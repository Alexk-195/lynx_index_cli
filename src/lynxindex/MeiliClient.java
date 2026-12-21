// @file_purpose Thin HTTP client facade for Meilisearch: index config, document push, filter-delete, search. See docs/search_index.md.
// @keywords meilisearch HTTP client facade search index settings facet waitForTasks addOrUpdateDocuments deleteDocumentsByFilter offset paging
package lynxindex;

import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.util.List;
import java.util.Map;

/**
 * Thin client for Meilisearch v1.x REST API.
 * Uses Java's built-in {@code java.net.http.HttpClient} and Jackson (already on classpath from external/jackson).
 *
 * <p>The master key is accepted via constructor — callers are responsible for reading it from
 * an env var (see {@link LynxIndexConfiguration#meili_master_key_env_name}). Never stored in source.
 *
 * <p>This class is the public facade; the work lives in package-private helpers:
 * {@link MeiliHttp} (transport), {@link MeiliTasks} (task polling), {@link MeiliIndexAdmin}
 * (index/settings), {@link MeiliDocuments} (document writes), {@link MeiliStats} (counts/facets),
 * {@link MeiliSearch} (search) and {@link MeiliBodies} (static body builders).
 */
public class MeiliClient {

    /**
     * Start value of {@link #POLL_INTERVAL_MS}: 500 ms, or the system property {@code lynx.meili_poll_ms} (the test runs of
     * run.sh set a short one, ticket 3360; a local Meilisearch finishes a small task in a few milliseconds).
     */
    public static final long DEFAULT_POLL_INTERVAL_MS = Long.getLong("lynx.meili_poll_ms", 500L);

    /** Polling interval when waiting for an async Meilisearch task to complete. Public to allow test speed-ups. */
    public static long POLL_INTERVAL_MS = DEFAULT_POLL_INTERVAL_MS;

    private final MeiliHttp http;
    private final MeiliTasks tasks;
    private final MeiliIndexAdmin admin;
    private final MeiliDocuments documents;
    private final MeiliStats stats;
    private final MeiliSearch searcher;

    /** One ranked hit returned by {@link #search}. */
    public record SearchHit(long id, String source, String path, int startLine, int endLine,
                            String type, String snippet, String content, int matchedChunks) {
        /** Un-collapsed hit: matchedChunks = 1. */
        public SearchHit(long id, String source, String path, int startLine, int endLine,
                         String type, String snippet, String content) {
            this(id, source, path, startLine, endLine, type, snippet, content, 1);
        }
        /** Copy with the given matched-chunk count (used when collapsing per file). */
        public SearchHit withMatchedChunks(int n) {
            return new SearchHit(id, source, path, startLine, endLine, type, snippet, content, n);
        }
    }

    /**
     * Hits of one search request plus the facet distributions requested with it (null when none were
     * requested; ticket 2590) and Meilisearch's {@code processingTimeMs} (-1 if absent).
     */
    public record SearchPage(List<SearchHit> hits, Map<String, Map<String, Long>> facets, long processingTimeMs) {}

    /** Hard upper bound for one Meilisearch request's limit (Meili default maxTotalHits is 1000). */
    public static final int MAX_LIMIT = 1000;

    /** Result of a facet-count query: exact per-facet value distributions for a search. */
    public record FacetResult(Map<String, Map<String, Long>> distributions) {
        /**
         * Total matching documents, derived by summing any one facet's distribution
         * (every doc has exactly one value per facet, so each facet sums to the total).
         * Returns 0 if no facets were returned.
         */
        public long total() {
            for (Map<String, Long> dist : distributions.values()) {
                long sum = 0;
                for (Long v : dist.values()) sum += v;
                return sum;
            }
            return 0;
        }
    }

    /**
     * Abstraction over a single task-status HTTP fetch, used to make {@link #awaitTerminal}
     * unit-testable without a live Meilisearch instance.
     */
    @FunctionalInterface
    public interface TaskStatusFetcher {
        /**
         * Returns the Meilisearch task status string (e.g. "enqueued", "processing", "succeeded").
         * Throws {@link IOException} if the task has failed, was canceled, or the request failed —
         * so callers only see non-error terminal statuses in the return value.
         */
        String fetch(long taskUid) throws IOException, InterruptedException;
    }

    /**
     * Called once per poll with the awaited tasks that are still open, so a caller can report
     * what has landed. The uids are passed (rather than just a count) because which tasks are
     * done is what lets a caller translate progress into its own units, e.g. documents.
     */
    public interface PendingListener {
        void onPending(List<Long> pendingUids, int total);
    }

    /** Default number of documents per HTTP call when pushing documents. */
    public static final int DEFAULT_BATCH_SIZE = 1000;

    public MeiliClient(String host, String masterKey) {
        this(new MeiliHttp(host, masterKey));
    }

    /** As above with a per-request timeout (default 10 s). */
    public MeiliClient(String host, String masterKey, java.time.Duration requestTimeout) {
        this(new MeiliHttp(host, masterKey, requestTimeout));
    }

    private MeiliClient(MeiliHttp http) {
        this.http = http;
        this.tasks = new MeiliTasks(http);
        this.admin = new MeiliIndexAdmin(http, tasks);
        this.documents = new MeiliDocuments(http);
        this.stats = new MeiliStats(http);
        this.searcher = new MeiliSearch(http);
    }

    /** Builds a client from the configuration: host from {@code meili_host}, key from the env var named in {@code meili_master_key_env_name} ("None" = no key). */
    public static MeiliClient fromConfig(LynxIndexConfiguration config) {
        String keyEnvName = config.meili_master_key_env_name;
        String key = ConfigValues.isUnset(keyEnvName) ? null : System.getenv(keyEnvName);
        return new MeiliClient(config.meili_host, key);
    }

    private static final java.util.concurrent.ConcurrentHashMap<String, MeiliClient> SHARED =
        new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * Process-wide client per (host, key): keeps one {@code HttpClient} (thread-safe, keep-alive connection)
     * for all searches instead of a new client and connection per call. A changed host or key env value
     * yields another entry, so config changes still apply.
     */
    public static MeiliClient shared(LynxIndexConfiguration config) {
        String keyEnvName = config.meili_master_key_env_name;
        String key = ConfigValues.isUnset(keyEnvName) ? null : System.getenv(keyEnvName);
        return SHARED.computeIfAbsent(config.meili_host + "\u0000" + key, k -> new MeiliClient(config.meili_host, key));
    }

    // ---- Health / connectivity ----

    /** True if Meilisearch is reachable at the configured host; never throws. */
    public boolean isReachable() { return http.isReachable(); }

    /** {@link #isReachable()} with a hard overall time limit; never throws. */
    public boolean isReachable(java.time.Duration timeout) { return http.isReachable(timeout); }

    /** True if an authenticated request succeeds (GET /version); false on connection or auth failure. */
    public boolean canAuthenticate() { return http.canAuthenticate(); }

    // ---- Index management ----

    /** Creates the index if missing and applies the settings in docs/search_index.md. Idempotent. */
    public void ensureIndexWithSettings(String indexName) throws IOException, InterruptedException {
        admin.ensureIndexWithSettings(indexName);
    }

    /** True if the index already exists (single cheap GET, no task enqueued). */
    public boolean indexExists(String indexName) throws IOException, InterruptedException {
        return admin.indexExists(indexName);
    }

    /**
     * Makes sure the index exists and carries the settings in docs/search_index.md, doing nothing when it already
     * does. Returns true if the index was created or its settings were rewritten.
     */
    public boolean ensureIndexWithSettingsIfNeeded(String indexName)
            throws IOException, InterruptedException {
        return admin.ensureIndexWithSettingsIfNeeded(indexName);
    }

    /** Deletes the index entirely. Used in tests for cleanup. */
    public void deleteIndex(String indexName) throws IOException, InterruptedException {
        admin.deleteIndex(indexName);
    }

    // ---- Document operations ----

    /** Adds or replaces documents in batches of {@link #DEFAULT_BATCH_SIZE}; returns the last task UID. */
    public long addOrUpdateDocuments(String indexName, List<Map<String, Object>> docs)
            throws IOException, InterruptedException {
        return documents.addOrUpdateDocuments(indexName, docs, DEFAULT_BATCH_SIZE);
    }

    /**
     * Adds or replaces documents in batches of {@code batchSize}.
     * Returns the task UID of the last batch (the one to wait on for completion).
     */
    public long addOrUpdateDocuments(String indexName, List<Map<String, Object>> docs, int batchSize)
            throws IOException, InterruptedException {
        return documents.addOrUpdateDocuments(indexName, docs, batchSize);
    }

    /** Deletes documents matching a Meilisearch filter expression; returns the task UID. */
    public long deleteDocumentsByFilter(String indexName, String filter)
            throws IOException, InterruptedException {
        return documents.deleteDocumentsByFilter(indexName, filter);
    }

    /** Deletes documents by primary key; returns the task UID, or -1 when {@code ids} is empty. */
    public long deleteDocumentsByIds(String indexName, List<Long> ids)
            throws IOException, InterruptedException {
        return documents.deleteDocumentsByIds(indexName, ids);
    }

    // ---- Counts / facets ----

    /** Total number of documents in the index. */
    public long countDocuments(String indexName) throws IOException, InterruptedException {
        return stats.countDocuments(indexName);
    }

    /** Result of {@link #compactIndex}: task uid and the pre/post sizes Meilisearch reports (human-readable, e.g. "72 KiB"). */
    public record CompactResult(long taskUid, String preSize, String postSize) {}

    /** Meilisearch database size in bytes: {@code file} on disk, {@code used} by live data (the rest is reclaimable by compaction). */
    public record DiskSize(long file, long used) {}

    /** Compacts the index and waits for the task; see {@link MeiliIndexAdmin#compactIndex}. */
    public CompactResult compactIndex(String indexName) throws IOException, InterruptedException {
        return admin.compactIndex(indexName);
    }

    /** File size and used size of the Meilisearch database (instance-wide, {@code GET /stats}). */
    public DiskSize diskSize() throws IOException, InterruptedException {
        return stats.diskSize();
    }

    /** Exact document count per source (facetDistribution); empty map if none. */
    public Map<String, Long> facetCountsBySource(String indexName)
            throws IOException, InterruptedException {
        return stats.facetCountsBySource(indexName);
    }

    /** Exact number of documents belonging to one source, via a filtered facet query. */
    public long countDocumentsForSource(String indexName, String source)
            throws IOException, InterruptedException {
        return stats.countDocumentsForSource(indexName, source);
    }

    /** Facet-only search (no hits): exact distributions for the requested facets. */
    public FacetResult queryFacets(String indexName, String query, String filter, List<String> facets)
            throws IOException, InterruptedException {
        return stats.queryFacets(indexName, query, filter, facets);
    }

    /**
     * As above with a Meilisearch {@code matchingStrategy} (null = Meili default {@code last}). The count tool
     * passes {@code "frequency"} so its candidate set equals that of search (ticket 2590).
     */
    public FacetResult queryFacets(String indexName, String query, String filter, List<String> facets,
                                   String matchingStrategy) throws IOException, InterruptedException {
        return stats.queryFacets(indexName, query, filter, facets, matchingStrategy);
    }

    /** Number of tasks in enqueued or processing state for the given index. */
    public int countPendingTasks(String indexName) throws IOException, InterruptedException {
        return tasks.countPendingTasks(indexName);
    }

    /**
     * Polls until no tasks remain enqueued/processing for the index, or the timeout elapses.
     *
     * @param timeoutMs total budget in milliseconds; 0 = wait indefinitely
     */
    public void drainTaskQueue(String indexName, long timeoutMs)
            throws IOException, InterruptedException {
        tasks.drainTaskQueue(indexName, timeoutMs);
    }

    // ---- Search ----

    /** Keyword search; {@code limit} 1-1000; most relevant hit first. */
    public List<SearchHit> search(String indexName, String query, String filter, int limit)
            throws IOException, InterruptedException {
        return search(indexName, query, filter, null, limit, null, null);
    }

    /** Keyword search with optional sort expressions (null/empty = relevance ranking). */
    public List<SearchHit> search(String indexName, String query, String filter,
                                  List<String> sort, int limit)
            throws IOException, InterruptedException {
        return search(indexName, query, filter, sort, limit, null, null);
    }

    /**
     * Keyword search with full query options.
     *
     * @param matchingStrategy {@code "frequency"}, {@code "all"} or {@code "last"} (Meili default); null = default
     * @param distinct         attribute for per-query deduplication, e.g. {@code "path"}; null = none
     */
    public List<SearchHit> search(String indexName, String query, String filter,
                                  List<String> sort, int limit,
                                  String matchingStrategy, String distinct)
            throws IOException, InterruptedException {
        return searcher.search(indexName, query, filter, sort, limit, matchingStrategy, distinct);
    }

    /** Paged keyword search: as above, skipping the first {@code offset} hits. */
    public List<SearchHit> search(String indexName, String query, String filter,
                                  List<String> sort, int limit, int offset,
                                  String matchingStrategy, String distinct)
            throws IOException, InterruptedException {
        return searcher.search(indexName, query, filter, sort, limit, offset, matchingStrategy, distinct);
    }

    /**
     * One search request that also returns the exact facet distributions over all candidates (query plus
     * filter) for {@code facets}; null or empty {@code facets} sends the same body as {@link #search}.
     */
    public SearchPage searchPage(String indexName, String query, String filter, List<String> sort, int limit,
                                 String matchingStrategy, List<String> facets)
            throws IOException, InterruptedException {
        return searcher.searchPage(indexName, query, filter, sort, limit, 0, matchingStrategy, null, facets);
    }

    // ---- Task polling ----

    /**
     * Polling loop core: polls {@code fetcher} until it returns {@code "succeeded"} or throws;
     * {@code timeoutMs <= 0} polls indefinitely.
     */
    public static void awaitTerminal(long taskUid, long timeoutMs, TaskStatusFetcher fetcher)
            throws IOException, InterruptedException {
        MeiliTasks.awaitTerminal(taskUid, timeoutMs, fetcher);
    }

    /** Blocks until the task reaches a terminal state or {@code timeoutMs} elapses. */
    public void waitForTask(long taskUid, long timeoutMs) throws IOException, InterruptedException {
        tasks.waitForTask(taskUid, timeoutMs);
    }

    /**
     * Blocks until every given task has left enqueued/processing, then reports any that failed
     * or were canceled. Enqueue everything first, then wait once here.
     *
     * @param timeoutMs total budget for the wait; 0 = wait indefinitely
     */
    public void waitForTasks(List<Long> taskUids, long timeoutMs)
            throws IOException, InterruptedException {
        tasks.waitForTasks(taskUids, timeoutMs, null);
    }

    /** As {@link #waitForTasks(List, long)}, reporting still-open tasks to {@code listener} on every poll. */
    public void waitForTasks(List<Long> taskUids, long timeoutMs, PendingListener listener)
            throws IOException, InterruptedException {
        tasks.waitForTasks(taskUids, timeoutMs, listener);
    }

    /** Applies config {@code meili_task_timeout_minutes} to every task wait of this process. */
    public static void configureTaskTimeout(long minutes) { MeiliTasks.configureWaitLimit(minutes); }

    /** Blocks until the task reaches a terminal state, bounded by the configured task timeout (large pushes). */
    public void waitForTaskNoTimeout(long taskUid) throws IOException, InterruptedException {
        tasks.waitForTaskNoTimeout(taskUid);
    }

    // ---- Static helpers (see MeiliBodies) ----

    /** Builds the search request body (unit-testable without a server). */
    public static ObjectNode buildSearchBody(String query, String filter, List<String> sort,
                                             int limit, String matchingStrategy, String distinct) {
        return MeiliBodies.buildSearchBody(query, filter, sort, limit, matchingStrategy, distinct);
    }

    /** As above with a {@code facets} list (null/empty = no facets field). */
    public static ObjectNode buildSearchBody(String query, String filter, List<String> sort, int limit,
                                             String matchingStrategy, String distinct, List<String> facets) {
        return MeiliBodies.buildSearchBody(query, filter, sort, limit, 0, matchingStrategy, distinct, facets);
    }

    /** First non-blank line of chunk content, truncated to 250 characters. */
    public static String extractSnippet(String content) { return MeiliBodies.extractSnippet(content); }

    /** Match-centred snippet from Meilisearch's {@code _formatted.content} (ticket 2330); first-line fallback. */
    public static String extractSnippet(String content, String formatted) {
        return MeiliBodies.extractSnippet(content, formatted);
    }

    /** Serializes a list of document maps to a JSON array string. */
    public static String buildDocumentsJson(List<Map<String, Object>> docs) throws IOException {
        return MeiliBodies.buildDocumentsJson(docs);
    }

    /** Builds the Meilisearch settings JSON body for the schema in docs/search_index.md. */
    public static String buildSettingsJson() throws IOException { return MeiliBodies.buildSettingsJson(); }

    /** Builds the JSON body for a filter-based document deletion request. */
    public static String buildDeleteByFilterBody(String filter) throws IOException {
        return MeiliBodies.buildDeleteByFilterBody(filter);
    }

    /** Serializes document ids for {@code POST /documents/delete-batch}. */
    public static String buildDeleteByIdsBody(List<Long> ids) throws IOException {
        return MeiliBodies.buildDeleteByIdsBody(ids);
    }

    /** Builds {@code path IN ["a", "b", ...]} for a batch of node paths; null for an empty list. */
    public static String buildPathInFilter(List<String> paths) { return MeiliBodies.buildPathInFilter(paths); }

    /** Splits a list into contiguous sublists of at most {@code size} elements. */
    public static <T> List<List<T>> partition(List<T> list, int size) { return MeiliBodies.partition(list, size); }
}
