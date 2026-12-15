// @file_purpose Ticket 1975 tests: MCP reads stay answered and fast (p99) while a prompt-typed refresh runs, and read commands pass a waiting exclusive command
// @keywords chunked refresh MCP latency p99 reader-priority write chunk prompt refresh waiting writer concurrent readers
import lynxindex.*;
import org.junit.jupiter.api.*;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/** Ticket 1975 (a): MCP latency while a chunked prompt refresh runs. Fixture: {@link GateTestBase}. */
public class ChunkedRefreshMcpLatencyTest extends GateTestBase {

    // ---------------------------------------------------------------------
    // (a) MCP read answered while a prompt-typed refresh runs
    // ---------------------------------------------------------------------

    /**
     * Deterministic: a long MCP read holds the read side, so the prompt refresh's next write
     * chunk has to wait (refresh stalled mid-run). Another MCP call issued now must still be
     * answered: no CLI-wide dispatch lock, no foreground-holds-everything path.
     */
    @Test
    void mcpCall_isAnsweredWhileAPromptRefreshIsMidRun() throws Exception {
        makeCorpus(200, 30);
        AtomicBoolean ok = new AtomicBoolean();
        long chunks0 = Database.gate().snapshot().writeChunks();
        Thread refresh = promptRefresh("alpha", ok);
        refresh.start();
        waitUntil("refresh writing", () -> Database.gate().snapshot().writeChunks() >= chunks0 + 5);

        Database.acquireRead(); // a "long MCP read": the refresh's next chunk must wait for it
        try {
            waitUntil("refresh chunk waiting for the reader", () -> Database.gate().snapshot().waitingWriters() == 1);
            assertTrue(refresh.isAlive(), "refresh is still running");
            long t0 = System.nanoTime();
            String resp = mcpCall("list_sources", "{}");
            String files = mcpCall("find_files", "{\"name\":\"file_1\",\"source\":\"alpha\"}");
            long ms = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0);
            assertTrue(resp.contains("alpha"), resp);
            assertTrue(files.contains("file_1"), files);
            assertTrue(ms < 2_000, "MCP calls answered during the refresh, took " + ms + " ms");
            assertTrue(refresh.isAlive(), "the refresh had not finished when the calls were answered");
        } finally {
            Database.releaseRead();
        }
        refresh.join(60_000);
        assertFalse(refresh.isAlive());
        assertTrue(ok.get());
        assertEquals(200, scalar("SELECT COUNT(*) FROM nodes WHERE type_id = " + Nodes.TYPE_FILE));
    }

    /**
     * Latency: MCP calls from several threads during a prompt refresh of a larger corpus. No
     * read ever waits for more than one write chunk, and p99 stays far below an MCP timeout.
     */
    @Test
    void mcpLatency_duringRefreshOfLargerCorpus_p99BelowThreshold() throws Exception {
        makeCorpus(1500, 40);
        AtomicBoolean ok = new AtomicBoolean();
        Thread refresh = promptRefresh("big", ok);
        List<Long> latenciesUs = Collections.synchronizedList(new ArrayList<>());
        AtomicInteger duringRefresh = new AtomicInteger();
        AtomicBoolean failed = new AtomicBoolean();
        List<Thread> readers = new ArrayList<>();
        refresh.start();
        waitUntil("refresh writing", () -> Database.gate().snapshot().writeChunks() >= 3);
        for (int r = 0; r < 3; r++) {
            int id = r;
            Thread t = new Thread(() -> {
                try {
                    while (refresh.isAlive()) {
                        long t0 = System.nanoTime();
                        String resp = id == 0 ? mcpCall("list_sources", "{}")
                            : mcpCall("find_files", "{\"name\":\"file_" + id + "\"}");
                        long us = TimeUnit.NANOSECONDS.toMicros(System.nanoTime() - t0);
                        if (resp == null || resp.contains("\"isError\":true")) failed.set(true);
                        latenciesUs.add(us);
                        if (refresh.isAlive()) duringRefresh.incrementAndGet();
                        // A client thinks between calls. Back-to-back calls from three threads
                        // would keep a reader inside the gate almost all the time, and readers
                        // win: the refresh would starve (accepted by design, but slow here).
                        Thread.sleep(3);
                    }
                } catch (Exception e) {
                    failed.set(true);
                }
            }, "mcp-reader-" + r);
            t.setDaemon(true);
            readers.add(t);
            t.start();
        }
        refresh.join(120_000);
        for (Thread t : readers) t.join(10_000);
        assertTrue(ok.get());
        assertFalse(failed.get(), "every MCP call succeeded");
        assertTrue(duringRefresh.get() >= 10, "reads ran during the refresh: " + duringRefresh.get());

        List<Long> sorted = new ArrayList<>(latenciesUs);
        Collections.sort(sorted);
        long p99Ms = sorted.get((int) Math.floor(0.99 * (sorted.size() - 1))) / 1000;
        long maxMs = sorted.get(sorted.size() - 1) / 1000;
        DbGate.GateStats s = Database.gate().snapshot();
        assertTrue(s.maxReaderWaitChunks() <= 1, "a read waited for " + s.maxReaderWaitChunks() + " chunks");
        System.err.println("[1975 latency] n=" + sorted.size() + " p99=" + p99Ms + "ms max=" + maxMs
            + "ms maxChunkHold=" + s.maxWriteHoldMs() + "ms chunks=" + s.writeChunks());
        assertTrue(p99Ms < 500, "p99 read latency " + p99Ms + " ms (max " + maxMs + " ms, n=" + sorted.size()
            + ", max chunk hold " + s.maxWriteHoldMs() + " ms)");
        assertEquals(1500, scalar("SELECT COUNT(*) FROM nodes WHERE type_id = " + Nodes.TYPE_FILE));
    }

    @Test
    void readCommandsRunConcurrently_whileAnExclusiveCommandWaits() throws Exception {
        makeCorpus(5, 10);
        run("add_source " + corpus + " --source gamma");
        // A reader holds the gate; an exclusive one-chunk command queues; MCP reads still pass.
        Database.acquireRead();
        Thread writer = new Thread(() -> run("change_source gamma --description \"later\""), "writer");
        try {
            writer.setDaemon(true);
            writer.start();
            waitUntil("change_source waiting", () -> Database.gate().snapshot().waitingWriters() == 1);
            String resp = mcpCall("list_sources", "{}");
            assertTrue(resp.contains("gamma"), resp);
            assertTrue(writer.isAlive());
        } finally {
            Database.releaseRead();
        }
        writer.join(10_000);
        assertFalse(writer.isAlive());
        assertTrue(mcpCall("list_sources", "{}").contains("later"));
    }
}
