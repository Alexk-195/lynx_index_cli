// @file_purpose Pure static JSON body/filter builders for Meilisearch requests (settings, search, delete, documents)
// @keywords Meilisearch JSON body builder settings search delete filter documents snippet partition path IN ranking sortable filterable offset paging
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

/** Internal helper of {@link MeiliClient}: stateless builders, unit-testable without a server. */
final class MeiliBodies {
    private MeiliBodies() {}

    private static final ObjectMapper MAPPER = MeiliHttp.MAPPER;

    /**
     * True if the given settings payload already matches what {@link #buildSettingsJson} writes.
     * Order matters for searchableAttributes and rankingRules (both are ranking-relevant);
     * Meilisearch may reorder the filterable/sortable sets, so those are compared as sets.
     */
    static boolean settingsMatch(JsonNode live) throws IOException {
        JsonNode want = MAPPER.readTree(buildSettingsJson());
        for (String key : List.of("searchableAttributes", "rankingRules")) {
            if (!stringList(live.path(key)).equals(stringList(want.path(key)))) return false;
        }
        for (String key : List.of("filterableAttributes", "sortableAttributes")) {
            if (!new java.util.HashSet<>(stringList(live.path(key)))
                    .equals(new java.util.HashSet<>(stringList(want.path(key))))) return false;
        }
        return true;
    }

    private static List<String> stringList(JsonNode arr) {
        List<String> out = new ArrayList<>();
        if (arr.isArray()) for (JsonNode n : arr) out.add(n.asText());
        return out;
    }

    /**
     * Builds the Meilisearch search request body as a Jackson ObjectNode.
     * Extracted for unit-testability — callers can inspect the JSON shape without a live server.
     */
    static ObjectNode buildSearchBody(String query, String filter, List<String> sort,
                                             int limit, String matchingStrategy, String distinct) {
        return buildSearchBody(query, filter, sort, limit, 0, matchingStrategy, distinct);
    }

    /** As above, with a paging {@code offset}; the field is omitted for offset 0 (body unchanged). */
    static ObjectNode buildSearchBody(String query, String filter, List<String> sort,
                                             int limit, int offset, String matchingStrategy, String distinct) {
        return buildSearchBody(query, filter, sort, limit, offset, matchingStrategy, distinct, null);
    }

    /**
     * As above, plus {@code facets} (ticket 2590): facet names whose exact distribution over all
     * candidates Meilisearch returns with the hits; null or empty = no {@code facets} field (body unchanged).
     */
    static ObjectNode buildSearchBody(String query, String filter, List<String> sort, int limit, int offset,
                                             String matchingStrategy, String distinct, List<String> facets) {
        ObjectNode body = MAPPER.createObjectNode();
        body.put("q", query != null ? query : "");
        body.put("limit", Math.max(1, Math.min(limit, MeiliClient.MAX_LIMIT)));
        if (offset > 0) body.put("offset", offset);
        body.set("attributesToRetrieve", MAPPER.createArrayNode()
            .add("id").add("source").add("path").add("start_line").add("end_line")
            .add("type").add("content"));
        // Ticket 2330: crop + highlight content so the snippet shows the text around the match.
        // Control characters as highlight tags never occur in code; cropMarker "" avoids an ellipsis.
        body.set("attributesToCrop", MAPPER.createArrayNode().add("content"));
        body.put("cropLength", CROP_LENGTH_WORDS);
        body.put("cropMarker", "");
        body.set("attributesToHighlight", MAPPER.createArrayNode().add("content"));
        body.put("highlightPreTag", HL_PRE);
        body.put("highlightPostTag", HL_POST);
        if (filter != null && !filter.isBlank()) {
            body.put("filter", filter);
        }
        if (sort != null && !sort.isEmpty()) {
            var sortArray = MAPPER.createArrayNode();
            sort.forEach(sortArray::add);
            body.set("sort", sortArray);
        }
        if (matchingStrategy != null && !matchingStrategy.isBlank()) {
            body.put("matchingStrategy", matchingStrategy);
        }
        if (distinct != null && !distinct.isBlank()) {
            body.put("distinct", distinct);
        }
        if (facets != null && !facets.isEmpty()) {
            var arr = MAPPER.createArrayNode();
            facets.forEach(arr::add);
            body.set("facets", arr);
        }
        return body;
    }

    /** Meilisearch crop length in words (an upper bound; Meilisearch has no character-based crop). */
    static final int CROP_LENGTH_WORDS = 50;
    /** Highlight markers: control characters that never occur in code. */
    static final String HL_PRE = "\u0001";
    static final String HL_POST = "\u0002";
    /** Maximum snippet length in characters (also the SNIPPET table column width). */
    static final int SNIPPET_MAX = 250;
    /** Matches closer than this many characters belong to the same cluster. */
    private static final int CLUSTER_GAP = 80;

    /**
     * Extracts a short, single-line snippet from chunk content: the first non-blank line,
     * truncated to {@link #SNIPPET_MAX} characters.
     */
    static String extractSnippet(String content) {
        if (content == null || content.isBlank()) return "";
        for (String line : content.split("\n", -1)) {
            String trimmed = line.stripLeading();
            if (!trimmed.isEmpty()) {
                return trimmed.length() > SNIPPET_MAX ? trimmed.substring(0, SNIPPET_MAX - 3) + "..." : trimmed;
            }
        }
        return "";
    }

    /**
     * Snippet from the cropped/highlighted {@code _formatted.content}: a window of at most
     * {@link #SNIPPET_MAX} characters centred on the first match cluster, markers removed,
     * whitespace collapsed to one line. Falls back to {@link #extractSnippet(String)} of
     * {@code content} when {@code formatted} is null or holds no marker.
     */
    static String extractSnippet(String content, String formatted) {
        if (formatted == null || formatted.indexOf(HL_PRE) < 0) return extractSnippet(content);
        StringBuilder clean = new StringBuilder(formatted.length());
        List<int[]> matches = new ArrayList<>();
        int open = -1;
        for (int i = 0; i < formatted.length(); i++) {
            char c = formatted.charAt(i);
            if (c == '\u0001') open = clean.length();
            else if (c == '\u0002') { if (open >= 0) matches.add(new int[] {open, clean.length()}); open = -1; }
            else clean.append(c);
        }
        if (matches.isEmpty()) return extractSnippet(content);
        int from = matches.get(0)[0];
        int to = matches.get(0)[1];
        for (int k = 1; k < matches.size(); k++) {
            int[] m = matches.get(k);
            if (m[0] - to > CLUSTER_GAP) break;
            to = m[1];
        }
        int len = clean.length();
        int start = Math.max(0, (from + to) / 2 - SNIPPET_MAX / 2);
        int end = Math.min(len, start + SNIPPET_MAX);
        start = Math.max(0, end - SNIPPET_MAX);
        String oneLine = clean.substring(start, end).replaceAll("\\s+", " ").strip();
        if (oneLine.isEmpty()) return extractSnippet(content);
        return oneLine;
    }

    /**
     * Serializes a list of document maps to a JSON array string.
     */
    static String buildDocumentsJson(List<Map<String, Object>> docs)
            throws IOException {
        return MAPPER.writeValueAsString(docs);
    }

    /**
     * Builds the Meilisearch settings JSON body for the schema in docs/search_index.md.
     */
    static String buildSettingsJson() throws IOException {
        ObjectNode settings = MAPPER.createObjectNode();

        // Searchable: content first (highest weight in attribute-based ranking)
        settings.set("searchableAttributes", MAPPER.createArrayNode()
            .add("content").add("filename").add("path"));

        // Filterable: facets + numeric/date fields (docs/search_index.md, DESIGN.md §6)
        settings.set("filterableAttributes", MAPPER.createArrayNode()
            .add("type").add("source").add("path").add("ext").add("filename")
            .add("path_depth").add("start_line").add("mtime").add("size_bytes").add("line_count")
            .add("version_num"));

        // Sortable: numeric tiebreakers per DESIGN.md §7 + version_num for range-sort queries
        settings.set("sortableAttributes", MAPPER.createArrayNode()
            .add("path_depth").add("start_line").add("mtime").add("size_bytes").add("line_count")
            .add("version_num"));

        // Ranking rules: defaults + content-agnostic tiebreakers (DESIGN.md §7)
        settings.set("rankingRules", MAPPER.createArrayNode()
            .add("words").add("typo").add("proximity").add("attribute").add("sort").add("exactness")
            .add("path_depth:asc").add("start_line:asc"));

        // No stopWords: ticket 1310 found that the only stop-word set that moved the
        // 40-pair eval (buddy/paravirtualized/watermarks/delivery/managing) was the
        // descriptive vocabulary of the golden QUERIES — overfitting that drops
        // meaningful technical tokens from both queries and documents and degrades
        // real search. Reverted; see 1310 result (keyword ranking near its ceiling).

        // distinctAttribute omitted for now; an earlier draft listed "path" but one-result-per-file
        // filtering is better done via per-query distinct than global setting
        // (global distinct can suppress useful multi-chunk hits from the same file).

        return MAPPER.writeValueAsString(settings);
    }

    /**
     * Builds the JSON body for a filter-based document deletion request.
     */
    static String buildDeleteByFilterBody(String filter) throws IOException {
        ObjectNode body = MAPPER.createObjectNode();
        body.put("filter", filter);
        return MAPPER.writeValueAsString(body);
    }

    /** Serializes document ids for {@code POST /documents/delete-batch}. */
    static String buildDeleteByIdsBody(List<Long> ids) throws IOException {
        return MAPPER.writeValueAsString(ids);
    }

    /**
     * Builds {@code path IN ["a", "b", ...]} for a batch of node paths, so one delete task
     * covers many paths instead of one task (and one round trip) per path.
     * Returns null for an empty list.
     */
    static String buildPathInFilter(List<String> paths) {
        if (paths.isEmpty()) return null;
        StringBuilder sb = new StringBuilder("path IN [");
        for (int i = 0; i < paths.size(); i++) {
            if (i > 0) sb.append(", ");
            sb.append('"').append(paths.get(i).replace("\\", "\\\\").replace("\"", "\\\"")).append('"');
        }
        return sb.append(']').toString();
    }

    /**
     * Splits a list into contiguous sublists of at most {@code size} elements.
     */
    static <T> List<List<T>> partition(List<T> list, int size) {
        List<List<T>> result = new ArrayList<>();
        for (int i = 0; i < list.size(); i += size) {
            result.add(list.subList(i, Math.min(i + size, list.size())));
        }
        return result;
    }}
