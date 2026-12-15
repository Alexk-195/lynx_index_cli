// @file_purpose Meilisearch document writes for MeiliClient: batched add/replace, delete by filter or ids
// @keywords Meilisearch documents addOrUpdateDocuments deleteDocumentsByFilter deleteDocumentsByIds batch push task uid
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
final class MeiliDocuments {
    private static final ObjectMapper MAPPER = MeiliHttp.MAPPER;
    private final MeiliHttp http;

    MeiliDocuments(MeiliHttp http) { this.http = http; }

    long addOrUpdateDocuments(String indexName, List<Map<String, Object>> docs)
            throws IOException, InterruptedException {
        return addOrUpdateDocuments(indexName, docs, MeiliClient.DEFAULT_BATCH_SIZE);
    }

    long addOrUpdateDocuments(String indexName, List<Map<String, Object>> docs, int batchSize)
            throws IOException, InterruptedException {
        if (docs.isEmpty()) return -1;
        List<List<Map<String, Object>>> batches = MeiliBodies.partition(docs, batchSize);
        long lastTaskId = -1;
        for (List<Map<String, Object>> batch : batches) {
            String body = MeiliBodies.buildDocumentsJson(batch);
            HttpRequest req = http.requestBuilder("/indexes/" + indexName + "/documents")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
            HttpResponse<String> resp = http.send(req);
            if (resp.statusCode() != 202 && resp.statusCode() != 200) {
                throw new IOException("Failed to push documents to '" + indexName + "': "
                    + resp.statusCode() + " — " + resp.body());
            }
            JsonNode node = http.json(resp);
            if (node.has("taskUid")) lastTaskId = node.get("taskUid").asLong();
        }
        return lastTaskId;
    }

    /**
     * Deletes documents matching the given Meilisearch filter expression.
     * Returns the enqueued task UID.
     * Example filter: {@code source = "linux"} or {@code path = "linux/foo.c"}.
     */
    long deleteDocumentsByFilter(String indexName, String filter)
            throws IOException, InterruptedException {
        String body = MeiliBodies.buildDeleteByFilterBody(filter);
        HttpRequest req = http.requestBuilder("/indexes/" + indexName + "/documents/delete")
            .POST(HttpRequest.BodyPublishers.ofString(body))
            .build();
        HttpResponse<String> resp = http.send(req);
        if (resp.statusCode() != 202 && resp.statusCode() != 200) {
            throw new IOException("Failed to delete documents by filter in '" + indexName + "': "
                + resp.statusCode() + " — " + resp.body());
        }
        JsonNode node = http.json(resp);
        return node.has("taskUid") ? node.get("taskUid").asLong() : -1;
    }

    /**
     * Deletes documents by primary key. Returns the enqueued task UID, or -1 when {@code ids}
     * is empty. Cheaper for Meilisearch than a filtered delete (no filter evaluation) and the
     * natural counterpart to chunk ids that survive a re-chunk.
     */
    long deleteDocumentsByIds(String indexName, List<Long> ids)
            throws IOException, InterruptedException {
        if (ids.isEmpty()) return -1;
        String body = MeiliBodies.buildDeleteByIdsBody(ids);
        HttpRequest req = http.requestBuilder("/indexes/" + indexName + "/documents/delete-batch")
            .POST(HttpRequest.BodyPublishers.ofString(body))
            .build();
        HttpResponse<String> resp = http.send(req);
        if (resp.statusCode() != 202 && resp.statusCode() != 200) {
            throw new IOException("Failed to delete documents by id in '" + indexName + "': "
                + resp.statusCode() + " — " + resp.body());
        }
        JsonNode node = http.json(resp);
        return node.has("taskUid") ? node.get("taskUid").asLong() : -1;
    }}
