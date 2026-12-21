// @file_purpose Test helper (ticket 3340): a scripted fake Meilisearch on a JDK HttpServer for unit tests of the Meili HTTP layer, no live Meilisearch needed
// @keywords FakeMeiliServer fake Meilisearch HttpServer scripted replies 503 401 403 failed task malformed truncated JSON slow timeout request log Bearer key test helper
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;

/**
 * Scripted fake Meilisearch. {@link #route} registers the replies for one method and path (query string ignored); the replies
 * are served in order and the last one repeats. An unknown route answers 404 {@code route_not_found}. With {@link #requireKey}
 * every path except {@code /health} answers 401 (no key) or 403 (wrong key) in Meilisearch's error shape.
 * {@link #requests()} lists what arrived as {@code "METHOD /path?query"}, {@link #bodies()} the request bodies.
 */
final class FakeMeiliServer implements AutoCloseable {

    /** One canned answer. {@code truncated}: announces more bytes than it sends, then closes the connection. */
    record Reply(int status, String body, long delayMs, boolean truncated) {
        static Reply json(int status, String body) { return new Reply(status, body, 0, false); }
        static Reply ok(String body) { return json(200, body); }
        static Reply accepted(long taskUid) { return json(202, "{\"taskUid\":" + taskUid + ",\"status\":\"enqueued\"}"); }
        static Reply error(int status, String code, String message) {
            return json(status, "{\"message\":\"" + message + "\",\"code\":\"" + code + "\",\"type\":\"x\",\"link\":\"l\"}");
        }
        static Reply task(String status) { return ok("{\"uid\":7,\"status\":\"" + status + "\"}"); }
        static Reply failedTask(String code, String message) {
            return ok("{\"uid\":7,\"status\":\"failed\",\"error\":{\"message\":\"" + message + "\",\"code\":\"" + code + "\"}}");
        }
        Reply after(long ms) { return new Reply(status, body, ms, truncated); }
        Reply cut() { return new Reply(status, body, delayMs, true); }
    }

    private final HttpServer server;
    private final Map<String, List<Reply>> routes = new HashMap<>();
    private final Map<String, Integer> served = new HashMap<>();
    private final List<String> requests = Collections.synchronizedList(new ArrayList<>());
    private final List<String> bodies = Collections.synchronizedList(new ArrayList<>());
    private final List<String> authHeaders = Collections.synchronizedList(new ArrayList<>());
    private volatile String requiredKey;

    FakeMeiliServer() throws IOException {
        this(0);
    }

    /** On a given port (0 = any free one): a test that restarts the server on the address a client already knows. */
    FakeMeiliServer(int port) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0);
        server.createContext("/", ex -> {
            String key = ex.getRequestMethod() + " " + ex.getRequestURI().getPath();
            requests.add(ex.getRequestMethod() + " " + ex.getRequestURI());
            bodies.add(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            String auth = ex.getRequestHeaders().getFirst("Authorization");
            authHeaders.add(auth);
            Reply r = pick(key, auth, ex.getRequestURI().getPath());
            try {
                if (r.delayMs() > 0) Thread.sleep(r.delayMs());
                byte[] b = r.body().getBytes(StandardCharsets.UTF_8);
                ex.getResponseHeaders().add("Content-Type", "application/json");
                if (r.truncated()) {
                    ex.sendResponseHeaders(r.status(), b.length + 500L);
                    ex.getResponseBody().write(b);
                } else {
                    ex.sendResponseHeaders(r.status(), b.length == 0 ? -1 : b.length);
                    if (b.length > 0) ex.getResponseBody().write(b);
                }
            } catch (IOException | InterruptedException ignored) { }
            ex.close();
        });
        server.setExecutor(Executors.newCachedThreadPool(r -> { Thread t = new Thread(r); t.setDaemon(true); return t; }));
        server.start();
    }

    private synchronized Reply pick(String key, String auth, String path) {
        if (requiredKey != null && !path.equals("/health")) {
            if (auth == null) return Reply.error(401, "missing_authorization_header", "The Authorization header is missing.");
            if (!auth.equals("Bearer " + requiredKey)) return Reply.error(403, "invalid_api_key", "The provided API key is invalid.");
        }
        List<Reply> list = routes.get(key);
        if (list == null) return Reply.error(404, "route_not_found", "Not found: " + key);
        int n = served.merge(key, 1, Integer::sum);
        return list.get(Math.min(n, list.size()) - 1);
    }

    synchronized FakeMeiliServer route(String method, String path, Reply... replies) {
        routes.put(method + " " + path, List.of(replies));
        served.remove(method + " " + path);
        return this;
    }

    FakeMeiliServer requireKey(String key) { requiredKey = key; return this; }

    String url() { return "http://127.0.0.1:" + server.getAddress().getPort(); }

    List<String> requests() { synchronized (requests) { return new ArrayList<>(requests); } }

    List<String> bodies() { synchronized (bodies) { return new ArrayList<>(bodies); } }

    List<String> authHeaders() { synchronized (authHeaders) { return new ArrayList<>(authHeaders); } }

    /** Number of requests whose "METHOD /path" starts with {@code prefix}. */
    long count(String prefix) { return requests().stream().filter(s -> s.startsWith(prefix)).count(); }

    @Override public void close() { server.stop(0); }
}
