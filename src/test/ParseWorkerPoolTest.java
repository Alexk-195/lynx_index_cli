// @file_purpose Tests for ParseWorkerPool (ticket 2452) with a fake worker: round trip, big strings, death, hang kill, respawn, garbage, crash storm, unavailable worker; real worker equals in-process extraction.
// @keywords ParseWorkerPoolTest FakeParseWorker WorkerDiedException WorkerUnavailableException isStopped respawn destroyForcibly hs_err LYNX_TEST_CRASH test_hooks defaultCommand
import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import lynxindex.parsing.Element;
import lynxindex.parsing.JavaElementExtractor;
import lynxindex.parsing.ParseDeadline;
import lynxindex.parsing.ParseWorkerMain;
import lynxindex.parsing.ParseWorkerPool;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

@org.junit.jupiter.api.Tag("slow")
@org.junit.jupiter.api.parallel.Execution(org.junit.jupiter.api.parallel.ExecutionMode.CONCURRENT) // each test owns its worker process and temp dir (ticket 3360)
class ParseWorkerPoolTest {
    @TempDir Path tempDir;

    private static byte[] b(String s) { return s.getBytes(StandardCharsets.UTF_8); }

    /** Command of the fake worker: same JVM, same class path as the real one. */
    private static List<String> fake(String... args) {
        List<String> real = ParseWorkerPool.defaultCommand("64m", Path.of(System.getProperty("java.io.tmpdir")), List.of());
        List<String> c = new ArrayList<>();
        c.add(real.get(0));
        c.add("-Xmx64m");
        c.add("-cp");
        c.add(real.get(real.indexOf("-cp") + 1));
        c.add("FakeParseWorker");
        c.addAll(List.of(args));
        return c;
    }

    private ParseWorkerPool fakePool(long hardMs, int maxDeaths) {
        return new ParseWorkerPool(fake(), hardMs, maxDeaths, tempDir);
    }

    @Test
    void roundTripKeepsNullsUnicodeAndBigStrings() {
        try (ParseWorkerPool p = fakePool(10_000, 5)) {
            List<Element> e = p.extract("java", b("abc"), 0);
            assertEquals(1, e.size());
            assertEquals("mth", e.get(0).kind());
            assertEquals("n3", e.get(0).qualifiedName());
            assertNull(e.get(0).returnType());
            assertEquals("dä", e.get(0).docText());
            assertNull(e.get(0).parentIndex());
            // 200,000 bytes: writeUTF would have failed at 65,535
            assertEquals(200_000, p.extract("java", b("BIG"), 0).get(0).qualifiedName().length());
            assertEquals(1, p.spawns());
            assertEquals(0, p.deaths());
        }
    }

    @Test
    void deathIsReportedAndNextCallRespawns() {
        try (ParseWorkerPool p = fakePool(10_000, 5)) {
            p.extract("java", b("ok"), 0);
            var ex = assertThrows(ParseWorkerPool.WorkerDiedException.class, () -> p.extract("java", b("DIE"), 0));
            assertTrue(ex.getMessage().contains("crashed (exit 7)"), ex.getMessage());
            assertFalse(ex.timedOut());
            assertEquals(1, p.deaths());
            assertEquals("n2", p.extract("java", b("ok"), 0).get(0).qualifiedName());
            assertEquals(2, p.spawns());
            assertFalse(p.isStopped());
        }
    }

    @Test
    void hangIsKilledAtTheDeadlineAndRespawned() {
        try (ParseWorkerPool p = fakePool(700, 5)) {
            long t0 = System.nanoTime();
            var ex = assertThrows(ParseWorkerPool.WorkerDiedException.class, () -> p.extract("java", b("HANG"), 0));
            long ms = (System.nanoTime() - t0) / 1_000_000;
            assertTrue(ex.timedOut());
            assertTrue(ex.getMessage().contains("timed out (killed after 700 ms)"), ex.getMessage());
            assertTrue(ms >= 600 && ms < 6000, "took " + ms);
            assertEquals(1, p.extract("java", b("ok"), 0).size());
            assertEquals(2, p.spawns());
        }
    }

    @Test
    void garbageOnStdoutCountsAsCrash() {
        try (ParseWorkerPool p = fakePool(10_000, 5)) {
            var ex = assertThrows(ParseWorkerPool.WorkerDiedException.class, () -> p.extract("java", b("GARBAGE"), 0));
            assertTrue(ex.getMessage().contains("crashed"), ex.getMessage());
            assertEquals(1, p.extract("java", b("ok"), 0).size());
        }
    }

    @Test
    void crashStormStopsThePool() {
        try (ParseWorkerPool p = fakePool(10_000, 3)) {
            for (int i = 0; i < 3; i++) {
                assertFalse(p.isStopped());
                assertThrows(ParseWorkerPool.WorkerDiedException.class, () -> p.extract("java", b("DIE"), 0));
            }
            assertEquals(3, p.deaths());
            assertTrue(p.isStopped());
        }
    }

    @Test
    void missingWorkerCommandIsUnavailable() {
        try (ParseWorkerPool p = new ParseWorkerPool(List.of("/nonexistent/java"), 1000, 5, tempDir)) {
            assertThrows(ParseWorkerPool.WorkerUnavailableException.class, () -> p.extract("java", b("x"), 0));
            assertTrue(p.isUnavailable());
        }
    }

    @Test
    void workerThatNeverSaysReadyIsUnavailable() {
        try (ParseWorkerPool p = new ParseWorkerPool(fake("noready"), 1000, 5, tempDir)) {
            assertThrows(ParseWorkerPool.WorkerUnavailableException.class, () -> p.extract("java", b("x"), 0));
            assertTrue(p.isUnavailable());
        }
    }

    // ===== the real worker (ParseWorkerMain) =====

    private static final String JAVA_SRC = "package p;\n/** doc */\npublic class A {\n  int f;\n  void m(int a) {}\n}\n";

    @Test
    void realWorkerGivesTheSameElementsAsInProcess() throws Exception {
        List<String> cmd = ParseWorkerPool.defaultCommand("256m", tempDir, List.of());
        assertTrue(cmd.contains("--enable-native-access=ALL-UNNAMED"));
        assertTrue(cmd.stream().anyMatch(a -> a.startsWith("-Dlynx.treesitter.dir=")));
        assertTrue(cmd.contains("-Xmx256m"));
        try (ParseWorkerPool p = new ParseWorkerPool(cmd, 30_000, 5, tempDir)) {
            List<Element> remote = p.extract("java", b(JAVA_SRC), 5000);
            assertEquals(JavaElementExtractor.extract(b(JAVA_SRC)), remote);
            assertFalse(remote.isEmpty());
        }
    }

    @Test
    void realWorkerParsesKotlinLikeInProcess() throws Exception {
        byte[] kt = b("package p\n/** doc */\nclass A(val x: Int) {\n  fun String.m(a: Int): Int = a\n}\n");
        try (ParseWorkerPool p = new ParseWorkerPool(ParseWorkerPool.defaultCommand("256m", tempDir, List.of()), 30_000, 5, tempDir)) {
            List<Element> remote = p.extract("kotlin", kt, 5000);
            assertEquals(lynxindex.parsing.KotlinElementExtractor.extract(kt), remote);
            assertEquals(5, remote.size());
            assertEquals("p.A.String.m(Int)", remote.get(4).qualifiedName());
        }
    }

    @Test
    void realWorkerReportsUnknownLanguageAsRemoteFailure() {
        try (ParseWorkerPool p = new ParseWorkerPool(ParseWorkerPool.defaultCommand("256m", tempDir, List.of()), 30_000, 5, tempDir)) {
            var ex = assertThrows(ParseWorkerPool.RemoteExtractException.class, () -> p.extract("cobol", b("x"), 0));
            assertEquals("IllegalArgumentException", ex.remoteName());
            assertEquals(1, p.extract("java", b(JAVA_SRC), 0).stream().filter(e -> e.kind().equals("cls")).count());
        }
    }

    @Test
    void realWorkerCrashHookIsContainedAndLeavesAnHsErrFile() throws Exception {
        List<String> cmd = ParseWorkerPool.defaultCommand("256m", tempDir, List.of("-D" + ParseWorkerMain.TEST_HOOKS_PROPERTY + "=true"));
        try (ParseWorkerPool p = new ParseWorkerPool(cmd, 30_000, 5, tempDir)) {
            assertFalse(p.extract("java", b(JAVA_SRC), 0).isEmpty());
            var ex = assertThrows(ParseWorkerPool.WorkerDiedException.class,
                () -> p.extract("java", b("// " + ParseWorkerMain.HOOK_CRASH + "\n" + JAVA_SRC), 0));
            assertTrue(ex.getMessage().contains("crashed (exit"), ex.getMessage());
            assertTrue(ex.getMessage().contains("hs_err_parser_"), ex.getMessage());
            Path hs = Path.of(ex.getMessage().substring(ex.getMessage().indexOf("see ") + 4));
            assertTrue(Files.isRegularFile(hs), hs.toString());
            // the pool keeps working with a fresh process
            assertFalse(p.extract("java", b(JAVA_SRC), 0).isEmpty());
            assertEquals(2, p.spawns());
        }
    }

    @Test
    void workerDeadlineComesBackAsParseTimeout() {
        try (ParseWorkerPool p = new ParseWorkerPool(ParseWorkerPool.defaultCommand("256m", tempDir, List.of()), 30_000, 5, tempDir)) {
            // a 1 ms cooperative budget on a big flat file expires inside the worker, which stays alive
            StringBuilder sb = new StringBuilder("class A {\n");
            for (int i = 0; i < 20000; i++) sb.append("  void m").append(i).append("() {}\n");
            sb.append("}\n");
            assertThrows(ParseDeadline.ParseTimeoutException.class, () -> p.extract("java", b(sb.toString()), 1));
            assertEquals(0, p.deaths());
            assertFalse(p.extract("java", b(JAVA_SRC), 0).isEmpty());
        }
    }
}
