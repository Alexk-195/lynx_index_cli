// @file_purpose Pure Tab-completion engine of the TUI prompt: given line + cursor returns replacement range, candidates (command, option, source, path, value) with one-line descriptions and their common prefix, driven by the CommandRegistry arg layout, a source-name supplier and the file system
// @keywords Completer CommandSpec ArgSpec specsOf quotePath commonPrefix Completion Candidate tab-completion
package lynxindex.tui;

import lynxindex.CommandArgsContainer;
import lynxindex.CommandRegistry;
import lynxindex.commands.Command;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;

/**
 * Completion engine of the bottom prompt (ticket 2001, epic #2000). It has no terminal dependency:
 * {@link #complete(String, int)} looks only at the text left of the cursor and returns a
 * {@link Completion} (the range to replace, the candidates and their common prefix). The Tab state
 * machine (insert common prefix, then cycle) is {@link CompletionCycler}.
 *
 * <p>All data comes from the command declarations: {@link #specsOf(CommandRegistry)} turns every
 * registered command's {@link CommandArgsContainer} into a {@link CommandSpec}, so a command added to
 * {@code commands/groups/*.def} is completable with no completion code. Value completion per argument:
 * <ul>
 *   <li>boolean: {@code true}/{@code false};</li>
 *   <li>an argument named {@code source}: source names from the supplier (comma lists supported);</li>
 *   <li>a {@link PathArg}: files and directories, relative to the base directory ({@code ~/} too);</li>
 *   <li>a description that lists {@code a|b|c}: those values (e.g. {@code --type code|docs|...});</li>
 *   <li>the positional argument of {@code help}: command names;</li>
 *   <li>anything else (free text, integers): no values; an empty word then offers the options.</li>
 * </ul>
 *
 * <p>Case rules: command names, option names, enum values and source names match
 * case-insensitively and are inserted in their declared spelling; paths match case-sensitively.
 * Options also match in their {@code --max-chunks} spelling and are offered as {@code --max_chunks};
 * options already on the line are not offered again. A candidate that completes a word ends with a
 * space; a directory ends with {@code /} so Tab can continue into it. A path containing whitespace
 * or a double quote is inserted quoted ({@code "my dir/"}); the closing quote is added once the
 * path is a file.
 */
public final class Completer {

    /** Candidate category, for colouring and grouping in the popup. */
    public enum Kind { COMMAND, OPTION, SOURCE, PATH, VALUE }

    /** How the value of an argument is completed. */
    public enum ValueType { STRING, INTEGER, BOOLEAN, PATH, SOURCE, COMMAND }

    /**
     * One completion candidate.
     *
     * @param text        display text (e.g. {@code search}, {@code --limit}, {@code src/})
     * @param insert      exact text that replaces the completion range (quoted path, trailing space)
     * @param description one-line description, may be empty
     * @param kind        category
     * @param group       group title of a command candidate (ticket 2042), "" otherwise
     */
    public record Candidate(String text, String insert, String description, Kind kind, String group) {
        public Candidate {
            group = group == null ? "" : group;
        }

        /** A candidate without a command group. */
        public Candidate(String text, String insert, String description, Kind kind) {
            this(text, insert, description, kind, "");
        }
    }

    /**
     * Result of {@link #complete}.
     *
     * @param start        start of the replaced range (char index into the line)
     * @param end          end of the replaced range (the cursor)
     * @param candidates   candidates, in display order; empty when there is nothing to complete
     * @param commonPrefix longest common prefix of all candidates' {@code insert}; "" when none
     */
    public record Completion(int start, int end, List<Candidate> candidates, String commonPrefix) {
        public Completion {
            candidates = List.copyOf(candidates);
        }

        public boolean isEmpty() { return candidates.isEmpty(); }

        /** The text currently in the range, i.e. the word being completed. */
        public String word(String line) { return line.substring(start, end); }
    }

    /** Declaration of one argument, independent of the {@link Arg} runtime class. */
    public record ArgSpec(String name, String description, ValueType type, boolean required,
                          List<String> enumValues) {
        public ArgSpec {
            description = description == null ? "" : description;
            enumValues = enumValues == null ? List.of() : List.copyOf(enumValues);
        }
    }

    /**
     * Declaration of one command: name, description, positional argument (or null), options, and the
     * title of its command group ("" when ungrouped, ticket 2042).
     */
    public record CommandSpec(String name, String description, ArgSpec positional, List<ArgSpec> options,
                              String group) {
        public CommandSpec(String name, String description, ArgSpec positional, List<ArgSpec> options) {
            this(name, description, positional, options, "");
        }

        public CommandSpec {
            group = group == null ? "" : group;
            description = description == null ? "" : description;
            options = options == null ? List.of() : List.copyOf(options);
        }

        /** The option with this name (case-insensitive, without {@code --}), or null. */
        public ArgSpec option(String name) {
            for (ArgSpec a : options) {
                if (a.name().equalsIgnoreCase(name)) return a;
            }
            return null;
        }
    }

    /** A source name with its description (from {@code projects}). */
    public record SourceInfo(String name, String description) {}

    private final List<CommandSpec> commands;
    private final Supplier<List<SourceInfo>> sources;
    private final Path baseDir;

    /**
     * @param commands command declarations (see {@link #specsOf(CommandRegistry)})
     * @param sources  source names, asked on each completion that needs them; may be null
     * @param baseDir  directory relative paths are resolved against
     */
    public Completer(List<CommandSpec> commands, Supplier<List<SourceInfo>> sources, Path baseDir) {
        this.commands = List.copyOf(commands);
        this.sources = sources != null ? sources : List::of;
        this.baseDir = Objects.requireNonNull(baseDir, "baseDir");
    }

    /** Completer over every registered command, sources from the database, paths from the cwd. */
    public static Completer forRegistry(CommandRegistry registry) {
        return new Completer(specsOf(registry), Completer::sourcesFromDatabase,
            Path.of("").toAbsolutePath());
    }

    public List<CommandSpec> commands() { return commands; }

    // ------------------------------------------------------------------ specs from the registry

    /** Builds a {@link CommandSpec} for every registered command, in registration order. */
    public static List<CommandSpec> specsOf(CommandRegistry registry) { return CompleterSupport.specsOf(registry); }

    /** {@link CommandSpec} of one command, from its {@link CommandArgsContainer}. */
    public static CommandSpec specOf(Command cmd) { return CompleterSupport.specOf(cmd); }

    /** The first {@code a|b|c} list in a description, or an empty list. */
    static List<String> enumValuesOf(String description) { return CompleterSupport.enumValuesOf(description); }

    /** Source names from {@code projects}, under a DB read unit; empty when the DB is unavailable. */
    public static List<SourceInfo> sourcesFromDatabase() { return CompleterSupport.sourcesFromDatabase(); }

    // ------------------------------------------------------------------ completion

    /** A word of the line: its start index and its unquoted text. */
    private record Word(int start, String raw, String text, boolean quoted) {}

    /**
     * Completes the word that ends at {@code cursor}. Only the text before the cursor is used; the
     * returned range is {@code [start, cursor)}.
     */
    public Completion complete(String line, int cursor) {
        if (line == null) line = "";
        cursor = Math.max(0, Math.min(cursor, line.length()));
        String head = line.substring(0, cursor);
        List<Word> words = split(head);
        Word current;
        if (words.isEmpty() || endsWithSeparator(head, words)) {
            current = new Word(cursor, "", "", false);
        } else {
            current = words.remove(words.size() - 1);
        }

        if (words.isEmpty()) {
            return result(current.start(), cursor, commandCandidates(current.text()));
        }
        CommandSpec cmd = find(words.get(0).text());
        if (cmd == null) return empty(cursor);

        // Walk the already-typed arguments: which options are used, is the positional filled,
        // and does the previous word expect a value?
        Set<String> used = new HashSet<>();
        boolean positionalFilled = false;
        ArgSpec pending = null;
        for (int i = 1; i < words.size(); i++) {
            String w = words.get(i).text();
            if (pending != null) {
                boolean consumes = pending.type() != ValueType.BOOLEAN || isBool(w);
                pending = null;
                if (consumes) continue;
            }
            ArgSpec opt = optionOf(cmd, w);
            if (opt != null) {
                used.add(opt.name());
                pending = opt;
            } else if (!w.startsWith("--")) {
                positionalFilled = true;
            }
        }

        String text = current.text();
        if (pending != null && !(pending.type() == ValueType.BOOLEAN && text.startsWith("-"))) {
            return valueCompletion(pending, current, cursor);
        }
        if (text.startsWith("-")) {
            return result(current.start(), cursor, CompleterSupport.optionCandidates(cmd, text, used));
        }
        if (cmd.positional() != null && !positionalFilled) {
            Completion c = valueCompletion(cmd.positional(), current, cursor);
            if (!c.isEmpty() || !text.isEmpty() || hasValueSource(cmd.positional())) return c;
        }
        if (text.isEmpty()) {
            return result(current.start(), cursor, CompleterSupport.optionCandidates(cmd, "", used));
        }
        return empty(cursor);
    }

    private static boolean hasValueSource(ArgSpec a) {
        return a.type() == ValueType.BOOLEAN || a.type() == ValueType.PATH || a.type() == ValueType.SOURCE
            || a.type() == ValueType.COMMAND || !a.enumValues().isEmpty();
    }

    private static boolean isBool(String w) {
        return w.equalsIgnoreCase("true") || w.equalsIgnoreCase("false");
    }

    private CommandSpec find(String name) {
        for (CommandSpec c : commands) {
            if (c.name().equalsIgnoreCase(name)) return c;
        }
        return null;
    }

    /** The option a word names ({@code --max_chunks} or {@code --max-chunks}), or null. */
    private static ArgSpec optionOf(CommandSpec cmd, String word) {
        if (!word.startsWith("--") || word.length() == 2) return null;
        return cmd.option(word.substring(2).replace('-', '_'));
    }

    private List<Candidate> commandCandidates(String prefix) {
        List<Candidate> out = new ArrayList<>();
        for (CommandSpec c : commands) {
            if (CompleterSupport.startsWithIgnoreCase(c.name(), prefix)) {
                out.add(new Candidate(c.name(), c.name() + " ", c.description(), Kind.COMMAND, c.group()));
            }
        }
        return out;
    }

    private Completion valueCompletion(ArgSpec arg, Word current, int cursor) {
        String text = current.text();
        switch (arg.type()) {
            case BOOLEAN:
                return result(current.start(), cursor, CompleterSupport.valueCandidates(List.of("true", "false"), text));
            case COMMAND: {
                List<Candidate> out = new ArrayList<>();
                for (Candidate c : commandCandidates(text)) {
                    out.add(new Candidate(c.text(), c.insert(), c.description(), Kind.VALUE, c.group()));
                }
                return result(current.start(), cursor, out);
            }
            case SOURCE:
                return sourceCompletion(current, cursor);
            case PATH:
                return pathCompletion(current, cursor);
            default:
                if (!arg.enumValues().isEmpty()) {
                    return result(current.start(), cursor, CompleterSupport.valueCandidates(arg.enumValues(), text));
                }
                return empty(cursor);
        }
    }

    /** Source names; in a comma list ({@code linux,my}) only the part after the last comma. */
    private Completion sourceCompletion(Word current, int cursor) {
        if (current.quoted()) return empty(cursor);
        String text = current.text();
        int start = current.start() + text.lastIndexOf(',') + 1;
        return result(start, cursor, CompleterSupport.sourceCandidates(text, sources.get()));
    }

    /** Files and directories matching the typed path; the whole word is replaced. */
    private Completion pathCompletion(Word current, int cursor) {
        List<Candidate> out = CompleterSupport.pathCandidates(current.text(), current.quoted(), baseDir);
        return out == null ? empty(cursor) : result(current.start(), cursor, out);
    }

    /** Insert text of a path (quoted when needed); see {@link CompleterSupport#quotePath}. */
    public static String quotePath(String path, boolean isDir, boolean alreadyQuoted) {
        return CompleterSupport.quotePath(path, isDir, alreadyQuoted);
    }

    // ------------------------------------------------------------------ helpers

    /** Splits on whitespace outside double quotes. A word's text has its quotes removed. */
    private static List<Word> split(String s) {
        List<Word> out = new ArrayList<>();
        int i = 0;
        int n = s.length();
        while (i < n) {
            while (i < n && Character.isWhitespace(s.charAt(i))) i++;
            if (i >= n) break;
            int start = i;
            boolean inQuote = false;
            boolean quoted = false;
            StringBuilder text = new StringBuilder();
            while (i < n && (inQuote || !Character.isWhitespace(s.charAt(i)))) {
                char ch = s.charAt(i);
                if (ch == '"') {
                    inQuote = !inQuote;
                    quoted = true;
                } else {
                    text.append(ch);
                }
                i++;
            }
            out.add(new Word(start, s.substring(start, i), text.toString(), quoted));
        }
        return out;
    }

    /** True when the cursor sits after whitespace that is not inside an open quote. */
    private static boolean endsWithSeparator(String head, List<Word> words) {
        if (head.isEmpty() || !Character.isWhitespace(head.charAt(head.length() - 1))) return false;
        Word last = words.get(words.size() - 1);
        return last.start() + last.raw().length() < head.length();
    }

    private static Completion empty(int cursor) {
        return new Completion(cursor, cursor, List.of(), "");
    }

    private static Completion result(int start, int end, List<Candidate> candidates) {
        return new Completion(start, end, candidates, commonPrefix(candidates));
    }

    /**
     * Longest common prefix of the candidates' insert texts (exact, case-sensitive). With
     * case-insensitive matching it can be shorter than the typed word (sources {@code Linux} and
     * {@code linux-next} for {@code lin}); {@link CompletionCycler} then leaves the word alone.
     */
    static String commonPrefix(List<Candidate> candidates) {
        if (candidates.isEmpty()) return "";
        String first = candidates.get(0).insert();
        int len = first.length();
        for (Candidate c : candidates) {
            String s = c.insert();
            int i = 0;
            int max = Math.min(len, s.length());
            while (i < max && first.charAt(i) == s.charAt(i)) i++;
            len = i;
        }
        return first.substring(0, len);
    }
}
