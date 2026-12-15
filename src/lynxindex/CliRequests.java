// @file_purpose Request-scheduler front door of a LynxIndexCLI: lazily created RequestScheduler, submit/submitStructured/runStructured/submitTask, binding the current request per worker thread
// @keywords CliRequests getRequestScheduler closeRequestScheduler requestSchedulerClosed submit submitStructured runStructured submitTask asRequest SubmitOptions RequestRejectedException publishRequestState Origin Work lane worker exit code
package lynxindex;

import java.util.Map;

import lynxindex.LynxIndexCLI.SubmitOptions;

/**
 * Runs commands and tasks as {@link RequestScheduler} requests (ticket 1974; moved out of
 * LynxIndexCLI unchanged by ticket 2130). {@link LynxIndexCLI} keeps the public delegates.
 * The per-thread console and current request are the ones of the CLI's {@link DispatchScope}.
 */
final class CliRequests {

    private final LynxIndexCLI cli;
    private final DispatchScope scope;
    /** Created on first use ({@link #getRequestScheduler()}); closed by {@link LynxIndexCLI#close()}. */
    private RequestScheduler requestScheduler;
    private boolean requestSchedulerClosed;

    CliRequests(LynxIndexCLI cli, DispatchScope scope) {
        this.cli = cli;
        this.scope = scope;
    }

    /**
     * The process's request scheduler, created on first use (so a one-shot non-interactive run
     * starts no scheduler threads unless it needs them) and closed by {@link LynxIndexCLI#close()}.
     *
     * @throws RequestScheduler.RequestRejectedException after {@link LynxIndexCLI#close()}
     */
    synchronized RequestScheduler getRequestScheduler() {
        if (requestScheduler == null) {
            if (requestSchedulerClosed) {
                throw new RequestScheduler.RequestRejectedException("scheduler is shut down");
            }
            requestScheduler = new RequestScheduler();
            // Every state change becomes an event-bus event (ticket 1983, for the Tasks view).
            requestScheduler.addListener(cli.getEventBus()::publishRequestState);
        }
        return requestScheduler;
    }

    /** Closes the request scheduler (if created) and refuses new requests. Idempotent. */
    void closeRequestScheduler() {
        RequestScheduler s;
        synchronized (this) {
            requestSchedulerClosed = true;
            s = requestScheduler;
        }
        if (s != null) s.close();
    }

    /**
     * The single entry point to run any command from any front end (ticket 1974): classifies the
     * line by its command's lane, queues it in the {@link RequestScheduler} as {@code origin} and
     * returns at once. The returned request gives the queue position
     * ({@link RequestScheduler#queuePosition}), cancel ({@link RequestScheduler#cancel}), the
     * captured output ({@link RequestScheduler.Request#output()}, streamed through
     * {@link SubmitOptions#lineListener} as lines are produced), and when finished the state and
     * {@link RequestScheduler.Request#exitCode() exit code}.
     *
     * <p>The command runs on a scheduler worker through {@link DispatchScope#dispatchCaptured}, so its output
     * console, question callback and exit code are that worker thread's alone; the command
     * registry still applies the lane locking and DB gate per command (DESIGN.md §9b), and the
     * request's {@link CancelToken} is bound while it runs. An unknown command prints its error
     * and ends DONE with exit code 1; a command that throws prints {@code Error: <message>},
     * exit code 1, and ends FAILED.
     *
     * @throws RequestScheduler.RequestRejectedException when the lane queue is full or shut down
     * @throws IllegalArgumentException for an empty line
     */
    RequestScheduler.Request submit(RequestScheduler.Origin origin, String commandLine,
                                    SubmitOptions options) {
        String line = commandLine == null ? "" : commandLine.trim();
        if (line.isEmpty()) throw new IllegalArgumentException("empty command line");
        SubmitOptions o = options != null ? options : new SubmitOptions();
        CapturedOutput sink = new CapturedOutput();
        sink.setLineListener(o.lineListener);
        sink.setStatusListener(o.statusListener);
        return getRequestScheduler().submit(origin, line, cli.getCommandRegistry().laneOfLine(line), sink, r -> {
            boolean found;
            try {
                found = asRequest(r, () -> scope.dispatchCaptured(line, sink, o.width, o.colors, o.ask));
            } catch (RuntimeException e) {
                if (!(e instanceof java.util.concurrent.CancellationException)) {
                    r.setExitCode(1);
                    sink.stream().println("Error: " + (e.getMessage() != null ? e.getMessage() : e.toString()));
                    sink.flushPartial();
                }
                throw e;
            }
            if (!found) r.setExitCode(1);
        });
    }

    /**
     * Structured variant of {@link #submit} for MCP tool calls: queues
     * {@link DispatchScope#dispatchStructured} as {@code origin} in the tool command's lane. Output goes to
     * {@code out} (the request has no captured output); {@code found} receives whether the tool
     * was recognised.
     */
    RequestScheduler.Request submitStructured(RequestScheduler.Origin origin, ConsoleOutput out,
                                              String hotword, String positional,
                                              Map<String, String> flags,
                                              java.util.concurrent.atomic.AtomicBoolean found) {
        String label = hotword + (positional != null && !positional.isEmpty() ? " " + positional : "");
        return getRequestScheduler().submit(origin, label, cli.getCommandRegistry().laneOfCommand(hotword.toLowerCase()), null, r -> {
            boolean f = asRequest(r, () -> scope.dispatchStructured(out, hotword, positional, flags));
            if (found != null) found.set(f);
            if (!f) r.setExitCode(1);
        });
    }

    /**
     * Blocking form of {@link #submitStructured} used by the MCP transports: waits for the
     * request and returns whether the tool was recognised. A failure of the command is rethrown
     * (unchecked, the original when it was unchecked).
     *
     * @throws RequestScheduler.RequestRejectedException when the lane queue is full
     */
    boolean runStructured(RequestScheduler.Origin origin, ConsoleOutput out, String hotword,
                          String positional, Map<String, String> flags) throws InterruptedException {
        java.util.concurrent.atomic.AtomicBoolean found = new java.util.concurrent.atomic.AtomicBoolean(true);
        RequestScheduler.Request r = submitStructured(origin, out, hotword, positional, flags, found);
        try {
            r.await();
        } catch (InterruptedException e) {
            try {
                getRequestScheduler().cancel(r.id());
            } catch (RequestScheduler.RequestRejectedException closed) {
                // scheduler already shut down: it cancelled the request itself
            }
            throw e;
        }
        Throwable err = r.error();
        if (r.state() == RequestScheduler.State.FAILED && err != null) {
            if (err instanceof RuntimeException re) throw re;
            if (err instanceof Error er) throw er;
            throw new RuntimeException(err.getMessage(), err);
        }
        return found.get();
    }

    /**
     * Queues work that is not a command line (auto-refresh, ticket 1974) as a scheduler request.
     * While it runs, {@link LynxIndexCLI#getConsole()} on the worker thread prints into the request's
     * captured output (plain, unlimited width) and {@link LynxIndexCLI#setExitCode} sets the request's code.
     * In the {@link CommandLane#EXCLUSIVE exclusive} lane the work also holds the command
     * registry's exclusive lock ({@link CommandRegistry#runExclusive}), so it never overlaps an
     * exclusive command dispatched outside the scheduler. The work takes its own DB units
     * (read units / write chunks); the request's cancel token is bound.
     */
    RequestScheduler.Request submitTask(RequestScheduler.Origin origin, String label,
                                        CommandLane lane, RequestScheduler.Work work) {
        CapturedOutput sink = new CapturedOutput();
        return getRequestScheduler().submit(origin, label, lane, sink, r -> {
            CapturedConsole out = new CapturedConsole(sink, false, null);
            ConsoleOutput prevActive = scope.dispatchConsole.get();
            RequestScheduler.Request prevRequest = scope.currentRequest.get();
            scope.dispatchConsole.set(out);
            scope.currentRequest.set(r);
            try {
                if (lane == CommandLane.EXCLUSIVE) {
                    cli.getCommandRegistry().runExclusive(() -> work.run(r));
                } else {
                    work.run(r);
                }
            } finally {
                scope.restoreDispatchConsole(prevActive);
                if (prevRequest == null) scope.currentRequest.remove(); else scope.currentRequest.set(prevRequest);
                sink.flushPartial();
            }
        });
    }

    /** Runs {@code body} with {@code r} as the thread's current request (exit codes land on it). */
    private boolean asRequest(RequestScheduler.Request r, java.util.function.BooleanSupplier body) {
        RequestScheduler.Request prev = scope.currentRequest.get();
        scope.currentRequest.set(r);
        try {
            return body.getAsBoolean();
        } finally {
            if (prev == null) scope.currentRequest.remove(); else scope.currentRequest.set(prev);
        }
    }
}
