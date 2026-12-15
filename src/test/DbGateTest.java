// @file_purpose Deterministic latch tests for the reader-priority DB gate (ticket 1975): readers share, readers win after a write chunk, writer waits for running and waiting readers, reentrancy, no deadlock
// @keywords DbGate reader-priority readers-win write chunk waitingReaders upgrade downgrade starvation random mix deadlock latch
import lynxindex.*;
import org.junit.jupiter.api.*;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Ticket 1975: the gate rules, each checked with latches and polled gate state rather than
 * sleeps, so the order of events is forced, not hoped for.
 */
public class DbGateTest {

    private DbGate gate;
    private final List<Thread> threads = new ArrayList<>();

    @BeforeEach
    void setUp() {
        gate = new DbGate();
        gate.setWriterWaitWarnMs(0);
        gate.setWriteHoldWarnMs(0);
    }

    @AfterEach
    void tearDown() throws Exception {
        for (Thread t : threads) {
            t.join(5_000);
            assertFalse(t.isAlive(), "test thread " + t.getName() + " did not finish");
        }
    }

    private Thread start(String name, Runnable r) {
        Thread t = new Thread(r, name);
        t.setDaemon(true);
        threads.add(t);
        t.start();
        return t;
    }

    private static void await(CountDownLatch latch) {
        try {
            assertTrue(latch.await(10, TimeUnit.SECONDS), "latch timed out");
        } catch (InterruptedException e) {
            throw new AssertionError(e);
        }
    }

    private static void waitUntil(String what, BooleanSupplier cond) throws InterruptedException {
        TestWait.waitUntil(what, cond, 10, 1);
    }

    // (c) many readers do not block each other
    @Test
    void manyReaders_holdTheGateAtTheSameTime() throws Exception {
        int n = 8;
        CyclicBarrier allInside = new CyclicBarrier(n);
        AtomicInteger passed = new AtomicInteger();
        for (int i = 0; i < n; i++) {
            start("reader-" + i, () -> {
                gate.acquireRead();
                try {
                    // Only passes if all n readers are inside together.
                    allInside.await(10, TimeUnit.SECONDS);
                    passed.incrementAndGet();
                } catch (Exception e) {
                    throw new AssertionError(e);
                } finally {
                    gate.releaseRead();
                }
            });
        }
        for (Thread t : threads) t.join(10_000);
        assertEquals(n, passed.get(), "all readers were inside the gate at once");
    }

    // Readers are admitted while a writer only waits (readers win, writer starvation accepted).
    @Test
    void readerArrivingWhileWriterWaits_isAdmittedAtOnce() throws Exception {
        CountDownLatch r1In = new CountDownLatch(1);
        CountDownLatch r1Release = new CountDownLatch(1);
        start("r1", () -> {
            gate.acquireRead();
            r1In.countDown();
            await(r1Release);
            gate.releaseRead();
        });
        await(r1In);
        CountDownLatch writerIn = new CountDownLatch(1);
        start("writer", () -> {
            gate.acquireWrite();
            writerIn.countDown();
            gate.releaseWrite();
        });
        waitUntil("writer waiting", () -> gate.snapshot().waitingWriters() == 1);

        long t0 = System.nanoTime();
        gate.acquireRead(); // r2 on the test thread: must not queue behind the waiting writer
        long waitedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0);
        try {
            assertEquals(1, writerIn.getCount(), "writer must still be waiting");
            assertTrue(waitedMs < 1_000, "reader admitted immediately, took " + waitedMs + " ms");
        } finally {
            gate.releaseRead();
        }
        r1Release.countDown();
        await(writerIn);
    }

    // (b) reader arriving during a chunk is served right after it, before the next chunk
    @Test
    void readerArrivingDuringChunk_runsBeforeTheNextChunk() throws Exception {
        List<String> events = Collections.synchronizedList(new ArrayList<>());
        CountDownLatch chunk1Running = new CountDownLatch(1);
        CountDownLatch endChunk1 = new CountDownLatch(1);
        CountDownLatch readerRelease = new CountDownLatch(1);

        start("writer", () -> {
            gate.acquireWrite();
            events.add("chunk1-start");
            chunk1Running.countDown();
            await(endChunk1);
            events.add("chunk1-end");
            gate.releaseWrite();
            // The very next chunk, asked for immediately (as a refresh loop does).
            gate.acquireWrite();
            events.add("chunk2-start");
            gate.releaseWrite();
        });
        await(chunk1Running);
        CountDownLatch readerIn = new CountDownLatch(1);
        start("reader", () -> {
            gate.acquireRead();
            events.add("read-start");
            readerIn.countDown();
            await(readerRelease);
            events.add("read-end");
            gate.releaseRead();
        });
        waitUntil("reader queued behind chunk 1", () -> gate.snapshot().waitingReaders() == 1);

        endChunk1.countDown();
        await(readerIn);
        waitUntil("chunk 2 waiting for the reader", () -> gate.snapshot().waitingWriters() == 1);
        assertFalse(events.contains("chunk2-start"), "chunk 2 must not start while the reader runs");
        readerRelease.countDown();
        for (Thread t : threads) t.join(10_000);

        assertEquals(List.of("chunk1-start", "chunk1-end", "read-start", "read-end", "chunk2-start"), events);
        assertEquals(1, gate.snapshot().maxReaderWaitChunks(), "the reader waited for exactly one chunk");
    }

    // (d) the next chunk waits until all readers, running and waiting, are done
    @Test
    void writer_waitsForRunningAndWaitingReaders() throws Exception {
        CountDownLatch w1In = new CountDownLatch(1);
        CountDownLatch w1Release = new CountDownLatch(1);
        start("w1", () -> {
            gate.acquireWrite();
            w1In.countDown();
            await(w1Release);
            gate.releaseWrite();
        });
        await(w1In);

        // Two readers queue behind w1, then w2 queues too.
        int nReaders = 2;
        CountDownLatch readersIn = new CountDownLatch(nReaders);
        CountDownLatch readersRelease = new CountDownLatch(1);
        for (int i = 0; i < nReaders; i++) {
            start("r" + i, () -> {
                gate.acquireRead();
                readersIn.countDown();
                await(readersRelease);
                gate.releaseRead();
            });
        }
        waitUntil("readers waiting", () -> gate.snapshot().waitingReaders() == nReaders);
        CountDownLatch w2In = new CountDownLatch(1);
        start("w2", () -> {
            gate.acquireWrite();
            w2In.countDown();
            gate.releaseWrite();
        });
        waitUntil("w2 waiting", () -> gate.snapshot().waitingWriters() == 1);

        w1Release.countDown();
        await(readersIn); // both readers admitted before w2
        // A reader arriving now (w2 still waiting) is admitted too.
        gate.acquireRead();
        gate.releaseRead();
        assertEquals(1, w2In.getCount(), "w2 must wait while readers run");
        DbGate.GateStats s = gate.snapshot();
        assertEquals(nReaders, s.activeReaders());
        assertFalse(s.writerActive());

        readersRelease.countDown();
        await(w2In);
    }

    @Test
    void writers_areAdmittedInArrivalOrder() throws Exception {
        List<String> order = Collections.synchronizedList(new ArrayList<>());
        gate.acquireRead(); // block all writers until every one has queued
        for (int i = 0; i < 4; i++) {
            String name = "w" + i;
            int queued = i + 1;
            start(name, () -> {
                gate.acquireWrite();
                order.add(name);
                gate.releaseWrite();
            });
            waitUntil(name + " queued", () -> gate.snapshot().waitingWriters() == queued);
        }
        gate.releaseRead();
        for (Thread t : threads) t.join(10_000);
        assertEquals(List.of("w0", "w1", "w2", "w3"), order);
    }

    @Test
    void reentrancy_readInRead_writeInWrite_readInWrite() {
        gate.acquireRead();
        gate.acquireRead();
        gate.releaseRead();
        assertTrue(gate.isHeldByCurrentThread());
        gate.releaseRead();
        assertFalse(gate.isHeldByCurrentThread());

        gate.acquireWrite();
        gate.acquireWrite();
        gate.acquireRead();
        gate.releaseRead();
        gate.releaseWrite();
        assertTrue(gate.isWriteHeldByCurrentThread());
        gate.releaseWrite();
        assertFalse(gate.isHeldByCurrentThread());
        DbGate.GateStats s = gate.snapshot();
        assertEquals(0, s.activeReaders());
        assertFalse(s.writerActive());
    }

    @Test
    void releasingWriteWithNestedRead_downgradesToReader() throws Exception {
        gate.acquireWrite();
        gate.acquireRead();
        gate.releaseWrite();
        assertTrue(gate.isHeldByCurrentThread());
        assertFalse(gate.isWriteHeldByCurrentThread());
        assertEquals(1, gate.snapshot().activeReaders(), "downgraded to a plain reader");
        CountDownLatch wIn = new CountDownLatch(1);
        start("w", () -> {
            gate.acquireWrite();
            wIn.countDown();
            gate.releaseWrite();
        });
        waitUntil("writer waiting on the downgraded reader", () -> gate.snapshot().waitingWriters() == 1);
        gate.releaseRead();
        await(wIn);
    }

    @Test
    void upgradeFromRead_failsFastInsteadOfDeadlocking() {
        gate.acquireRead();
        try {
            assertThrows(IllegalStateException.class, gate::acquireWrite);
        } finally {
            gate.releaseRead();
        }
        assertEquals(0, gate.snapshot().waitingWriters(), "the failed upgrade left no waiter behind");
        gate.acquireWrite();
        gate.releaseWrite();
    }

    @Test
    void releaseWithoutHold_throws() {
        assertThrows(IllegalMonitorStateException.class, gate::releaseRead);
        assertThrows(IllegalMonitorStateException.class, gate::releaseWrite);
    }

    @Test
    void starvingWriter_isReportedButNeverPreemptsReaders() throws Exception {
        gate.setWriterWaitWarnMs(30);
        CountDownLatch rRelease = new CountDownLatch(1);
        CountDownLatch rIn = new CountDownLatch(1);
        start("reader", () -> {
            gate.acquireRead();
            rIn.countDown();
            await(rRelease);
            gate.releaseRead();
        });
        await(rIn);
        CountDownLatch wIn = new CountDownLatch(1);
        start("writer", () -> {
            gate.acquireWrite();
            wIn.countDown();
            gate.releaseWrite();
        });
        waitUntil("writer reported as starving", () -> gate.snapshot().starvedWriters() == 1);
        DbGate.GateStats s = gate.snapshot();
        assertEquals(1, s.waitingWriters());
        assertTrue(s.oldestWriterWaitMs() >= 30, "wait time visible: " + s.oldestWriterWaitMs());
        assertEquals(1, wIn.getCount(), "a starving writer still never preempts a running reader");
        rRelease.countDown();
        await(wIn);
    }

    @Test
    void interruptWhileWaiting_isKeptAndTheGateStillAcquired() throws Exception {
        gate.acquireWrite();
        CountDownLatch done = new CountDownLatch(1);
        boolean[] interruptedAfter = new boolean[1];
        Thread reader = start("reader", () -> {
            gate.acquireRead();
            interruptedAfter[0] = Thread.currentThread().isInterrupted();
            gate.releaseRead();
            done.countDown();
        });
        waitUntil("reader waiting", () -> gate.snapshot().waitingReaders() == 1);
        reader.interrupt();
        Thread.sleep(20);
        assertEquals(1, done.getCount(), "an interrupt does not abandon the wait");
        gate.releaseWrite();
        await(done);
        assertTrue(interruptedAfter[0], "interrupt re-asserted once the gate is held");
    }

    // (f) no deadlock and mutual exclusion under random mixes
    @Test
    void randomMix_noDeadlock_writersAlwaysExclusive() throws Exception {
        int nThreads = 12;
        int opsPerThread = 400;
        AtomicInteger readersInside = new AtomicInteger();
        AtomicInteger writersInside = new AtomicInteger();
        AtomicInteger violations = new AtomicInteger();
        AtomicInteger completed = new AtomicInteger();
        CountDownLatch go = new CountDownLatch(1);
        for (int t = 0; t < nThreads; t++) {
            long seed = 1975L * 31 + t;
            start("mix-" + t, () -> {
                Random rnd = new Random(seed);
                await(go);
                for (int i = 0; i < opsPerThread; i++) {
                    int op = rnd.nextInt(10);
                    if (op < 6) {
                        gate.acquireRead();
                        try {
                            readersInside.incrementAndGet();
                            if (writersInside.get() != 0) violations.incrementAndGet();
                            if (rnd.nextInt(4) == 0) { gate.acquireRead(); gate.releaseRead(); }
                            spin(rnd.nextInt(50));
                        } finally {
                            readersInside.decrementAndGet();
                            gate.releaseRead();
                        }
                    } else {
                        gate.acquireWrite();
                        try {
                            if (writersInside.incrementAndGet() != 1 || readersInside.get() != 0) {
                                violations.incrementAndGet();
                            }
                            if (rnd.nextBoolean()) { gate.acquireRead(); gate.releaseRead(); }
                            if (rnd.nextInt(3) == 0) { gate.acquireWrite(); gate.releaseWrite(); }
                            spin(rnd.nextInt(50));
                        } finally {
                            writersInside.decrementAndGet();
                            gate.releaseWrite();
                        }
                    }
                }
                completed.incrementAndGet();
            });
        }
        go.countDown();
        for (Thread th : threads) {
            th.join(60_000);
            assertFalse(th.isAlive(), "deadlock: " + th.getName() + " still running");
        }
        assertEquals(nThreads, completed.get());
        assertEquals(0, violations.get(), "a writer overlapped another writer or a reader");
        DbGate.GateStats s = gate.snapshot();
        assertEquals(0, s.activeReaders());
        assertEquals(0, s.waitingReaders());
        assertEquals(0, s.waitingWriters());
        assertFalse(s.writerActive());
        assertTrue(s.maxReaderWaitChunks() <= 1,
            "no reader ever waited for more than one write chunk: " + s.maxReaderWaitChunks());
    }

    private static void spin(int micros) {
        long end = System.nanoTime() + micros * 1_000L;
        while (System.nanoTime() < end) Thread.onSpinWait();
    }
}
