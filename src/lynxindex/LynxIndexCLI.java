// @file_purpose Lynx Index CLI. Main command-line interface for text search indexing and retrieval
// @keywords CLI dispatch dispatchCaptured submit runStructured submitTask SubmitOptions getRequestScheduler closeRequestScheduler UserInputCallback runInteractive runNonInteractive REPL MCP ConsoleOutput NO_TUI_FLAG main initializeArgs getNextArg getUserInput setStrictNonInteractive setExitCode delegates DispatchScope CliRequests CliBase
package lynxindex;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.function.IntSupplier;

import lynxindex.tui.PlainShell;
import lynxindex.tui.TuiApp;
import lynxindex.tui.TuiLauncher;

public class LynxIndexCLI extends CliBase {

    /**
     * Answers an interactive question a command asks via {@link #getUserInput} on the
     * captured path ({@link #dispatchCaptured}), instead of reading stdin.
     * Return {@code null} for "no answer" (the default value is used, or the required
     * argument is reported missing); an empty answer behaves like pressing Enter.
     */
    @FunctionalInterface
    public interface UserInputCallback {
        String ask(String prompt, String defaultValue);
    }

    public static final String VERSION = "10.17.0";

    /** Per-thread dispatch state (console override, capture context, current request) and dispatch. */
    private final DispatchScope scope = new DispatchScope(this);
    /** Request-scheduler front door ({@link #submit} and friends). */
    private final CliRequests requests = new CliRequests(this, scope);
    private boolean isNonInteractiveMode;
    private boolean strictNonInteractive;

    private List<String> commandLineArgs;
    private int argIndex;
    private int exitCode = 0;

    public LynxIndexCLI() {
        this.isNonInteractiveMode = false;
        this.strictNonInteractive = false;
    }

    /**
     * Sets a non-zero exit code to be propagated to the process after runNonInteractive returns.
     * Inside a scheduler request ({@link #submit}) it sets that request's exit code instead.
     */
    public void setExitCode(int code) {
        RequestScheduler.Request r = scope.request();
        if (r != null) r.setExitCode(code); else this.exitCode = code;
    }

    /** True while the calling thread runs a request that came in over MCP (ticket 2300). */
    public boolean isMcpRequest() {
        RequestScheduler.Request r = scope.request();
        return r != null && r.origin() == RequestScheduler.Origin.MCP;
    }

    /** Returns the exit code set by the last command (0 = success); inside a request, the request's. */
    public int getExitCode() {
        RequestScheduler.Request r = scope.request();
        return r != null ? r.exitCode() : exitCode;
    }

    // ========== Arg access ==========

    public void initializeArgs(String[] args) {
        this.commandLineArgs = new ArrayList<>(Arrays.asList(args));
        this.argIndex = 0;
    }

    public String getNextArg() {
        if (scope.isCaptured()) return null;
        return argIndex < commandLineArgs.size() ? commandLineArgs.get(argIndex++) : null;
    }

    public String peekNextArg() {
        if (scope.isCaptured()) return null;
        return argIndex < commandLineArgs.size() ? commandLineArgs.get(argIndex) : null;
    }

    public boolean hasMoreArgs() {
        if (scope.isCaptured()) return false;
        return commandLineArgs != null && argIndex < commandLineArgs.size();
    }

    public List<String> getRemainingArgs() {
        if (scope.isCaptured()) return new ArrayList<>();
        return argIndex < commandLineArgs.size()
            ? commandLineArgs.subList(argIndex, commandLineArgs.size())
            : new ArrayList<>();
    }

    public String getUserInput(String prompt, String defaultValue) {
        if (hasMoreArgs()) {
            String arg = getNextArg();
            if (!isNonInteractiveMode) console.printInfo("Using argument: " + arg);
            return arg;
        }
        UserInputCallback ask = scope.captureAsk();
        if (ask != null) {
            String answer = ask.ask(prompt, defaultValue);
            if (answer == null) {
                return (defaultValue != null && !defaultValue.isEmpty()) ? defaultValue : null;
            }
            answer = answer.trim();
            return (answer.isEmpty() && defaultValue != null) ? defaultValue : answer;
        }
        if (isStrictNonInteractive()) {
            // Never block on stdin; return default or null (null signals missing required arg)
            return (defaultValue != null && !defaultValue.isEmpty()) ? defaultValue : null;
        }
        System.out.print(prompt);
        if (defaultValue != null && !defaultValue.isEmpty()) System.out.print(" [" + defaultValue + "]");
        System.out.print(": ");
        String line = readStdinLine();
        if (line == null) {
            // End of input: same answer as the strict non-interactive path (default, or null for a required value)
            System.out.println();
            return (defaultValue != null && !defaultValue.isEmpty()) ? defaultValue : null;
        }
        String input = line.trim();
        return (input.isEmpty() && defaultValue != null) ? defaultValue : input;
    }

    // ========== Accessors ==========

    /**
     * The console commands print to: inside a dispatch on this thread, the dispatch's output
     * console; everywhere else (other threads, background tasks) the base console.
     */
    public ConsoleOutput getConsole() {
        ConsoleOutput active = scope.activeConsole();
        return active != null ? active : console;
    }

    /**
     * Enables strict non-interactive mode: {@code getUserInput} never blocks on stdin,
     * returning the default value when available or {@code null} for required args.
     * Used by headless/MCP runs and the plain shell, where no prompt may block on stdin.
     */
    public void setStrictNonInteractive(boolean enabled) {
        this.strictNonInteractive = enabled;
    }

    public boolean isStrictNonInteractive() {
        return strictNonInteractive || scope.isCaptured();
    }

    // ========== Dispatch (implemented in DispatchScope) ==========

    /** Dispatches one input line with output to {@code out}; true if recognised. See {@link DispatchScope#dispatch}. */
    public boolean dispatch(ConsoleOutput out, String input) {
        return scope.dispatch(out, input);
    }

    /** MCP dispatch from pre-parsed args, captured semantics. See {@link DispatchScope#dispatchStructured}. */
    public boolean dispatchStructured(ConsoleOutput out, String hotword,
                                      String positional, Map<String, String> flags) {
        return scope.dispatchStructured(out, hotword, positional, flags);
    }

    /**
     * Runs one input line with its output captured into {@code sink} at a fixed width, using
     * the CLI console's colour setting and no question callback (questions get their default).
     *
     * @see #dispatchCaptured(String, CapturedOutput, IntSupplier, boolean, UserInputCallback)
     */
    public boolean dispatchCaptured(String input, CapturedOutput sink, int width) {
        return dispatchCaptured(input, sink, () -> width, console.areColorsEnabled(), null);
    }

    /** TUI dispatch (ticket 1962): output into {@code sink}, questions to {@code ask}. See {@link DispatchScope#dispatchCaptured}. */
    public boolean dispatchCaptured(String input, CapturedOutput sink, IntSupplier width,
                                    boolean colors, UserInputCallback ask) {
        return scope.dispatchCaptured(input, sink, width, colors, ask);
    }

    // ========== Request scheduler (ticket 1974, implemented in CliRequests) ==========

    /** Output settings of a {@link #submit(RequestScheduler.Origin, String, SubmitOptions)} request. */
    public static final class SubmitOptions {
        /** Current pane width for table fitting; {@code null} or {@code <= 0} = unlimited. */
        public IntSupplier width;
        /** Keep ANSI styling in the captured lines. */
        public boolean colors;
        /** Answers questions; {@code null} = defaults (strict non-interactive). */
        public UserInputCallback ask;
        /** Sees every output line as it is produced, in order (on the worker thread). */
        public CapturedOutput.LineListener lineListener;
        /** Sees spinner/progress status ({@code null} message = cleared). */
        public ConsoleOutput.StatusListener statusListener;
    }

    /** The request scheduler, created on first use; see {@link CliRequests#getRequestScheduler}. */
    public RequestScheduler getRequestScheduler() { return requests.getRequestScheduler(); }

    /** Closes the request scheduler (if created) and refuses new requests. Idempotent. */
    @Override
    void closeRequestScheduler() { requests.closeRequestScheduler(); }

    /** {@link #submit(RequestScheduler.Origin, String, SubmitOptions)} with default output settings. */
    public RequestScheduler.Request submit(RequestScheduler.Origin origin, String commandLine) {
        return submit(origin, commandLine, null);
    }

    /** Queues a command line as a scheduler request, the entry point of every front end. See {@link CliRequests#submit}. */
    public RequestScheduler.Request submit(RequestScheduler.Origin origin, String commandLine,
                                           SubmitOptions options) {
        return requests.submit(origin, commandLine, options);
    }

    /** Blocking {@link CliRequests#submitStructured} for the MCP transports, see {@link CliRequests#runStructured}. */
    public boolean runStructured(RequestScheduler.Origin origin, ConsoleOutput out, String hotword,
                                 String positional, Map<String, String> flags) throws InterruptedException {
        return requests.runStructured(origin, out, hotword, positional, flags);
    }

    /** Queues work that is not a command line (auto-refresh), see {@link CliRequests#submitTask}. */
    public RequestScheduler.Request submitTask(RequestScheduler.Origin origin, String label,
                                               CommandLane lane, RequestScheduler.Work work) {
        return requests.submitTask(origin, label, lane, work);
    }

    // ========== Run modes ==========

    public void runNonInteractive() {
        this.isNonInteractiveMode = true;
        while (hasMoreArgs()) {
            String input = getUserInput("idx>", PN.help);
            if (input.equals("exit") || input.equals("quit")) break;
            // An unknown command is also what a stray token after a command's arguments turns into (ticket 2982)
            if (!dispatch(console, input)) setExitCode(1);
        }
    }

    /**
     * Plain line prompt ({@code --no-tui}, no TTY, ticket 1969): banner, then one command per
     * input line via {@link PlainShell}; no raw terminal mode, no line editing or history.
     * The prompt is only printed when stdin is a terminal.
     */
    public void runInteractive() {
        printWelcome(console);
        PlainShell.run(this, System.in, Interactive.isTerminal() ? console.cyan("idx> ") : null, System.out);
        console.printInfo("Exiting...");
    }

    // ========== Main ==========

    /** Program flag: plain line prompt instead of the full-screen TUI (ticket 1968). */
    public static final String NO_TUI_FLAG = "--no-tui";

    public static void main(String[] args) {
        // --headless (ticket 1963): runtime + HTTP MCP, no interactive front end.
        List<String> argList = new ArrayList<>(Arrays.asList(args));
        boolean headless = argList.remove(AppRuntime.HEADLESS_FLAG);
        // --no-tui (ticket 1968): never start the full-screen UI, use the plain line prompt.
        boolean noTui = argList.remove(NO_TUI_FLAG);
        LynxIndexConfiguration.ConfigResolution res;
        try {
            res = LynxIndexConfiguration.resolveConfigPath(argList.toArray(new String[0]));
        } catch (IllegalArgumentException e) {
            System.err.println(e.getMessage());
            System.exit(1);
            return;
        }
        if (headless) {
            int code = AppRuntime.runHeadless(res);
            if (code != 0) System.exit(code);
            return;
        }
        // Ticket 1968: the TUI is the default on a TTY without a command. It owns its own
        // AppRuntime (one DB connection), so it starts before any CLI of this method exists.
        if (res.remainingArgs.length == 0 && !noTui && TuiApp.canRun()) {
            try {
                int code = TuiLauncher.runDefault(res.explicit ? res.path : null, res.autoRefresh);
                if (code != 0) System.exit(code);
            } catch (Exception e) {
                System.err.println("Fatal error: " + e.getMessage());
                e.printStackTrace();
                System.exit(1);
            }
            return;
        }

        LynxIndexCLI cli = new LynxIndexCLI();
        try {
            cli.initializeArgs(res.remainingArgs);
            if (res.explicit) cli.setConfigPath(res.path);
            if (res.autoRefresh) cli.setAutoRefreshArg(true);
            cli.initialize();
            if (res.remainingArgs.length > 0) {
                cli.runNonInteractive();
                int code = cli.getExitCode();
                if (code != 0) System.exit(code);
            } else {
                cli.runInteractive();
            }
        } catch (Exception e) {
            System.err.println("Fatal error: " + e.getMessage());
            e.printStackTrace();
            System.exit(1);
        } finally {
            cli.close();
        }
    }
}
