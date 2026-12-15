// @file_purpose Ticket 1983 unit tests for EventBus: ordering, ring bound, snapshot plus live without gap, slow subscriber never blocks publishers, secrets redacted, args summary, log bridge, scheduler listener
// @keywords EventBusTest EventBus Subscription snapshot dropped ring buffer slow subscriber redact registerSecret summarizeArgs LogHandler RequestStateChange McpCall LogLine
import lynxindex.*;
import org.junit.jupiter.api.*;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

public class EventBusTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static EventBus.McpCall call(EventBus bus, String tool) {
        return bus.publishMcpCall(Instant.now(), null, tool, "", 1, true, null);
    }

    private static List<Long> seqs(List<EventBus.Event> events) {
        List<Long> out = new ArrayList<>();
        for (EventBus.Event e : events) out.add(e.seq());
        return out;
    }

    @Test
    void eventsKeepPublishOrder_andSeqIncreases() throws Exception {
        EventBus bus = new EventBus(100, 100);
        EventBus.Subscription sub = bus.subscribe();
        for (int i = 0; i < 50; i++) call(bus, "t" + i);
        List<EventBus.Event> live = sub.drain();
        assertEquals(50, live.size());
        for (int i = 0; i < 50; i++) {
            assertEquals("t" + i, ((EventBus.McpCall) live.get(i)).tool());
            if (i > 0) assertTrue(live.get(i).seq() > live.get(i - 1).seq());
        }
        assertEquals(seqs(live), seqs(bus.snapshot()));
    }

    @Test
    void ringIsBounded_keepsNewest() {
        EventBus bus = new EventBus(10, 10);
        for (int i = 0; i < 25; i++) call(bus, "t" + i);
        List<EventBus.Event> snap = bus.snapshot();
        assertEquals(10, snap.size());
        assertEquals("t15", ((EventBus.McpCall) snap.get(0)).tool());
        assertEquals("t24", ((EventBus.McpCall) snap.get(9)).tool());
        assertEquals(25, bus.totalPublished());
    }

    @Test
    void subscriberGetsSnapshotPlusLive_withoutGapOrDuplicate() throws Exception {
        EventBus bus = new EventBus(1000, 100_000);
        for (int i = 0; i < 20; i++) call(bus, "before" + i);
        // publishers race with the subscribe: snapshot + live must still be one gap-free sequence
        Thread pub = new Thread(() -> { for (int i = 0; i < 5000; i++) call(bus, "during" + i); });
        pub.start();
        EventBus.Subscription sub = bus.subscribe();
        pub.join();
        List<EventBus.Event> all = new ArrayList<>(sub.snapshot());
        all.addAll(sub.drain());
        List<Long> s = seqs(all);
        for (int i = 1; i < s.size(); i++) assertEquals(s.get(i - 1) + 1, s.get(i), "gap or duplicate at " + i);
        assertEquals(bus.totalPublished(), s.get(s.size() - 1));
    }

    @Test
    void slowSubscriber_doesNotBlockPublisher_andDropsOldest() throws Exception {
        EventBus bus = new EventBus(100, 5);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch entered = new CountDownLatch(1);
        List<String> seen = Collections.synchronizedList(new ArrayList<>());
        EventBus.Subscription slow = bus.subscribe(e -> {
            entered.countDown();
            try { release.await(); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); }
            seen.add(((EventBus.McpCall) e).tool());
        });
        EventBus.Subscription fast = bus.subscribe();
        call(bus, "first");
        assertTrue(entered.await(5, TimeUnit.SECONDS), "listener got the first event and now blocks");

        long t0 = System.nanoTime();
        for (int i = 0; i < 10_000; i++) call(bus, "e" + i);
        long ms = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0);
        assertTrue(ms < 5_000, "publishing must not wait for the blocked subscriber (" + ms + " ms)");
        assertEquals(10_000 - 5, slow.dropped(), "slow queue keeps its 5 newest events");
        assertEquals(5, fast.drain().size()); // the pull subscriber is bounded the same way
        assertEquals(10_001 - 5, fast.dropped());

        release.countDown();
        TestWait.waitUntil("the listener caught up after the stall", () -> seen.size() >= 6);
        assertEquals(List.of("first", "e9995", "e9996", "e9997", "e9998", "e9999"), seen,
            "after the stall the listener gets the newest events, in order");
        slow.close();
        fast.close();
        assertEquals(0, bus.subscriberCount());
    }

    @Test
    void pollWaitsForLiveEvent() throws Exception {
        EventBus bus = new EventBus();
        EventBus.Subscription sub = bus.subscribe();
        assertNull(sub.poll(10));
        new Thread(() -> { try { Thread.sleep(50); } catch (InterruptedException ignored) { } call(bus, "late"); }).start();
        EventBus.Event e = sub.poll(5_000);
        assertNotNull(e);
        assertEquals("late", ((EventBus.McpCall) e).tool());
        sub.close();
        assertTrue(sub.isClosed());
        call(bus, "after-close");
        assertTrue(sub.drain().isEmpty());
    }

    @Test
    void secretsNeverAppearInEvents() throws Exception {
        EventBus bus = new EventBus();
        String token = "tok-ABCDEF-123456";
        String apiKey = "meili-master-key-XYZ";
        bus.registerSecret(token);
        bus.registerSecret(apiKey);
        bus.registerSecret("None"); // ignored
        bus.registerSecret("ab");   // too short, ignored

        String args = EventBus.summarizeArgs(MAPPER.readTree(
            "{\"query\":\"find " + token + " here\",\"api_key\":\"plain-value-1\",\"auth_token\":\"plain-value-2\",\"password\":\"pw-value\"}"));
        assertFalse(args.contains("plain-value-1") || args.contains("plain-value-2") || args.contains("pw-value"), args);
        bus.publishMcpCall(Instant.now(), "curl/8 Bearer " + token, "search", args, 3, false,
            "Error: upstream said key " + apiKey + " invalid; header Authorization: Bearer other-secret-777");
        bus.publishLog(Instant.now(), Level.WARNING, "lynxindex.x", "using key " + apiKey);

        RequestScheduler rs = new RequestScheduler();
        try {
            rs.addListener(bus::publishRequestState);
            RequestScheduler.Request r = rs.submit(RequestScheduler.Origin.PROMPT, "db_query " + token,
                CommandLane.READ, null, req -> { throw new RuntimeException("bad " + apiKey); });
            assertTrue(r.await(5_000));
            TestWait.waitUntil("5 events on the bus", () -> bus.snapshot().size() >= 5);
        } finally {
            rs.close();
        }

        List<EventBus.Event> all = bus.snapshot();
        assertEquals(5, all.size(), all.toString()); // mcp, log, QUEUED, RUNNING, FAILED
        for (EventBus.Event e : all) {
            String s = e.toString();
            assertFalse(s.contains(token), s);
            assertFalse(s.contains(apiKey), s);
            assertFalse(s.contains("other-secret-777"), s);
        }
        EventBus.RequestStateChange failed = (EventBus.RequestStateChange) all.get(4);
        assertEquals(RequestScheduler.State.FAILED, failed.to());
        assertEquals("bad " + EventBus.REDACTED, failed.error());
        assertEquals("db_query " + EventBus.REDACTED, failed.commandLine());
    }

    @Test
    void summarizeArgs_truncatesLongValuesAndWhole() throws Exception {
        String longVal = "x".repeat(500);
        String s = EventBus.summarizeArgs(MAPPER.readTree(
            "{\"query\":\"" + longVal + "\",\"limit\":5,\"a\":\"" + longVal + "\",\"b\":\"" + longVal + "\",\"c\":\"" + longVal + "\"}"));
        assertTrue(s.startsWith("query=\"xxx"), s);
        assertTrue(s.contains("...\" limit=5"), s);
        assertTrue(s.length() <= EventBus.MAX_ARGS_SUMMARY, "length " + s.length());
        assertEquals("", EventBus.summarizeArgs(null));
        assertEquals("", EventBus.summarizeArgs(MAPPER.readTree("{}")));
        assertEquals("name=\"a b\"", EventBus.summarizeArgs(MAPPER.readTree("{\"name\":\"a\\nb\"}")));
    }

    @Test
    void logHandler_publishesWarningsOnly_andSkipsItsOwnLogger() throws Exception {
        EventBus bus = new EventBus();
        EventBus.LogHandler h = new EventBus.LogHandler(bus).install();
        try {
            Logger.getLogger("lynxindex.eventbus_test").info("not surfaced");
            Logger.getLogger("lynxindex.eventbus_test").warning("disk is slow");
            Logger.getLogger("lynxindex.event_bus").warning("own logger, skipped");
        } finally {
            h.uninstall();
        }
        Logger.getLogger("lynxindex.eventbus_test").warning("after uninstall");
        List<EventBus.Event> all = bus.snapshot();
        assertEquals(1, all.size(), all.toString());
        EventBus.LogLine l = (EventBus.LogLine) all.get(0);
        assertEquals(Level.WARNING, l.level());
        assertEquals("lynxindex.eventbus_test", l.logger());
        assertEquals("disk is slow", l.message());
    }

    @Test
    void schedulerListener_publishesStateChangesInOrder() throws Exception {
        EventBus bus = new EventBus();
        RequestScheduler rs = new RequestScheduler();
        try {
            rs.addListener(bus::publishRequestState);
            RequestScheduler.Request r = rs.submit(RequestScheduler.Origin.MCP, "list_sources",
                CommandLane.READ, null, req -> req.setExitCode(0));
            assertTrue(r.await(5_000));
            TestWait.waitUntil("3 events on the bus", () -> bus.snapshot().size() >= 3);
        } finally {
            rs.close();
        }
        List<EventBus.Event> all = bus.snapshot();
        assertEquals(3, all.size());
        List<RequestScheduler.State> to = new ArrayList<>();
        for (EventBus.Event e : all) {
            EventBus.RequestStateChange c = (EventBus.RequestStateChange) e;
            assertEquals(RequestScheduler.Origin.MCP, c.origin());
            assertEquals(CommandLane.READ, c.lane());
            assertEquals("list_sources", c.commandLine());
            to.add(c.to());
        }
        assertEquals(List.of(RequestScheduler.State.QUEUED, RequestScheduler.State.RUNNING, RequestScheduler.State.DONE), to);
        assertNull(((EventBus.RequestStateChange) all.get(0)).from());
    }

    @Test
    void closedBus_ignoresPublishes() {
        EventBus bus = new EventBus();
        EventBus.Subscription sub = bus.subscribe();
        bus.close();
        assertTrue(sub.isClosed());
        assertNull(call(bus, "x"));
        assertTrue(bus.subscribe().isClosed());
    }
}
