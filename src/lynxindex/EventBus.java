// @file_purpose In-process publish/subscribe event bus with a bounded ring buffer (ticket 1983): MCP call, request state change and log events for the TUI MCP log and Tasks views; never blocks publishers, redacts secrets
// @keywords EventBus Event McpCall RequestStateChange LogLine Subscription snapshot ring buffer bounded dropped slow subscriber publish subscribe redact secrets summarizeArgs registerSecretsFrom LogHandler mcp_http_auth_token MEILI_MASTER_KEY
package lynxindex;

import com.fasterxml.jackson.databind.JsonNode;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * In-process publish/subscribe for runtime events (ticket 1983), feeding the TUI's MCP log view
 * (#1966) and Tasks view (#1967). Pure Java, no TUI or DB dependency.
 *
 * <p><b>Events</b> are immutable records with a bus-wide sequence number and a timestamp:
 * {@link McpCall} (one MCP {@code tools/call}: client, tool, args summary, duration, ok/error),
 * {@link RequestStateChange} (from the {@link RequestScheduler} listeners) and {@link LogLine}
 * (log records of level WARNING and above, via {@link LogHandler}).
 *
 * <p><b>Bounded, never blocks publishers.</b> The bus keeps the last {@code capacity} events in a
 * ring buffer. {@link #publish} takes one short lock (append to the ring, offer to every
 * subscription's own bounded queue) and returns; it never waits for a subscriber. A subscription
 * whose queue is full drops its <i>oldest</i> queued event and counts it ({@link Subscription#dropped()}),
 * so a slow subscriber loses events instead of slowing anyone down.
 *
 * <p><b>Subscribe</b> returns a {@link Subscription} holding a snapshot of the ring buffer taken
 * atomically with the registration: the snapshot plus the live events form one gap-free,
 * duplicate-free sequence. Live events are pulled ({@link Subscription#poll}, {@link Subscription#drain})
 * or, with a listener, pushed on the subscription's own daemon thread.
 *
 * <p><b>No secrets.</b> Every text field is passed through {@link #redact} ({@link EventRedactor}):
 * registered secrets ({@link #registerSecretsFrom}) and {@code Bearer ...} strings become
 * {@value #REDACTED}; {@link #summarizeArgs} also hides credential-named arguments.
 */
public final class EventBus implements AutoCloseable {

    /** Replacement text of a redacted secret. */
    public static final String REDACTED = "***";
    /** Default ring buffer size (events). */
    public static final int DEFAULT_CAPACITY = 2000;
    /** Default per-subscription queue size (events). */
    public static final int DEFAULT_SUBSCRIBER_QUEUE = 1000;
    /** Max length of an MCP args summary. */
    public static final int MAX_ARGS_SUMMARY = 200;
    /** Max length of one argument value inside an args summary. */
    public static final int MAX_ARG_VALUE = 60;
    /** Max length of any other text field (error message, command line, log message). */
    public static final int MAX_TEXT = 300;
    /** Max length of the result text kept in an {@link McpCall} (the MCP log detail pane, ticket 1966). */
    public static final int MAX_RESPONSE = 1000;

    /** Logger of the bus itself; its records are never re-published (no feedback loop). */
    static final String LOGGER_NAME = Log.ROOT + ".event_bus";
    private static final Logger LOG = Logger.getLogger(LOGGER_NAME);

    // =========================================================================
    // Events
    // =========================================================================

    /** A bus event. {@link #seq()} is unique and increasing in publish order. */
    public sealed interface Event permits McpCall, RequestStateChange, LogLine {
        long seq();
        Instant time();
    }

    /**
     * One MCP tool call.
     *
     * @param time        when the call arrived
     * @param client      client description if known (User-Agent / remote address), else null
     * @param tool        tool name
     * @param argsSummary redacted, truncated argument summary
     * @param durationMs  wall time of the call including the scheduler queue wait
     * @param ok          false for a tool error or a rejected (server busy) call
     * @param error       redacted, truncated error text when not ok, else null
     * @param responseChars length of the tool's result text ({@code -1} = no result, e.g. a rejected call)
     * @param response    redacted start of the result text (at most {@value #MAX_RESPONSE} chars), or null
     */
    public record McpCall(long seq, Instant time, String client, String tool, String argsSummary,
                          long durationMs, boolean ok, String error, int responseChars, String response)
        implements Event {}

    /** A {@link RequestScheduler} state change ({@code from} is null for the initial QUEUED). */
    public record RequestStateChange(long seq, Instant time, long requestId, RequestScheduler.Origin origin,
                                     CommandLane lane, String commandLine, RequestScheduler.State from,
                                     RequestScheduler.State to, int exitCode, String error) implements Event {}

    /** A log record worth surfacing (WARNING and above). */
    public record LogLine(long seq, Instant time, Level level, String logger, String message) implements Event {}

    // =========================================================================
    // State
    // =========================================================================

    private final int capacity;
    private final int subscriberQueue;
    private final ReentrantLock lock = new ReentrantLock();
    private final ArrayDeque<Event> ring;
    private final List<Subscription> subscriptions = new ArrayList<>();
    private final AtomicLong nextSeq = new AtomicLong(1);
    private final EventRedactor redactor = new EventRedactor();
    private long totalPublished;
    private boolean closed;

    public EventBus() {
        this(DEFAULT_CAPACITY, DEFAULT_SUBSCRIBER_QUEUE);
    }

    public EventBus(int capacity, int subscriberQueue) {
        if (capacity < 1 || subscriberQueue < 1) throw new IllegalArgumentException("EventBus sizes must be positive");
        this.capacity = capacity;
        this.subscriberQueue = subscriberQueue;
        this.ring = new ArrayDeque<>(Math.min(capacity, 4096));
    }

    public int capacity() { return capacity; }

    // =========================================================================
    // Publishing
    // =========================================================================

    /**
     * Publishes an MCP call event (text fields are redacted here).
     *
     * @return the published event, or null when the bus is closed
     */
    public McpCall publishMcpCall(Instant time, String client, String tool, String argsSummary,
                                  long durationMs, boolean ok, String error) {
        return publishMcpCall(time, client, tool, argsSummary, durationMs, ok, error, null);
    }

    /**
     * Publishes an MCP call event with the tool's result text (ticket 1966): only its length and
     * its redacted start ({@value #MAX_RESPONSE} chars) are kept.
     *
     * @param response the full result text, or null when the call produced none
     * @return the published event, or null when the bus is closed
     */
    public McpCall publishMcpCall(Instant time, String client, String tool, String argsSummary,
                                  long durationMs, boolean ok, String error, String response) {
        // cut before redacting (bounded work), then again: a secret cut in half is not matched,
        // so the cut keeps a margin and the redacted text is clipped to the final length
        String head = response == null ? null
            : redact(response.length() > MAX_RESPONSE + 200 ? response.substring(0, MAX_RESPONSE + 200) : response);
        return (McpCall) publish(seq -> new McpCall(seq, time, clip(redact(client), MAX_TEXT), tool,
            clip(redact(argsSummary), MAX_ARGS_SUMMARY), durationMs, ok,
            error == null ? null : clip(redact(error), MAX_TEXT),
            response == null ? -1 : response.length(), head == null ? null : clip(head, MAX_RESPONSE)));
    }

    /** Publishes a scheduler state change; suitable as a {@link RequestScheduler.Listener}. */
    public RequestStateChange publishRequestState(RequestScheduler.Request r, RequestScheduler.State from,
                                                  RequestScheduler.State to) {
        Throwable err = to == RequestScheduler.State.FAILED ? r.error() : null;
        String errText = err == null ? null : clip(redact(err.getMessage() != null ? err.getMessage() : err.toString()), MAX_TEXT);
        return (RequestStateChange) publish(seq -> new RequestStateChange(seq, Instant.now(), r.id(), r.origin(),
            r.lane(), clip(redact(r.commandLine()), MAX_TEXT), from, to,
            to.isFinished() ? r.exitCode() : 0, errText));
    }

    /** Publishes a log line (redacted, truncated). */
    public LogLine publishLog(Instant time, Level level, String logger, String message) {
        return (LogLine) publish(seq -> new LogLine(seq, time, level, logger, clip(redact(message), MAX_TEXT)));
    }

    private interface Factory {
        Event create(long seq);
    }

    /** Appends to the ring and offers to every subscription. Never waits for a subscriber. */
    private Event publish(Factory factory) {
        lock.lock();
        try {
            if (closed) return null;
            Event e = factory.create(nextSeq.getAndIncrement());
            ring.addLast(e);
            if (ring.size() > capacity) ring.removeFirst();
            totalPublished++;
            for (Subscription s : subscriptions) s.offer(e);
            return e;
        } finally {
            lock.unlock();
        }
    }

    // =========================================================================
    // Subscribing / querying
    // =========================================================================

    /** Pull subscription: read live events with {@link Subscription#poll} / {@link Subscription#drain}. */
    public Subscription subscribe() {
        return subscribe(null);
    }

    /**
     * Subscribes. With a non-null {@code listener}, live events are delivered to it in order on
     * the subscription's own daemon thread (a slow or failing listener affects only itself); the
     * snapshot is not replayed to the listener, read it with {@link Subscription#snapshot()}.
     */
    public Subscription subscribe(Consumer<Event> listener) {
        Subscription s;
        lock.lock();
        try {
            s = new Subscription(List.copyOf(ring), subscriberQueue);
            if (!closed) subscriptions.add(s); else s.closed = true;
        } finally {
            lock.unlock();
        }
        if (listener != null && !s.closed) s.startDelivery(listener);
        return s;
    }

    /** The ring buffer contents, oldest first. */
    public List<Event> snapshot() {
        lock.lock();
        try {
            return List.copyOf(ring);
        } finally {
            lock.unlock();
        }
    }

    /** Number of events published since creation (including those already evicted from the ring). */
    public long totalPublished() {
        lock.lock();
        try {
            return totalPublished;
        } finally {
            lock.unlock();
        }
    }

    /** Number of open subscriptions. */
    public int subscriberCount() {
        lock.lock();
        try {
            return subscriptions.size();
        } finally {
            lock.unlock();
        }
    }

    private void unsubscribe(Subscription s) {
        lock.lock();
        try {
            subscriptions.remove(s);
        } finally {
            lock.unlock();
        }
    }

    /** Closes every subscription; later publishes are ignored. Idempotent. */
    @Override
    public void close() {
        List<Subscription> subs;
        lock.lock();
        try {
            closed = true;
            subs = new ArrayList<>(subscriptions);
        } finally {
            lock.unlock();
        }
        for (Subscription s : subs) s.close();
    }

    // =========================================================================
    // Subscription
    // =========================================================================

    /** One subscriber: the snapshot at subscribe time plus its own bounded queue of live events. */
    public final class Subscription implements AutoCloseable {
        private final List<Event> snapshot;
        private final int max;
        private final ArrayDeque<Event> queue = new ArrayDeque<>();
        private final ReentrantLock qlock = new ReentrantLock();
        private final Condition available = qlock.newCondition();
        private long dropped;
        private volatile boolean closed;
        private Thread delivery;

        private Subscription(List<Event> snapshot, int max) {
            this.snapshot = snapshot;
            this.max = max;
        }

        /** The ring buffer at subscribe time, oldest first; live events continue after its last seq. */
        public List<Event> snapshot() { return snapshot; }

        /** Live events dropped because this subscription's queue was full (oldest dropped first). */
        public long dropped() {
            qlock.lock();
            try {
                return dropped;
            } finally {
                qlock.unlock();
            }
        }

        public boolean isClosed() { return closed; }

        /** Called by the publisher with the bus lock held: O(1), never waits. */
        private void offer(Event e) {
            qlock.lock();
            try {
                if (closed) return;
                if (queue.size() >= max) {
                    queue.removeFirst();
                    dropped++;
                }
                queue.addLast(e);
                available.signal();
            } finally {
                qlock.unlock();
            }
        }

        /** Next live event, waiting up to {@code timeoutMs}; null on timeout or when closed and empty. */
        public Event poll(long timeoutMs) throws InterruptedException {
            long nanos = TimeUnit.MILLISECONDS.toNanos(timeoutMs);
            qlock.lock();
            try {
                while (queue.isEmpty()) {
                    if (closed || nanos <= 0) return null;
                    nanos = available.awaitNanos(nanos);
                }
                return queue.pollFirst();
            } finally {
                qlock.unlock();
            }
        }

        /** All queued live events, oldest first (does not wait). */
        public List<Event> drain() {
            qlock.lock();
            try {
                List<Event> out = new ArrayList<>(queue);
                queue.clear();
                return out;
            } finally {
                qlock.unlock();
            }
        }

        private void startDelivery(Consumer<Event> listener) {
            delivery = new Thread(() -> {
                while (true) {
                    Event e;
                    try {
                        e = poll(1000);
                    } catch (InterruptedException ie) {
                        return;
                    }
                    if (e == null) {
                        if (closed) return;
                        continue;
                    }
                    try {
                        listener.accept(e);
                    } catch (Throwable t) {
                        LOG.log(Level.WARNING, "event bus subscriber failed: " + t, t);
                    }
                }
            }, "event-bus-subscriber");
            delivery.setDaemon(true);
            delivery.start();
        }

        /** Stops receiving events; a delivery thread exits after the queued events. Idempotent. */
        @Override
        public void close() {
            unsubscribe(this);
            qlock.lock();
            try {
                closed = true;
                available.signalAll();
            } finally {
                qlock.unlock();
            }
        }
    }

    // =========================================================================
    // Secrets and summaries (delegated to EventRedactor)
    // =========================================================================

    /** Registers a secret value that must never appear in an event (ignored if null, "None" or very short). */
    public void registerSecret(String value) { redactor.register(value); }

    /**
     * Registers the secrets of a configuration: the MCP bearer token ({@code mcp_http_auth_token})
     * and the values of the Meilisearch master key environment variable.
     */
    public void registerSecretsFrom(LynxIndexConfiguration config) { redactor.registerFrom(config); }

    /** {@code text} with every registered secret and every {@code Bearer <token>} replaced by {@value #REDACTED}. */
    public String redact(String text) { return redactor.redact(text); }

    /** Short, credential-free summary of MCP tool arguments; see {@link EventRedactor#summarizeArgs}. */
    public static String summarizeArgs(JsonNode args) { return EventRedactor.summarizeArgs(args); }

    /** {@code s} cut to {@code max} chars, ending in "..." when cut. */
    static String clip(String s, int max) { return EventRedactor.clip(s, max); }

    // =========================================================================
    // Log bridge
    // =========================================================================

    /**
     * A {@code java.util.logging} handler that publishes records of level WARNING and above as
     * {@link LogLine}s (implementation: {@link EventBusLogHandler}). Install it on the
     * {@code lynxindex} root logger ({@link #install}).
     */
    public static final class LogHandler extends EventBusLogHandler {
        public LogHandler(EventBus bus) { super(bus); }

        @Override
        public LogHandler install() {
            super.install();
            return this;
        }
    }
}
