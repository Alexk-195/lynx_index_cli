// @file_purpose Base class for all CLI commands
// @keywords execute executeImpl hotword CommandArgsContainer parameters usageTemplate
package lynxindex.commands;
import lynxindex.*;

import java.util.List;
import java.util.Map;

public abstract class Command {

    private final String hotword;
    private final String description;
    private final String usageTemplate;
    private final List<CommandParameter> parameters;

    /**
     * Typed argument container used by code-generated commands (see commands/commands.jtl).
     * Hand-written commands that override {@link #execute(LynxIndexCLI, String)} can ignore
     * this field; it stays empty for them.
     */
    protected final CommandArgsContainer args = new CommandArgsContainer();

    /** Use when the command exposes typed, named parameters (e.g. interactive prompts). */
    protected Command(String hotword, String description, List<CommandParameter> parameters) {
        this.hotword = hotword;
        this.description = description;
        this.usageTemplate = null;
        this.parameters = parameters != null ? parameters : List.of();
    }

    /** Use when the command takes a free-form argument string described by a usage template. */
    protected Command(String hotword, String description, String usageTemplate) {
        this.hotword = hotword;
        this.description = description;
        this.usageTemplate = usageTemplate;
        this.parameters = List.of();
    }

    /**
     * Use for generated commands whose argument layout lives in {@link #args}.
     * The usage line is derived from the container at runtime.
     */
    protected Command(String hotword, String description) {
        this.hotword = hotword;
        this.description = description;
        this.usageTemplate = null;
        this.parameters = List.of();
    }

    /**
     * Default dispatcher: parses the raw argument string through {@link #args}
     * and delegates to {@link #executeImpl(LynxIndexCLI)} on success.
     *
     * <p>Hand-written commands still override this directly during the
     * transition; once migrated to the def-file pipeline they only override
     * {@link #executeImpl(LynxIndexCLI)}.
     */
    public void execute(LynxIndexCLI cli, String arg) {
        // For generated commands with a positional text arg: if no inline arg was supplied,
        // consume the next queued CLI arg (supports: ./run.sh run add_note "text here").
        // Skip if the next token looks like a flag (starts with "--"): it belongs to the flag loop below.
        if ((arg == null || arg.isEmpty()) && args.getTextArgument() != null && cli.hasMoreArgs()) {
            String peek = cli.peekNextArg();
            if (peek != null && !peek.startsWith("--")) {
                arg = cli.getNextArg();
            }
        }
        // Consume remaining CLI args that look like flags (--flag [value]) so they are not
        // dispatched as separate commands (e.g. runCommand("db_gc", "--dry-run")).
        if (!args.getFlags().isEmpty()) {
            StringBuilder extra = new StringBuilder(arg == null ? "" : arg);
            while (cli.hasMoreArgs()) {
                String peek = cli.peekNextArg();
                if (peek == null || !peek.startsWith("--")) break;
                String flag = cli.getNextArg();
                if (extra.length() > 0) extra.append(" ");
                extra.append(flag);
                // Consume the value token if it does not start with '--'
                if (cli.hasMoreArgs()) {
                    String val = cli.peekNextArg();
                    if (val != null && !val.startsWith("--")) {
                        String rawVal = cli.getNextArg();
                        // Preserve empty, blank, or multi-word values by quoting so that
                        // extractFlag can recover the original token via its quote path.
                        if (rawVal.isEmpty() || rawVal.contains(" ") || rawVal.contains("\"")) {
                            extra.append(" \"").append(rawVal.replace("\\", "\\\\").replace("\"", "\\\"")).append("\"");
                        } else {
                            extra.append(" ").append(rawVal);
                        }
                    }
                }
            }
            arg = extra.toString();
        }
        CommandArgsContainer.ParseResult r = args.parse(arg);
        if (!r.ok) {
            cli.getConsole().printError(r.error);
            cli.setExitCode(1);
            return;
        }
        executeImpl(cli);
    }

    /**
     * Body of a generated command. Default is a no-op so that legacy commands
     * which fully override {@link #execute(LynxIndexCLI, String)} are unaffected.
     */
    protected void executeImpl(LynxIndexCLI cli) {}

    /** Executes the command with an empty argument string. */
    public void execute(LynxIndexCLI cli) {
        execute(cli, "");
    }

    /**
     * Structured variant used by the MCP server.  Populates {@link #args} via
     * {@link CommandArgsContainer#parseStructured} (injection-safe) and then calls
     * {@link #executeImpl(LynxIndexCLI)}.
     *
     * @param positional the positional argument value (null or blank = absent)
     * @param flags      flag name to value map (keys without leading "--")
     */
    public void executeStructured(LynxIndexCLI cli, String positional, Map<String, String> flags) {
        CommandArgsContainer.ParseResult r = args.parseStructured(positional, flags);
        if (!r.ok) {
            cli.getConsole().printError(r.error);
            cli.setExitCode(1);
            return;
        }
        executeImpl(cli);
    }

    /**
     * True if this command does its own DB chunking (ticket 1975): the dispatcher then holds no
     * gate around it, and every DB access inside it is a short read unit
     * ({@link Database#read}) or write chunk ({@link Database#writeChunk}), with IO and
     * network waits in between. Only meaningful for exclusive-lane commands; read-lane commands
     * always run under the read side. An exclusive command that returns false (the default)
     * runs as <b>one</b> write chunk, so it must be short and bounded.
     */
    public boolean isChunked() {
        return false;
    }

    /**
     * True if this command stops cleanly when its request is cancelled (ticket 1973): it polls
     * {@link CancelToken#current()} at its chunk boundaries and throws {@link CancelledException}
     * there, leaving the DB and Meilisearch consistent. The default is false: the dispatcher then
     * runs the command under {@link CancelToken#shield()}, so a cancel request is ignored and the
     * command runs to its end. Override (in the helpers section) only after making every stop
     * point safe. The cancellable and uncancellable commands are listed in DESIGN.md §9b.
     */
    public boolean isCancellable() {
        return false;
    }

    /**
     * Per-instance lock: a command object keeps its parsed arguments in {@link #args}, so two
     * threads must not run the same command at once. Different commands run concurrently.
     */
    public final java.util.concurrent.locks.ReentrantLock runLock() {
        return runLock;
    }

    private final java.util.concurrent.locks.ReentrantLock runLock =
        new java.util.concurrent.locks.ReentrantLock(true);

    /**
     * Returns true if the given input equals the hotword (the public name), one of its
     * {@link #getAliases() aliases} or its {@link #getInternalName() internal name}, the hidden alias
     * (case-insensitive).
     */
    public boolean matches(String input) {
        if (hotword.equalsIgnoreCase(input)) return true;
        if (getInternalName().equalsIgnoreCase(input)) return true;
        for (String alias : getAliases()) {
            if (alias.equalsIgnoreCase(input)) return true;
        }
        return false;
    }

    /**
     * Group id of this command (ticket 2040), declared once per group file in commands/groups/
     * and emitted by the generator; null for a hand-registered command (tests) without a group.
     */
    public String getGroup() { return null; }

    /** Display title of {@link #getGroup()}, null when the command has no group. */
    public String getGroupTitle() { return null; }

    /**
     * Visible alternative names declared with {@code alias(...)} in the group file (ticket 2040); the
     * hotword stays the canonical name. Empty by default. Does NOT contain the hidden
     * {@link #getInternalName() internal name}.
     */
    public List<String> getAliases() { return List.of(); }

    /**
     * The internal name (ticket 3052): the {@code command(<entity>)} name in commands/groups/*.def, the stable
     * key of the lane map, {@code commands/docs/<entity>.txt}, {@code PN} and tests. A hidden alias: it is
     * accepted wherever a command name is looked up but never listed (not in {@link #getAliases()}, help,
     * completion, tools/list). The generated classes override it; a hand-registered command has none apart
     * from its hotword.
     */
    public String getInternalName() { return hotword; }

    /** The public (visible) name: what help, usage, completion and tools/list show (ticket 3052). */
    public String getHotword()       { return hotword; }
    public String getDescription()   { return description; }
    public String getUsageTemplate() { return usageTemplate; }

    /**
     * Read-only view of the typed argument layout (positional + flags) declared in commands.def.
     * Used by the TUI completion engine (ticket 2001); callers must not parse through it.
     */
    public CommandArgsContainer getArgs() { return args; }

    public List<CommandParameter> getParameters() { return parameters; }
    public boolean hasParameters()                { return !parameters.isEmpty(); }

    /** Returns the parameter with the given name, or null if not found. */
    public CommandParameter getParameter(String name) {
        return parameters.stream()
            .filter(p -> p.getName().equals(name))
            .findFirst().orElse(null);
    }

    /**
     * Returns true when the command needs an argument but none was provided.
     * For parameter-based commands, checks whether the first parameter is required.
     * For template-based commands, any non-empty template implies an argument is required.
     */
    public boolean requiresArgument(String arg) {
        if (!parameters.isEmpty()) {
            return parameters.get(0).isRequired() && arg.isEmpty();
        }
        return usageTemplate != null && !usageTemplate.isEmpty() && arg.isEmpty();
    }

    /** Returns the usage string to display when the command is invoked incorrectly. */
    public String getUsageError() { return getUsage(); }

    /**
     * Resolves a single parameter value: uses {@code arg} if non-empty, otherwise
     * prompts the user interactively. Prints a usage error and returns null when the
     * value is empty and the parameter is required.
     */
    protected String getParameter(LynxIndexCLI cli, String arg, String prompt,
                                   String defaultValue, boolean required) {
        String value = (arg == null || arg.isEmpty())
            ? cli.getUserInput(prompt, defaultValue)
            : arg;
        if ((value == null || value.isEmpty()) && required) {
            cli.getConsole().printError(getUsageError());
            return null;
        }
        return value;
    }

    /** Builds and returns the one-line usage string for this command. */
    public String getUsage() {
        if (args.getTextArgument() != null || !args.getFlags().isEmpty()) {
            String tail = args.renderUsage();
            return tail.isEmpty() ? "Usage: " + hotword : "Usage: " + hotword + " " + tail;
        }
        if (!parameters.isEmpty()) {
            StringBuilder sb = new StringBuilder("Usage: ").append(hotword);
            for (CommandParameter param : parameters) {
                sb.append(param.isRequired()
                    ? " <" + param.getName() + ">"
                    : " [" + param.getName() + "]");
            }
            return sb.toString();
        }
        if (usageTemplate == null || usageTemplate.isEmpty()) return "Usage: " + hotword;
        return "Usage: " + hotword + " " + usageTemplate;
    }

    /**
     * Returns the full help text for this command: usage line, description, parameter
     * details (if any), and optional extended help from {@link #getExtendedHelp()}.
     */
    public String getDetailedHelp() {
        StringBuilder sb = new StringBuilder(getUsage()).append("\n\n").append(description).append("\n\n");
        if (!getAliases().isEmpty()) {
            sb.append("Aliases: ").append(String.join(", ", getAliases())).append("\n\n");
        }
        Arg<?> textArg = args.getTextArgument();
        if (textArg != null || !args.getFlags().isEmpty()) {
            sb.append("Parameters:\n");
            if (textArg != null) appendArgLine(sb, textArg, true);
            for (Arg<?> flag : args.getFlags()) appendArgLine(sb, flag, false);
        } else if (!parameters.isEmpty()) {
            sb.append("Parameters:\n");
            for (CommandParameter param : parameters) {
                sb.append("  ").append(param.getName())
                  .append(" (").append(param.getType()).append(")");
                if (!param.isRequired()) sb.append(" [optional]");
                sb.append("\n    ").append(param.getDescription());
                if (param.getDefaultValue() != null)
                    sb.append(" (default: ").append(param.getDefaultValue()).append(")");
                sb.append("\n");
            }
        }
        String extended = getExtendedHelp();
        if (extended != null) {
            sb.append("\n").append(extended);
        }
        return sb.toString();
    }

    /** Renders one parameter line in {@link #getDetailedHelp()}'s Parameters section. */
    private void appendArgLine(StringBuilder sb, Arg<?> arg, boolean positional) {
        String label = positional ? arg.getName() : "--" + arg.getName();
        sb.append("  ").append(label)
          .append(" (").append(arg.typeLabel()).append(")");
        if (!arg.isRequired()) sb.append(" [optional]");
        String desc = arg.getDescription();
        if (desc != null && !desc.isEmpty()) sb.append("\n    ").append(desc);
        Object def = arg.getDefault();
        if (def != null) sb.append(" (default: ").append(def).append(")");
        sb.append("\n");
    }

    /**
     * Additional help text appended after the parameter list in {@link #getDetailedHelp()}. Default (ticket 3160):
     * the classpath resource {@code command_help/<internal name>.txt} generated from
     * {@code commands/docs/<entity>.txt} (see {@link CommandHelpResources}; cached); null when there is none, which omits
     * the section. A hand-written command may override this method to supply its own text.
     */
    public String getExtendedHelp() {
        return CommandHelpResources.get(getInternalName());
    }

    /** Returns the single-line help entry shown in the command listing. */
    public String getHelpLine(ConsoleOutput console) {
        List<String> aliases = getAliases();
        String name = aliases.isEmpty() ? hotword
            : hotword + " (alias: " + String.join(", ", aliases) + ")";
        return console.bold(name) + " - " + description;
    }
}
