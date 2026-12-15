// @file_purpose Per-thread dispatch state of a LynxIndexCLI (output console override, captured-dispatch context, current scheduler request) and the dispatch entry points that set and restore it
// @keywords DispatchScope dispatchConsole captureContext CaptureContext currentRequest ThreadLocal restoreDispatchConsole dispatch dispatchStructured dispatchCaptured CapturedConsole captureAsk isCaptured per-thread console exit code request
package lynxindex;

import java.util.Map;
import java.util.function.IntSupplier;

import lynxindex.LynxIndexCLI.UserInputCallback;

/**
 * The per-thread state of one {@link LynxIndexCLI} and the dispatch methods that bind it
 * (ticket 2130, moved out of LynxIndexCLI unchanged). Every entry point saves the previous
 * value of each ThreadLocal it sets and restores it in a {@code finally} block, so nested
 * dispatches (e.g. a command dispatching another one) restore the outer state.
 * {@link CliRequests} binds {@link #dispatchConsole} and {@link #currentRequest} the same way.
 */
final class DispatchScope {

    private final LynxIndexCLI cli;
    /**
     * Per-thread console override set for the duration of a dispatch (ticket 1963). A dispatch
     * no longer swaps the shared field, so a background thread calling {@link LynxIndexCLI#getConsole()}
     * while a foreground command runs keeps writing to the base console instead of leaking
     * into that command's captured output (e.g. an MCP response).
     */
    final ThreadLocal<ConsoleOutput> dispatchConsole = new ThreadLocal<>();
    /**
     * Per-thread state of a captured dispatch ({@link #dispatchCaptured}): queued program args
     * hidden, strict non-interactive semantics, and the question callback (ticket 1975). Kept
     * per thread instead of swapping the shared fields, so a captured prompt command and MCP
     * calls on other threads can run at the same time without seeing each other's state.
     * Foreground dispatch is no longer serialised by one CLI-wide lock: the
     * {@link CommandRegistry} runs read-lane commands concurrently (shared DB read side) and
     * exclusive-lane commands one at a time. See DESIGN.md §9b.
     */
    private static final class CaptureContext {
        final UserInputCallback ask;
        CaptureContext(UserInputCallback ask) { this.ask = ask; }
    }

    private final ThreadLocal<CaptureContext> captureContext = new ThreadLocal<>();
    /**
     * The scheduler request the calling thread is running (ticket 1974), so a command's
     * {@link LynxIndexCLI#setExitCode} lands on that request instead of the process-wide exit code.
     */
    final ThreadLocal<RequestScheduler.Request> currentRequest = new ThreadLocal<>();

    DispatchScope(LynxIndexCLI cli) {
        this.cli = cli;
    }

    /** The calling thread's dispatch console, or {@code null} outside a dispatch. */
    ConsoleOutput activeConsole() { return dispatchConsole.get(); }

    /** True while the calling thread runs a captured or structured dispatch. */
    boolean isCaptured() { return captureContext.get() != null; }

    /** Question callback of the calling thread's captured dispatch, or {@code null}. */
    UserInputCallback captureAsk() {
        CaptureContext captured = captureContext.get();
        return captured != null ? captured.ask : null;
    }

    /** The scheduler request the calling thread runs, or {@code null}. */
    RequestScheduler.Request request() { return currentRequest.get(); }

    /**
     * Dispatches a single input line, routing output through {@code out}.
     * The console is swapped for the duration of the call so all
     * {@code cli.getConsole()} calls inside command implementations use {@code out}.
     * Returns {@code true} if the command was recognised, {@code false} otherwise.
     */
    boolean dispatch(ConsoleOutput out, String input) {
        String[] parts = input.split("\\s+", 2);
        String command = parts[0].toLowerCase();
        String arg = parts.length > 1 ? parts[1] : "";

        boolean helpSkill = command.equals(PN.help) && (arg.trim().startsWith("--skill") || arg.trim().startsWith("--reports") || arg.trim().startsWith("--topic"));
        if (!helpSkill && (command.equals(PN.help) || command.equals("--help") || command.equals("-h"))) {
            // "help --skill ..." falls through to HelpCommand (the agent skill file / quick reference)
            if (arg.isEmpty()) cli.getCommandRegistry().printHelp(out);
            else cli.getCommandRegistry().printCommandHelp(out, arg);
            return true;
        }

        ConsoleOutput prevActive = dispatchConsole.get();
        ConsoleOutput prev = cli.getConsole();
        out.setOutputMode(prev.getOutputMode());
        out.setPlainMaxWidth(prev.getPlainMaxWidth());
        dispatchConsole.set(out);
        boolean found;
        try {
            found = cli.getCommandRegistry().execute(cli, command, arg);
            // old name used: accepted, answered with a one-line hint after the result (ticket 3056)
            String hint = found ? cli.getCommandRegistry().renameHint(command) : null;
            if (hint != null) out.println(hint);
        } finally {
            prev.setOutputMode(out.getOutputMode());
            restoreDispatchConsole(prevActive);
        }
        if (!found) {
            out.printError(RemovedTools.unknownMessage("command", command));
        }
        return found;
    }

    /**
     * Structured dispatch used by the MCP server: populates command args directly from
     * pre-parsed values rather than re-tokenizing a CLI arg string, which avoids
     * injection issues when positional text contains "--flag" patterns.
     *
     * <p>Output is routed through {@code out} for the duration of the call, with {@code out}'s
     * own settings (ticket 1982): unlike {@link #dispatch} it neither copies the output mode and
     * plain width of the shared console into {@code out} nor writes a mode change back, so an MCP
     * call ({@link McpProtocolHandler#newMcpConsole}: plain, no colours) and the prompt never
     * switch each other's console. The call runs with captured-dispatch semantics: queued program
     * arguments are hidden and questions get their default (strict non-interactive), whatever the
     * CLI-wide {@link LynxIndexCLI#setStrictNonInteractive} flag says.
     * Returns {@code true} if the hotword was recognised, {@code false} otherwise.
     */
    boolean dispatchStructured(ConsoleOutput out, String hotword,
                               String positional, Map<String, String> flags) {
        ConsoleOutput prevActive = dispatchConsole.get();
        CaptureContext prevCtx = captureContext.get();
        dispatchConsole.set(out);
        captureContext.set(new CaptureContext(null));
        boolean found;
        try {
            found = cli.getCommandRegistry().executeStructured(cli, hotword, positional, flags);
        } finally {
            if (prevCtx == null) captureContext.remove(); else captureContext.set(prevCtx);
            restoreDispatchConsole(prevActive);
        }
        if (!found) {
            out.printError(RemovedTools.unknownMessage("tool", hotword));
        }
        return found;
    }

    void restoreDispatchConsole(ConsoleOutput prevActive) {
        if (prevActive == null) dispatchConsole.remove(); else dispatchConsole.set(prevActive);
    }

    /**
     * Structured entry point for the TUI (ticket 1962): runs one input line like
     * {@link #dispatch} but with all output going into {@code sink} (line by line, ANSI styling
     * kept when {@code colors} is on, tables stored structurally so they re-flow on resize) and
     * never touching {@code System.out}, {@code System.err} or {@code System.in}:
     * <ul>
     *   <li>output goes through a {@link CapturedConsole} fitted to {@code width};</li>
     *   <li>spinners/progress are reported to {@code sink}'s status listener;</li>
     *   <li>questions from {@link LynxIndexCLI#getUserInput} go to {@code ask}; with {@code ask == null}
     *       strict non-interactive semantics apply (default value, or null for a required arg);</li>
     *   <li>queued program arguments are hidden for the call, so a command never consumes them.</li>
     * </ul>
     * A trailing unterminated line is committed when the command returns.
     * Safe to call from any thread: the capture state is per thread, and the command registry
     * applies the lane locking (DESIGN.md §9b).
     *
     * @return {@code true} if the command was recognised
     */
    boolean dispatchCaptured(String input, CapturedOutput sink, IntSupplier width,
                             boolean colors, UserInputCallback ask) {
        CapturedConsole out = new CapturedConsole(sink, colors, width);
        CaptureContext prevCtx = captureContext.get();
        captureContext.set(new CaptureContext(ask));
        try {
            return dispatch(out, input == null ? "" : input.trim());
        } finally {
            if (prevCtx == null) captureContext.remove(); else captureContext.set(prevCtx);
            sink.flushPartial();
        }
    }
}
