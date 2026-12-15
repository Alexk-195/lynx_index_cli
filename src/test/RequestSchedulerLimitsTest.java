// @file_purpose Tests RequestScheduler limits (tickets 1972, 1982): bounded queues, per-origin load-shedding cap, removing queued requests
// @keywords RequestScheduler bounded queue overflow RequestRejectedException BUSY_MESSAGE setOriginLimit activeCount remove queuePosition
import lynxindex.RequestScheduler;
import lynxindex.SchedulerBase.Origin;
import lynxindex.SchedulerBase.Request;
import lynxindex.SchedulerBase.RequestRejectedException;
import lynxindex.SchedulerBase.State;
import org.junit.jupiter.api.*;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static lynxindex.CommandLane.EXCLUSIVE;
import static lynxindex.CommandLane.READ;
import static org.junit.jupiter.api.Assertions.*;

/** Ticket 1972/1982: queue bounds, origin limit and removal (fixture in {@link RequestSchedulerTestBase}). */
public class RequestSchedulerLimitsTest extends RequestSchedulerTestBase {

    @Test
    void queuesAreBoundedAndOverflowIsRejected() throws Exception {
        create(1, 2, 1, 10);
        CountDownLatch started = new CountDownLatch(2);
        CountDownLatch release = new CountDownLatch(1);
        Request r0 = scheduler.submit(Origin.MCP, "r0", READ, null, blocker(started, release));
        Request e0 = scheduler.submit(Origin.PROMPT, "e0", EXCLUSIVE, null, blocker(started, release));
        assertTrue(started.await(T, TimeUnit.MILLISECONDS));
        // running requests do not count against the queue limit
        Request r1 = scheduler.submit(Origin.MCP, "r1", READ, null, r -> { });
        Request r2 = scheduler.submit(Origin.MCP, "r2", READ, null, r -> { });
        RequestRejectedException ex = assertThrows(RequestRejectedException.class,
            () -> scheduler.submit(Origin.MCP, "r3", READ, null, r -> { }));
        assertTrue(ex.getMessage().startsWith(RequestScheduler.BUSY_MESSAGE), ex.getMessage());
        assertTrue(ex.getMessage().contains("read lane"), ex.getMessage());
        Request e1 = scheduler.submit(Origin.AUTO, "e1", EXCLUSIVE, null, r -> { });
        RequestRejectedException ex2 = assertThrows(RequestRejectedException.class,
            () -> scheduler.submit(Origin.PROMPT, "e2", EXCLUSIVE, null, r -> { }));
        assertTrue(ex2.getMessage().contains("exclusive lane"), ex2.getMessage());
        release.countDown();
        awaitAll(r0, e0, r1, r2, e1);
        // room again after the queue drained
        awaitAll(scheduler.submit(Origin.MCP, "r4", READ, null, r -> { }));
    }

    /** Ticket 1982: the MCP load-shedding cap counts queued + running requests of one origin. */
    @Test
    void originLimit_capsQueuedPlusRunningOfThatOriginOnly() throws Exception {
        create(1, 10, 10, 10);
        scheduler.setOriginLimit(Origin.MCP, 2);
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Request running = scheduler.submit(Origin.MCP, "m0", READ, null, blocker(started, release));
        assertTrue(started.await(T, TimeUnit.MILLISECONDS));
        Request queued = scheduler.submit(Origin.MCP, "m1", READ, null, r -> { });
        assertEquals(2, scheduler.activeCount(Origin.MCP));
        RequestRejectedException ex = assertThrows(RequestRejectedException.class,
            () -> scheduler.submit(Origin.MCP, "m2", READ, null, r -> { }));
        assertTrue(ex.getMessage().startsWith(RequestScheduler.BUSY_MESSAGE), ex.getMessage());
        assertTrue(ex.getMessage().contains("mcp limit"), ex.getMessage());
        // other origins are not capped by the MCP limit
        Request prompt = scheduler.submit(Origin.PROMPT, "p0", READ, null, r -> { });
        release.countDown();
        awaitAll(running, queued, prompt);
        assertEquals(0, scheduler.activeCount(Origin.MCP));
        awaitAll(scheduler.submit(Origin.MCP, "m3", READ, null, r -> { }));
        // 0 removes the cap
        scheduler.setOriginLimit(Origin.MCP, 0);
        CountDownLatch started2 = new CountDownLatch(1);
        CountDownLatch release2 = new CountDownLatch(1);
        Request b = scheduler.submit(Origin.MCP, "b", READ, null, blocker(started2, release2));
        assertTrue(started2.await(T, TimeUnit.MILLISECONDS));
        List<Request> more = new ArrayList<>();
        for (int i = 0; i < 5; i++) more.add(scheduler.submit(Origin.MCP, "x" + i, READ, null, r -> { }));
        release2.countDown();
        awaitAll(b);
        awaitAll(more.toArray(new Request[0]));
    }

    @Test
    void removeQueuedRequest() throws Exception {
        create(1, 10, 10, 10);
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger ran = new AtomicInteger();
        Request run = scheduler.submit(Origin.PROMPT, "refresh", EXCLUSIVE, null, blocker(started, release));
        assertTrue(started.await(T, TimeUnit.MILLISECONDS));
        Request a = scheduler.submit(Origin.PROMPT, "a", EXCLUSIVE, null, r -> ran.incrementAndGet());
        Request b = scheduler.submit(Origin.PROMPT, "b", EXCLUSIVE, null, r -> ran.incrementAndGet());
        assertEquals(2, scheduler.queuePosition(b.id()));
        assertTrue(scheduler.remove(a.id()));
        assertEquals(State.CANCELLED, a.state());
        assertTrue(a.await(0));
        assertNull(a.startedAt());
        assertNotNull(a.finishedAt());
        assertEquals(-1, scheduler.queuePosition(a.id()));
        assertEquals(1, scheduler.queuePosition(b.id()));
        assertFalse(scheduler.remove(a.id()), "already removed");
        assertFalse(scheduler.remove(run.id()), "running request cannot be removed");
        assertFalse(scheduler.remove(9999), "unknown id");
        assertEquals(List.of(b), scheduler.queued(EXCLUSIVE));
        release.countDown();
        awaitAll(run, b);
        assertEquals(1, ran.get());
        assertEquals(-1, scheduler.queuePosition(b.id()));
    }
}
