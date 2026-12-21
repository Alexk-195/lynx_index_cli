// @file_purpose Implementation of command for hotword "search"
// @keywords search query full-text ranked typo-tolerance Meilisearch collapse
// Partially generated from commands/groups/*.def and commands/commands.jtl.
// To change hotword/description/parameters: edit commands/groups/*.def and regenerate with: ./run.sh generate
// To change command behavior: edit ONLY the manual sections in this file, which are marked with "//--jtl--"

package lynxindex.commands;
import lynxindex.*;

//--jtl--imports--begin--*
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
//--jtl--imports--end--*

public class SearchCommand extends Command {

    // Argument declarations (generated) 
    private final StringArg query = new StringArg("query", true, null, "Full-text search query (typo tolerance on)");
    private final StringArg source = new StringArg("source", false, null, "Filter by source/project name — single string \"linux\", comma-separated \"linux,myrepo\", or JSON array [\"linux\",\"myrepo\"]");
    private final StringArg type = new StringArg("type", false, null, "Filter by content type: code|docs|book|example (omit = all types)");
    private final StringArg ext = new StringArg("ext", false, null, "Filter by file extension (e.g. .c or .py)");
    private final StringArg date_after = new StringArg("date_after", false, null, "Filter: modified on or after this date (ISO 8601 e.g. 2024-01-01 or Unix epoch seconds)");
    private final StringArg date_before = new StringArg("date_before", false, null, "Filter: modified on or before this date (ISO 8601 or Unix epoch seconds)");
    private final StringArg sort = new StringArg("sort", false, null, "Sort field:asc or field:desc; valid fields: mtime, size_bytes, line_count, version_num, path_depth, start_line (e.g. sort=mtime:desc)");
    private final IntegerArg limit = new IntegerArg("limit", false, 20, "Maximum number of final results: files if collapse=true, chunks if collapse=false (default 20)");
    private final IntegerArg max_chunks = new IntegerArg("max_chunks", false, 100, "Chunks fetched from the index before collapsing to files (default 100, max 1000, must be >= limit); ignored when collapse=false. matched_chunks counts chunks within this window");
    private final BooleanArg collapse = new BooleanArg("collapse", false, true, "Collapse results to one (top-ranked) hit per file (default true; pass false for every matching chunk)");
    private final StringArg include_files = new StringArg("include_files", false, null, "Keep only files whose name matches at least one of these globs — string, comma-separated or JSON array; * = any run of characters (also /), ? = one character, no / = filename, with / = whole path (leading directories may be omitted); case-insensitive; combines with the other filters by AND");
    private final StringArg exclude_files = new StringArg("exclude_files", false, null, "Drop files whose name matches any of these globs (same dialect and input forms as include_files); exclude wins over include");
    private final BooleanArg case_sensitive_files = new BooleanArg("case_sensitive_files", false, false, "Match include_files/exclude_files case-sensitively (default false); content matching stays case-insensitive — use search_regex for case-sensitive content search");
    private final BooleanArg facets = new BooleanArg("facets", false, true, "Add a line with the matching chunks per source and ext over ALL matches, not only the listed ones (default true; false = no line); act on it with source= or ext=; also the counts without the filters on a weak scoped result (under 3 files)");

    public SearchCommand() {
        super("search", "Full-text search over indexed content; returns ranked hits with chunk UID (C-...), file UID (F-..., column FILE_UID), project-prefixed path (e.g. linux/fs/read_file.c), line range and, for parsed code files, the enclosing element (IN column) for drill-down via read_file_lines");
        args.setTextArgument(query);
        args.addFlag(source);
        args.addFlag(type);
        args.addFlag(ext);
        args.addFlag(date_after);
        args.addFlag(date_before);
        args.addFlag(sort);
        args.addFlag(limit);
        args.addFlag(max_chunks);
        args.addFlag(collapse);
        args.addFlag(include_files);
        args.addFlag(exclude_files);
        args.addFlag(case_sensitive_files);
        args.addFlag(facets);
    }

    /**
     * User-editable command body. The Arg<T> fields above are populated by
     * the base-class dispatcher before this method is called; read values
     * via {@code <name>.get()}.
     */
    @Override
    protected void executeImpl(LynxIndexCLI cli) {
//--jtl--execute--begin--*
        ConsoleOutput console = cli.getConsole();
        LynxIndexConfiguration config = cli.getConfig();

        String queryStr   = this.query.get();
        String sourceName = this.source.get();
        String typeName   = this.type.get();
        String extName    = this.ext.get();
        int limitVal      = this.limit.get() != null ? this.limit.get() : 20;
        boolean collapseVal = Boolean.TRUE.equals(this.collapse.get());
        int maxChunksVal  = this.max_chunks.get() != null ? this.max_chunks.get() : DEFAULT_MAX_CHUNKS;

        try {
            validateLimits(limitVal, maxChunksVal, collapseVal);
        } catch (IllegalArgumentException e) {
            console.printError(e.getMessage()); return;
        }

        try {
            String srcErr = Projects.checkSources(sourceName);
            if (srcErr != null) { console.printError(srcErr); return; }
        } catch (java.sql.SQLException e) {
            console.printError("Database error: " + e.getMessage()); return;
        }

        String filter;
        SearchFileFilter fileFilter;
        try {
            filter = resolveFilter(sourceName, typeName, extName,
                this.date_after.get(), this.date_before.get());
            fileFilter = SearchFileFilter.parse(this.include_files.get(), this.exclude_files.get(),
                Boolean.TRUE.equals(this.case_sensitive_files.get()));
        } catch (IllegalArgumentException e) {
            console.printError(e.getMessage()); return;
        }
        if (fileFilter != null) {
            filter = fileFilter.mergeFilter(filter, SearchFileFilter.sourcesInScope(sourceName));
        }

        List<String> sortList = List.of();
        String sortArg = this.sort.get();
        if (sortArg != null && !sortArg.isBlank()) {
            try { sortList = buildSort(sortArg); }
            catch (IllegalArgumentException e) {
                console.printError("--sort: " + e.getMessage()); return;
            }
        }

        List<MeiliClient.SearchHit> hits;
        String fileFooter = null;
        String facetLine = null;
        String weakLine = null;
        FileTotal moreFiles = null;
        try {
            if (fileFilter == null) {
                // Ticket 2590: the facet counts come with the same (first) request; no facets with globs,
                // because the globs are checked in Java and Meili's counts would disagree with the hits.
                boolean withFacets = !Boolean.FALSE.equals(this.facets.get());
                Counted counted = runSearchCounted(config, queryStr, filter, sortList, limitVal,
                    maxChunksVal, collapseVal, withFacets ? FACETS : null);
                MeiliClient.SearchPage page = counted.page();
                moreFiles = counted.more();
                hits = page.hits();
                if (!hits.isEmpty()) facetLine = facetLine(page.facets(), sourceName, extName);
            } else {
                int scanCap = collapseVal ? maxChunksVal : Math.max(maxChunksVal, limitVal);
                Filtered r = runSearchFiltered(config, queryStr, filter, sortList, limitVal, scanCap,
                    collapseVal, fileFilter);
                hits = r.hits();
                fileFooter = r.footer();
                moreFiles = r.more();
            }
            // Ticket 2580: a weak result of a scoped search gets one extra request without the filters.
            if (isWeak(hits, limitVal) && !Boolean.FALSE.equals(this.facets.get())) {
                String scope = scopeText(sourceName, typeName, extName, this.date_after.get(),
                    this.date_before.get(), fileFilter != null);
                if (scope != null) {
                    MeiliClient.SearchPage all = runSearchPage(config, queryStr, null, List.of(), 1,
                        1, false, FACETS);
                    weakLine = weakLine(SearchFacetLines.distinctFiles(hits), scope, all.facets(), sourceName, extName);
                }
            }
        } catch (IOException e) {
            console.printError(e.getMessage());
            return;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            console.printError("Search interrupted.");
            return;
        }

        if (hits.isEmpty()) {
            console.printInfo("No results for: " + queryStr + (fileFooter == null ? "" : "\n" + fileFooter)
                + (weakLine == null ? "" : "\n" + weakLine));
            return;
        }

        // The weak line replaces the facet line: with so few hits the unfiltered counts are what helps.
        printResults(console, hits, collapseVal, fileFooter, SearchResultFormat.elementLabels(hits),
            fileUids(hits), weakLine != null ? weakLine : facetLine, moreFiles);
//--jtl--execute--end--*
    }

//--jtl--helpers--begin--*
    // Filter/sort/limit helpers live in SearchFilters; thin delegates keep the callers unchanged.
    public static final int DEFAULT_MAX_CHUNKS = SearchFilters.DEFAULT_MAX_CHUNKS;
    public static String resolveFilter(String source, String type, String ext, String dateAfter, String dateBefore) {
        return SearchFilters.resolveFilter(source, type, ext, dateAfter, dateBefore);
    }
    public static void validateLimits(int limit, int maxChunks, boolean collapse) {
        SearchFilters.validateLimits(limit, maxChunks, collapse);
    }
    public static String buildFilter(String source, String type, String ext, Long dateAfter, Long dateBefore) {
        return SearchFilters.buildFilter(source, type, ext, dateAfter, dateBefore);
    }
    public static String buildFilter(String source, String type, String ext) {
        return SearchFilters.buildFilter(source, type, ext);
    }
    public static List<String> parseSources(String source) { return SearchFilters.parseSources(source); }
    public static String buildSourceClause(List<String> sources) { return SearchFilters.buildSourceClause(sources); }
    public static List<String> buildSort(String sortArg) { return SearchFilters.buildSort(sortArg); }
    public static long parseDate(String dateStr) { return SearchFilters.parseDate(dateStr); }
    public static long yearStart(int year) { return SearchFilters.yearStart(year); }
    public static long yearEnd(int year) { return SearchFilters.yearEnd(year); }

    /**
     * Collapses a rule-ordered chunk list to one hit per file: the FIRST chunk of each path (its
     * best-ranked one, identical to Meilisearch distinct=path), in order of first appearance, with
     * matchedChunks = number of chunks of that path in the list. At most {@code limit} files.
     * Do NOT re-sort by score: Meilisearch ranking rules are a lexicographic chain.
     */
    public static List<MeiliClient.SearchHit> collapseByPath(List<MeiliClient.SearchHit> chunks, int limit) {
        java.util.LinkedHashMap<String, MeiliClient.SearchHit> first = new java.util.LinkedHashMap<>();
        java.util.HashMap<String, Integer> counts = new java.util.HashMap<>();
        for (MeiliClient.SearchHit h : chunks) {
            first.putIfAbsent(h.path(), h);
            counts.merge(h.path(), 1, Integer::sum);
        }
        List<MeiliClient.SearchHit> out = new ArrayList<>();
        for (var e : first.entrySet()) {
            if (out.size() >= limit) break;
            out.add(e.getValue().withMatchedChunks(counts.get(e.getKey())));
        }
        return out;
    }

    /**
     * Ticket 3510: how many files the fetched window holds when more than the shown ones; {@code exact} false means a
     * lower bound (the window was full or the scan stopped early, so further files may exist).
     */
    public record FileTotal(int total, boolean exact) {
        /** Result-line text, e.g. {@code 20 of 34 files} or {@code 20 of >=34 files}. */
        public String text(int shown) { return shown + " of " + (exact ? "" : ">=") + total + " files"; }
    }

    /** Number of distinct paths in {@code chunks}. */
    public static int countFiles(List<MeiliClient.SearchHit> chunks) {
        java.util.HashSet<String> paths = new java.util.HashSet<>();
        for (MeiliClient.SearchHit h : chunks) paths.add(h.path());
        return paths.size();
    }

    /** The note for the result line, or null when the window holds no more files than {@code limit}. */
    static FileTotal moreFiles(List<MeiliClient.SearchHit> window, int limit, boolean exact) {
        int total = countFiles(window);
        return total > limit ? new FileTotal(total, exact) : null;
    }

    /** A search page plus the optional "more files than shown" note. */
    public record Counted(MeiliClient.SearchPage page, FileTotal more) {}

    /**
     * Shared keyword-search path; throws IOException with a user-facing message on failure.
     * With collapse, fetches {@code maxChunks} chunks and returns up to {@code limit} files; without
     * collapse, fetches {@code limit} chunks (maxChunks ignored).
     */
    public static List<MeiliClient.SearchHit> runSearch(LynxIndexConfiguration config, String query,
            String filter, List<String> sort, int limit, int maxChunks, boolean collapse)
            throws IOException, InterruptedException {
        return runSearchPage(config, query, filter, sort, limit, maxChunks, collapse, null).hits();
    }

    /** Meilisearch matchingStrategy of search; count uses it too, so both see the same candidates (2590). */
    public static final String MATCHING_STRATEGY = "frequency";

    /** Facets of the facet line (ticket 2590), see {@link SearchFacetLines}. */
    public static final List<String> FACETS = SearchFacetLines.FACETS;

    /**
     * As {@link #runSearch(LynxIndexConfiguration, String, String, List, int, int, boolean)}, but the same
     * (single) Meilisearch request also asks for the distributions of {@code facets} (null = none, body
     * unchanged). The hits of the returned page are already collapsed.
     */
    public static MeiliClient.SearchPage runSearchPage(LynxIndexConfiguration config, String query,
            String filter, List<String> sort, int limit, int maxChunks, boolean collapse, List<String> facets)
            throws IOException, InterruptedException {
        return runSearchCounted(config, query, filter, sort, limit, maxChunks, collapse, facets).page();
    }

    /**
     * As {@link #runSearchPage}, plus (collapse only) the number of files of the fetched window when it exceeds
     * {@code limit}: exact while the window is not full ({@code maxChunks} chunks), else a lower bound.
     */
    public static Counted runSearchCounted(LynxIndexConfiguration config, String query,
            String filter, List<String> sort, int limit, int maxChunks, boolean collapse, List<String> facets)
            throws IOException, InterruptedException {
        MeiliClient meili = MeiliClient.shared(config); // one client, no per-search /health probe
        try {
            MeiliClient.SearchPage page = withRetry(() -> meili.searchPage(config.meili_index_name, query, filter, sort,
                collapse ? maxChunks : limit, MATCHING_STRATEGY, facets));
            List<MeiliClient.SearchHit> hits = collapse ? collapseByPath(page.hits(), limit) : page.hits();
            FileTotal more = collapse ? moreFiles(page.hits(), limit, page.hits().size() < maxChunks) : null;
            return new Counted(new MeiliClient.SearchPage(hits, page.facets(), page.processingTimeMs()), more);
        } catch (IOException e) {
            throw searchFailure(config, e, "Search error: ");
        }
    }

    /** One Meilisearch call that may be repeated once ({@link #withRetry}). */
    @FunctionalInterface
    public interface MeiliCall<T> { T call() throws IOException, InterruptedException; }

    /**
     * Runs {@code call}; a transport failure that is neither a refused connection nor a timeout (typically the stale
     * keep-alive connection of the shared client after a Meilisearch restart) is retried once on a fresh connection.
     */
    public static <T> T withRetry(MeiliCall<T> call) throws IOException, InterruptedException {
        try {
            return call.call();
        } catch (IOException e) {
            if (!isRetryable(e)) throw e;
            return call.call();
        }
    }

    /** False for a refused connection (down), a timeout (a frozen server must not double the wait) and an unreadable or failed answer. */
    public static boolean isRetryable(IOException e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof java.net.ConnectException || t instanceof java.net.http.HttpTimeoutException
                    || t instanceof com.fasterxml.jackson.core.JsonProcessingException) return false;
        }
        String m = e.getMessage();
        return m == null || !(m.contains(" failed on '") || m.contains(" returned an unreadable answer "));
    }

    /** The error of a failed Meilisearch call: "not reachable" when the connection was refused, else {@code prefix} plus the message. */
    public static IOException searchFailure(LynxIndexConfiguration config, IOException e, String prefix) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof java.net.ConnectException) {
                return new IOException("Meilisearch is not reachable at " + config.meili_host
                    + ". Start Meilisearch and retry.", e);
            }
        }
        return new IOException(prefix + e.getMessage(), e);
    }

    // Facet line / weak-result text lives in SearchFacetLines; thin delegates keep the callers unchanged.
    public static final int WEAK_FILES = SearchFacetLines.WEAK_FILES;
    public static String facetLine(java.util.Map<String, java.util.Map<String, Long>> dists, String sourceArg,
            String extArg) {
        return SearchFacetLines.facetLine(dists, sourceArg, extArg);
    }
    public static boolean isWeak(List<MeiliClient.SearchHit> hits, int limit) { return SearchFacetLines.isWeak(hits, limit); }
    public static String scopeText(String source, String type, String ext, String dateAfter, String dateBefore,
            boolean globs) {
        return SearchFacetLines.scopeText(source, type, ext, dateAfter, dateBefore, globs);
    }
    public static String weakLine(int files, String scope, java.util.Map<String, java.util.Map<String, Long>> dists,
            String sourceArg, String extArg) {
        return SearchFacetLines.weakLine(files, scope, dists, sourceArg, extArg);
    }

    /** Overload without max_chunks (used when collapse=false). */
    public static List<MeiliClient.SearchHit> runSearch(LynxIndexConfiguration config, String query,
            String filter, List<String> sort, int limit, boolean collapse)
            throws IOException, InterruptedException {
        return runSearch(config, query, filter, sort, limit, Math.max(limit, DEFAULT_MAX_CHUNKS), collapse);
    }

    /** Result of a glob-filtered search: the final hits plus the optional "File filter:" footer. */
    public record Filtered(List<MeiliClient.SearchHit> hits, String footer, FileTotal more) {}

    /**
     * Glob-filtered search (--include_files/--exclude_files): pages through Meilisearch, checks every
     * chunk exactly, then collapses; stops at {@code limit} results or {@code scanCap} scanned chunks.
     * {@code filter} must already contain the pushdown clauses ({@link SearchFileFilter#mergeFilter}).
     */
    public static Filtered runSearchFiltered(LynxIndexConfiguration config, String query, String filter,
            List<String> sort, int limit, int scanCap, boolean collapse, SearchFileFilter ff)
            throws IOException, InterruptedException {
        MeiliClient meili = MeiliClient.shared(config); // one client, no per-search /health probe
        try {
            SearchFileFilter.Fetched f = ff.fetch((off, size) -> withRetry(() -> meili.search(config.meili_index_name, query,
                filter, sort, size, off, "frequency", null)), SearchFileFilter.PAGE_SIZE, limit, scanCap, collapse);
            List<MeiliClient.SearchHit> hits = collapse ? collapseByPath(f.accepted(), limit)
                : f.accepted().subList(0, Math.min(limit, f.accepted().size()));
            FileTotal more = collapse ? moreFiles(f.accepted(), limit, f.exhausted()) : null;
            return new Filtered(hits, ff.footer(f, hits.size(), limit, scanCap < MeiliClient.MAX_LIMIT), more);
        } catch (IOException e) {
            throw searchFailure(config, e, "Search error: ");
        }
    }

    public static void printResults(ConsoleOutput console, List<MeiliClient.SearchHit> hits, boolean collapsed) {
        printResults(console, hits, collapsed, null);
    }

    /** As above; a non-null {@code fileFooter} (glob filter statistics) is added before the Next line. */
    public static void printResults(ConsoleOutput console, List<MeiliClient.SearchHit> hits, boolean collapsed,
            String fileFooter) {
        printResults(console, hits, collapsed, fileFooter, java.util.Map.of());
    }

    /**
     * As above with the enclosing elements ({@code chunk id -> "kind qualified.name"}). The IN column is added
     * (after LINES) only when at least one hit has an element, so results from files without elements print
     * exactly as before; a hit without an element gets an empty cell.
     */
    public static void printResults(ConsoleOutput console, List<MeiliClient.SearchHit> hits, boolean collapsed,
            String fileFooter, java.util.Map<Long, String> elements) {
        printResults(console, hits, collapsed, fileFooter, elements, null);
    }

    /** As above; a non-null {@code facetLine} ({@link #facetLine}) is printed before the Next line. */
    public static void printResults(ConsoleOutput console, List<MeiliClient.SearchHit> hits, boolean collapsed,
            String fileFooter, java.util.Map<Long, String> elements, String facetLine) {
        printResults(console, hits, collapsed, fileFooter, elements, java.util.Map.of(), facetLine);
    }
    public static void printResults(ConsoleOutput console, List<MeiliClient.SearchHit> hits, boolean collapsed,
            String fileFooter, java.util.Map<Long, String> elements, java.util.Map<Long, String> fileUids, String facetLine) {
        printResults(console, hits, collapsed, fileFooter, elements, fileUids, facetLine, null);
    }
    public static void printResults(ConsoleOutput console, List<MeiliClient.SearchHit> hits, boolean collapsed,
            String fileFooter, java.util.Map<Long, String> elements, java.util.Map<Long, String> fileUids, String facetLine,
            FileTotal more) {
        SearchResultFormat.printResults(console, hits, collapsed, fileFooter, elements, fileUids, facetLine, more);
    }

    // The result table lives in SearchResultFormat; thin delegates keep the callers unchanged.
    public static java.util.Map<Long, String> fileUids(List<MeiliClient.SearchHit> hits) {
        return SearchResultFormat.fileUids(hits);
    }
//--jtl--helpers--end--*

    // Internal name (the entity name; hidden alias, never listed), group and aliases (generated from
    // command(...) / group(...) / alias(...) in commands/groups/*.def)
    @Override
    public String getInternalName() {
        return "search";
    }

    @Override
    public String getGroup() {
        return "search";
    }

    @Override
    public String getGroupTitle() {
        return "Search";
    }

}
