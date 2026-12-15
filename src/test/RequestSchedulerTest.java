// @file_purpose Tests RequestScheduler lanes (ticket 1972): read-lane concurrency, exclusive FIFO, origin priority, lane is the command's
// @keywords RequestScheduler Origin MCP PROMPT AUTO READ EXCLUSIVE lane priority concurrency queuePosition FIFO latch
import lynxindex.SchedulerBase.Origin;
import lynxindex.SchedulerBase.Request;
import lynxindex.SchedulerBase.State;
import org.junit.jupiter.api.*;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static lynxindex.CommandLane.EXCLUSIVE;
import static lynxindex.CommandLane.READ;
import static org.junit.jupiter.api.Assertions.*;

/** Ticket 1972: lane and priority tests (fixture in {@link RequestSchedulerTestBase}). */
public class RequestSchedulerTest extends RequestSchedulerTestBase {

    @Test
    void readsRunConcurrently() throws Exception {
        create(3, 10, 10, 10);
        CountDownLatch started = new CountDownLatch(3);
        CountDownLatch release = new CountDownLatch(1);
        Request a = scheduler.submit(Origin.MCP, "search a", READ, null, blocker(started, release));
        Request b = scheduler.submit(Origin.PROMPT, "search b", READ, null, blocker(started, release));
        Request c = scheduler.submit(Origin.MCP, "search c", READ, null, blocker(started, release));
        assertTrue(started.await(T, TimeUnit.MILLISECONDS), "three reads must run at the same time");
        assertEquals(3, scheduler.running().size());
        release.countDown();
        awaitAll(a, b, c);
        assertEquals(State.DONE, a.state());
    }

    @Test
    void readPoolIsBounded() throws Exception {
        create(2, 10, 10, 10);
        CountDownLatch started = new CountDownLatch(2);
        CountDownLatch release = new CountDownLatch(1);
        Request a = scheduler.submit(Origin.MCP, "a", READ, null, blocker(started, release));
        Request b = scheduler.submit(Origin.MCP, "b", READ, null, blocker(started, release));
        assertTrue(started.await(T, TimeUnit.MILLISECONDS));
        Request c = scheduler.submit(Origin.MCP, "c", READ, null, r -> { });
        assertEquals(State.QUEUED, c.state());
        assertEquals(1, scheduler.queuePosition(c.id()));
        release.countDown();
        awaitAll(a, b, c);
    }

    @Test
    void exclusiveLaneIsFifoAndOneAtATime() throws Exception {
        create(2, 10, 10, 10);
        AtomicInteger concurrent = new AtomicInteger();
        AtomicInteger maxConcurrent = new AtomicInteger();
        List<String> order = Collections.synchronizedList(new ArrayList<>());
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Request first = scheduler.submit(Origin.PROMPT, "refresh 0", EXCLUSIVE, null, blocker(started, release));
        assertTrue(started.await(T, TimeUnit.MILLISECONDS));
        List<Request> rs = new ArrayList<>();
        for (int i = 1; i <= 4; i++) {
            String name = "refresh " + i;
            rs.add(scheduler.submit(Origin.PROMPT, name, EXCLUSIVE, null, r -> {
                int now = concurrent.incrementAndGet();
                maxConcurrent.accumulateAndGet(now, Math::max);
                order.add(name);
                concurrent.decrementAndGet();
            }));
        }
        for (int i = 0; i < 4; i++) assertEquals(i + 1, scheduler.queuePosition(rs.get(i).id()));
        assertEquals(0, scheduler.queuePosition(first.id()));
        release.countDown();
        awaitAll(rs.toArray(new Request[0]));
        assertEquals(List.of("refresh 1", "refresh 2", "refresh 3", "refresh 4"), order);
        assertEquals(1, maxConcurrent.get());
    }

    @Test
    void readLaneServesMcpBeforePrompt() throws Exception {
        create(1, 10, 10, 10);
        List<String> order = Collections.synchronizedList(new ArrayList<>());
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Request block = scheduler.submit(Origin.PROMPT, "block", READ, null, blocker(started, release));
        assertTrue(started.await(T, TimeUnit.MILLISECONDS));
        Request p1 = scheduler.submit(Origin.PROMPT, "p1", READ, null, record(order, "p1"));
        Request m1 = scheduler.submit(Origin.MCP, "m1", READ, null, record(order, "m1"));
        Request p2 = scheduler.submit(Origin.PROMPT, "p2", READ, null, record(order, "p2"));
        Request m2 = scheduler.submit(Origin.MCP, "m2", READ, null, record(order, "m2"));
        assertEquals(1, scheduler.queuePosition(m1.id()));
        assertEquals(2, scheduler.queuePosition(m2.id()));
        assertEquals(3, scheduler.queuePosition(p1.id()));
        assertEquals(4, scheduler.queuePosition(p2.id()));
        release.countDown();
        awaitAll(block, p1, m1, p2, m2);
        assertEquals(List.of("m1", "m2", "p1", "p2"), order);
    }

    @Test
    void exclusiveLaneRunsPromptBeforeAuto() throws Exception {
        create(1, 10, 10, 10);
        List<String> order = Collections.synchronizedList(new ArrayList<>());
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        // A running auto-refresh is not preempted.
        Request running = scheduler.submit(Origin.AUTO, "auto running", EXCLUSIVE, null, blocker(started, release));
        assertTrue(started.await(T, TimeUnit.MILLISECONDS));
        Request a1 = scheduler.submit(Origin.AUTO, "a1", EXCLUSIVE, null, record(order, "a1"));
        Request p1 = scheduler.submit(Origin.PROMPT, "p1", EXCLUSIVE, null, record(order, "p1"));
        Request a2 = scheduler.submit(Origin.AUTO, "a2", EXCLUSIVE, null, record(order, "a2"));
        Request p2 = scheduler.submit(Origin.PROMPT, "p2", EXCLUSIVE, null, record(order, "p2"));
        assertEquals(State.RUNNING, running.state());
        release.countDown();
        awaitAll(running, a1, p1, a2, p2);
        assertEquals(List.of("p1", "p2", "a1", "a2"), order);
    }

    @Test
    void laneIsTheCommandsNotTheOrigins() throws Exception {
        // The lane is the command's: an exclusive request runs in the exclusive lane whatever its
        // origin (MCP tools are all read lane since #1984; the scheduler itself does not care).
        create(2, 10, 10, 10);
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Request refresh = scheduler.submit(Origin.PROMPT, "refresh", EXCLUSIVE, null, blocker(started, release));
        assertTrue(started.await(T, TimeUnit.MILLISECONDS));
        Request idx = scheduler.submit(Origin.MCP, "some_write x", EXCLUSIVE, null, r -> { });
        assertEquals(EXCLUSIVE, idx.lane());
        assertEquals(State.QUEUED, idx.state());
        assertEquals(1, scheduler.queuePosition(idx.id()));
        release.countDown();
        awaitAll(refresh, idx);
    }

    @Test
    void readNeverWaitsBehindExclusiveJob() throws Exception {
        create(1, 10, 10, 10);
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Request refresh = scheduler.submit(Origin.PROMPT, "refresh", EXCLUSIVE, null, blocker(started, release));
        Request queuedWrite = scheduler.submit(Origin.PROMPT, "verify", EXCLUSIVE, null, r -> { });
        assertTrue(started.await(T, TimeUnit.MILLISECONDS));
        Request search = scheduler.submit(Origin.MCP, "search x", READ, null, r -> { });
        assertTrue(search.await(T), "read must complete while the exclusive job runs");
        assertEquals(State.DONE, search.state());
        assertEquals(State.RUNNING, refresh.state());
        assertEquals(State.QUEUED, queuedWrite.state());
        release.countDown();
        awaitAll(refresh, queuedWrite);
    }
}
