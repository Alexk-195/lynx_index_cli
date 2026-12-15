// @file_purpose Tests RequestScheduler state machine, timestamps, captured output, bounded history and listeners (ticket 1972)
// @keywords RequestScheduler State DONE FAILED CANCELLED timestamps CapturedOutput history listener transitions slow listener
import lynxindex.SchedulerBase.Origin;
import lynxindex.SchedulerBase.Request;
import lynxindex.SchedulerBase.ShutdownMode;
import lynxindex.SchedulerBase.State;
import org.junit.jupiter.api.*;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static lynxindex.CommandLane.EXCLUSIVE;
import static lynxindex.CommandLane.READ;
import static org.junit.jupiter.api.Assertions.*;

/** Ticket 1972: request states, history and listeners (fixture in {@link RequestSchedulerTestBase}). */
public class RequestSchedulerStateTest extends RequestSchedulerTestBase {

    @Test
    void stateMachineTimestampsAndFailure() throws Exception {
        create(1, 10, 10, 10);
        RuntimeException boom = new RuntimeException("boom");
        Request ok = scheduler.submit(Origin.PROMPT, "list_sources", READ, null, r -> { });
        Request bad = scheduler.submit(Origin.PROMPT, "search", READ, null, r -> { throw boom; });
        Request cancelled = scheduler.submit(Origin.AUTO, "refresh", EXCLUSIVE, null,
            r -> { throw new CancellationException(); });
        awaitAll(ok, bad, cancelled);
        assertEquals(State.DONE, ok.state());
        assertNull(ok.error());
        assertEquals(State.FAILED, bad.state());
        assertSame(boom, bad.error());
        assertEquals(State.CANCELLED, cancelled.state());
        for (Request r : List.of(ok, bad, cancelled)) {
            assertTrue(r.state().isFinished());
            assertNotNull(r.submittedAt());
            assertNotNull(r.startedAt());
            assertNotNull(r.finishedAt());
            assertFalse(r.startedAt().isBefore(r.submittedAt()));
            assertFalse(r.finishedAt().isBefore(r.startedAt()));
            assertEquals(r, scheduler.find(r.id()).orElseThrow());
        }
        assertEquals("search", bad.commandLine());
        assertEquals(Origin.PROMPT, bad.origin());
        assertTrue(ok.id() < bad.id());
    }

    @Test
    void capturedOutputReferenceIsKept() throws Exception {
        create(1, 10, 10, 10);
        lynxindex.CapturedOutput out = new lynxindex.CapturedOutput();
        Request r = scheduler.submit(Origin.PROMPT, "version", READ, out, req -> { });
        awaitAll(r);
        assertSame(out, r.output());
    }

    @Test
    void historyIsBounded() throws Exception {
        create(1, 10, 10, 3);
        List<Request> rs = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            Request r = scheduler.submit(Origin.PROMPT, "c" + i, EXCLUSIVE, null, req -> { });
            awaitAll(r);
            rs.add(r);
        }
        List<Request> h = scheduler.history();
        assertEquals(List.of(rs.get(2), rs.get(3), rs.get(4)), h);
        assertTrue(scheduler.find(rs.get(0).id()).isEmpty());
    }

    @Test
    void listenersSeeOrderedTransitions() throws Exception {
        create(2, 10, 10, 10);
        List<String> events = Collections.synchronizedList(new ArrayList<>());
        CountDownLatch done = new CountDownLatch(3);
        scheduler.addListener((r, from, to) -> {
            events.add(r.commandLine() + ":" + from + "->" + to);
            if (to.isFinished()) done.countDown();
        });
        scheduler.addListener((r, from, to) -> { throw new IllegalStateException("listener bug"); });
        Request a = scheduler.submit(Origin.PROMPT, "a", EXCLUSIVE, null, r -> { });
        Request b = scheduler.submit(Origin.MCP, "b", READ, null, r -> { throw new RuntimeException("x"); });
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Request c = scheduler.submit(Origin.PROMPT, "c", EXCLUSIVE, null, blocker(started, release));
        assertTrue(started.await(T, TimeUnit.MILLISECONDS));
        release.countDown();
        awaitAll(a, b, c);
        assertTrue(done.await(T, TimeUnit.MILLISECONDS));
        for (String name : List.of("a", "c")) {
            assertEquals(List.of(name + ":null->QUEUED", name + ":QUEUED->RUNNING", name + ":RUNNING->DONE"),
                events.stream().filter(e -> e.startsWith(name + ":")).toList());
        }
        assertEquals(List.of("b:null->QUEUED", "b:QUEUED->RUNNING", "b:RUNNING->FAILED"),
            events.stream().filter(e -> e.startsWith("b:")).toList());
        // exclusive FIFO is visible in the global event order too
        assertTrue(events.indexOf("a:RUNNING->DONE") < events.indexOf("c:QUEUED->RUNNING"));
    }

    @Test
    void slowListenerDoesNotBlockWorkers() throws Exception {
        create(1, 10, 10, 10);
        CountDownLatch listenerEntered = new CountDownLatch(1);
        CountDownLatch listenerRelease = new CountDownLatch(1);
        List<State> seen = Collections.synchronizedList(new ArrayList<>());
        scheduler.addListener((r, from, to) -> {
            listenerEntered.countDown();
            try {
                listenerRelease.await(T, TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            seen.add(to);
        });
        Request r1 = scheduler.submit(Origin.PROMPT, "r1", READ, null, r -> { });
        Request r2 = scheduler.submit(Origin.PROMPT, "r2", READ, null, r -> { });
        assertTrue(listenerEntered.await(T, TimeUnit.MILLISECONDS));
        awaitAll(r1, r2); // finishes while the listener is still blocked
        assertTrue(seen.isEmpty());
        listenerRelease.countDown();
        scheduler.shutdown(ShutdownMode.DRAIN);
        assertTrue(scheduler.awaitTermination(T));
        assertEquals(6, seen.size(), "all events delivered before termination");
    }
}
