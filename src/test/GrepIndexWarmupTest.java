// @file_purpose Tests of the grep index warm-up (ticket 3026): reads every posting area, skipped when grep_index_warmup is false, does not block a grep, stops on cancel and shutdown, tolerates a missing or damaged index.
// @keywords GrepIndexWarmupTest warm-up warmAll request stop completedRuns grep_index_warmup disabled cancel damaged truncated missing index posting area bytes GrepIndexCache open ticket 3026
import lynxindex.*;
import org.junit.jupiter.api.*;

import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

@org.junit.jupiter.api.Tag("slow")
class GrepIndexWarmupTest extends RefreshTestBase {

    @BeforeEach
    void corpus() throws Exception {
        for (int i = 0; i < 20; i++) writeNestedFile("d" + i % 3 + "/f" + i + ".c", "int alpha_token" + i + " = beta_token(" + i + ");\n".repeat(5));
        cli.getConfig().grep_index_warmup = "False"; // the refresh must not start its own warm-up
        run("refresh", "--dir", srcDir.toString(), "--source", "s");
    }

    @AfterEach
    void stopWarmup() {
        GrepIndexWarmup.stop();
    }

    private Path root() { return GrepIndexMaintainer.rootDir(); }

    private long postingBytes() throws Exception {
        long sum = 0;
        try (var ds = Files.newDirectoryStream(root(), Files::isDirectory)) {
            for (Path d : ds) try (GrepIndexStore s = GrepIndexStore.open(d)) {
                for (GrepIndexReader r : s.readers()) sum += r.postingsLength();
            }
        }
        return sum;
    }

    @Test
    void readsTheWholePostingAreaOfEverySegment() throws Exception {
        long expected = postingBytes();
        assertTrue(expected > 0);
        GrepIndexWarmup.Result r = GrepIndexWarmup.warmAll(root(), () -> false);
        assertEquals(1, r.sources());
        assertEquals(1, r.segments());
        assertEquals(expected, r.bytes());
    }

    @Test
    void warmupOpensTheStoreSoTheNextGrepReusesIt() throws Exception {
        GrepIndexWarmup.warmAll(root(), () -> false);
        assertFalse(GrepIndexCache.open(GrepIndexMaintainer.dirFor(projects.listAll().get(0).id())).isEmpty());
        String out = run("grep", "--fixed", "alpha_token3", "--source", "s", "--profile", "true");
        assertTrue(out.contains("yes ("), out);
    }

    @Test
    void requestRunsInBackgroundAndIsSkippedWhenDisabled() throws Exception {
        long before = GrepIndexWarmup.completedRuns();
        GrepIndexWarmup.requestAll(cli.getConfig()); // disabled
        GrepIndexWarmup.request(cli.getConfig(), root());
        GrepIndexWarmup.stop();
        assertEquals(before, GrepIndexWarmup.completedRuns(), "disabled: nothing queued");

        cli.getConfig().grep_index_warmup = "True";
        GrepIndexWarmup.requestAll(cli.getConfig());
        TestWait.waitUntil("warm-up finished", () -> GrepIndexWarmup.completedRuns() > before);
    }

    @Test
    void refreshThatWroteSegmentsRequestsAWarmup() throws Exception {
        cli.getConfig().grep_index_warmup = "True";
        long before = GrepIndexWarmup.completedRuns();
        writeNestedFile("d0/new.c", "int gamma_token;\n");
        run("refresh", "--dir", srcDir.toString(), "--source", "s");
        TestWait.waitUntil("warm-up after refresh", () -> GrepIndexWarmup.completedRuns() > before);
    }

    @Test
    void grepDoesNotWaitForARunningWarmup() throws Exception {
        CountDownLatch inside = new CountDownLatch(1), release = new CountDownLatch(1);
        AtomicInteger calls = new AtomicInteger();
        Thread t = new Thread(() -> GrepIndexWarmup.warmAll(root(), () -> {
            if (calls.incrementAndGet() >= 3) { // store is open, posting read not started: hold here
                inside.countDown();
                try { release.await(30, TimeUnit.SECONDS); } catch (InterruptedException e) { return true; }
            }
            return false;
        }));
        t.start();
        try {
            assertTrue(inside.await(20, TimeUnit.SECONDS));
            String out = run("grep", "--fixed", "alpha_token3", "--source", "s");
            assertTrue(out.contains("f3.c"), out);
        } finally {
            release.countDown();
            t.join(20_000);
        }
        assertFalse(t.isAlive());
    }

    @Test
    void cancelStopsTheRead() throws Exception {
        GrepIndexWarmup.Result r = GrepIndexWarmup.warmAll(root(), () -> true);
        assertEquals(0, r.bytes());
        AtomicInteger calls = new AtomicInteger();
        r = GrepIndexWarmup.warmAll(root(), () -> calls.incrementAndGet() > 2); // open the store, then stop before the first chunk
        assertEquals(0, r.bytes());
    }

    @Test
    void stopEndsTheThreadAndLaterRequestsStartAgain() throws Exception {
        cli.getConfig().grep_index_warmup = "True";
        GrepIndexWarmup.requestAll(cli.getConfig());
        GrepIndexWarmup.stop();
        assertTrue(Thread.getAllStackTraces().keySet().stream().noneMatch(t -> t.getName().equals("grep-index-warmup") && t.isAlive()));
        long before = GrepIndexWarmup.completedRuns();
        GrepIndexWarmup.requestAll(cli.getConfig());
        TestWait.waitUntil("warm-up after stop", () -> GrepIndexWarmup.completedRuns() > before);
    }

    @Test
    void toleratesMissingAndDamagedIndex() throws Exception {
        assertEquals(0, GrepIndexWarmup.warmAll(root().resolve("nope"), () -> false).segments());
        assertEquals(0, GrepIndexWarmup.warm(List.of(root().resolve("99")), () -> false).segments());
        Path seg;
        try (var ds = Files.walk(root())) { seg = ds.filter(p -> p.toString().endsWith(".lgti")).findFirst().orElseThrow(); }
        GrepIndexWarmup.warmAll(root(), () -> false);
        try (FileChannel ch = FileChannel.open(seg, StandardOpenOption.WRITE)) { ch.truncate(ch.size() - 7); }
        GrepIndexWarmup.Result r = GrepIndexWarmup.warmAll(root(), () -> false);
        assertEquals(0, r.segments());
        assertEquals(0, r.bytes());
        assertTrue(run("grep", "--fixed", "alpha_token3", "--source", "s").contains("f3.c"), "grep falls back to a scan");
    }
}
