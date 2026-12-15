// @file_purpose Structured help content of one command for the TUI help card and Help view: usage line, description, arguments with type/default/required, two examples and the extended help, built from the Command declaration (same data as `help <cmd>`)
// @keywords CommandHelp getDetailedHelp sampleValue explicitExamples lookupOf typeLabel MAX_EXAMPLES usage examples extended help
package lynxindex.tui;

import lynxindex.Arg;
import lynxindex.BooleanArg;
import lynxindex.CommandArgsContainer;
import lynxindex.CommandParameter;
import lynxindex.CommandRegistry;
import lynxindex.commands.Command;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Help content of one command (ticket 2003, epic #2000), taken from the same declaration that
 * {@code help <cmd>} prints ({@link Command#getDetailedHelp()}), but as data instead of text: the
 * help card ({@link HelpCard}) and the Help view lay it out themselves, so nothing parses printed
 * help.
 *
 * <p>Examples come from the declaration too: an {@code Example: <command> ...} sentence in the
 * extended help is used as written; the rest are built from the arguments (the required ones, then
 * the first optional options with a sample value: the first listed value, the non-default boolean,
 * the default number, or a {@code <name>} placeholder). At most {@link #MAX_EXAMPLES}.
 *
 * @param name        the command's hotword
 * @param usage       the usage line as {@code help <cmd>} prints it, starting with {@code Usage: }
 * @param description the one-line description
 * @param arguments   positional argument first, then the options in declaration order
 * @param examples    one or two example invocations
 * @param details     the extended help (paragraphs separated by a blank line), or ""
 * @param group       title of the command's group (ticket 2042), or "" when it has none
 */
public record CommandHelp(String name, String usage, String description, List<Argument> arguments,
                          List<String> examples, String details, String group) {

    /** Without a group (hand-built help). */
    public CommandHelp(String name, String usage, String description, List<Argument> arguments,
                       List<String> examples, String details) {
        this(name, usage, description, arguments, examples, details, "");
    }

    /** Most examples per command. */
    public static final int MAX_EXAMPLES = 2;

    public CommandHelp {
        description = description == null ? "" : description;
        details = details == null ? "" : details;
        group = group == null ? "" : group;
        arguments = List.copyOf(arguments);
        examples = List.copyOf(examples);
    }

    /**
     * One argument.
     *
     * @param name         {@code --limit} for an option, the bare name for the positional argument
     * @param positional   true for the positional argument
     * @param type         type label as in {@code help <cmd>} ({@code string}, {@code integer}, ...)
     * @param required     whether it must be given
     * @param defaultValue the declared default, or null
     * @param description  its description, may be empty
     * @param values       the allowed values listed in the description ({@code a|b|c}), or empty
     */
    public record Argument(String name, boolean positional, String type, boolean required,
                           String defaultValue, String description, List<String> values) {
        public Argument {
            description = description == null ? "" : description;
            values = values == null ? List.of() : List.copyOf(values);
        }

        /** The bare name ({@code limit} for {@code --limit}). */
        public String bareName() {
            return positional ? name : name.substring(2);
        }

        /** {@code required}, or {@code optional} with the default when there is one. */
        public String requirement() {
            if (required) return "required";
            return defaultValue == null ? "optional" : "default: " + defaultValue;
        }
    }

    /** The usage line without its {@code Usage: } prefix ({@code search <query> [--limit <limit>]}). */
    public String usageTail() {
        return usage.startsWith("Usage: ") ? usage.substring(7) : usage;
    }

    // ------------------------------------------------------------------ active argument

    /**
     * The argument the cursor is in (ticket 2004): the text left of {@code cursor} is read like
     * {@link Completer#complete} does. A word starting with {@code --} is that option (an exact name,
     * else the only option it is a prefix of); a word that follows an option expecting a value (a
     * boolean takes {@code true}/{@code false} only) belongs to that option; any other word, or the
     * blanks after the command, belong to the next unfilled positional argument. Null when the cursor
     * is in the command word, on an unknown option, or past the last positional argument.
     */
    public Argument activeAt(String line, int cursor) {
        if (line == null) return null;
        String head = line.substring(0, Math.max(0, Math.min(cursor, line.length())));
        List<String> words = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean inWord = false;
        boolean quoted = false;
        for (int i = 0; i < head.length(); i++) {
            char ch = head.charAt(i);
            if (ch == '"') {
                quoted = !quoted;
                inWord = true;
            } else if (Character.isWhitespace(ch) && !quoted) {
                if (inWord) words.add(cur.toString());
                cur.setLength(0);
                inWord = false;
            } else {
                cur.append(ch);
                inWord = true;
            }
        }
        String current = inWord ? cur.toString() : "";
        if (inWord && words.isEmpty()) return null; // still typing the command word
        if (words.isEmpty()) return null;
        Argument pending = null;
        int positionalsFilled = 0;
        for (int i = 1; i < words.size(); i++) {
            String w = words.get(i);
            if (pending != null) {
                boolean consumes = !"boolean".equals(pending.type()) || "true".equalsIgnoreCase(w) || "false".equalsIgnoreCase(w);
                pending = null;
                if (consumes) continue;
            }
            Argument opt = option(w, true);
            if (opt != null) pending = opt;
            else if (!w.startsWith("--")) positionalsFilled++;
        }
        if (current.startsWith("--")) return option(current, false);
        if (pending != null && !(("boolean".equals(pending.type())) && current.startsWith("-"))) return pending;
        int n = 0;
        for (Argument a : arguments) {
            if (!a.positional()) continue;
            if (n++ == positionalsFilled) return a;
        }
        return null;
    }

    /** The option a word names ({@code --max-chunks} = {@code --max_chunks}); a prefix counts unless {@code exact}. */
    private Argument option(String word, boolean exact) {
        if (!word.startsWith("--") || word.length() == 2) return null;
        String norm = word.substring(2).replace('-', '_').toLowerCase(Locale.ROOT);
        Argument found = null;
        int hits = 0;
        for (Argument a : arguments) {
            if (a.positional()) continue;
            String n = a.bareName().toLowerCase(Locale.ROOT);
            if (n.equals(norm)) return a;
            if (!exact && n.startsWith(norm)) {
                hits++;
                found = a;
            }
        }
        return hits == 1 ? found : null;
    }

    // ------------------------------------------------------------------ building

    /** {@link CommandHelp} of every registered command, keyed by lower-case name, in registry order. */
    public static Map<String, CommandHelp> allOf(CommandRegistry registry) {
        Map<String, CommandHelp> out = new LinkedHashMap<>();
        for (Command c : registry.getAllCommands()) {
            CommandHelp help = of(c);
            out.put(c.getHotword().toLowerCase(Locale.ROOT), help);
            // Ticket 2040: an alias is keyed to the same entry as the canonical command.
            for (String alias : c.getAliases()) out.put(alias.toLowerCase(Locale.ROOT), help);
        }
        return out;
    }

    /** One help entry per command (no aliases) in the order {@code help} lists them: the registry's help order. */
    public static List<CommandHelp> inHelpOrder(CommandRegistry registry) {
        List<CommandHelp> out = new ArrayList<>();
        for (Command c : registry.getCommandsInHelpOrder()) out.add(of(c));
        return out;
    }

    /** A case-insensitive lookup over {@code helps} (unknown names give null). */
    public static Function<String, CommandHelp> lookupOf(Map<String, CommandHelp> helps) {
        Map<String, CommandHelp> copy = Map.copyOf(helps);
        return n -> n == null ? null : copy.get(n.trim().toLowerCase(Locale.ROOT));
    }

    /** The help content of one command, from its declaration. */
    public static CommandHelp of(Command cmd) {
        CommandArgsContainer c = cmd.getArgs();
        List<Argument> args = new ArrayList<>();
        if (c.getTextArgument() != null) args.add(argument(c.getTextArgument(), true));
        for (Arg<?> f : c.getFlags()) args.add(argument(f, false));
        if (args.isEmpty()) {
            for (CommandParameter p : cmd.getParameters()) {
                args.add(new Argument(p.getName(), true, String.valueOf(p.getType()).toLowerCase(Locale.ROOT),
                    p.isRequired(), p.getDefaultValue(), p.getDescription(), List.of()));
            }
        }
        String details = cmd.getExtendedHelp();
        String desc = cmd.getDescription() == null ? "" : cmd.getDescription();
        return new CommandHelp(cmd.getHotword(), cmd.getUsage(), desc, args,
            examples(cmd.getHotword(), args, details), details, cmd.getGroupTitle());
    }

    private static Argument argument(Arg<?> a, boolean positional) {
        Object def = a.getDefault();
        List<String> values = a instanceof BooleanArg ? List.of("true", "false")
            : Completer.enumValuesOf(a.getDescription());
        return new Argument(positional ? a.getName() : "--" + a.getName(), positional, a.typeLabel(),
            a.isRequired(), def == null ? null : String.valueOf(def), Text.oneLine(a.getDescription()), values);
    }

    // ------------------------------------------------------------------ examples

    /** {@code Example: <name> ...} / {@code Examples: <name> ...} up to the end of the paragraph. */
    private static final String EXAMPLE_INTRO = "(?:^|\\s)Examples?:\\s+";

    static List<String> examples(String name, List<Argument> args, String details) {
        Set<String> out = new LinkedHashSet<>(explicitExamples(name, details));
        StringBuilder min = new StringBuilder(name);
        for (Argument a : args) {
            if (a.required()) append(min, a);
        }
        out.add(min.toString());
        StringBuilder more = new StringBuilder(min);
        Argument pos = args.stream().filter(Argument::positional).findFirst().orElse(null);
        if (pos != null && !pos.required()) append(more, pos);
        int added = 0;
        for (Argument a : args) {
            if (a.required() || a.positional() || added >= 2) continue;
            append(more, a);
            added++;
        }
        out.add(more.toString());
        List<String> list = new ArrayList<>(out);
        return list.subList(0, Math.min(MAX_EXAMPLES, list.size()));
    }

    /** Example invocations written in the extended help ({@code Example: refresh --source y}). */
    static List<String> explicitExamples(String name, String details) {
        List<String> out = new ArrayList<>();
        if (details == null || details.isEmpty()) return out;
        Pattern p = Pattern.compile(EXAMPLE_INTRO + "(" + Pattern.quote(name) + " [^\\n]+)");
        for (String para : details.split("\\n\\s*\\n")) {
            Matcher m = p.matcher(para.replace('\n', ' '));
            if (m.find()) out.add(m.group(1).trim());
        }
        return out;
    }

    private static void append(StringBuilder sb, Argument a) {
        String v = sampleValue(a);
        if (a.positional()) sb.append(' ').append(v);
        else sb.append(' ').append(a.name()).append(' ').append(v);
    }

    /** A value that shows how an argument is written. */
    public static String sampleValue(Argument a) {
        if ("boolean".equals(a.type())) return "false".equals(a.defaultValue()) || a.defaultValue() == null ? "true" : "false";
        if (!a.values().isEmpty()) return a.values().get(0);
        if ("integer".equals(a.type()) && a.defaultValue() != null) return a.defaultValue();
        return "<" + a.bareName() + ">";
    }
}
