// @file_purpose Internal-name leak test (ticket 3055, step E of 3050): with public names that differ from the entity names, no visible text (generated docs, help texts, tool descriptions, registry output) may print the internal name
// @keywords InternalNameLeakTest internal name leak public_name PN rename trial generated docs tools/list help usage completion CommandNameLiteralTest ticket 3055 3050
import static org.junit.jupiter.api.Assertions.*;

import lynxindex.*;
import lynxindex.commands.Command;
import lynxindex.tui.CommandHelp;
import lynxindex.tui.Completer;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.file.*;
import java.util.*;
import java.util.regex.*;
import java.util.stream.*;
import org.junit.jupiter.api.*;

/**
 * Step E of the naming umbrella 3050. Today every public name equals its entity name, so a leak of the internal name
 * cannot show. The test therefore changes the names without touching the real defs:
 * <ol>
 *   <li><b>Trial generation</b> (a): the merged def gets {@code public_name(zz_<entity>)} for EVERY command; the JTL
 *       templates of {@code commands/} run on it in a temp project (like {@code DocRegistryConsistencyTest}); then the
 *       generated texts (Markdown docs, the LaTeX overview, {@code McpToolRegistrar}, the command classes with their
 *       descriptions and {@code commands/docs} texts, {@code CommandRegistrar}) must not name any entity name that was
 *       renamed. "Names" means the forms {@link CommandNameLiteralTest} classifies as AUTO or REVIEW (a name with {@code _},
 *       a call form, in backticks or quotes, with a flag, after use/run/Next:, in a list, behind an arrow). A one-word name
 *       in plain prose (search, count, status, ...) is not caught by design, see {@link #DOC_ALLOWED}.</li>
 *   <li><b>Registry paths</b> (b): hand-registered commands with public != internal; help, compact list, detailed help,
 *       welcome text, usage error and completion are scanned for the internal name.</li>
 *   <li><b>Real build</b> (c): the same scan over the checked-in generated files for every entity whose real public name
 *       differs (none today; meaningful after step F).</li>
 * </ol>
 * The scan itself is proven by an injected leak. The Java sources are guarded by {@link CommandNameLiteralTest}.
 */
class InternalNameLeakTest {

    private static final String PREFIX = "zz_";

    /**
     * Lines of the generated docs that keep an entity name on purpose because it is not a command reference: the
     * line must match one of these regular expressions. Each entry has its reason.
     */
    private static final List<Pattern> DOC_ALLOWED = List.of(
        // the field "version" of the SKILL.md front matter, the report column names `summary` and `version`, the parameter `count`
        Pattern.compile("`version` field|^\\| `(summary|version)` \\|"),
        Pattern.compile("`count` ignores it|rows, order, `count`, `limit`"),
        // the string `version` stored for display (DESIGN.md), Kotlin `init` blocks (README.md)
        Pattern.compile("The string `version` is kept|`init` blocks"),
        // report SQL: the aggregate count sum avg ... in backticks
        Pattern.compile("\\(`count sum avg"),
        // the parameter count of find_files / grep ("ignored with count"), the sub-command verify of grep_index, summary in "path->summary"
        Pattern.compile("ignored with count"),
        Pattern.compile("(?i)With verify:|_index verify|_regex verify|and verify per source|--fix with verify|--deep with verify|, merge and verify|merge, verify"),
        Pattern.compile("path->summary"),
        // the parameter table of docs/mcp_tools_overview.md: a row whose first cell is the PARAMETER `count` (not the command)
        Pattern.compile("^\\| `count` \\| boolean \\| no \\|"));

    // ------------------------------------------------------------------ helpers

    private static boolean docAllowed(String text) {
        return DOC_ALLOWED.stream().anyMatch(p -> p.matcher(text).find());
    }

    private static List<String> entities() {
        CommandNameLiteralTest.init();
        List<String> names = new ArrayList<>();
        for (Field f : PN.class.getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers()) && f.getType() == String.class && !f.isSynthetic()) names.add(f.getName());
        }
        return names;
    }

    /** Scan result line: where, the entity named and how. */
    record Leak(String where, String entity, String kind, String text) {
        @Override public String toString() { return where + ": " + text.trim() + "  <- names the internal name " + entity + " (" + kind + ")"; }
    }

    /**
     * Leaks of one text document: every AUTO / REVIEW occurrence of an entity name in {@code entities}, line by line.
     * LaTeX: {@code \_} counts as {@code _}; {@code tool:<name>} (hyperref labels, never printed) is ignored.
     */
    static List<Leak> scanText(String where, String text, Set<String> entities) {
        CommandNameLiteralTest.init();
        List<Leak> found = new ArrayList<>();
        String[] lines = text.replace("\\_", "_").replaceAll("tool:\\w+", "tool:").split("\n", -1);
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            if (docAllowed(line)) continue;
            Matcher m = CommandNameLiteralTest.nameRe.matcher(line);
            while (m.find()) {
                if (!entities.contains(m.group(1))) continue;
                String kind = CommandNameLiteralTest.classify(line, m);
                if (kind.equals("AUTO") || kind.equals("REVIEW")) {
                    found.add(new Leak(where + ":" + (i + 1), m.group(1), kind, line.length() > 160 ? line.substring(0, 160) : line));
                    break;
                }
            }
        }
        return found;
    }

    /** Leaks of one generated Java file: string literals only (keys, i.e. literals that are exactly one name, are skipped). */
    static List<Leak> scanJava(String where, String source, Set<String> entities) {
        List<Leak> found = new ArrayList<>();
        for (CommandNameLiteralTest.Finding f : CommandNameLiteralTest.scan("src/lynxindex/Trial.java", source, true, InternalNameLeakTest::docAllowed)) {
            if (entities.contains(f.entity())) found.add(new Leak(where + ":" + f.line(), f.entity(), f.kind(), f.literal()));
        }
        return found;
    }

    // ------------------------------------------------------------------ (a) trial generation

    private static Map<String, String> trialOutputs;

    /** Runs the JTL templates on the merged def with every public name prefixed; returns relative path -> content of the outputs. */
    private static synchronized Map<String, String> trial() throws Exception {
        if (trialOutputs != null) return trialOutputs;
        Path root = Path.of("").toAbsolutePath();
        Path jtl = root.resolve("external/jtl/build/jtl.sh");
        assertTrue(Files.isRegularFile(jtl), "JTL not found at " + jtl + " (./run.sh prepare-repo)");
        Path tmp = Files.createTempDirectory("leak_trial");
        try {
            Files.createDirectories(tmp.resolve("commands/docs"));
            Files.createDirectories(tmp.resolve("build/generated"));
            Files.createDirectories(tmp.resolve("src/lynxindex/commands"));
            Files.createDirectories(tmp.resolve("docs"));
            Files.createDirectories(tmp.resolve("skills/lynx-search"));
            List<String> templates = List.of("commands", "commands_registrar", "mcp_tools", "public_names", "mcp_tools_overview", "mcp_tools_overview_md", "text_docs");
            StringBuilder project = new StringBuilder("lynx_index\n{\n");
            for (String t : templates) {
                for (String ext : List.of(".jtl", ".jtl_header")) {
                    Path src = root.resolve("commands").resolve(t + ext);
                    if (Files.isRegularFile(src)) Files.copy(src, tmp.resolve("commands").resolve(t + ext));
                }
                project.append("    ").append(t).append("\n    {\n        folder(\"commands\")\n        template(\"").append(t).append(".jtl\")\n")
                    .append("        defs\n        {\n            def(\"../build/generated/commands.def\")\n        }\n    }\n");
            }
            try (Stream<Path> s = Files.list(root.resolve("commands/docs"))) {
                for (Path d : s.filter(p -> p.toString().endsWith(".txt")).toList()) Files.copy(d, tmp.resolve("commands/docs").resolve(d.getFileName().toString()));
            }
            try (Stream<Path> w = Files.walk(root.resolve("docs/src"))) {
                for (Path src : w.filter(Files::isRegularFile).filter(p -> !p.getFileName().toString().startsWith(".")).toList()) {
                    String srcRel = root.resolve("docs/src").relativize(src).toString();
                    Path dst = tmp.resolve("docs/src").resolve(srcRel);
                    Files.createDirectories(dst.getParent());
                    Files.copy(src, dst);
                    Files.createDirectories(tmp.resolve(srcRel.substring(0, srcRel.length() - ".tmpl".length())).getParent());
                }
            }
            Files.copy(root.resolve("src/lynxindex/LynxIndexCLI.java"), tmp.resolve("src/lynxindex/LynxIndexCLI.java"));
            StringBuilder def = new StringBuilder("commands\n{\n");   // same merge as merge_command_groups in scripts/run_generate.sh
            try (Stream<Path> s = Files.list(root.resolve("commands/groups"))) {
                for (Path g : s.filter(p -> p.toString().endsWith(".def")).sorted().toList()) def.append(Files.readString(g)).append('\n');
            }
            String trialDef = def.append("}\n").toString()
                .replaceAll("(?s)command\\((\\w+)\\)(.*?)public_name\\(\\w+\\)", "command($1)$2public_name(" + PREFIX + "$1)");   // zz_<ENTITY>, not zz_<current public name>
            assertTrue(trialDef.contains("public_name(" + PREFIX), "no public_name(...) found in the defs");
            Files.writeString(tmp.resolve("build/generated/commands.def"), trialDef);
            Files.writeString(tmp.resolve("p.jtlp"), project.append("}\n").toString());
            Process proc = new ProcessBuilder(jtl.toString(), tmp.resolve("p.jtlp").toString())
                .directory(tmp.toFile()).redirectErrorStream(true).start();
            String out = new String(proc.getInputStream().readAllBytes());
            assertTrue(proc.waitFor() == 0 && !out.contains("Exception") && !out.contains("Compilation failed"), "JTL failed on the trial defs:\n" + out);
            Map<String, String> result = new TreeMap<>();
            try (Stream<Path> w = Files.walk(tmp)) {
                for (Path f : w.filter(Files::isRegularFile).toList()) {
                    String rel = tmp.relativize(f).toString().replace('\\', '/');
                    boolean output = rel.endsWith(".md") && !rel.startsWith("docs/src/") || rel.endsWith(".tex")
                        || rel.startsWith("src/lynxindex/") && rel.endsWith(".java") && !rel.endsWith("LynxIndexCLI.java")
                        || rel.startsWith("src/resources/command_help/") && rel.endsWith(".txt");   // ticket 3160: the commands/docs texts
                    if (output && !rel.startsWith("commands/")) result.put(rel, Files.readString(f));
                }
            }
            trialOutputs = result;
            return result;
        } finally {
            try (Stream<Path> w = Files.walk(tmp)) {
                w.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
            }
        }
    }

    @Test
    void trialRename_noGeneratedTextNamesAnInternalName() throws Exception {
        Map<String, String> out = trial();
        assertTrue(out.containsKey("src/lynxindex/McpToolRegistrar.java") && out.containsKey("docs/mcp_tools_overview.tex") && out.containsKey("docs/mcp_tools_overview.md")
            && out.containsKey("README.md") && out.containsKey("skills/lynx-search/SKILL.md")
            && out.keySet().stream().anyMatch(k -> k.startsWith("src/lynxindex/commands/") && k.endsWith("FindFilesCommand.java")), "trial outputs missing: " + out.keySet());
        Set<String> entities = new HashSet<>(entities());
        assertTrue(out.get("src/lynxindex/PN.java").contains("String read_file_lines = \"" + PREFIX + "read_file_lines\""), "the trial renamed the commands");
        List<Leak> leaks = new ArrayList<>();
        for (Map.Entry<String, String> e : out.entrySet()) {
            if (e.getKey().endsWith(".java")) {
                if (!e.getKey().endsWith("/PN.java")) leaks.addAll(scanJava(e.getKey(), e.getValue(), entities));
            } else {
                leaks.addAll(scanText(e.getKey(), e.getValue(), entities));
            }
        }
        assertTrue(leaks.isEmpty(), "a generated text names the internal name of a renamed command: write {{entity}} in the source "
            + "(commands/groups/*.def, commands/docs/*.txt, docs/src/**/*.tmpl) instead of the plain name, or add the line to DOC_ALLOWED with a reason:\n"
            + leaks.stream().map(Leak::toString).collect(Collectors.joining("\n")));
    }

    @Test
    void trialRename_everyPublicNameIsRenamed_andShownEverywhereInsteadOfTheInternalName() throws Exception {
        Map<String, String> out = trial();
        String tools = out.get("src/lynxindex/McpToolRegistrar.java");
        for (String e : entities()) {
            String pub = PREFIX + e;
            assertTrue(out.get("src/lynxindex/PN.java").contains("String " + e + " = \"" + pub + "\""), "PN." + e);
        }
        // tools/list source: the tool name of a renamed MCP tool is the public name
        assertTrue(tools.contains("tool(mapper, \"" + PREFIX + "read_file_lines\", \"" + PREFIX + "read_file_lines("), tools.substring(0, Math.min(400, tools.length())));
        assertFalse(tools.contains("tool(mapper, \"read_file_lines\""), "the internal name is not a tool name");
        String overview = out.get("docs/mcp_tools_overview.tex").replace("\\_", "_");
        assertTrue(overview.contains("\\texttt{" + PREFIX + "read_file_lines}"), "the LaTeX overview shows the public name");
        assertTrue(out.get("docs/mcp_tools_overview.md").contains("### `" + PREFIX + "read_file_lines`"), "the Markdown overview shows the public name");
    }

    // ------------------------------------------------------------------ the scan itself (injected leaks)

    @Test
    void scan_failsOnAnInjectedLeak_inDocsAndInJava() {
        Set<String> names = Set.of("read_file_lines", "refresh", "search");
        assertEquals(1, scanText("X.md", "Next: read_file_lines(uid)", names).size());
        assertEquals(1, scanText("X.md", "run `refresh --source x`", names).size());
        assertEquals(1, scanText("X.md", "then run 'refresh' again", names).size());
        assertEquals(1, scanText("X.tex", "\\texttt{read\\_file\\_lines} and more", names).size(), "LaTeX escapes are undone");
        assertEquals(1, scanText("X.md", "search->read_file_lines workflow", names).size());
        assertEquals(1, scanJava("X.java", "class X { String a = \"Hint: use read_file_lines(uid)\"; }", names).size());
        assertEquals(1, scanJava("X.java", "class X { String a = \"run 'refresh --source x'\"; }", names).size());
        // not a leak: a renamed name, prose, a key, a label, an allowed line
        assertEquals(0, scanText("X.md", "Next: zz_read_file_lines(uid) and the next refresh of the source", names).size());
        assertEquals(0, scanText("X.tex", "\\label{tool:read_file_lines} \\hyperref[tool:search]{x}", names).size());
        assertEquals(0, scanText("X.md", "| `version` | semver string |", Set.of("version")).size());
        assertEquals(0, scanJava("X.java", "class X { String k = \"read_file_lines\"; String n = PN.read_file_lines + \"(uid)\"; }", names).size());
        assertEquals(0, scanText("X.md", "Next: read_file_lines(uid)", Set.of("search")).size(), "only the renamed entities count");
    }

    // ------------------------------------------------------------------ (b) registry paths with public != internal

    private static class NamedCommand extends Command {
        final String internal;

        NamedCommand(String pub, String internal) {
            super(pub, "Test command " + pub);
            this.internal = internal;
        }

        @Override public String getInternalName() { return internal; }
        @Override public void execute(LynxIndexCLI cli, String arg) { }
    }

    private static ConsoleOutput plainConsole(ByteArrayOutputStream sink) {
        ConsoleOutput out = new ConsoleOutput(new PrintStream(sink, true), false);
        out.setOutputMode(ConsoleOutput.OutputMode.PLAIN);
        out.setColorsEnabled(false);
        return out;
    }

    @Test
    void registryTexts_neverShowTheInternalName() {
        CommandRegistry registry = new CommandRegistry(null);
        registry.register(new NamedCommand("zz_pub_a", "zz_int_a"), CommandLane.READ);
        registry.register(new NamedCommand("zz_pub_b", "zz_int_b"), CommandLane.EXCLUSIVE);
        ByteArrayOutputStream sink = new ByteArrayOutputStream();
        ConsoleOutput out = plainConsole(sink);
        StringBuilder all = new StringBuilder();
        all.append(registry.generateHelp(out)).append(registry.generateCompactCommandList(out));
        for (String asked : List.of("zz_pub_a", "zz_int_a", "zz_pub_b", "zz_int_b")) all.append(registry.generateDetailedHelp(out, asked));
        all.append(CommandHelp.allOf(registry).keySet());
        Completer.specsOf(registry).forEach(s -> all.append(s.name()).append(' '));
        assertTrue(all.indexOf("zz_pub_a") >= 0 && all.indexOf("zz_pub_b") >= 0, all.toString());
        assertEquals(-1, all.indexOf("zz_int_"), "an internal name is printed:\n" + all);
    }

    // ------------------------------------------------------------------ (c) the real build

    @Test
    void realOutputs_nameNoEntityWhosePublicNameDiffers() throws IOException {
        Set<String> renamed = new HashSet<>();
        for (String e : entities()) {
            try {
                if (!e.equals(PN.class.getField(e).get(null))) renamed.add(e);
            } catch (ReflectiveOperationException ex) {
                fail(ex);
            }
        }
        List<Leak> leaks = new ArrayList<>();
        for (String f : List.of("README.md", "DESIGN.md", "docs/mcp_tools.md", "docs/reports.md", "docs/mcp_tools_overview.tex", "docs/mcp_tools_overview.md", "skills/lynx-search/SKILL.md")) {
            leaks.addAll(scanText(f, Files.readString(Path.of(f)), renamed));
        }
        leaks.addAll(scanJava("McpToolRegistrar.java", Files.readString(Path.of("src/lynxindex/McpToolRegistrar.java")), renamed));
        try (Stream<Path> s = Files.list(Path.of("src/lynxindex/commands"))) {
            for (Path p : s.filter(x -> x.toString().endsWith("Command.java")).toList()) {
                // generated parts only matter here; manual parts are covered by CommandNameLiteralTest, so scan the whole file (stricter)
                leaks.addAll(scanJava(p.toString(), Files.readString(p), renamed));
            }
        }
        try (Stream<Path> s = Files.list(Path.of("src/resources/command_help"))) {   // ticket 3160: the generated help texts
            for (Path p : s.filter(x -> x.toString().endsWith(".txt")).toList()) {
                leaks.addAll(scanText(p.toString(), Files.readString(p), renamed));
            }
        }
        assertTrue(leaks.isEmpty(), "the checked-in output names a command by its internal name:\n" + leaks.stream().map(Leak::toString).collect(Collectors.joining("\n")));
    }
}
