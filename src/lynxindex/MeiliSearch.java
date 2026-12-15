// @file_purpose Meilisearch keyword search execution for MeiliClient: request, hit parsing
// @keywords Meilisearch search hits query filter sort matchingStrategy distinct snippet SearchHit parse offset paging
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
final class MeiliSearch {
    private static final ObjectMapper MAPPER = MeiliHttp.MAPPER;
    private final MeiliHttp http;

    MeiliSearch(MeiliHttp http) { this.http = http; }

    /**
     * Executes a keyword search against the given index.
     *
     * @param indexName Meilisearch index to search
     * @param query     Free-text query (typo tolerance is on by default)
     * @param filter    Optional Meilisearch filter expression (null or blank = no filter)
     * @param limit     Maximum number of hits to return (1–1000)
     * @return Ordered list of hits, most relevant first; empty list if none found
     */
    List<MeiliClient.SearchHit> search(String indexName, String query, String filter, int limit)
            throws IOException, InterruptedException {
        return search(indexName, query, filter, null, limit, null, null);
    }

    /**
     * Executes a keyword search with optional sort expressions.
     *
     * @param sort  Optional list of Meilisearch sort expressions, e.g. {@code ["mtime:desc"]}.
     *              Null or empty list = default relevance ranking.
     */
    List<MeiliClient.SearchHit> search(String indexName, String query, String filter,
                                  List<String> sort, int limit)
            throws IOException, InterruptedException {
        return search(indexName, query, filter, sort, limit, null, null);
    }

    /**
     * Executes a keyword search with full query options.
     *
     * @param sort             Optional sort expressions; null or empty = relevance ranking.
     * @param matchingStrategy Meilisearch matchingStrategy: {@code "frequency"} (keep rarest
     *                         tokens, improves natural-language queries), {@code "all"}, or
     *                         {@code "last"} (Meili default). Null = use Meili default ("last").
     * @param distinct         Attribute name for per-query deduplication, e.g. {@code "path"}
     *                         to return at most one chunk per file. Null = no deduplication.
     */
    List<MeiliClient.SearchHit> search(String indexName, String query, String filter,
                                  List<String> sort, int limit,
                                  String matchingStrategy, String distinct)
            throws IOException, InterruptedException {
        return search(indexName, query, filter, sort, limit, 0, matchingStrategy, distinct);
    }

    /** As above, skipping the first {@code offset} hits (paging; offset + limit is bounded by Meilisearch's maxTotalHits). */
    List<MeiliClient.SearchHit> search(String indexName, String query, String filter,
                                  List<String> sort, int limit, int offset,
                                  String matchingStrategy, String distinct)
            throws IOException, InterruptedException {
        return searchPage(indexName, query, filter, sort, limit, offset, matchingStrategy, distinct, null).hits();
    }

    /**
     * One search request returning the hits plus, when {@code facets} is non-empty, the exact facet
     * distributions over all candidates (ticket 2590) and Meilisearch's {@code processingTimeMs}.
     */
    MeiliClient.SearchPage searchPage(String indexName, String query, String filter,
                                  List<String> sort, int limit, int offset,
                                  String matchingStrategy, String distinct, List<String> facets)
            throws IOException, InterruptedException {

        ObjectNode body = MeiliBodies.buildSearchBody(query, filter, sort, limit, offset, matchingStrategy, distinct,
            facets);

        HttpRequest req = http.requestBuilder("/indexes/" + indexName + "/search")
            .POST(HttpRequest.BodyPublishers.ofString(MAPPER.writeValueAsString(body)))
            .build();
        HttpResponse<String> resp = http.send(req);
        if (resp.statusCode() != 200) {
            throw new IOException("Search failed on '" + indexName + "': "
                + resp.statusCode() + " — " + resp.body());
        }

        JsonNode root = http.json(resp);
        JsonNode hits = root.path("hits");
        List<MeiliClient.SearchHit> results = new ArrayList<>();
        if (hits.isArray()) {
            for (JsonNode hit : hits) {
                long id = hit.path("id").asLong();
                String source = hit.path("source").asText("");
                String path = hit.path("path").asText("");
                int startLine = hit.path("start_line").asInt(0);
                int endLine = hit.path("end_line").asInt(0);
                String type = hit.path("type").asText("code");
                String content = hit.path("content").asText("");
                String formatted = hit.path("_formatted").path("content").isTextual()
                    ? hit.path("_formatted").path("content").asText() : null;
                String snippet = MeiliBodies.extractSnippet(content, formatted);
                results.add(new MeiliClient.SearchHit(id, source, path, startLine, endLine, type, snippet, content));
            }
        }
        Map<String, Map<String, Long>> dists = null;
        if (facets != null && !facets.isEmpty()) {
            dists = new LinkedHashMap<>();
            JsonNode fd = root.path("facetDistribution");
            for (String facet : facets) {
                JsonNode fnode = fd.path(facet);
                Map<String, Long> values = new LinkedHashMap<>();
                if (fnode.isObject()) fnode.fieldNames().forEachRemaining(k -> values.put(k, fnode.get(k).asLong(0)));
                dists.put(facet, values);
            }
        }
        return new MeiliClient.SearchPage(results, dists, root.path("processingTimeMs").asLong(-1));
    }}
