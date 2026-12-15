// @file_purpose Registry for managing and dispatching CLI commands
// @keywords execute executeStructured hotword findCommand generateHelp generateDetailedHelp generateCompactCommandList runExclusive ExclusiveBody laneOfLine laneOfCommand printHelp printCommandHelp
package lynxindex;
import lynxindex.commands.*;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class CommandRegistry {

    private final List<Command> commands = new ArrayList<>();
    /** Scheduler lane per INTERNAL name (tickets 1971, 3052); every registered command has one. */
    private final Map<String, CommandLane> lanes = new HashMap<>();
    private final BackgroundTaskRunner runner;
    /** Group id to title, in group-file order (ticket 2040). */
    private final Map<String, String> groupOrder = new java.util.LinkedHashMap<>();

    public CommandRegistry(BackgroundTaskRunner runner) {
        this.runner = runner;
    }

    /**
     * Serialises exclusive-lane commands from every front end (prompt, MCP, nested dispatch):
     * one exclusive command at a time, fair (FIFO). Reentrant, so an exclusive command may
     * dispatch another one ({@code verify --fix} -> {@code reindex}). Read-lane commands never
     * take it. Lock order: exclusive lock -> command lock -> DB gate.
     */
    private final java.util.concurrent.locks.ReentrantLock exclusiveLock =
        new java.util.concurrent.locks.ReentrantLock(true);

    /**
     * Find and execute a command by hotword under its lane's locking (ticket 1975, DESIGN.md §9b):
     * <ul>
     *   <li><b>read lane:</b> the command's own lock, then the shared read side of the
     *       {@link Database} gate for the whole command. Reads run concurrently with each other
     *       and wait at most for the one write chunk that is running when they arrive.</li>
     *   <li><b>exclusive lane:</b> {@link #exclusiveLock}, background tasks paused (bounded
     *       wait), the command's own lock; then a {@link Command#isChunked() chunked} command
     *       runs with no gate held (it takes short read units / write chunks itself), and any
     *       other exclusive command runs as one write chunk.</li>
     * </ul>
     * Returns false if the hotword is not recognised.
     */
    public boolean execute(LynxIndexCLI cli, String hotword, String arg) {
        Command cmd = findCommand(hotword);
        if (cmd == null) return false;
        runInLane(cli, cmd, () -> cmd.execute(cli, arg));
        return true;
    }

    /**
     * Structured dispatch variant used by the MCP server.
     * Bypasses CLI arg-string tokenization; see {@link Command#executeStructured}.
     * Same lane locking as {@link #execute}.
     */
    public boolean executeStructured(LynxIndexCLI cli, String hotword,
                                     String positional, Map<String, String> flags) {
        Command cmd = findCommand(hotword);
        if (cmd == null) return false;
        runInLane(cli, cmd, () -> cmd.executeStructured(cli, positional, flags));
        return true;
    }

    /**
     * Runs {@code body} in the command's lane with its cancellation policy (ticket 1973): an
     * uncancellable command runs under {@link CancelToken#shield()} (a cancel request is ignored);
     * a cancellable one sees the caller's token, is refused before it starts when that token is
     * already cancelled, and its {@link CancelledException} gets exactly one
     * {@code Cancelled: <command> - <where it stopped>} output line before it propagates (the
     * scheduler then ends the request CANCELLED).
     */
    private void runInLane(LynxIndexCLI cli, Command cmd, Runnable body) {
        if (!cmd.isCancellable()) {
            try (CancelToken.Scope ignored = CancelToken.shield()) {
                runLocked(cmd, body);
            }
            return;
        }
        try {
            CancelToken.current().throwIfCancelled("cancelled before it started");
            runLocked(cmd, () -> {
                // Re-check once the locks are held: the request may have waited for them.
                CancelToken.current().throwIfCancelled("cancelled before it started");
                body.run();
            });
        } catch (CancelledException e) {
            if (!e.isReported()) {
                e.markReported();
                cli.getConsole().printWarning("Cancelled: " + cmd.getHotword() + " - " + e.getMessage());
            }
            throw e;
        }
    }

    /** Body of {@link #runExclusive}; may throw any exception. */
    @FunctionalInterface
    public interface ExclusiveBody {
        void run() throws Exception;
    }

    /**
     * Runs work that is not a registered command (auto-refresh, ticket 1974) under the same
     * exclusive-lane locking as an exclusive command: {@link #exclusiveLock}, background tasks
     * paused. No DB gate is taken; the body takes its own read units and write chunks, like a
     * {@link Command#isChunked() chunked} command. So such work never runs at the same time as
     * an exclusive command dispatched outside the request scheduler (non-interactive CLI, plain
     * shell, nested dispatch).
     */
    public void runExclusive(ExclusiveBody body) throws Exception {
        exclusiveLock.lock();
        try {
            if (runner != null) runner.pause();
            try {
                body.run();
            } finally {
                if (runner != null) runner.resume();
            }
        } finally {
            exclusiveLock.unlock();
        }
    }

    private void runLocked(Command cmd, Runnable body) {
        if (lanes.get(cmd.getInternalName()) == CommandLane.READ) {
            cmd.runLock().lock();
            try {
                Database.acquireRead();
                try {
                    body.run();
                } finally {
                    Database.releaseRead();
                }
            } finally {
                cmd.runLock().unlock();
            }
            return;
        }
        exclusiveLock.lock();
        try {
            if (runner != null) runner.pause();
            try {
                cmd.runLock().lock();
                try {
                    if (cmd.isChunked()) {
                        body.run();
                    } else {
                        Database.acquireWrite();
                        try {
                            body.run();
                        } finally {
                            Database.releaseWrite();
                        }
                    }
                } finally {
                    cmd.runLock().unlock();
                }
            } finally {
                if (runner != null) runner.resume();
            }
        } finally {
            exclusiveLock.unlock();
        }
    }

    /**
     * Registers a command with its scheduler lane (ticket 1971). The lane is mandatory: generated
     * registrations take it from {@code lane(...)} in commands.def, ad-hoc registrations (tests)
     * must state it explicitly. Rule: writes the DB/Meilisearch or holds the DB for long ->
     * {@link CommandLane#EXCLUSIVE}; otherwise {@link CommandLane#READ}.
     */
    public void register(Command command, CommandLane lane) {
        if (lane == null) {
            throw new IllegalArgumentException("Command '" + command.getHotword() + "' needs a lane");
        }
        checkNameFree(command);
        commands.add(command);
        lanes.put(command.getInternalName(), lane);
    }

    /**
     * Tickets 2040, 3052: the public name, the internal name and the aliases of a new command must not
     * equal the public name, internal name or an alias of an already registered command
     * (case-insensitive); the generator checks the same at generation time. A command's internal
     * name may equal its own public name; any other repeated name of one command is an error.
     */
    private void checkNameFree(Command command) {
        List<String> names = new ArrayList<>();
        names.add(command.getHotword());
        if (!command.getInternalName().equalsIgnoreCase(command.getHotword())) names.add(command.getInternalName());
        names.addAll(command.getAliases());
        for (String name : names) {
            for (Command other : commands) {
                if (other.matches(name)) {
                    throw new IllegalArgumentException("Command name '" + name + "' of '"
                        + command.getHotword() + "' collides with command '" + other.getHotword() + "'");
                }
            }
        }
        for (int i = 0; i < names.size(); i++) {
            for (int j = i + 1; j < names.size(); j++) {
                if (names.get(i).equalsIgnoreCase(names.get(j))) {
                    throw new IllegalArgumentException("Command name '" + names.get(j) + "' of '"
                        + command.getHotword() + "' is declared twice");
                }
            }
        }
    }

    /**
     * Declares a command group; the registration order of groups is the order of the group
     * headings in {@link #generateHelp} (ticket 2040). Called by the generated CommandRegistrar
     * in group-file order.
     */
    public void registerGroup(String id, String title) {
        groupOrder.putIfAbsent(id, title);
    }

    /**
     * Scheduler lane of a registered command, looked up by public name, internal name or alias (case-insensitive, as in
     * dispatch). For an MCP tool pass {@code McpToolRegistrar.commandOf(tool)}.
     *
     * @throws IllegalArgumentException if no such command is registered
     */
    public CommandLane laneOf(String commandName) {
        Command cmd = findCommand(commandName);
        if (cmd == null) {
            throw new IllegalArgumentException("Unknown command: " + commandName);
        }
        return lanes.get(cmd.getInternalName());
    }

    /**
     * Scheduler lane of an input line: its command's lane ({@link #laneOf});
     * {@code help} and unknown commands are read lane (they only print).
     */
    public CommandLane laneOfLine(String commandLine) {
        String hotword = commandLine == null ? "" : commandLine.trim().split("\\s+", 2)[0].toLowerCase();
        return laneOfCommand(hotword);
    }

    /** Lane of a lower-case hotword; {@code help} and unknown commands are read lane. */
    CommandLane laneOfCommand(String hotword) {
        if (hotword.isEmpty() || hotword.equals(PN.help) || hotword.equals("--help") || hotword.equals("-h")) {
            return CommandLane.READ;
        }
        try {
            return laneOf(hotword);
        } catch (IllegalArgumentException unknown) {
            return CommandLane.READ;
        }
    }

    /**
     * Ticket 3056: the one-line hint for a command typed by its internal (old) name: {@code Note: find_element is now
     * search_by_element (the old name still works).} {@code null} when the name is the public name, an unknown name
     * or the name of a command whose public name equals its entity name. The old names stay accepted forever.
     */
    public String renameHint(String typed) {
        if (typed == null) return null;
        Command cmd = findCommand(typed);
        if (cmd == null || cmd.getHotword().equalsIgnoreCase(typed)) return null;
        return "Note: " + typed + " is now " + cmd.getHotword() + " (the old name still works).";
    }

    public Command findCommand(String hotword) {
        for (Command cmd : commands) {
            if (cmd.matches(hotword)) return cmd;
        }
        return null;
    }

    public List<Command> getAllCommands() {
        return new ArrayList<>(commands);
    }

    public int size() { return commands.size(); }

    /**
     * Commands by group heading, the single grouping used by {@link #generateHelp} and
     * {@link #generateCompactCommandList}: group-file order, empty groups skipped. The key is the
     * group title; ungrouped commands (hand-registered in tests) come last under "Ungrouped", or
     * under a null key when no command has a group at all. Commands are already in help order
     * (alphabetical inside a group, registration order for the ungrouped).
     */
    private Map<String, List<Command>> groupedCommands() {
        Map<String, List<Command>> sortedGroups = new java.util.LinkedHashMap<>();
        for (Map.Entry<String, List<Command>> e : unsortedGroups().entrySet()) {
            sortedGroups.put(e.getKey(), sortedForHelp(e.getKey(), e.getValue()));
        }
        return sortedGroups;
    }

    private Map<String, List<Command>> unsortedGroups() {
        Map<String, List<Command>> byGroup = new java.util.LinkedHashMap<>();
        for (String id : groupOrder.keySet()) byGroup.put(id, new ArrayList<>());
        List<Command> ungrouped = new ArrayList<>();
        for (Command cmd : commands) {
            if (cmd.getGroup() == null) ungrouped.add(cmd);
            else byGroup.computeIfAbsent(cmd.getGroup(), k -> new ArrayList<>()).add(cmd);
        }
        Map<String, List<Command>> result = new java.util.LinkedHashMap<>();
        for (Map.Entry<String, List<Command>> e : byGroup.entrySet()) {
            if (e.getValue().isEmpty()) continue;
            String title = groupOrder.get(e.getKey());
            if (title == null) title = e.getValue().get(0).getGroupTitle();
            result.put(title, e.getValue());
        }
        if (!ungrouped.isEmpty()) result.put(ungrouped.size() == commands.size() ? null : "Ungrouped", ungrouped);
        return result;
    }

    /**
     * Every command in the order {@code help} lists them (ticket 2042): group-file order,
     * alphabetical within a group; ungrouped commands last in registration order. The TUI completion
     * uses it so Tab lists commands like {@code help} does.
     */
    public List<Command> getCommandsInHelpOrder() {
        List<Command> out = new ArrayList<>();
        for (List<Command> cmds : groupedCommands().values()) out.addAll(cmds);
        return out;
    }

    private static List<Command> sortedForHelp(String title, List<Command> cmds) {
        List<Command> sorted = new ArrayList<>(cmds);
        if (title != null && !"Ungrouped".equals(title)) {
            sorted.sort((a, b) -> a.getHotword().compareToIgnoreCase(b.getHotword()));
        }
        return sorted;
    }

    /**
     * Command list under one heading per group, in group-file order; alphabetical within a group
     * (ticket 2040). Commands without a group (hand-registered in tests) come last.
     */
    public String generateHelp(ConsoleOutput console) {
        StringBuilder sb = new StringBuilder("\n")
            .append(console.bold("Available Commands:")).append("\n\n");
        for (Map.Entry<String, List<Command>> e : groupedCommands().entrySet()) {
            appendGroup(sb, console, e.getKey(), e.getValue());
        }
        sb.append(console.bold("Other Commands:")).append("\n");
        for (String[] o : otherCommands()) {
            sb.append("  ").append("exit".equals(o[0]) ? console.red(o[0]) : console.green(o[0])).append(" - ").append(o[1]).append("\n");
        }
        sb.append("\n");
        return sb.toString();
    }

    /**
     * The "Other Commands" block of {@code help} as {name, description} pairs, shared with the TUI
     * Help view (ticket 3080).
     */
    public static List<String[]> otherCommands() {
        return List.of(
            new String[] {PN.help, "Show this help message"},
            new String[] {PN.help + " <command>", "Show detailed help for a command"},
            new String[] {"exit", "Exit the application"});
    }

    private void appendGroup(StringBuilder sb, ConsoleOutput console, String title, List<Command> cmds) {
        if (title != null) sb.append(console.bold(title)).append("\n");
        for (Command cmd : cmds) {
            sb.append("  ").append(cmd.getHelpLine(console)).append("\n");
            String usage = cmd.getUsageTemplate();
            if (usage != null && !usage.isEmpty())
                sb.append("    Usage: ").append(cmd.getHotword()).append(" ").append(usage).append("\n");
        }
        sb.append("\n");
    }

    /** Prints the full help (the {@code help} line of a dispatch) to {@code out}. */
    void printHelp(ConsoleOutput out) {
        out.println("");
        out.println(out.boldBlue("=== Lynx Index - Available Commands ==="));
        out.println("  Config: " + out.bold("--config <path>") + " or env var " + out.bold("LYNX_INDEX_CONFIG=<path>") + " to specify the configuration file.");
        out.println("  Start with '" + PN.search + "' for content, '" + PN.find_files + "' for filenames, '" + PN.find_element + "' or '" + PN.outline + "' for structure");
        out.println(generateHelp(out));
    }

    /** Prints the detailed help of one command ({@code help <cmd>}), or an unknown-command error. */
    void printCommandHelp(ConsoleOutput out, String hotword) {
        String help = generateDetailedHelp(out, hotword);
        if (help == null) {
            out.printError(RemovedTools.unknownMessage("command", hotword));
            out.println("Use '" + PN.help + "' to see all available commands.");
        } else {
            out.println("");
            // the title shows the public name, also when the help was asked by the hidden internal name (ticket 3052)
            out.println(out.boldBlue("=== Command Help: " + findCommand(hotword).getHotword() + " ==="));
            out.println(help);
            String hint = renameHint(hotword);
            if (hint != null) out.println(hint);
        }
    }

    public String generateDetailedHelp(ConsoleOutput console, String hotword) {
        Command cmd = findCommand(hotword);
        return cmd != null ? cmd.getDetailedHelp() : null;
    }

    /**
     * Compact one-line-per-command list for the welcome banner, under one heading line per group
     * (same grouping and order as {@link #generateHelp}, no blank lines; ticket 2041).
     */
    public String generateCompactCommandList(ConsoleOutput console) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, List<Command>> e : groupedCommands().entrySet()) {
            String title = e.getKey();
            if (title != null) sb.append(console.cyan(title)).append("\n");
            for (Command cmd : e.getValue()) {
                String usage = cmd.getUsageTemplate();
                String full = cmd.getHotword() + (usage != null && !usage.isEmpty() ? " " + usage : "");
                sb.append("  ").append(console.bold(full));
                sb.append(" ".repeat(Math.max(0, 35 - full.length()))).append("- ").append(cmd.getDescription()).append("\n");
            }
        }
        return sb.toString();
    }
}
