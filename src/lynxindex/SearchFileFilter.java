// @file_purpose Glob file filter for search (--include_files/--exclude_files/--case_sensitive_files): pushdown merge, exact Java check, paging fetch loop and footer
// @keywords SearchFileFilter include_files exclude_files case_sensitive_files paging offset scan cap PageFetcher File filter footer dropped chunks sourcesInScope pushdown merge
package lynxindex;

import java.io.IOException;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * File-name glob filtering for the search commands (ticket 2282, spec #2280). Two layers: the
 * Meilisearch filter gets the {@link FileGlobPushdown} clauses ANDed on ({@link #mergeFilter}), and
 * every returned chunk is checked exactly with {@link FileGlob#matches} before the per-file collapse
 * ({@link #fetch}), paging through Meilisearch with offset/limit until enough results are collected
 * or the scan cap is reached. Commands without globs never touch this class' fetch path.
 */
public final class SearchFileFilter {

    /** Chunks requested per Meilisearch page while a glob filter is active. */
    public static final int PAGE_SIZE = 100;

    private final List<FileGlob> include;
    private final List<FileGlob> exclude;
    private final boolean caseSensitive;

    private SearchFileFilter(List<FileGlob> include, List<FileGlob> exclude, boolean caseSensitive) {
        this.include = include;
        this.exclude = exclude;
        this.caseSensitive = caseSensitive;
    }

    /**
     * Parses the three options. Returns null when neither include nor exclude is given
     * (case_sensitive_files alone has nothing to act on).
     *
     * @throws IllegalArgumentException with a user-facing message for an empty glob
     */
    public static SearchFileFilter parse(String includeFiles, String excludeFiles, boolean caseSensitiveFiles) {
        List<FileGlob> inc = parseOpt("--include_files", includeFiles);
        List<FileGlob> exc = parseOpt("--exclude_files", excludeFiles);
        if (inc.isEmpty() && exc.isEmpty()) return null;
        return new SearchFileFilter(inc, exc, caseSensitiveFiles);
    }

    private static List<FileGlob> parseOpt(String option, String raw) {
        try {
            return FileGlob.parseList(raw);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(option + ": " + e.getMessage());
        }
    }

    /**
     * The sources the search covers: the {@code --source} list, or every registered source when it
     * is absent. Empty if unknown (no database), which disables the path-prefix pushdown.
     */
    public static List<String> sourcesInScope(String sourceArg) {
        List<String> named = SearchFilters.parseSources(sourceArg);
        if (!named.isEmpty() || !Database.isInitialized()) return named;
        try {
            List<String> all = new ArrayList<>();
            for (Projects.Entry e : new Projects(Database.getConnection()).listAll()) all.add(e.name());
            return all;
        } catch (SQLException e) {
            return List.of();
        }
    }

    /** {@code baseFilter} (may be null/blank) ANDed with the include and exclude pushdown clauses. */
    public String mergeFilter(String baseFilter, List<String> sourcesInScope) {
        List<String> parts = new ArrayList<>();
        if (baseFilter != null && !baseFilter.isBlank()) parts.add(baseFilter);
        String inc = FileGlobPushdown.includeClause(include, sourcesInScope);
        if (inc != null) parts.add(inc);
        String exc = caseSensitive ? null : FileGlobPushdown.excludeClause(exclude, sourcesInScope);
        if (exc != null) parts.add(exc);
        return String.join(" AND ", parts);
    }

    /** Exact check: at least one include (or none given) and no exclude (exclude wins). */
    public boolean accepts(String path) {
        if (!include.isEmpty() && include.stream().noneMatch(g -> g.matches(path, caseSensitive))) return false;
        return exclude.stream().noneMatch(g -> g.matches(path, caseSensitive));
    }

    /** Fetches one Meilisearch page of chunks in ranking order. */
    @FunctionalInterface
    public interface PageFetcher {
        List<MeiliClient.SearchHit> fetch(int offset, int pageSize) throws IOException, InterruptedException;
    }

    /**
     * Outcome of {@link #fetch}: the chunks that passed the exact check (before collapse), the
     * number of chunks scanned, and whether the scan stopped at the cap with more possibly left.
     */
    public record Fetched(List<MeiliClient.SearchHit> accepted, int scanned, boolean capReached, boolean exhausted) {
        public int dropped() { return scanned - accepted.size(); }
    }

    /**
     * Pages through the index until {@code limit} results are collected (distinct files when
     * {@code collapse}, chunks otherwise), the index is exhausted (short page) or {@code scanCap}
     * chunks were scanned.
     */
    public Fetched fetch(PageFetcher pages, int pageSize, int limit, int scanCap, boolean collapse)
            throws IOException, InterruptedException {
        List<MeiliClient.SearchHit> accepted = new ArrayList<>();
        Set<String> files = new LinkedHashSet<>();
        int scanned = 0;
        boolean exhausted = false;
        while (scanned < scanCap) {
            int want = Math.min(pageSize, scanCap - scanned);
            List<MeiliClient.SearchHit> page = pages.fetch(scanned, want);
            for (MeiliClient.SearchHit h : page) {
                if (accepts(h.path())) { accepted.add(h); files.add(h.path()); }
            }
            scanned += page.size();
            if (page.size() < want) { exhausted = true; break; }
            if ((collapse ? files.size() : accepted.size()) >= limit) break;
        }
        boolean enough = (collapse ? files.size() : accepted.size()) >= limit;
        return new Fetched(accepted, scanned, !exhausted && !enough && scanned >= scanCap, exhausted);
    }

    /**
     * Footer for the result summary, or null when no chunk was dropped. Names the globs and, when
     * the scan cap ended the search before {@code limit} results were found, hints to raise
     * {@code --max_chunks}.
     */
    public String footer(Fetched f, int resultCount, int limit, boolean maxChunksCanBeRaised) {
        if (f.dropped() <= 0) return null;
        List<String> desc = new ArrayList<>();
        if (!include.isEmpty()) desc.add("include " + String.join(",", include.stream().map(FileGlob::pattern).toList()));
        if (!exclude.isEmpty()) desc.add("exclude " + String.join(",", exclude.stream().map(FileGlob::pattern).toList()));
        if (caseSensitive) desc.add("case-sensitive");
        String s = "File filter: " + f.accepted().size() + " of " + f.scanned() + " scanned chunks matched ("
            + String.join("; ", desc) + ")";
        if (f.capReached() && resultCount < limit && maxChunksCanBeRaised) {
            s += "\nFewer than " + limit + " results: the scan stopped after " + f.scanned()
                + " chunks. Raise --max_chunks (max " + MeiliClient.MAX_LIMIT + ") to scan deeper.";
        }
        return s;
    }
}
