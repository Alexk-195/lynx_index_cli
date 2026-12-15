// @file_purpose Unit tests of the pure TUI completion engine (ticket 2001): every registered command and option reachable by Tab, source names and comma lists, PathArg paths in a temp dir with quoting, enum and boolean values, case rules, common prefix and the Tab cycle
// @keywords CompleterTest everyRegisteredCommandIsReachable everyOptionOfEveryCommandIsReachableAndTypeAware specsComeFromTheArgDeclarations quotePathRules backTabCyclesBackwardsAndTextAfterCursorIsKept commonPrefixShorterThanWordLeavesTheWord
import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import lynxindex.CommandRegistrar;
import lynxindex.CommandRegistry;
import lynxindex.tui.Completer;
import lynxindex.tui.Completer.ArgSpec;
import lynxindex.tui.Completer.Candidate;
import lynxindex.tui.Completer.CommandSpec;
import lynxindex.tui.Completer.Completion;
import lynxindex.tui.Completer.Kind;
import lynxindex.tui.Completer.SourceInfo;
import lynxindex.tui.Completer.ValueType;
import lynxindex.tui.CompletionCycler;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CompleterTest {

    @TempDir
    Path dir;

    private List<CommandSpec> specs;
    private List<SourceInfo> sources;
    private Completer completer;

    @BeforeEach
    void setUp() throws Exception {
        CommandRegistry registry = new CommandRegistry(null);
        CommandRegistrar.registerAllCommands(registry, true);
        specs = Completer.specsOf(registry);
        sources = new ArrayList<>(List.of(
            new SourceInfo("linux", "Linux kernel"),
            new SourceInfo("libfoo", "Foo library"),
            new SourceInfo("opencv", null)));
        completer = new Completer(specs, () -> sources, dir);
    }

    private static List<String> texts(Completion c) {
        return c.candidates().stream().map(Candidate::text).collect(Collectors.toList());
    }

    private Completion at(String line) {
        return completer.complete(line, line.length());
    }

    private CommandSpec spec(String name) {
        return specs.stream().filter(s -> s.name().equals(name)).findFirst().orElseThrow();
    }

    /** Applies Tabs through a cycler, as the prompt would. */
    private static String tab(CompletionCycler cy, String line, int times) {
        int cursor = line.length();
        for (int i = 0; i < times; i++) {
            CompletionCycler.Edit e = cy.tab(line, cursor);
            line = e.line();
            cursor = e.cursor();
        }
        return line;
    }

    // ------------------------------------------------------------------ registry coverage

    @Test
    void everyRegisteredCommandIsReachable() {
        assertFalse(specs.isEmpty());
        for (CommandSpec s : specs) {
            // the full name, and every prefix, offers it
            for (int len = 0; len <= s.name().length(); len++) {
                Completion c = at(s.name().substring(0, len));
                assertTrue(texts(c).contains(s.name()), s.name() + " from prefix len " + len);
                assertEquals(0, c.start());
            }
            Candidate cand = at(s.name()).candidates().stream()
                .filter(x -> x.text().equals(s.name())).findFirst().orElseThrow();
            assertEquals(Kind.COMMAND, cand.kind());
            assertEquals(s.name() + " ", cand.insert());
            assertFalse(cand.description().contains("\n"));
        }
    }

    @Test
    void everyOptionOfEveryCommandIsReachableAndTypeAware() {
        int options = 0;
        for (CommandSpec s : specs) {
            String base = s.name() + " ";
            List<String> all = texts(at(base + "--"));
            for (ArgSpec a : s.options()) {
                options++;
                String flag = "--" + a.name();
                assertTrue(all.contains(flag), s.name() + " " + flag);
                // reachable by its own prefix, unique once fully typed
                Completion one = at(base + flag);
                assertTrue(texts(one).contains(flag));
                assertEquals(base.length(), one.start());
                // its value position is completed according to its type, never with options
                Completion v = at(base + flag + " ");
                for (Candidate c : v.candidates()) assertNotEquals(Kind.OPTION, c.kind(), s.name() + " " + flag);
                if (a.type() == ValueType.BOOLEAN) assertEquals(List.of("true", "false"), texts(v));
                if (a.type() == ValueType.SOURCE) assertEquals(3, v.candidates().size());
                if (!a.enumValues().isEmpty()) assertEquals(a.enumValues(), texts(v));
            }
            if (s.options().isEmpty()) assertTrue(all.isEmpty(), s.name());
        }
        assertTrue(options > 50, "registry should have many options: " + options);
    }

    @Test
    void specsComeFromTheArgDeclarations() {
        CommandSpec search = spec("search");
        assertEquals("query", search.positional().name());
        assertEquals(ValueType.SOURCE, search.option("source").type());
        assertEquals(ValueType.INTEGER, search.option("limit").type());
        assertEquals(ValueType.BOOLEAN, search.option("collapse").type());
        assertEquals(List.of("code", "docs", "book", "example"), search.option("type").enumValues());
        assertEquals(ValueType.PATH, spec("source_add").positional().type());
        assertEquals(ValueType.SOURCE, spec("source_remove").positional().type());
        assertEquals(ValueType.COMMAND, spec("help").positional().type());
    }

    // ------------------------------------------------------------------ commands, options, values

    @Test
    void commandPrefixAndCommonPrefix() {
        Completion c = at("sea");
        assertEquals(List.of("search", "search_by_element", "search_by_filename", "search_count", "search_recent", "search_regex"), texts(c));
        assertEquals("search", c.commonPrefix());
        assertEquals(0, c.start());
        assertEquals(3, c.end());
        assertTrue(at("zzz").isEmpty());
        assertTrue(at("zzz ").isEmpty(), "unknown command: no argument completion");
    }

    @Test
    void commandMatchIsCaseInsensitiveAndInsertsDeclaredSpelling() {
        Completion c = at("SEARCH_REC");
        assertEquals(List.of("search_recent"), texts(c));
        assertEquals("search_recent ", c.commonPrefix());
        // arguments of a command typed in upper case still complete
        assertTrue(texts(at("SEARCH q --lim")).contains("--limit"));
    }

    @Test
    void optionsDashSpellingCaseAndAlreadyUsed() {
        assertEquals(List.of("--max_chunks"), texts(at("search q --max-ch")));
        assertEquals(List.of("--max_chunks"), texts(at("search q --MAX_CH")));
        List<String> rest = texts(at("search q --limit 5 --"));
        assertFalse(rest.contains("--limit"));
        assertTrue(rest.contains("--source"));
        // options are also offered on an empty word after a free-text positional
        assertTrue(texts(at("search q ")).contains("--limit"));
        assertTrue(texts(at("search ")).contains("--limit"));
        // a free-text word is not completed
        assertTrue(at("search qu").isEmpty());
        assertTrue(at("search q --limit 1").isEmpty());
        Candidate lim = at("search q --limi").candidates().get(0);
        assertEquals(Kind.OPTION, lim.kind());
        assertTrue(lim.description().startsWith("<integer>"), lim.description());
    }

    @Test
    void booleanAndEnumValues() {
        assertEquals(List.of("true", "false"), texts(at("search q --collapse ")));
        assertEquals(List.of("false"), texts(at("search q --collapse F")));
        Completion t = at("search q --type d");
        assertEquals(List.of("docs"), texts(t));
        assertEquals(Kind.VALUE, t.candidates().get(0).kind());
        assertEquals("docs ", t.commonPrefix());
        // a bare boolean flag followed by another option: the option completes
        assertTrue(texts(at("search q --collapse --li")).contains("--limit"));
        // a boolean flag with its value given does not swallow the next word
        assertTrue(texts(at("search q --collapse true --li")).contains("--limit"));
    }

    @Test
    void helpCompletesCommandNames() {
        Completion c = at("help sea");
        assertEquals(List.of("search", "search_by_element", "search_by_filename", "search_count", "search_recent", "search_regex"), texts(c));
        assertEquals(Kind.VALUE, c.candidates().get(0).kind());
        assertEquals(5, c.start());
    }

    // ------------------------------------------------------------------ sources

    @Test
    void sourcesWithDescriptionsCaseAndCommaList() {
        Completion c = at("search q --source li");
        assertEquals(List.of("linux", "libfoo"), texts(c));
        assertEquals(Kind.SOURCE, c.candidates().get(0).kind());
        assertEquals("Linux kernel", c.candidates().get(0).description());
        assertEquals("li", c.commonPrefix());
        assertEquals(List.of("linux"), texts(at("search q --source LIN")));
        assertEquals("", at("search q --source op").candidates().get(0).description(), "null description");

        String line = "search q --source linux,o";
        Completion list = at(line);
        assertEquals(List.of("opencv"), texts(list));
        assertEquals(line.length() - 1, list.start());
        // already listed sources are not offered again
        assertEquals(List.of("libfoo", "opencv"), texts(at("search q --source linux,")));
        // positional source argument
        assertEquals(List.of("opencv"), texts(at("source_remove o")));
        // the supplier is asked each time: a new source shows up
        sources.add(new SourceInfo("oxide", "Rust"));
        assertEquals(List.of("opencv", "oxide"), texts(at("source_remove o")));
    }

    // ------------------------------------------------------------------ paths

    @Test
    void pathsFromTheFileSystemWithQuoting() throws Exception {
        Files.createDirectories(dir.resolve("src/main"));
        Files.createDirectories(dir.resolve("my dir"));
        Files.writeString(dir.resolve("my dir/a b.txt"), "x");
        Files.writeString(dir.resolve("readme.md"), "x");
        Files.writeString(dir.resolve("Readme2.md"), "x");
        Files.writeString(dir.resolve(".hidden"), "x");

        Completion all = at("source_add ");
        assertEquals(List.of("Readme2.md", "my dir/", "readme.md", "src/"), texts(all));
        assertEquals(Kind.PATH, all.candidates().get(0).kind());
        assertEquals(List.of(".hidden"), texts(at("source_add .")));

        // case-sensitive
        assertEquals(List.of("readme.md"), texts(at("source_add rea")));
        assertEquals("readme.md ", at("source_add rea").commonPrefix());

        // directory: trailing slash, no space, continue into it
        assertEquals("src/", at("source_add sr").commonPrefix());
        Completion sub = at("source_add src/");
        assertEquals(List.of("main/"), texts(sub));
        assertEquals("src/main/", sub.commonPrefix());
        assertEquals("source_add ".length(), sub.start());

        // spaces: quoted, quote left open for a directory, closed for a file
        assertEquals("\"my dir/", at("source_add my").commonPrefix());
        Completion inQuote = at("source_add \"my dir/a");
        assertEquals(List.of("a b.txt"), texts(inQuote));
        assertEquals("\"my dir/a b.txt\" ", inQuote.commonPrefix());

        // absolute path and a path option (--dir of refresh)
        String abs = dir.toString() + "/src/m";
        assertEquals(abs + "ain/", at("source_add " + abs).commonPrefix());
        assertEquals(List.of("src/"), texts(at("refresh --dir s")));
        // nonexistent directory: nothing
        assertTrue(at("source_add nope/x").isEmpty());
    }

    @Test
    void quotePathRules() {
        assertEquals("a/b ", Completer.quotePath("a/b", false, false));
        assertEquals("a/", Completer.quotePath("a/", true, false));
        assertEquals("\"a b\" ", Completer.quotePath("a b", false, false));
        assertEquals("\"ab\" ", Completer.quotePath("ab", false, true));
    }

    // ------------------------------------------------------------------ cursor and range

    @Test
    void onlyTextLeftOfTheCursorCounts() {
        String line = "sea --limit 5";
        Completion c = completer.complete(line, 3);
        assertEquals(List.of("search", "search_by_element", "search_by_filename", "search_count", "search_recent", "search_regex"), texts(c));
        assertEquals(0, c.start());
        assertEquals(3, c.end());
        assertTrue(completer.complete("", 0).candidates().size() == specs.size());
        assertEquals(specs.size(), completer.complete("   ", 3).candidates().size());
    }

    // ------------------------------------------------------------------ Tab cycle

    @Test
    void firstTabInsertsCommonPrefixThenCycles() {
        CompletionCycler cy = new CompletionCycler(completer);
        assertEquals("search", tab(cy, "sea", 1));
        assertTrue(cy.isCycling());
        assertEquals(-1, cy.selectedIndex());

        cy.reset();
        assertEquals("search ", tab(cy, "sea", 2));
        assertEquals(0, cy.selectedIndex());
        cy.reset();
        assertEquals("search_by_element ", tab(cy, "sea", 3));
        cy.reset();
        assertEquals("search ", tab(cy, "sea", 8), "wraps around after the six candidates");
    }

    @Test
    void uniqueCandidateIsInsertedWithSpaceAndCycleEnds() {
        CompletionCycler cy = new CompletionCycler(completer);
        assertEquals("search_recent ", tab(cy, "search_rec", 1));
        assertFalse(cy.isCycling());
        // next Tab completes the next word: the options of the command, common prefix "--"
        CompletionCycler.Edit e = cy.tab("search_recent ", 14);
        assertTrue(cy.isCycling());
        assertEquals("search_recent --", e.line());
        assertEquals(16, e.cursor());
    }

    @Test
    void backTabCyclesBackwardsAndTextAfterCursorIsKept() {
        CompletionCycler cy = new CompletionCycler(completer);
        String line = "sea --limit 5";
        CompletionCycler.Edit e = cy.tab(line, 3);
        assertEquals("search --limit 5", e.line());
        assertEquals(6, e.cursor());
        e = cy.backTab(e.line(), e.cursor());
        assertEquals("search_regex  --limit 5", e.line());
        assertEquals(13, e.cursor());
        e = cy.backTab(e.line(), e.cursor());
        assertEquals("search_recent  --limit 5", e.line());
    }

    @Test
    void editingEndsTheCycleAndNoCandidateChangesNothing() {
        CompletionCycler cy = new CompletionCycler(completer);
        CompletionCycler.Edit e = cy.tab("sea", 3);
        assertEquals("search", e.line());
        // user typed something: a fresh completion, not a cycle step
        e = cy.tab("search_rec", 10);
        assertEquals("search_recent ", e.line());
        e = cy.tab("zzz", 3);
        assertEquals(new CompletionCycler.Edit("zzz", 3), e);
        assertFalse(cy.isCycling());
    }

    @Test
    void commonPrefixShorterThanWordLeavesTheWord() {
        sources.add(new SourceInfo("Linux-next", ""));
        String line = "search q --source lin";
        assertEquals(List.of("linux", "Linux-next"), texts(at(line)));
        assertEquals("", at(line).commonPrefix());
        assertEquals(line, tab(new CompletionCycler(completer), line, 1), "word kept, cycle armed");
        assertEquals("search q --source linux ", tab(new CompletionCycler(completer), line, 2));
        assertEquals("search q --source Linux-next ", tab(new CompletionCycler(completer), line, 3));
    }
}
