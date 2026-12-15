// @file_purpose Tests for the DB gate + real background checkpoint/pause (ticket 1591)
// @keywords Database acquireGate releaseGate BackgroundTaskRunner withGate checkpoint pause close latency
import lynxindex.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Ticket 1591: a background task must be able to do real SQLite work while foreground
 * commands / MCP requests keep arriving, with a hard ceiling of 1 s on how long a foreground
 * request waits on an in-flight background task (tested here at 250 ms, well under the ceiling).
 */
public class BackgroundTaskGateTest {

    @TempDir
    Path tempDir;

    private LynxIndexCLI cli;

    @BeforeEach
    void setUp() throws Exception {
        Database.initialize(new LynxIndexConfiguration(), tempDir.resolve("test.db").toString());
        cli = new LynxIndexCLI();
    }

    @AfterEach
    void tearDown() {
        if (Database.isInitialized()) Database.close();
    }

    /** A task that loops N times, each iteration doing one gated unit of trivial DB work. */
    private static BackgroundTask loopingTask(int iterations, long perUnitSleepMs, AtomicInteger completedUnits) {
        return new BackgroundTask() {
            @Override
            public String getName() {
                return "looping-test-task";
            }

            @Override
            public void run(LynxIndexCLI cli, Runnable checkpoint) throws Exception {
                for (int i = 0; i < iterations; i++) {
                    int idx = i;
                    BackgroundTaskRunner.withGate(checkpoint, () -> {
                        // A tiny "unit of work": touch the DB connection, then simulate work time.
                        Database.getConnection().getAutoCommit();
                        if (perUnitSleepMs > 0) Thread.sleep(perUnitSleepMs);
                        completedUnits.incrementAndGet();
                        return null;
                    });
                }
            }
        };
    }

    @Test
    void gate_isMutuallyExclusive() throws Exception {
        AtomicInteger overlapCount = new AtomicInteger(0);
        AtomicInteger inside = new AtomicInteger(0);
        int threads = 8;
        CountDownLatch done = new CountDownLatch(threads);
        Runnable work = () -> {
            for (int i = 0; i < 50; i++) {
                Database.acquireGate();
                try {
                    if (inside.incrementAndGet() > 1) overlapCount.incrementAndGet();
                    inside.decrementAndGet();
                } finally {
                    Database.releaseGate();
                }
            }
            done.countDown();
        };
        for (int i = 0; i < threads; i++) new Thread(work).start();
        assertTrue(done.await(10, TimeUnit.SECONDS), "all threads should finish");
        assertEquals(0, overlapCount.get(), "no two threads should ever hold the gate simultaneously");
    }

    @Test
    void checkpoint_parksWhilePaused_andResumesOnResume() throws Exception {
        BackgroundTaskRunner runner = new BackgroundTaskRunner(cli);
        AtomicInteger completed = new AtomicInteger(0);
        // 20 iterations x 20ms each == ~400ms of total work, so it is still mid-run when we
        // pause it shortly after submitting, and pause()'s bounded wait catches it at the next
        // checkpoint rather than racing it to completion.
        BackgroundTaskRunner.TaskHandle handle = runner.submit(loopingTask(20, 20, completed));

        boolean parked = runner.pause();
        try {
            assertTrue(parked, "pause() must observe the worker parked within its bound");
            assertFalse(handle.isDone(), "task must not have finished all 20 units yet");
            int snapshot = completed.get();
            Thread.sleep(150); // negative check (nothing happens while paused): a real wait is inherent
            assertEquals(snapshot, completed.get(), "no further units must complete while paused");
        } finally {
            runner.resume();
        }

        assertTrue(handle.await(2000), "task must complete once resumed");
        assertEquals(20, completed.get());
        assertNull(handle.getError());
        runner.close();
    }

    @Test
    void checkpoint_throwsOnInterrupt() throws Exception {
        // A task with many iterations and no per-unit sleep still calls checkpoint() often
        // enough that an interrupt raised while it's parked on pause is observed and stops it.
        BackgroundTaskRunner runner = new BackgroundTaskRunner(cli);
        AtomicInteger completed = new AtomicInteger(0);
        BackgroundTaskRunner.TaskHandle handle = runner.submit(loopingTask(1_000_000, 1, completed));

        // Let the worker actually start and pause it so it parks in checkpoint().
        TestWait.waitUntil("worker started", () -> completed.get() > 0);
        runner.pause();

        runner.close(); // interrupts the worker; checkpoint() must throw and unwind the task

        assertTrue(handle.isDone(), "close() must stop the parked task, not hang");
        assertNotEquals(1_000_000, completed.get(), "task must not have run to completion");
    }

    @Test
    void pause_boundedWait_returnsPromptlyWhenWorkerIdle() {
        BackgroundTaskRunner runner = new BackgroundTaskRunner(cli);
        long start = System.nanoTime();
        boolean parked = runner.pause();
        long elapsedMs = (System.nanoTime() - start) / 1_000_000L;
        runner.resume();
        assertTrue(parked, "pause() on an idle runner should observe idle immediately");
        assertTrue(elapsedMs < 250, "pause() on an idle runner must return promptly, took " + elapsedMs + "ms");
        runner.close();
    }

    @Test
    void close_stopsLongRunningTask_withinExistingJoinWindow() throws Exception {
        BackgroundTaskRunner runner = new BackgroundTaskRunner(cli);
        AtomicInteger completed = new AtomicInteger(0);
        // Many small units so the task calls checkpoint() frequently and observes the interrupt.
        BackgroundTaskRunner.TaskHandle handle = runner.submit(loopingTask(1_000_000, 1, completed));
        TestWait.waitUntil("worker started", () -> completed.get() > 0);

        long start = System.nanoTime();
        runner.close();
        long elapsedMs = (System.nanoTime() - start) / 1_000_000L;

        assertTrue(elapsedMs < 2500, "close() must return within its 2s join bound, took " + elapsedMs + "ms");
        assertTrue(handle.isDone(), "the long task must have been stopped");
    }

    /**
     * The headline test from the ticket: a synthetic BackgroundTask does a few hundred small DB
     * transactions on the worker; a foreground command issued mid-run must start (acquire the
     * gate) within 250 ms, well under the 1 s hard ceiling.
     */
    @Test
    void foregroundCommand_startsWithin250ms_whileBackgroundTaskRuns() throws Exception {
        BackgroundTaskRunner runner = new BackgroundTaskRunner(cli);
        AtomicInteger completed = new AtomicInteger(0);
        // 300 small units, 3ms of "work" each == ~900ms total background runtime.
        BackgroundTaskRunner.TaskHandle handle = runner.submit(loopingTask(300, 3, completed));

        TestWait.waitUntil("background task well underway", () -> completed.get() >= 5);

        AtomicLong foregroundStartWaitMs = new AtomicLong(-1);
        AtomicBoolean foregroundRan = new AtomicBoolean(false);
        Thread foreground = new Thread(() -> {
            long start = System.nanoTime();
            boolean parked = runner.pause();
            Database.acquireGate();
            try {
                foregroundStartWaitMs.set((System.nanoTime() - start) / 1_000_000L);
                foregroundRan.set(parked || true);
            } finally {
                Database.releaseGate();
                runner.resume();
            }
        }, "foreground-simulator");
        foreground.start();
        foreground.join(5000);

        assertTrue(foregroundRan.get(), "foreground command must have run");
        long waited = foregroundStartWaitMs.get();
        assertTrue(waited >= 0, "foreground wait must have been measured");
        assertTrue(waited < 250, "foreground command must start within 250ms, took " + waited + "ms");

        handle.await(5000);
        runner.close();
    }
}
