// @file_purpose Tests RequestScheduler shutdown (ticket 1972): DRAIN, CANCEL, cancelling a running request, close() stops all threads
// @keywords RequestScheduler shutdown DRAIN CANCEL isCancelRequested cancel close leaked threads awaitTermination
import lynxindex.RequestScheduler;
import lynxindex.SchedulerBase.Origin;
import lynxindex.SchedulerBase.Request;
import lynxindex.SchedulerBase.RequestRejectedException;
import lynxindex.SchedulerBase.ShutdownMode;
import lynxindex.SchedulerBase.State;
import org.junit.jupiter.api.*;

import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static lynxindex.CommandLane.EXCLUSIVE;
import static lynxindex.CommandLane.READ;
import static org.junit.jupiter.api.Assertions.*;

/** Ticket 1972: shutdown and cancel (fixture in {@link RequestSchedulerTestBase}). */
public class RequestSchedulerShutdownTest extends RequestSchedulerTestBase {

    @Test
    void shutdownDrainRunsQueuedRequests() throws Exception {
        create(1, 10, 10, 10);
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Request run = scheduler.submit(Origin.PROMPT, "refresh", EXCLUSIVE, null, blocker(started, release));
        assertTrue(started.await(T, TimeUnit.MILLISECONDS));
        Request q1 = scheduler.submit(Origin.AUTO, "q1", EXCLUSIVE, null, r -> { });
        Request q2 = scheduler.submit(Origin.PROMPT, "q2", READ, null, r -> { });
        scheduler.shutdown(ShutdownMode.DRAIN);
        assertTrue(scheduler.isShutdown());
        RequestRejectedException ex = assertThrows(RequestRejectedException.class,
            () -> scheduler.submit(Origin.MCP, "late", READ, null, r -> { }));
        assertTrue(ex.getMessage().contains("shut down"));
        release.countDown();
        assertTrue(scheduler.awaitTermination(T));
        assertEquals(State.DONE, run.state());
        assertEquals(State.DONE, q1.state());
        assertEquals(State.DONE, q2.state());
        assertEquals(0, liveSchedulerThreads());
    }

    @Test
    void shutdownCancelCancelsQueuedAndFlagsRunning() throws Exception {
        create(1, 10, 10, 10);
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch flagged = new CountDownLatch(1);
        Request run = scheduler.submit(Origin.PROMPT, "refresh", EXCLUSIVE, null, r -> {
            started.countDown();
            assertTrue(flagged.await(T, TimeUnit.MILLISECONDS));
            if (r.isCancelRequested()) throw new CancellationException("cancelled at chunk boundary");
        });
        assertTrue(started.await(T, TimeUnit.MILLISECONDS));
        Request q1 = scheduler.submit(Origin.AUTO, "q1", EXCLUSIVE, null, r -> fail("must not run"));
        Request q2 = scheduler.submit(Origin.PROMPT, "q2", READ, null, r -> { });
        awaitAll(q2);
        scheduler.shutdown(ShutdownMode.CANCEL);
        assertEquals(State.CANCELLED, q1.state());
        assertTrue(run.isCancelRequested());
        assertEquals(State.RUNNING, run.state(), "running request is not preempted");
        flagged.countDown();
        assertTrue(scheduler.awaitTermination(T));
        assertEquals(State.CANCELLED, run.state());
        assertEquals(0, liveSchedulerThreads());
    }

    @Test
    void cancelRunningRequestOnlySetsFlag() throws Exception {
        create(1, 10, 10, 10);
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Request run = scheduler.submit(Origin.PROMPT, "refresh", EXCLUSIVE, null, blocker(started, release));
        assertTrue(started.await(T, TimeUnit.MILLISECONDS));
        assertTrue(scheduler.cancel(run.id()));
        assertTrue(run.isCancelRequested());
        assertEquals(State.RUNNING, run.state());
        release.countDown();
        awaitAll(run);
        assertEquals(State.DONE, run.state(), "work that ignores the flag completes normally");
        assertFalse(scheduler.cancel(run.id()));
    }

    @Test
    void closeStopsAllThreads() throws Exception {
        RequestScheduler s = new RequestScheduler();
        assertEquals(RequestScheduler.Options.DEFAULT, s.options());
        assertTrue(liveSchedulerThreads() > 0);
        awaitAll(s.submit(Origin.PROMPT, "version", READ, null, r -> { }));
        s.close();
        assertEquals(0, liveSchedulerThreads());
        assertThrows(IllegalArgumentException.class, () -> new RequestScheduler.Options(0, 1, 1, 1));
    }
}
