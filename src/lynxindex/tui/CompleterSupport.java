// @file_purpose Static helpers behind Completer (ticket 2200): CommandSpec building from the CommandRegistry arg layout, enum-value parsing of descriptions, source lookup from the database, option/value/source candidate lists, and file-system path candidates with quoting
// @keywords CompleterSupport optionCandidates valueCandidates sourceCandidates startsWithIgnoreCase specsOf specOf argSpec enumValuesOf sourcesFromDatabase pathCandidates resolveDir quotePath ENUM_IN_DESCRIPTION
package lynxindex.tui;

import lynxindex.Arg;
import lynxindex.BooleanArg;
import lynxindex.CommandArgsContainer;
import lynxindex.CommandRegistry;
import lynxindex.Database;
import lynxindex.IntegerArg;
import lynxindex.PathArg;
import lynxindex.Projects;
import lynxindex.commands.Command;
import lynxindex.tui.Completer.ArgSpec;
import lynxindex.tui.Completer.Candidate;
import lynxindex.tui.Completer.CommandSpec;
import lynxindex.tui.Completer.Kind;
import lynxindex.tui.Completer.SourceInfo;
import lynxindex.tui.Completer.ValueType;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Stateless helpers of {@link Completer} (ticket 2200, moved out of it unchanged): the data side
 * (turning the registered commands into {@link CommandSpec}s, reading source names from the
 * database) the candidate lists (options, values, sources) and the file-system side (path candidates, {@code ~/} and relative resolution,
 * quoting). {@link Completer} keeps public delegates so its callers do not change.
 */
final class CompleterSupport {

    private CompleterSupport() {}

    /** Values listed as {@code a|b|c} in an argument description. */
    private static final Pattern ENUM_IN_DESCRIPTION =
        Pattern.compile("(?<![\\w|])([A-Za-z0-9_.-]+(?:\\|[A-Za-z0-9_.-]+)+)(?![\\w|])");

    // ------------------------------------------------------------------ specs from the registry

    /** Builds a {@link CommandSpec} for every registered command, in registration order. */
    static List<CommandSpec> specsOf(CommandRegistry registry) {
        List<CommandSpec> out = new ArrayList<>();
        for (Command cmd : registry.getCommandsInHelpOrder()) {
            CommandSpec spec = specOf(cmd);
            out.add(spec);
            // Ticket 2040: an alias completes like the canonical command (same arguments).
            for (String alias : cmd.getAliases()) {
                out.add(new CommandSpec(alias, spec.description(), spec.positional(), spec.options(), spec.group()));
            }
        }
        return out;
    }

    /** {@link CommandSpec} of one command, from its {@link CommandArgsContainer}. */
    static CommandSpec specOf(Command cmd) {
        CommandArgsContainer c = cmd.getArgs();
        ArgSpec positional = null;
        if (c.getTextArgument() != null) {
            positional = argSpec(c.getTextArgument());
        } else if ("help".equalsIgnoreCase(cmd.getInternalName())) {   // a key: the internal name, not the public one (ticket 3052)
            positional = new ArgSpec("command", "Command to show help for", ValueType.COMMAND, false, null);
        }
        List<ArgSpec> options = new ArrayList<>();
        for (Arg<?> f : c.getFlags()) options.add(argSpec(f));
        return new CommandSpec(cmd.getHotword(), Text.oneLine(cmd.getDescription()), positional, options,
            cmd.getGroupTitle());
    }

    private static ArgSpec argSpec(Arg<?> a) {
        ValueType t;
        if (a instanceof BooleanArg) t = ValueType.BOOLEAN;
        else if (a instanceof PathArg) t = ValueType.PATH;
        else if (a instanceof IntegerArg) t = ValueType.INTEGER;
        else if ("source".equalsIgnoreCase(a.getName())) t = ValueType.SOURCE;
        else t = ValueType.STRING;
        List<String> values = t == ValueType.STRING ? enumValuesOf(a.getDescription()) : List.of();
        return new ArgSpec(a.getName(), Text.oneLine(a.getDescription()), t, a.isRequired(), values);
    }

    /** The first {@code a|b|c} list in a description, or an empty list. */
    static List<String> enumValuesOf(String description) {
        if (description == null) return List.of();
        Matcher m = ENUM_IN_DESCRIPTION.matcher(description);
        if (!m.find()) return List.of();
        return List.of(m.group(1).split("\\|"));
    }

    /** Source names from {@code projects}, under a DB read unit; empty when the DB is unavailable. */
    static List<SourceInfo> sourcesFromDatabase() {
        try {
            return Database.read(() -> {
                List<SourceInfo> out = new ArrayList<>();
                for (Projects.Info i : new Projects(Database.getConnection()).listInfo()) {
                    out.add(new SourceInfo(i.name(), i.description()));
                }
                return out;
            });
        } catch (Exception e) {
            return List.of();
        }
    }

    // ------------------------------------------------------------------ candidates

    static List<Candidate> optionCandidates(CommandSpec cmd, String typed, Set<String> used) {
        String norm = typed.startsWith("--") ? "--" + typed.substring(2).replace('-', '_') : typed;
        List<Candidate> out = new ArrayList<>();
        for (ArgSpec a : cmd.options()) {
            if (used.contains(a.name())) continue;
            String flag = "--" + a.name();
            if (!startsWithIgnoreCase(flag, norm)) continue;
            out.add(new Candidate(flag, flag + " ", optionDescription(a), Kind.OPTION));
        }
        return out;
    }

    private static String optionDescription(ArgSpec a) {
        String type = a.type().name().toLowerCase(Locale.ROOT);
        if (a.type() == ValueType.SOURCE) type = "source";
        String head = "<" + type + ">" + (a.required() ? " required" : "");
        return a.description().isEmpty() ? head : head + " " + a.description();
    }

    static List<Candidate> valueCandidates(List<String> values, String prefix) {
        List<Candidate> out = new ArrayList<>();
        for (String v : values) {
            if (startsWithIgnoreCase(v, prefix)) out.add(new Candidate(v, v + " ", "", Kind.VALUE));
        }
        return out;
    }

    /**
     * Source candidates for the typed word; in a comma list ({@code linux,my}) only the part after
     * the last comma is matched and already listed sources are skipped.
     */
    static List<Candidate> sourceCandidates(String text, List<SourceInfo> sources) {
        int comma = text.lastIndexOf(',');
        String prefix = text.substring(comma + 1);
        Set<String> listed = new HashSet<>();
        if (comma >= 0) {
            for (String s : text.substring(0, comma).split(",")) listed.add(s.trim().toLowerCase(Locale.ROOT));
        }
        List<Candidate> out = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (SourceInfo s : sources) {
            String name = s.name();
            if (name == null || !seen.add(name)) continue;
            if (listed.contains(name.toLowerCase(Locale.ROOT))) continue;
            if (!startsWithIgnoreCase(name, prefix)) continue;
            String desc = s.description() == null ? "" : Text.oneLine(s.description());
            out.add(new Candidate(name, name + " ", desc, Kind.SOURCE));
        }
        return out;
    }

    static boolean startsWithIgnoreCase(String s, String prefix) {
        return s.regionMatches(true, 0, prefix, 0, prefix.length());
    }

    // ------------------------------------------------------------------ paths

    /**
     * Files and directories matching the typed path (unquoted text of the word). Returns
     * {@code null} when the directory cannot be resolved or read (the caller offers nothing);
     * otherwise the possibly empty candidate list.
     */
    static List<Candidate> pathCandidates(String typed, boolean quoted, Path baseDir) {
        int slash = typed.lastIndexOf('/');
        String dirPart = slash >= 0 ? typed.substring(0, slash + 1) : "";
        String namePrefix = typed.substring(slash + 1);
        Path dir = resolveDir(dirPart, baseDir);
        if (dir == null || !Files.isDirectory(dir)) return null;

        List<Path> entries = new ArrayList<>();
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(dir)) {
            for (Path p : ds) entries.add(p);
        } catch (IOException | SecurityException e) {
            return null;
        }
        entries.sort(Comparator.comparing(p -> p.getFileName().toString()));
        boolean showHidden = namePrefix.startsWith(".");
        List<Candidate> out = new ArrayList<>();
        for (Path p : entries) {
            String name = p.getFileName().toString();
            if (!name.startsWith(namePrefix)) continue;
            if (name.startsWith(".") && !showHidden) continue;
            boolean isDir = Files.isDirectory(p);
            String path = dirPart + name + (isDir ? "/" : "");
            String display = name + (isDir ? "/" : "");
            out.add(new Candidate(display, quotePath(path, isDir, quoted),
                isDir ? "directory" : "file", Kind.PATH));
        }
        return out;
    }

    private static Path resolveDir(String dirPart, Path baseDir) {
        try {
            if (dirPart.isEmpty()) return baseDir;
            if (dirPart.equals("~/") || dirPart.startsWith("~/")) {
                String home = System.getProperty("user.home");
                return Path.of(home).resolve(dirPart.substring(2));
            }
            Path p = Path.of(dirPart);
            return p.isAbsolute() ? p : baseDir.resolve(p);
        } catch (RuntimeException e) {
            return null;
        }
    }

    /**
     * Insert text of a path: quoted when it contains whitespace or a quote, or when the user
     * already opened a quote. A directory leaves the quote open so Tab can continue; a file
     * closes it and adds a space.
     */
    static String quotePath(String path, boolean isDir, boolean alreadyQuoted) {
        boolean needsQuote = alreadyQuoted || path.chars().anyMatch(ch -> Character.isWhitespace(ch) || ch == '"');
        if (!needsQuote) return isDir ? path : path + " ";
        return "\"" + path + (isDir ? "" : "\" ");
    }
}
