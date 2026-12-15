// @file_purpose Meilisearch counts and facet distributions for MeiliClient: document totals, per-source counts, queryFacets
// @keywords Meilisearch stats countDocuments facetDistribution facetCountsBySource countDocumentsForSource queryFacets exact count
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
final class MeiliStats {
    private static final ObjectMapper MAPPER = MeiliHttp.MAPPER;
    private final MeiliHttp http;

    MeiliStats(MeiliHttp http) { this.http = http; }

    /**
     * Returns the total number of documents in the index.
     */
    long countDocuments(String indexName) throws IOException, InterruptedException {
        HttpRequest req = http.requestBuilder("/indexes/" + indexName + "/stats").GET().build();
        HttpResponse<String> resp = http.send(req);
        if (resp.statusCode() != 200) {
            throw new IOException("Failed to get stats for '" + indexName + "': "
                + resp.statusCode() + " — " + resp.body());
        }
        JsonNode node = http.json(resp);
        return node.has("numberOfDocuments") ? node.get("numberOfDocuments").asLong() : 0;
    }

    /** Instance-wide LMDB sizes from {@code GET /stats}: file size on disk and the part actually used. */
    MeiliClient.DiskSize diskSize() throws IOException, InterruptedException {
        HttpRequest req = http.requestBuilder("/stats").GET().build();
        HttpResponse<String> resp = http.send(req);
        if (resp.statusCode() != 200) {
            throw new IOException("Failed to get Meilisearch stats: " + resp.statusCode() + " — " + resp.body());
        }
        JsonNode node = http.json(resp);
        return new MeiliClient.DiskSize(node.path("databaseSize").asLong(0), node.path("usedDatabaseSize").asLong(0));
    }

    /**
     * Returns the exact document count per source using Meilisearch facetDistribution.
     * Issues a {@code {q:"", facets:["source"], limit:0}} search and reads the
     * {@code facetDistribution.source} map — never uses estimatedTotalHits (capped at 1000).
     *
     * @return map from source name → exact doc count; empty map if no documents or index absent
     */
    Map<String, Long> facetCountsBySource(String indexName)
            throws IOException, InterruptedException {
        ObjectNode body = MAPPER.createObjectNode();
        body.put("q", "");
        body.put("limit", 0);
        body.set("facets", MAPPER.createArrayNode().add("source"));

        HttpRequest req = http.requestBuilder("/indexes/" + indexName + "/search")
            .POST(HttpRequest.BodyPublishers.ofString(MAPPER.writeValueAsString(body)))
            .build();
        HttpResponse<String> resp = http.send(req);
        if (resp.statusCode() != 200) {
            throw new IOException("facetCountsBySource failed on '" + indexName + "': "
                + resp.statusCode() + " — " + resp.body());
        }
        JsonNode root = http.json(resp);
        JsonNode dist = root.path("facetDistribution").path("source");
        Map<String, Long> result = new LinkedHashMap<>();
        if (dist.isObject()) {
            dist.fieldNames().forEachRemaining(key -> result.put(key, dist.get(key).asLong(0)));
        }
        return result;
    }

    /**
     * Returns the exact number of documents belonging to one source, via a filtered facet query.
     * Unlike {@link MeiliClient#facetCountsBySource} this is not subject to the index-wide
     * {@code maxValuesPerFacet} cap, so it stays correct with any number of sources.
     */
    long countDocumentsForSource(String indexName, String source)
            throws IOException, InterruptedException {
        String filter = "source = " + SearchFilters.quote(source);
        return queryFacets(indexName, "", filter, List.of("source")).total();
    }

    /**
     * Runs a search that returns only facet distributions (no hits) for the given query/filter.
     * facetDistribution counts are exact (not capped like estimatedTotalHits), so this gives a
     * token-cheap, precise breakdown of matches by each requested facet (e.g. source, type, ext).
     */
    MeiliClient.FacetResult queryFacets(String indexName, String query, String filter, List<String> facets)
            throws IOException, InterruptedException {
        return queryFacets(indexName, query, filter, facets, null);
    }

    /** As above with a {@code matchingStrategy} (null = Meili default {@code last}, field omitted). */
    MeiliClient.FacetResult queryFacets(String indexName, String query, String filter, List<String> facets,
                                        String matchingStrategy) throws IOException, InterruptedException {
        ObjectNode body = MAPPER.createObjectNode();
        body.put("q", query != null ? query : "");
        body.put("limit", 0);
        var arr = MAPPER.createArrayNode();
        for (String f : facets) arr.add(f);
        body.set("facets", arr);
        if (filter != null && !filter.isBlank()) body.put("filter", filter);
        if (matchingStrategy != null && !matchingStrategy.isBlank()) body.put("matchingStrategy", matchingStrategy);

        HttpRequest req = http.requestBuilder("/indexes/" + indexName + "/search")
            .POST(HttpRequest.BodyPublishers.ofString(MAPPER.writeValueAsString(body)))
            .build();
        HttpResponse<String> resp = http.send(req);
        if (resp.statusCode() != 200) {
            throw new IOException("queryFacets failed on '" + indexName + "': "
                + resp.statusCode() + " — " + resp.body());
        }
        JsonNode root = http.json(resp);
        JsonNode dist = root.path("facetDistribution");
        Map<String, Map<String, Long>> result = new LinkedHashMap<>();
        for (String facet : facets) {
            JsonNode fnode = dist.path(facet);
            Map<String, Long> values = new LinkedHashMap<>();
            if (fnode.isObject()) {
                fnode.fieldNames().forEachRemaining(k -> values.put(k, fnode.get(k).asLong(0)));
            }
            result.put(facet, values);
        }
        return new MeiliClient.FacetResult(result);
    }}
