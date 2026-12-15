// @file_purpose Meilisearch index lifecycle for MeiliClient: create, apply/compare settings, exists, delete
// @keywords Meilisearch index create ensure settings applySettings indexExists deleteIndex ensureIndexWithSettingsIfNeeded
package lynxindex;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Internal helper of {@link MeiliClient}; not part of the public API. */
final class MeiliIndexAdmin {
    private static final ObjectMapper MAPPER = MeiliHttp.MAPPER;
    private final MeiliHttp http;
    private final MeiliTasks tasks;

    MeiliIndexAdmin(MeiliHttp http, MeiliTasks tasks) { this.http = http; this.tasks = tasks; }

    /**
     * Creates the index if it does not exist and applies the schema settings in docs/search_index.md.
     * Idempotent: safe to call on every startup.
     */
    void ensureIndexWithSettings(String indexName) throws IOException, InterruptedException {
        ensureIndex(indexName);
        applySettings(indexName);
    }

    /**
     * Returns true if the index already exists (single cheap GET, no task enqueued).
     * <p>Callers on a hot path (e.g. every {@code refresh}) use this to skip
     * {@link MeiliClient#ensureIndexWithSettings}: that call PATCHes the settings on every invocation and
     * then waits for the resulting task with no deadline, which on a busy instance queues behind
     * the entire backlog — and a settings task can make Meilisearch re-index the whole index.
     * Index creation and settings belong to {@code init}/{@code reindex}, not to each sync.
     */
    boolean indexExists(String indexName) throws IOException, InterruptedException {
        HttpRequest req = http.requestBuilder("/indexes/" + indexName).GET().build();
        HttpResponse<String> resp = http.send(req);
        if (resp.statusCode() == 200) return true;
        if (resp.statusCode() == 404) return false;
        throw new IOException("Unexpected status querying index '" + indexName + "': "
            + resp.statusCode() + " — " + resp.body());
    }

    /**
     * Makes sure the index exists and carries the settings in docs/search_index.md, doing nothing when it already
     * does. Returns true if the index was created or its settings were rewritten.
     *
     * <p>{@link MeiliClient#ensureIndexWithSettings} unconditionally PATCHes the settings and then waits for
     * the resulting task with no deadline, which on a hot path (every {@code refresh}) queues
     * behind the whole backlog and can make Meilisearch re-index. Reading the settings back and
     * comparing them costs one GET and still repairs an index whose settings are genuinely out of
     * date — e.g. after a version of lynx_index that adds a filterable attribute.
     */
    boolean ensureIndexWithSettingsIfNeeded(String indexName)
            throws IOException, InterruptedException {
        // GET the settings once: 404 also answers "does the index exist?", so the common
        // already-configured case costs a single request.
        HttpRequest req = http.requestBuilder("/indexes/" + indexName + "/settings").GET().build();
        HttpResponse<String> resp = http.send(req);
        if (resp.statusCode() == 404) {
            ensureIndexWithSettings(indexName);
            return true;
        }
        if (resp.statusCode() != 200) {
            throw new IOException("Failed to read settings of index '" + indexName + "': "
                + resp.statusCode() + " — " + resp.body());
        }
        if (!MeiliBodies.settingsMatch(http.json(resp))) {
            applySettings(indexName);
            return true;
        }
        return false;
    }

    private void ensureIndex(String indexName) throws IOException, InterruptedException {
        // POST /indexes — returns 202 (async task) for both creation and when already exists.
        // The task may fail with "index_already_exists" on a second call; treat that as success.
        String body = "{\"uid\":\"" + indexName + "\",\"primaryKey\":\"id\"}";
        HttpRequest req = http.requestBuilder("/indexes")
            .POST(HttpRequest.BodyPublishers.ofString(body))
            .build();
        HttpResponse<String> resp = http.send(req);
        int status = resp.statusCode();
        if (status == 201 || status == 202) {
            JsonNode node = http.json(resp);
            if (node.has("taskUid")) {
                try {
                    // No fixed deadline: on a large/backlogged index the creation task can
                    // queue behind millions of doc-push tasks and exceed any short timeout.
                    tasks.waitForTaskNoTimeout(node.get("taskUid").asLong());
                } catch (IOException e) {
                    // "index_already_exists" is fine — we just want it to exist
                    if (!e.getMessage().contains("index_already_exists")) throw e;
                }
            }
        } else if (status != 409) {
            throw new IOException("Unexpected status creating index '" + indexName + "': "
                + status + " — " + resp.body());
        }
    }

    private void applySettings(String indexName) throws IOException, InterruptedException {
        String body = MeiliBodies.buildSettingsJson();
        HttpRequest req = http.requestBuilder("/indexes/" + indexName + "/settings")
            .method("PATCH", HttpRequest.BodyPublishers.ofString(body))
            .build();
        HttpResponse<String> resp = http.send(req);
        if (resp.statusCode() == 202) {
            JsonNode node = http.json(resp);
            if (node.has("taskUid")) {
                try {
                    tasks.waitForTaskNoTimeout(node.get("taskUid").asLong());
                } catch (IOException e) {
                    throw new IOException("Settings update of index '" + indexName + "': "
                        + e.getMessage(), e);
                }
            }
        } else if (resp.statusCode() != 200) {
            throw new IOException("Failed to apply settings to '" + indexName + "': "
                + resp.statusCode() + " — " + resp.body());
        }
    }

    /**
     * Compacts the index ({@code POST /indexes/<uid>/compact}, ticket 2790) and waits for the task.
     * Bulk loads leave freed LMDB pages behind; compaction rewrites the files down to the used size.
     * Search results are unchanged. Needs free disk of about one index while it runs.
     */
    MeiliClient.CompactResult compactIndex(String indexName) throws IOException, InterruptedException {
        HttpRequest req = http.requestBuilder("/indexes/" + indexName + "/compact")
            .POST(HttpRequest.BodyPublishers.noBody())
            .build();
        HttpResponse<String> resp = http.send(req);
        if (resp.statusCode() != 202) {
            throw new IOException("Failed to compact index '" + indexName + "': "
                + resp.statusCode() + " — " + resp.body());
        }
        long uid = http.json(resp).path("taskUid").asLong(-1);
        if (uid < 0) throw new IOException("Compaction of '" + indexName + "' returned no task uid");
        tasks.waitForTaskNoTimeout(uid);
        JsonNode details = tasks.fetchTask(uid).path("details");
        return new MeiliClient.CompactResult(uid,
            details.path("preCompactionSize").asText("?"), details.path("postCompactionSize").asText("?"));
    }

    /**
     * Deletes the index entirely. Used in tests for cleanup.
     */
    void deleteIndex(String indexName) throws IOException, InterruptedException {
        HttpRequest req = http.requestBuilder("/indexes/" + indexName)
            .DELETE().build();
        HttpResponse<String> resp = http.send(req);
        int status = resp.statusCode();
        if (status == 202) {
            JsonNode node = http.json(resp);
            if (node.has("taskUid")) {
                tasks.waitForTask(node.get("taskUid").asLong(), 10_000);
            }
        } else if (status != 404) {
            throw new IOException("Failed to delete index '" + indexName + "': "
                + status + " — " + resp.body());
        }
    }}
