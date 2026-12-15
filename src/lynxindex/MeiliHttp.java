// @file_purpose HTTP transport for MeiliClient: base URL, auth header, timeouts, health probes
// @keywords Meilisearch HTTP transport HttpClient request builder auth Bearer master key timeout health version reachable
package lynxindex;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.ConnectException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;

/** Internal helper of {@link MeiliClient}: owns the HTTP client, host and master key. */
final class MeiliHttp {
    static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(3);
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(10);
    private static final int BODY_EXCERPT_CHARS = 120;

    private final String host;   // e.g. "http://localhost:7700"
    private final String masterKey; // null = no auth
    private final HttpClient http;
    private final Duration requestTimeout;

    MeiliHttp(String host, String masterKey) {
        this(host, masterKey, REQUEST_TIMEOUT);
    }

    /** As above with the per-request timeout (tests use a short one against a slow fake server). */
    MeiliHttp(String host, String masterKey, Duration requestTimeout) {
        this.requestTimeout = requestTimeout;
        this.host = host.endsWith("/") ? host.substring(0, host.length() - 1) : host;
        this.masterKey = masterKey;
        this.http = HttpClient.newBuilder()
            .connectTimeout(CONNECT_TIMEOUT)
            .build();
    }

    /**
     * Returns true if Meilisearch is reachable at the configured host.
     * Never throws — returns false on any error (connection refused, timeout, DNS failure).
     */
    boolean isReachable() {
        try {
            HttpRequest req = requestBuilder("/health").GET().build();
            HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
            return resp.statusCode() == 200;
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * Returns true if an authenticated request succeeds (GET /version).
     * Returns false on connection errors or auth failures (401/403).
     * Use after {@link #isReachable()} to distinguish "up but no key" from "down".
     */
    boolean canAuthenticate() {
        try {
            HttpRequest req = requestBuilder("/version").GET().build();
            HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
            return resp.statusCode() == 200;
        } catch (Exception e) {
            return false;
        }
    }

    /** Like {@link #isReachable()} but the whole probe (connect included) is cut off after {@code timeout}. */
    boolean isReachable(Duration timeout) {
        try {
            HttpRequest req = requestBuilder("/health").timeout(timeout).GET().build();
            return http.send(req, HttpResponse.BodyHandlers.ofString()).statusCode() == 200;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        } catch (Exception e) {
            return false;
        }
    }

    HttpRequest.Builder requestBuilder(String path) {
        HttpRequest.Builder b = HttpRequest.newBuilder()
            .uri(URI.create(host + path))
            .timeout(requestTimeout)
            .header("Content-Type", "application/json");
        if (masterKey != null && !masterKey.isBlank()) {
            b.header("Authorization", "Bearer " + masterKey);
        }
        return b;
    }

    HttpResponse<String> send(HttpRequest req) throws IOException, InterruptedException {
        try {
            return http.send(req, HttpResponse.BodyHandlers.ofString());
        } catch (ConnectException e) {
            throw new IOException("Meilisearch unreachable at " + host
                + ": connection refused", e);
        } catch (HttpTimeoutException e) {
            Duration limit = req.timeout().orElse(requestTimeout);
            throw new IOException("Meilisearch at " + host + " did not answer " + req.method() + " "
                + req.uri().getRawPath() + " within " + limit.toMillis() + " ms", e);
        }
    }

    /**
     * Parses a response body as JSON. A body that is empty, truncated or not JSON (a proxy's HTML page, a cut
     * connection) becomes an IOException naming the request and the start of the body, not Jackson's raw message.
     */
    JsonNode json(HttpResponse<String> resp) throws IOException {
        String body = resp.body();
        try {
            JsonNode node = MAPPER.readTree(body);
            if (node == null || node.isMissingNode()) throw new IOException("empty body");
            return node;
        } catch (IOException e) {
            String excerpt = body == null ? "" : body.strip();
            if (excerpt.length() > BODY_EXCERPT_CHARS) excerpt = excerpt.substring(0, BODY_EXCERPT_CHARS) + "...";
            throw new IOException("Meilisearch at " + host + " returned an unreadable answer to "
                + resp.request().method() + " " + resp.request().uri().getRawPath() + " (status "
                + resp.statusCode() + "): " + excerpt, e);
        }
    }
}
