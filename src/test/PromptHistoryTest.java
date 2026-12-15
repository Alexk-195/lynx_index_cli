// @file_purpose Tests of the prompt history (ticket 1992): bound, no repeats, unsent draft, file persistence round-trip, 0600 mode, concurrent threads and processes not corrupting the file, Ctrl+R reverse search and HistoryLineEditor
// @keywords PromptHistoryTest PromptInputHistory PromptHistorySearch HistoryLineEditor persistence round-trip 0600 posix permissions concurrent sessions FileLock atomic rename child JVM reverse-i-search Ctrl+R history_file
import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import lynxindex.LynxIndexConfiguration;
import lynxindex.PromptHistorySearch;
import lynxindex.PromptInputHistory;
import lynxindex.tui.HistoryLineEditor;
import lynxindex.tui.KeyAction;
import lynxindex.tui.KeyBindings;
import lynxindex.tui.KeyEvent;
import lynxindex.tui.LineEditor;
import lynxindex.tui.LineEditor.Result;
import org.jline.keymap.KeyMap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PromptHistoryTest {

    @TempDir
    Path dir;

    private static boolean posix() {
        return java.nio.file.FileSystems.getDefault().supportedFileAttributeViews().contains("posix");
    }

    private static String mode(Path p) throws Exception {
        return PosixFilePermissions.toString(Files.getPosixFilePermissions(p));
    }

    // ------------------------------------------------------------------ in memory

    @Test
    void boundDropsOldestAndRepeatsAreSkipped() {
        PromptInputHistory h = new PromptInputHistory(3);
        h.add("a");
        h.add("a");
        h.add("  ");
        h.add("");
        h.add(null);
        h.add("b");
        h.add("a"); // not a repeat of the newest
        h.add("c");
        assertEquals(List.of("b", "a", "c"), h.getHistory());
        assertThrows(IllegalArgumentException.class, () -> new PromptInputHistory(0));
    }

    @Test
    void upDownKeepsTheUnsentDraft() {
        PromptInputHistory h = new PromptInputHistory();
        h.add("one");
        h.add("two");
        assertEquals("two", h.goBack("draft"));
        assertEquals("one", h.goBack("ignored"));
        assertEquals("one", h.goBack("ignored"), "stays at the oldest");
        assertEquals("two", h.goForward());
        assertEquals("draft", h.goForward());
        assertNull(h.goForward(), "not navigating any more");
    }

    // ------------------------------------------------------------------ persistence

    @Test
    void persistenceRoundTripIncludingSpecialCharacters() throws Exception {
        Path f = dir.resolve("sub/hist");
        PromptInputHistory h = PromptInputHistory.open(f, 100);
        assertTrue(h.getHistory().isEmpty(), "missing file = empty history");
        List<String> entries = List.of("search kmalloc --source linux", "multi\nline\r\nentry",
            "back\\slash \\n literal", "unicode äöü 漢字 😀", "trailing space ");
        for (String e : entries) h.add(e);
        assertTrue(Files.exists(f));
        assertEquals(entries.size(), Files.readAllLines(f, StandardCharsets.UTF_8).size(), "one line per entry");

        PromptInputHistory reopened = PromptInputHistory.open(f, 100);
        assertEquals(entries, reopened.getHistory(), "history survives a restart");
        assertEquals("trailing space ", reopened.goBack(""));
    }

    @Test
    void fileIsBoundedAndHasNoRepeats() throws Exception {
        Path f = dir.resolve("hist");
        PromptInputHistory h = PromptInputHistory.open(f, 5);
        for (int i = 0; i < 12; i++) {
            h.add("cmd " + i);
            h.add("cmd " + i);
        }
        List<String> lines = Files.readAllLines(f);
        assertEquals(List.of("cmd 7", "cmd 8", "cmd 9", "cmd 10", "cmd 11"), lines);
        assertEquals(lines, PromptInputHistory.open(f, 5).getHistory());
        assertEquals(List.of("cmd 10", "cmd 11"), PromptInputHistory.open(f, 2).getHistory(), "smaller bound on load");
    }

    @Test
    void fileIsOwnerReadWriteOnly() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(posix());
        Path f = dir.resolve("hist");
        PromptInputHistory.open(f, 10).add("secret --api_key abc");
        assertEquals("rw-------", mode(f));
        assertEquals("rw-------", mode(dir.resolve("hist.lock")));

        // an existing file with wider permissions is tightened on open and on write
        Path g = dir.resolve("old");
        Files.writeString(g, "x\n");
        Files.setPosixFilePermissions(g, PosixFilePermissions.fromString("rw-r--r--"));
        PromptInputHistory h = PromptInputHistory.open(g, 10);
        assertEquals("rw-------", mode(g));
        assertEquals(List.of("x"), h.getHistory());
        h.add("y");
        assertEquals("rw-------", mode(g));
    }

    @Test
    void unwritableFileKeepsHistoryInMemory() throws Exception {
        Path blocker = dir.resolve("file");
        Files.writeString(blocker, "");
        PromptInputHistory h = PromptInputHistory.open(blocker.resolve("hist"), 10); // parent is a file
        h.add("a");
        assertEquals(List.of("a"), h.getHistory());
    }

    @Test
    void concurrentSessionsInOneJvmDoNotLoseOrCorruptEntries() throws Exception {
        Path f = dir.resolve("hist");
        int sessions = 4;
        int perSession = 40;
        CountDownLatch go = new CountDownLatch(1);
        List<Thread> threads = new ArrayList<>();
        List<Throwable> errors = java.util.Collections.synchronizedList(new ArrayList<>());
        for (int s = 0; s < sessions; s++) {
            int id = s;
            PromptInputHistory h = PromptInputHistory.open(f, 10_000);
            Thread t = new Thread(() -> {
                try {
                    go.await();
                    for (int i = 0; i < perSession; i++) h.add("s" + id + " cmd " + i);
                } catch (Throwable e) {
                    errors.add(e);
                }
            });
            threads.add(t);
            t.start();
        }
        go.countDown();
        for (Thread t : threads) t.join(30_000);
        assertTrue(errors.isEmpty(), errors.toString());
        assertAllEntries(f, sessions, perSession, "s");
    }

    @Test
    void concurrentSessionsInSeveralProcessesDoNotLoseOrCorruptEntries() throws Exception {
        Path f = dir.resolve("hist");
        int procs = 3;
        int perProc = 30;
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        List<Process> ps = new ArrayList<>();
        for (int p = 0; p < procs; p++) {
            ps.add(new ProcessBuilder(java, "-cp", childClasspath(),
                "PromptHistoryTest", f.toString(), "p" + p, String.valueOf(perProc))
                .redirectErrorStream(true).start());
        }
        for (Process p : ps) {
            assertTrue(p.waitFor(60, TimeUnit.SECONDS), "child finished");
            assertEquals(0, p.exitValue(), new String(p.getInputStream().readAllBytes()));
        }
        Set<String> want = new HashSet<>();
        for (int p = 0; p < procs; p++) for (int i = 0; i < perProc; i++) want.add("p" + p + " cmd " + i);
        List<String> lines = Files.readAllLines(f);
        assertEquals(want, new HashSet<>(lines));
        assertEquals(want.size(), lines.size());
    }

    /** The build directories of this test and of the main classes (the JUnit launcher's class path is its own jar). */
    private static String childClasspath() throws Exception {
        Set<String> cp = new java.util.LinkedHashSet<>();
        for (Class<?> c : new Class<?>[] {PromptHistoryTest.class, PromptInputHistory.class}) {
            cp.add(Path.of(c.getProtectionDomain().getCodeSource().getLocation().toURI()).toString());
        }
        return String.join(java.io.File.pathSeparator, cp);
    }

    /** Child process of {@link #concurrentSessionsInSeveralProcessesDoNotLoseOrCorruptEntries}. */
    public static void main(String[] args) {
        PromptInputHistory h = PromptInputHistory.open(Path.of(args[0]), 10_000);
        int n = Integer.parseInt(args[2]);
        for (int i = 0; i < n; i++) h.add(args[1] + " cmd " + i);
    }

    private void assertAllEntries(Path f, int sessions, int per, String prefix) throws Exception {
        Set<String> want = new HashSet<>();
        for (int s = 0; s < sessions; s++) for (int i = 0; i < per; i++) want.add(prefix + s + " cmd " + i);
        List<String> lines = Files.readAllLines(f);
        assertEquals(want, new HashSet<>(lines), "every entry present and well-formed");
        assertEquals(want.size(), lines.size(), "no duplicates or torn lines");
        try (var s = Files.list(dir)) {
            assertTrue(s.noneMatch(p -> p.getFileName().toString().endsWith(".tmp")), "no temp files left");
        }
    }

    @Test
    void configResolvesNextToTheDatabaseAndCanBeDisabled() {
        LynxIndexConfiguration c = new LynxIndexConfiguration();
        c.database_name = dir.resolve("db/lynx.db").toString();
        assertEquals(dir.resolve("db/lynx_index_history").toAbsolutePath(), PromptInputHistory.historyPath(c));
        c.history_file = "/abs/h";
        assertEquals(Path.of("/abs/h"), PromptInputHistory.historyPath(c));
        c.history_file = "None";
        assertNull(PromptInputHistory.historyPath(c));
        c.history_size = "x";
        PromptInputHistory h = PromptInputHistory.fromConfig(c);
        assertNull(h.file());
        assertEquals(PromptInputHistory.DEFAULT_MAX_SIZE, h.maxSize());
        c.history_file = "h";
        c.history_size = "7";
        h = PromptInputHistory.fromConfig(c);
        assertEquals(dir.resolve("db/h").toAbsolutePath(), h.file());
        assertEquals(7, h.maxSize());
    }

    // ------------------------------------------------------------------ reverse search

    private static PromptInputHistory sample() {
        PromptInputHistory h = new PromptInputHistory();
        h.add("search kmalloc");
        h.add("list_sources");
        h.add("search spinlock --source linux");
        h.add("status");
        return h;
    }

    @Test
    void reverseSearchFindsNewestThenOlderMatches() {
        PromptHistorySearch s = new PromptHistorySearch(sample());
        s.start("draft");
        assertTrue(s.isActive());
        assertEquals("(reverse-i-search)`': ", s.indicator());
        s.type("sea");
        assertEquals("search spinlock --source linux", s.match());
        assertEquals("(reverse-i-search)`sea': search spinlock --source linux", s.indicator());
        s.type("rch k");
        assertEquals("search kmalloc", s.match());
        assertEquals(0, s.matchOffset());
        s.next();
        assertTrue(s.isFailing(), "no older match");
        assertEquals("search kmalloc", s.match(), "keeps the last match");
        assertTrue(s.indicator().startsWith("(failing reverse-i-search)`search k': "));
        for (int i = 0; i < 5; i++) s.backspace();
        assertEquals("sea", s.query());
        assertEquals("search spinlock --source linux", s.match(), "searches again from the newest");
        s.next();
        assertEquals("search kmalloc", s.match());
        assertEquals("search kmalloc", s.accept());
        assertFalse(s.isActive());
    }

    @Test
    void reverseSearchCancelAndNoMatch() {
        PromptHistorySearch s = new PromptHistorySearch(sample());
        s.start("draft");
        s.type("zzz");
        assertTrue(s.isFailing());
        assertNull(s.match());
        assertEquals("draft", s.accept(), "no match: the original line");
        s.start("draft");
        s.type("stat");
        assertEquals("status", s.match());
        assertEquals("draft", s.cancel());
        s.start("x");
        s.type("source");
        assertEquals("search spinlock --source linux".indexOf("source"), s.matchOffset());
    }

    @Test
    void multiLineMatchIsShownOnOneLine() {
        PromptInputHistory h = new PromptInputHistory();
        h.add("a\nb");
        PromptHistorySearch s = new PromptHistorySearch(h);
        s.start("");
        s.type("b");
        assertEquals("(reverse-i-search)`b': a b", s.indicator());
        assertEquals("a\nb", s.accept());
    }

    // ------------------------------------------------------------------ keys

    @Test
    void ctrlRIsBoundInTheTuiKeyMap() throws Exception {
        KeyMap<KeyAction> km = KeyBindings.defaults().buildKeyMap(null, 50);
        assertEquals(KeyAction.CTRL_R, km.getBound(KeyMap.ctrl('R')));
    }

    private static KeyEvent key(KeyAction a) { return KeyEvent.of(a); }

    private static void type(HistoryLineEditor e, String s) {
        s.codePoints().forEach(cp -> e.handle(new KeyEvent(KeyAction.CHAR, new String(Character.toChars(cp)))));
    }

    @Test
    void historyLineEditorUpDownAndSubmit() throws Exception {
        Path f = dir.resolve("hist");
        HistoryLineEditor e = new HistoryLineEditor(new LineEditor(), PromptInputHistory.open(f, 10));
        type(e, "first");
        assertEquals("first", e.submit());
        assertEquals("", e.editor().text());
        type(e, "second");
        e.submit();
        type(e, "dra");
        assertEquals(Result.CHANGED, e.handle(key(KeyAction.UP)));
        assertEquals("second", e.editor().text());
        e.handle(key(KeyAction.UP));
        assertEquals("first", e.editor().text());
        e.handle(key(KeyAction.DOWN));
        e.handle(key(KeyAction.DOWN));
        assertEquals("dra", e.editor().text(), "draft restored");
        assertEquals(Result.NONE, e.handle(key(KeyAction.DOWN)));
        assertEquals(Result.NOT_HANDLED, e.handle(key(KeyAction.ENTER)), "owner submits");

        // a new session sees the persisted history
        HistoryLineEditor next = new HistoryLineEditor(new LineEditor(), PromptInputHistory.open(f, 10));
        next.handle(key(KeyAction.UP));
        assertEquals("second", next.editor().text());
    }

    @Test
    void historyLineEditorCtrlR() {
        HistoryLineEditor e = new HistoryLineEditor(new LineEditor(), sample());
        type(e, "draft");
        assertNull(e.indicator());
        assertEquals(-1, e.indicatorCursorColumn());
        assertEquals(Result.CHANGED, e.handle(key(KeyAction.CTRL_R)));
        assertTrue(e.isSearching());
        type(e, "search");
        assertEquals("(reverse-i-search)`search': search spinlock --source linux", e.indicator());
        assertEquals("(reverse-i-search)`search': ".length(), e.indicatorCursorColumn());
        e.handle(key(KeyAction.CTRL_R));
        assertEquals("(reverse-i-search)`search': search kmalloc", e.indicator());
        assertEquals("draft", e.editor().text(), "line untouched while searching");

        // Esc cancels
        e.handle(key(KeyAction.ESC));
        assertFalse(e.isSearching());
        assertEquals("draft", e.editor().text());

        // another key accepts the match and is applied to it
        e.handle(key(KeyAction.CTRL_R));
        type(e, "list");
        assertEquals(Result.MOVED, e.handle(key(KeyAction.LEFT)));
        assertFalse(e.isSearching());
        assertEquals("list_sources", e.editor().text());
        assertEquals("list_sources".length() - 1, e.editor().cursorIndex());

        // Enter accepts and leaves submitting to the owner
        e.handle(key(KeyAction.CTRL_R));
        type(e, "stat");
        e.handle(key(KeyAction.BACKSPACE));
        assertEquals("(reverse-i-search)`sta': status", e.indicator());
        assertEquals(Result.NOT_HANDLED, e.handle(key(KeyAction.ENTER)));
        assertEquals("status", e.submit());
        assertEquals("status", e.history().getHistory().get(e.history().size() - 1));
    }
}
