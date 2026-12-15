// @file_purpose MCP HTTP server: exposes lynx_index read-side tools over HTTP (JSON-RPC 2.0, POST /mcp)
// @keywords EventBus clientOf User-Agent /mcp JSON-RPC 2.0 Bearer load-shedding mcp_http_enabled mcp_http_bind_address mcp_http_port mcp_http_auth_token mcp_http_max_pending_requests mcp_http_max_body_bytes 413 Origin 403 /health GET health uptime meili reachable cached probe loopback MessageDigest ThreadPoolExecutor auto-refresh
package lynxindex;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * MCP server over HTTP (JSON-RPC 2.0, POST /mcp).
 *
 * <p>All tool dispatch delegates to {@link McpProtocolHandler#process}, which
 * runs each tool call through {@link LynxIndexCLI#runStructured} — no tool definitions are
 * duplicated. This is the only MCP transport (the STDIO server was removed in ticket 1981).
 *
 * <p>Bind address and port come from {@code mcp_http_bind_address} / {@code mcp_http_port} in the
 * project config. Requires {@code mcp_http_enabled=True} before starting.
 *
 * <p>Optional Bearer-token authentication ({@code mcp_http_auth_token}; "None" = disabled).
 *
 * <p><b>Scheduler and load-shedding (ticket 1982).</b> Every {@code tools/call} is a
 * {@link RequestScheduler} request of origin MCP in its command's (read) lane, awaited by the
 * HTTP handler thread without a timeout of its own (the client's timeout applies; on
 * {@link #close()} a handler still waiting after {@value #CLOSE_DRAIN_MS} ms is interrupted and its
 * request cancelled). There is one admission mechanism: the scheduler. The server caps MCP-origin
 * requests (queued + running) at {@code mcp_http_max_pending_requests} (0 = unlimited) via
 * {@link RequestScheduler#setOriginLimit}; that cap and a full lane queue both raise
 * {@link RequestScheduler.RequestRejectedException}, answered with HTTP 503 and the JSON-RPC error
 * {@code -32000 "server busy, retry later"}. Protocol messages that run no command
 * ({@code initialize}, {@code tools/list}, {@code ping}, notifications) are never shed.
 *
 * <p><b>Transport hardening (ticket 3240).</b> The request body is capped at {@code mcp_http_max_body_bytes}
 * (default 1 MB, 0 = unlimited): HTTP 413 with a JSON-RPC error, rejected early on Content-Length and capped
 * while reading otherwise. Handler threads come from a bounded pool (cap {@code mcp_http_max_pending_requests}
 * plus a few protocol threads, queue of the cap's size). The bearer token is compared in constant time. A request
 * with an {@code Origin} header whose host is not loopback or the bind address gets HTTP 403.
 *
 * <p><b>GET /health (ticket 3320).</b> Not an MCP tool (absent from {@code tools/list}). JSON with version, schema
 * version, uptime, scheduler counts (running, pending, shed) and the DB gate state, plus whether Meilisearch is
 * reachable: HTTP 200 when it is, 503 otherwise. Token rule: no token when the server binds to loopback only,
 * otherwise the same bearer token as {@code /mcp}. The Meilisearch probe has a 1 s timeout, its result is cached
 * for {@value #HEALTH_CACHE_MS} ms and it runs on the handler thread, never in the scheduler.
 *
 * <p><b>Events (ticket 1983).</b> Each tool call, shed ones included, appears on the CLI's
 * {@link EventBus} as an {@link EventBus.McpCall} with the client from {@link #clientOf}
 * (User-Agent and remote address, never the Authorization header); the bearer token is a
 * registered bus secret.
 */
public class LynxIndexHttpMcpServer implements AutoCloseable {

    private static final ObjectMapper MAPPER = McpProtocolHandler.MAPPER;
    private static final Logger LOG = Log.get("http_mcp_server");

    private final LynxIndexConfiguration config;
    private final McpProtocolHandler mcpServer;
    /** The scheduler tool calls are submitted to; held so counts stay readable after it closes. */
    private final RequestScheduler scheduler;

    private HttpServer httpServer;
    private ThreadPoolExecutor executor;

    /** Handler threads beyond the pending-request cap, for requests that run no command (ping, initialize). */
    private static final int PROTOCOL_HEADROOM_THREADS = 4;
    /** Pool and queue size when {@code mcp_http_max_pending_requests} is 0 (unlimited). */
    private static final int UNLIMITED_POOL_SIZE = 64;
    /** Default of {@code mcp_http_max_body_bytes}. */
    static final long DEFAULT_MAX_BODY_BYTES = 1_048_576L;

    /** How long a Meilisearch reachability result is reused by /health. */
    static final long HEALTH_CACHE_MS = 5_000;
    /** Time limit of one Meilisearch probe made by /health. */
    static final Duration HEALTH_PROBE_TIMEOUT = Duration.ofSeconds(1);

    private final long startedNanos = System.nanoTime();
    /** Tool calls answered with 503 (shed) since the server was created. */
    private final AtomicLong shedCount = new AtomicLong();
    private final Object probeLock = new Object();
    private volatile boolean meiliUp;
    private volatile long meiliCheckedNanos;
    private volatile boolean meiliChecked;

    public LynxIndexHttpMcpServer(LynxIndexCLI cli) {
        this.config = cli.getConfig();
        requireEnabled(config);
        this.mcpServer = new McpProtocolHandler(cli);
        this.scheduler = cli.getRequestScheduler();
        // MCP call events (ticket 1983): the bearer token may have been set after the CLI loaded
        // its config, so register the config's secrets with the event bus again.
        cli.getEventBus().registerSecretsFrom(config);
        // One load-shedding mechanism (ticket 1982): the scheduler admits at most
        // mcp_http_max_pending_requests MCP requests (queued + running); 0 = unlimited.
        scheduler.setOriginLimit(RequestScheduler.Origin.MCP, config.get_mcp_http_max_pending_requests());
    }

    private static void requireEnabled(LynxIndexConfiguration config) {
        if (!config.get_mcp_http_enabled())
            throw new IllegalStateException("mcp_http_enabled must be True");
    }

    // =========================================================================
    // Lifecycle
    // =========================================================================

    /**
     * Starts the HTTP server on the given port. Pass 0 for an ephemeral port.
     *
     * @return the actual bound port (useful when port=0)
     */
    public int start(int port) throws IOException {
        if (httpServer != null) throw new IllegalStateException("HTTP server already started");
        InetSocketAddress addr = new InetSocketAddress(config.mcp_http_bind_address, port);
        httpServer = HttpServer.create(addr, 0);
        httpServer.createContext("/", this::handle);
        executor = newBoundedExecutor(handlerLimit());
        httpServer.setExecutor(executor);
        httpServer.start();
        int bound = httpServer.getAddress().getPort();
        LOG.info("Listening on " + config.mcp_http_bind_address + ":" + bound);
        return bound;
    }

    /** Pending-request cap that sizes the handler pool and its queue; 64 when the cap is off (0). */
    private int handlerLimit() {
        int pending = config.get_mcp_http_max_pending_requests();
        return pending > 0 ? pending : UNLIMITED_POOL_SIZE;
    }

    /**
     * Bounded handler pool (ticket 3240): at most {@code limit + headroom} threads and {@code limit} queued
     * connections. Tool calls beyond {@code mcp_http_max_pending_requests} are shed by the scheduler (503)
     * before they can occupy a thread for long; when even the pool is saturated, the JDK server drops
     * the connection.
     */
    private static ThreadPoolExecutor newBoundedExecutor(int limit) {
        AtomicInteger n = new AtomicInteger();
        int threads = limit + PROTOCOL_HEADROOM_THREADS;
        ThreadPoolExecutor pool = new ThreadPoolExecutor(threads, threads, 30, TimeUnit.SECONDS,
            new LinkedBlockingQueue<>(limit), r -> {
                Thread t = new Thread(r, "mcp-http-" + n.incrementAndGet());
                t.setDaemon(true);
                return t;
            });
        pool.allowCoreThreadTimeOut(true);
        return pool;
    }

    /** Maximum number of handler threads (for tests and status). */
    public int getHandlerMaxThreads() {
        return executor == null ? 0 : executor.getMaximumPoolSize();
    }

    /** Capacity of the handler queue (for tests and status). */
    public int getHandlerQueueCapacity() {
        return executor == null ? 0 : executor.getQueue().remainingCapacity() + executor.getQueue().size();
    }

    /** Largest number of handler threads that were alive at the same time (for tests). */
    public int getHandlerLargestPoolSize() {
        return executor == null ? 0 : executor.getLargestPoolSize();
    }

    public int getPort() {
        if (httpServer == null) throw new IllegalStateException("HTTP server not started");
        return httpServer.getAddress().getPort();
    }

    /** How long {@link #close()} waits for in-flight requests to finish their dispatch. */
    private static final long CLOSE_DRAIN_MS = 10_000;

    /**
     * Stops accepting requests, then lets requests already in dispatch finish (bounded by
     * {@link #CLOSE_DRAIN_MS}) before interrupting the rest. A request that finishes after its
     * socket was closed only fails to write its response; what matters for the shutdown order
     * of {@link AppRuntime} is that no handler still touches the database after this returns.
     */
    @Override
    public void close() {
        if (httpServer != null) {
            httpServer.stop(0);
            httpServer = null;
        }
        if (executor != null) {
            executor.shutdown();
            try {
                if (!executor.awaitTermination(CLOSE_DRAIN_MS, java.util.concurrent.TimeUnit.MILLISECONDS)) {
                    LOG.warning("in-flight MCP requests did not finish within " + CLOSE_DRAIN_MS + " ms; interrupting");
                    executor.shutdownNow();
                }
            } catch (InterruptedException e) {
                executor.shutdownNow();
                Thread.currentThread().interrupt();
            }
            executor = null;
        }
    }

    /**
     * Number of MCP requests currently queued or running in the scheduler (for tests and status);
     * the count {@code mcp_http_max_pending_requests} limits.
     */
    public int getPendingCount() {
        return scheduler.activeCount(RequestScheduler.Origin.MCP);
    }

    // =========================================================================
    // HTTP request handler
    // =========================================================================

    private void handle(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        String method = exchange.getRequestMethod();

        if ("/health".equals(path)) {
            handleHealth(exchange, method);
            return;
        }
        if (!"/mcp".equals(path)) {
            sendEmpty(exchange, 404);
            return;
        }
        if (!"POST".equals(method)) {
            sendEmpty(exchange, 405);
            return;
        }
        if (!isOriginAllowed(exchange)) {
            sendEmpty(exchange, 403);
            return;
        }
        if (!isAuthorized(exchange)) {
            sendEmpty(exchange, 401);
            return;
        }
        if (!isJsonContentType(exchange)) {
            sendEmpty(exchange, 415);
            return;
        }

        long maxBody = maxBodyBytes();
        String declared = exchange.getRequestHeaders().getFirst("Content-Length");
        if (maxBody > 0 && declared != null && parseLong(declared, 0) > maxBody) {
            sendTooLarge(exchange, maxBody);
            return;
        }
        String body;
        try (InputStream is = exchange.getRequestBody()) {
            // Cap while reading too: the header may be absent (chunked) or wrong.
            byte[] bytes = maxBody > 0 ? is.readNBytes((int) Math.min(maxBody + 1, Integer.MAX_VALUE - 8)) : is.readAllBytes();
            if (maxBody > 0 && bytes.length > maxBody) {
                sendTooLarge(exchange, maxBody);
                return;
            }
            body = new String(bytes, StandardCharsets.UTF_8).trim();
        }

        // Each tool call is an MCP-origin scheduler request (ticket 1982); requests run
        // concurrently in the read lane under the shared read side of the DB gate. Admission
        // (load-shedding) is the scheduler's: its rejection is the 503 below.
        McpProtocolHandler.Reply reply;
        try {
            // Request headers are passed for the 2026-07-28 header validation of modern requests (ticket 2870);
            // the legacy path ignores them.
            reply = mcpServer.process(body, clientOf(exchange), name -> exchange.getRequestHeaders().getFirst(name));
        } catch (RequestScheduler.RequestRejectedException busy) {
            shedCount.incrementAndGet();
            sendJson(exchange, 503, busyError());
            return;
        } catch (Exception e) {
            sendJson(exchange, 200, internalError(body, e));
            return;
        }

        // A null body is an MCP notification (no id) — HTTP 202, no body. Legacy requests are always 200; modern
        // ones may be 400 (header mismatch, unsupported version) or 404 (unknown method).
        if (reply.body() == null) {
            sendEmpty(exchange, 202);
        } else {
            sendJson(exchange, reply.httpStatus(), reply.body());
        }
    }

    // =========================================================================
    // GET /health (ticket 3320)
    // =========================================================================

    private void handleHealth(HttpExchange exchange, String method) throws IOException {
        if (!"GET".equals(method)) {
            sendEmpty(exchange, 405);
            return;
        }
        if (!isOriginAllowed(exchange)) {
            sendEmpty(exchange, 403);
            return;
        }
        if (!isLoopbackBind() && !isAuthorized(exchange)) {
            sendEmpty(exchange, 401);
            return;
        }
        boolean meili = meiliReachableCached();
        ObjectNode out = MAPPER.createObjectNode();
        out.put("state", meili ? "ok" : "degraded");
        out.put("app_version", LynxIndexCLI.VERSION);
        out.put("schema_version", DatabaseSchema.SCHEMA_VERSION);
        out.put("uptime_seconds", TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - startedNanos));
        ObjectNode m = out.putObject("meilisearch");
        m.put("reachable", meili);
        m.put("cache_ttl_ms", HEALTH_CACHE_MS);
        ObjectNode sch = out.putObject("scheduler");
        sch.put("running", scheduler.countInState(RequestScheduler.Origin.MCP, RequestScheduler.State.RUNNING));
        sch.put("pending", scheduler.countInState(RequestScheduler.Origin.MCP, RequestScheduler.State.QUEUED));
        sch.put("shed", shedCount.get());
        DbGate.GateStats g = Database.gate().snapshot();
        ObjectNode gate = out.putObject("gate");
        gate.put("active_readers", g.activeReaders());
        gate.put("waiting_readers", g.waitingReaders());
        gate.put("writer_active", g.writerActive());
        gate.put("waiting_writers", g.waitingWriters());
        sendJson(exchange, meili ? 200 : 503, out.toString());
    }

    /** True when the bind address is a loopback address (or localhost); then /health needs no token. */
    private boolean isLoopbackBind() {
        String bind = config.mcp_http_bind_address;
        if (bind == null) return false;
        bind = bind.trim();
        if (bind.startsWith("[") && bind.endsWith("]")) bind = bind.substring(1, bind.length() - 1);
        return bind.equalsIgnoreCase("localhost") || isLoopbackLiteral(bind);
    }

    /**
     * Meilisearch reachability, probed with a 1 s limit and reused for {@value #HEALTH_CACHE_MS} ms. Only one
     * thread probes at a time; another handler waits for that probe (at most about 1 s) and then reads the fresh
     * value. The scheduler is never involved.
     */
    private boolean meiliReachableCached() {
        if (cacheFresh()) return meiliUp;
        synchronized (probeLock) {
            if (cacheFresh()) return meiliUp;
            boolean up = MeiliClient.fromConfig(config).isReachable(HEALTH_PROBE_TIMEOUT);
            meiliUp = up;
            meiliCheckedNanos = System.nanoTime();
            meiliChecked = true;
            return up;
        }
    }

    private boolean cacheFresh() {
        return meiliChecked && System.nanoTime() - meiliCheckedNanos < TimeUnit.MILLISECONDS.toNanos(HEALTH_CACHE_MS);
    }

    // =========================================================================
    // Helpers
    // =========================================================================

    /**
     * Client description for the MCP call events (ticket 1983): the User-Agent header (cut to 80
     * chars) and the remote address. Never the Authorization header.
     */
    static String clientOf(HttpExchange exchange) {
        String ua = exchange.getRequestHeaders().getFirst("User-Agent");
        String addr = null;
        InetSocketAddress remote = exchange.getRemoteAddress();
        if (remote != null && remote.getAddress() != null) addr = remote.getAddress().getHostAddress();
        if (ua != null) {
            ua = ua.replaceAll("\\p{Cntrl}", " ").trim();
            if (ua.length() > 80) ua = ua.substring(0, 80);
            if (ua.isEmpty()) ua = null;
        }
        if (ua == null) return addr;
        return addr == null ? ua : ua + " (" + addr + ")";
    }

    private boolean isAuthorized(HttpExchange exchange) {
        if (ConfigValues.isNone(config.mcp_http_auth_token)) return true;
        String header = exchange.getRequestHeaders().getFirst("Authorization");
        if (header == null) return false;
        // Constant-time comparison of the UTF-8 bytes (ticket 3240).
        return MessageDigest.isEqual(header.getBytes(StandardCharsets.UTF_8),
            ("Bearer " + config.mcp_http_auth_token).getBytes(StandardCharsets.UTF_8));
    }

    private long maxBodyBytes() {
        return config.get_mcp_http_max_body_bytes();
    }

    /**
     * DNS-rebinding protection (ticket 3240): a request with an {@code Origin} header is allowed only when
     * the origin's host is a loopback address or the configured bind address. No Origin header (CLI clients,
     * server-to-server) is allowed.
     */
    private boolean isOriginAllowed(HttpExchange exchange) {
        String origin = exchange.getRequestHeaders().getFirst("Origin");
        if (origin == null) return true;
        String host;
        try {
            host = URI.create(origin.trim()).getHost();
        } catch (Exception e) {
            return false; // "null" and other unparsable origins
        }
        if (host == null) return false;
        if (host.startsWith("[") && host.endsWith("]")) host = host.substring(1, host.length() - 1);
        if (host.equalsIgnoreCase("localhost") || host.equalsIgnoreCase(config.mcp_http_bind_address)) return true;
        return isLoopbackLiteral(host);
    }

    /** True for a numeric loopback address (127.0.0.0/8, ::1); never resolves a name (no DNS lookup). */
    private static boolean isLoopbackLiteral(String host) {
        if (!host.matches("[0-9.]+") && !host.contains(":")) return false;
        try {
            return InetAddress.getByName(host).isLoopbackAddress();
        } catch (Exception e) {
            return false;
        }
    }

    private static void sendTooLarge(HttpExchange exchange, long max) throws IOException {
        exchange.getResponseHeaders().set("Connection", "close");
        sendJson(exchange, 413, errorJson(-32600, "request body too large (max " + max + " bytes)"));
    }

    private static String errorJson(int code, String message) {
        ObjectNode resp = MAPPER.createObjectNode();
        resp.put("jsonrpc", "2.0");
        resp.putNull("id");
        ObjectNode error = resp.putObject("error");
        error.put("code", code);
        error.put("message", message);
        return resp.toString();
    }

    private static boolean isJsonContentType(HttpExchange exchange) {
        String ct = exchange.getRequestHeaders().getFirst("Content-Type");
        return ct != null && ct.toLowerCase().startsWith("application/json");
    }

    private static void sendEmpty(HttpExchange exchange, int status) throws IOException {
        exchange.sendResponseHeaders(status, -1);
        exchange.close();
    }

    private static void sendJson(HttpExchange exchange, int status, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    private static String busyError() {
        try {
            ObjectNode resp = MAPPER.createObjectNode();
            resp.put("jsonrpc", "2.0");
            resp.putNull("id");
            ObjectNode error = resp.putObject("error");
            error.put("code", -32000);
            error.put("message", "server busy, retry later");
            return MAPPER.writeValueAsString(resp);
        } catch (Exception e) {
            throw new RuntimeException("Failed to serialize busy error", e);
        }
    }

    private static String internalError(String requestJson, Exception cause) {
        try {
            JsonNode req = MAPPER.readTree(requestJson);
            JsonNode id = req.has("id") && !req.get("id").isNull() ? req.get("id") : null;
            ObjectNode resp = MAPPER.createObjectNode();
            resp.put("jsonrpc", "2.0");
            if (id != null) resp.set("id", id); else resp.putNull("id");
            ObjectNode error = resp.putObject("error");
            error.put("code", -32603);
            error.put("message", "Internal error: " + cause.getMessage());
            return MAPPER.writeValueAsString(resp);
        } catch (Exception e) {
            return "{\"jsonrpc\":\"2.0\",\"id\":null,\"error\":{\"code\":-32603,\"message\":\"Internal error\"}}";
        }
    }

    private static long parseLong(String value, long defaultValue) {
        try { return Long.parseLong(value.trim()); } catch (Exception e) { return defaultValue; }
    }

}
