// @file_purpose Ticket 3160: Command.getExtendedHelp() reads the generated classpath resource command_help/<internal name>.txt; loader (found, missing, UTF-8, cache, override) and every command's text equals its resolved commands/docs file
// @keywords CommandHelpResourcesTest getExtendedHelp command_help CommandHelpResources src/resources classpath resource commands/docs resolved public names freshness generated ticket 3160
import lynxindex.*;
import lynxindex.commands.Command;
import lynxindex.commands.CommandHelpResources;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.regex.*;
import java.util.stream.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Ticket 3160: the long help text of a command is no string literal in the generated class any more. The base class
 * loads {@code command_help/<getInternalName()>.txt} from the classpath (written by {@code ./run.sh generate} to
 * {@code src/resources/command_help/}, copied next to the classes by run.sh build/test/package and into the jar).
 * The text must stay byte-identical to the old literal: {@code commands/docs/<entity>.txt} lines joined by a blank
 * line, {@code {{entity}}} resolved to the PUBLIC name.
 */
class CommandHelpResourcesTest {

    private static final Path DOCS = Path.of("commands/docs");
    private static final Path RESOURCES = Path.of("src/resources/command_help");
    /** Commands whose def block is commented out (TemplateUtil.DISABLED_DOCS): their docs file has no command and no resource. */
    private static final Set<String> DISABLED = Set.of("summary", "set_summary");
    private static final Pattern REF = Pattern.compile("\\{\\{([A-Za-z0-9_]+)}}");

    private static CommandRegistry registry() {
        CommandRegistry registry = new CommandRegistry(null);
        CommandRegistrar.registerAllCommands(registry, true);
        return registry;
    }

    private static Map<String, String> publicNames(CommandRegistry registry) {
        Map<String, String> names = new TreeMap<>();
        for (Command c : registry.getAllCommands()) names.put(c.getInternalName(), c.getHotword());
        return names;
    }

    /** The text as the old generator produced it: the doc file's lines joined by a blank line, {{entity}} -> public name. */
    private static String resolvedDoc(Path doc, Map<String, String> pub) throws Exception {
        String content = Files.readString(doc, StandardCharsets.UTF_8);
        if (content.endsWith("\n")) content = content.substring(0, content.length() - 1);
        String text = String.join("\n\n", content.split("\n", -1));
        Matcher m = REF.matcher(text);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            String p = pub.get(m.group(1));
            assertNotNull(p, doc + ": {{" + m.group(1) + "}} names no command");
            m.appendReplacement(sb, Matcher.quoteReplacement(p));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    /** A class loader that sees {@code dir} as a classpath root (and nothing else of the application). */
    private static URLClassLoader loaderOf(Path dir) throws Exception {
        return new URLClassLoader(new URL[] {dir.toUri().toURL()}, null);
    }

    // ------------------------------------------------------------------ the loader

    @Test
    void loader_findsTheResource_utf8_andStripsTheOneTrailingNewline(@TempDir Path tmp) throws Exception {
        Files.createDirectories(tmp.resolve("command_help"));
        String text = "Zeile mit Umlauten: äöüß, Pfeil →, Gedankenstrich — und Emoji-frei.\n\nZweiter Absatz.";
        Files.writeString(tmp.resolve("command_help/zz_utf.txt"), text + "\n", StandardCharsets.UTF_8);
        try (URLClassLoader cl = loaderOf(tmp)) {
            assertEquals(text, CommandHelpResources.get("zz_utf", cl));
        }
    }

    @Test
    void loader_missingOrEmptyResource_isNull_neverAnException(@TempDir Path tmp) throws Exception {
        Files.createDirectories(tmp.resolve("command_help"));
        Files.writeString(tmp.resolve("command_help/zz_empty.txt"), "");
        Files.writeString(tmp.resolve("command_help/zz_nl.txt"), "\n");
        try (URLClassLoader cl = loaderOf(tmp)) {
            assertNull(CommandHelpResources.get("zz_absent", cl));
            assertNull(CommandHelpResources.get("zz_empty", cl), "an empty file means no extended help");
            assertNull(CommandHelpResources.get("zz_nl", cl), "a file with only a newline means no extended help");
            assertNull(CommandHelpResources.get(null, cl));
            assertNull(CommandHelpResources.get("", cl));
            assertNull(CommandHelpResources.get("../zz_utf", cl), "the name never leaves the folder");
            assertNull(CommandHelpResources.get("a/b", cl));
        }
        assertNull(CommandHelpResources.get("zz_not_a_command"));
    }

    @Test
    void loader_readsOnce_cachedAfterwards(@TempDir Path tmp) throws Exception {
        Files.createDirectories(tmp.resolve("command_help"));
        Path f = tmp.resolve("command_help/zz_cached.txt");
        Files.writeString(f, "first");
        try (URLClassLoader cl = loaderOf(tmp)) {
            String a = CommandHelpResources.get("zz_cached", cl);
            assertEquals("first", a);
            Files.writeString(f, "changed");
            assertSame(a, CommandHelpResources.get("zz_cached", cl), "served from the cache, not read again");
            Files.delete(f);
            assertSame(a, CommandHelpResources.get("zz_cached", cl));
            assertNull(CommandHelpResources.get("zz_late", cl));
            Files.writeString(tmp.resolve("command_help/zz_late.txt"), "late");
            assertNull(CommandHelpResources.get("zz_late", cl), "an absent text is cached too");
        }
    }

    private static class Plain extends Command {
        final String internal;

        Plain(String hotword, String internal) {
            super(hotword, "A test command", "usage");
            this.internal = internal;
        }

        @Override public String getInternalName() { return internal; }
        @Override public void execute(LynxIndexCLI cli, String arg) { }
    }

    private static class Overriding extends Plain {
        Overriding(String hotword, String internal) { super(hotword, internal); }

        @Override public String getExtendedHelp() { return "hand-written text"; }
    }

    @Test
    void baseClass_defaultIsTheResourceOfTheInternalName_andAnOverrideWins() {
        // a hand-registered command without override: keyed by getInternalName() (defaults to the hotword), here a name without resource
        assertNull(new Plain("zz_no_such_help", "zz_no_such_help").getExtendedHelp());
        // the key is the INTERNAL name, not the public one
        String search = new Plain("zz_other_public_name", "search").getExtendedHelp();
        assertNotNull(search, "command_help/search.txt must be on the classpath (run.sh build copies src/resources/)");
        assertNull(new Plain("search", "zz_internal_without_help").getExtendedHelp());
        // a hand-written override still wins
        assertEquals("hand-written text", new Overriding("search", "search").getExtendedHelp());
        assertEquals("hand-written text", new Overriding("x", "x").getExtendedHelp());
    }

    // ------------------------------------------------------------------ every command, against the docs

    @Test
    void everyCommand_extendedHelpEqualsItsResolvedDocsFile() throws Exception {
        CommandRegistry registry = registry();
        Map<String, String> pub = publicNames(registry);
        assertTrue(pub.size() >= 40, "commands registered: " + pub.size());
        int withHelp = 0;
        for (Command c : registry.getAllCommands()) {
            Path doc = DOCS.resolve(c.getInternalName() + ".txt");
            String help = c.getExtendedHelp();
            if (Files.isRegularFile(doc)) {
                withHelp++;
                String expected = resolvedDoc(doc, pub);
                assertEquals(expected, help, "extended help of " + c.getInternalName() + " vs commands/docs/" + c.getInternalName() + ".txt");
                assertFalse(help.contains("{{") || help.contains("}}"), c.getInternalName() + ": placeholder left");
                assertTrue(c.getDetailedHelp().contains(expected), "help <" + c.getHotword() + "> shows the text");
            } else {
                assertNull(help, c.getInternalName() + " has no docs file, so no extended help");
            }
        }
        assertTrue(withHelp >= 40, "commands with a long description: " + withHelp);
        // every docs file belongs to a command (or is a disabled one)
        try (Stream<Path> s = Files.list(DOCS)) {
            for (String n : s.map(p -> p.getFileName().toString()).filter(n -> n.endsWith(".txt")).map(n -> n.substring(0, n.length() - 4)).toList()) {
                assertTrue(pub.containsKey(n) || DISABLED.contains(n), "commands/docs/" + n + ".txt has no command");
            }
        }
    }

    // ------------------------------------------------------------------ the generated files

    @Test
    void resourceFiles_areTheResolvedDocs_oneFilePerCommandWithDocs_andNoOthers() throws Exception {
        Map<String, String> pub = publicNames(registry());
        Set<String> expectedNames = new TreeSet<>();
        try (Stream<Path> s = Files.list(DOCS)) {
            for (Path doc : s.filter(p -> p.toString().endsWith(".txt")).sorted().toList()) {
                String n = doc.getFileName().toString().replaceAll("\\.txt$", "");
                if (DISABLED.contains(n)) continue;
                expectedNames.add(n);
                Path res = RESOURCES.resolve(n + ".txt");
                assertTrue(Files.isRegularFile(res), "missing generated " + res + " (run ./run.sh generate)");
                assertEquals(resolvedDoc(doc, pub) + "\n", Files.readString(res, StandardCharsets.UTF_8), res + " is stale (run ./run.sh generate)");
            }
        }
        Set<String> actual;
        try (Stream<Path> s = Files.list(RESOURCES)) {
            actual = s.map(p -> p.getFileName().toString()).filter(n -> !n.startsWith(".")).collect(Collectors.toCollection(TreeSet::new));
        }
        Set<String> expectedFiles = expectedNames.stream().map(n -> n + ".txt").collect(Collectors.toCollection(TreeSet::new));
        assertEquals(expectedFiles, actual, "src/resources/command_help holds exactly one .txt per command with a docs file");
    }

    @Test
    void resourceFiles_areOnTheClasspath_likeInTheJar() throws Exception {
        try (Stream<Path> s = Files.list(RESOURCES)) {
            for (Path res : s.filter(p -> p.toString().endsWith(".txt")).toList()) {
                String name = CommandHelpResources.resourceName(res.getFileName().toString().replaceAll("\\.txt$", ""));
                try (var in = CommandHelpResourcesTest.class.getClassLoader().getResourceAsStream(name)) {
                    assertNotNull(in, name + " not on the classpath (run.sh build/test copies src/resources/ to build/)");
                    assertArrayEquals(Files.readAllBytes(res), in.readAllBytes(), name);
                }
            }
        }
    }

    /** The generator, run on the real defs and docs in a temp project, produces exactly the checked-in resource files. */
    @Test
    void generator_producesExactlyTheCheckedInResourceFiles_andNoLongStringInTheClasses() throws Exception {
        StringBuilder def = new StringBuilder("commands\n{\n");   // same merge as merge_command_groups in scripts/run_generate.sh
        try (Stream<Path> s = Files.list(Path.of("commands/groups"))) {
            for (Path g : s.filter(p -> p.toString().endsWith(".def")).sorted().toList()) def.append(Files.readString(g)).append('\n');
        }
        def.append("}\n");
        Map<String, String> docs = new TreeMap<>();
        try (Stream<Path> s = Files.list(DOCS)) {
            for (Path d : s.filter(p -> p.toString().endsWith(".txt")).toList()) docs.put(d.getFileName().toString(), Files.readString(d));
        }
        List<String> files = new ArrayList<>();
        try (Stream<Path> s = Files.list(RESOURCES)) {
            s.filter(p -> p.toString().endsWith(".txt")).forEach(p -> files.add("src/resources/command_help/" + p.getFileName()));
        }
        files.add("src/lynxindex/commands/SearchCommand.java");
        Map<String, String> r = DocRegistryJtl.jtlRun(def.toString(), List.of("commands"), files, docs);
        assertEquals("", r.get("out"), "JTL failed");
        for (String f : files) {
            assertNotNull(r.get(f), "the generator did not write " + f);
            if (f.endsWith(".txt")) assertEquals(Files.readString(Path.of(f), StandardCharsets.UTF_8), r.get(f), f + " differs from what ./run.sh generate writes (run it)");
        }
        String search = r.get("src/lynxindex/commands/SearchCommand.java");
        assertFalse(search.contains("getExtendedHelp"), "the generated class has no getExtendedHelp override");
    }

    @Test
    void noGeneratedCommandClass_overridesGetExtendedHelp_orHoldsTheHelpLiteral() throws Exception {
        try (Stream<Path> s = Files.list(Path.of("src/lynxindex/commands"))) {
            for (Path f : s.filter(p -> p.getFileName().toString().endsWith("Command.java")).toList()) {
                if (f.getFileName().toString().equals("Command.java")) continue;
                if (f.getFileName().toString().matches("(Summary|SetSummary)Command\\.java")) continue;   // disabled commands (def commented out): no longer generated, kept as they were
                String src = Files.readString(f);
                assertFalse(src.contains("String getExtendedHelp()"), f + " overrides getExtendedHelp(): the text belongs to commands/docs/<entity>.txt");
            }
        }
    }
}
