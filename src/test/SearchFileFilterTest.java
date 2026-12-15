// @file_purpose Unit tests for SearchFileFilter: option parsing, pushdown filter merge, exact include/exclude check, paging loop, scan cap and footer (ticket 2282)
// @keywords SearchFileFilter include_files exclude_files case_sensitive_files mergeFilter accepts fetch paging scan cap footer PageFetcher
import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import lynxindex.MeiliClient.SearchHit;
import lynxindex.SearchFileFilter;
import org.junit.jupiter.api.Test;

class SearchFileFilterTest {

    private static SearchHit hit(long id, String path) {
        return new SearchHit(id, "linux", path, 1, 10, "code", "snip", "content");
    }

    private static SearchFileFilter f(String inc, String exc, boolean cs) {
        return SearchFileFilter.parse(inc, exc, cs);
    }

    /** Fake index: a fixed ranked chunk list served by offset/limit; records every request. */
    private static final class Fake implements SearchFileFilter.PageFetcher {
        final List<SearchHit> corpus;
        final List<int[]> calls = new ArrayList<>();
        Fake(List<SearchHit> corpus) { this.corpus = corpus; }
        @Override public List<SearchHit> fetch(int offset, int size) {
            calls.add(new int[] {offset, size});
            int to = Math.min(corpus.size(), offset + size);
            return offset >= to ? List.of() : new ArrayList<>(corpus.subList(offset, to));
        }
    }

    private static List<SearchHit> corpus(int n, java.util.function.IntFunction<String> path) {
        List<SearchHit> l = new ArrayList<>();
        for (int i = 0; i < n; i++) l.add(hit(i, path.apply(i)));
        return l;
    }

    // ---- parse -------------------------------------------------------------

    @Test
    void parse_noGlobs_returnsNull_evenWithCaseFlag() {
        assertNull(f(null, null, false));
        assertNull(f("", "  ", true));
    }

    @Test
    void parse_emptyArray_isNoFilter() {
        assertNotNull(f("*.c", null, false));
        assertNull(f("[]", null, false));
    }

    // ---- accepts -----------------------------------------------------------

    @Test
    void accepts_includeOnly_excludeOnly_both_excludeWins() {
        assertTrue(f("*.c", null, false).accepts("linux/mm/a.c"));
        assertFalse(f("*.c", null, false).accepts("linux/mm/a.h"));
        assertFalse(f(null, "*.md", false).accepts("linux/README.md"));
        assertTrue(f(null, "*.md", false).accepts("linux/a.c"));
        SearchFileFilter both = f("*.c", "*test*", false);
        assertTrue(both.accepts("linux/mm/a.c"));
        assertFalse(both.accepts("linux/mm/a_test.c"), "exclude wins over include");
    }

    @Test
    void accepts_severalGlobs_inAllThreeInputForms() {
        for (String form : new String[] {"*.c,*.h", "[\"*.c\",\"*.h\"]", "*.c, *.h"}) {
            SearchFileFilter ff = f(form, null, false);
            assertTrue(ff.accepts("s/a.c"), form);
            assertTrue(ff.accepts("s/a.h"), form);
            assertFalse(ff.accepts("s/a.py"), form);
        }
        assertTrue(f("*.c", null, false).accepts("s/a.c"), "single string");
        SearchFileFilter ex = f(null, "[\"Documentation/*\",\"*.rst\"]", false);
        assertFalse(ex.accepts("linux/Documentation/x.txt"));
        assertFalse(ex.accepts("linux/a.rst"));
        assertTrue(ex.accepts("linux/a.c"));
    }

    @Test
    void accepts_caseInsensitiveByDefault_caseSensitiveOnRequest() {
        assertTrue(f("readme*", null, false).accepts("s/README.md"));
        assertFalse(f("readme*", null, true).accepts("s/README.md"));
        assertTrue(f("README*", null, true).accepts("s/README.md"));
        assertTrue(f(null, "*.C", true).accepts("s/a.c"), "case-sensitive exclude *.C does not drop a.c");
        assertFalse(f(null, "*.C", false).accepts("s/a.c"));
    }

    @Test
    void accepts_pathPattern_leadingDirectoriesMayBeOmitted() {
        SearchFileFilter ff = f("net/*.c", null, false);
        assertTrue(ff.accepts("linux/drivers/net/a.c"));
        assertFalse(ff.accepts("linux/drivers/network/a.c"));
    }

    // ---- mergeFilter -------------------------------------------------------

    @Test
    void mergeFilter_andsPushdownToSourceTypeExt() {
        String base = "source = \"linux\" AND type = \"code\" AND ext = \".c\"";
        assertEquals(base + " AND ext = \".c\" AND ext != \".md\"",
            f("*.c", "*.md", false).mergeFilter(base, List.of("linux")));
    }

    @Test
    void mergeFilter_noBase_noPushdown_andCaseSensitiveExclude() {
        assertEquals("ext = \".c\"", f("*.c", null, false).mergeFilter("", List.of()));
        assertEquals("", f("*.c,*foo*", null, false).mergeFilter(null, List.of()),
            "an unrestricted include glob pushes nothing");
        assertEquals("type = \"docs\"", f(null, "*.md", true).mergeFilter("type = \"docs\"", List.of()),
            "case-sensitive excludes are never pushed");
    }

    @Test
    void mergeFilter_severalIncludes_orGroupedBeforeAnd() {
        assertEquals("type = \"code\" AND (ext = \".c\" OR ext = \".h\")",
            f("*.c,*.h", null, false).mergeFilter("type = \"code\"", List.of()));
    }

    // ---- fetch -------------------------------------------------------------

    @Test
    void fetch_stopsAtLimit_inFiles_whenCollapse() throws Exception {
        Fake fake = new Fake(corpus(300, i -> "s/f" + (i / 2) + ".c"));
        SearchFileFilter.Fetched r = f("*.c", null, false).fetch(fake, 100, 3, 1000, true);
        assertEquals(1, fake.calls.size(), "first page already holds 3 files");
        assertEquals(100, r.scanned());
        assertFalse(r.capReached());
    }

    @Test
    void fetch_narrowInclude_needsSeveralPages() throws Exception {
        Fake fake = new Fake(corpus(300, i -> i == 230 ? "linux/mm/slab.c" : "linux/fs/x" + i + ".h"));
        SearchFileFilter.Fetched r = f("mm/*.c", null, false).fetch(fake, 100, 20, 300, true);
        assertEquals(1, r.accepted().size());
        assertEquals(230L, r.accepted().get(0).id());
        assertEquals(List.of(0, 100, 200), fake.calls.stream().map(c -> c[0]).toList());
        assertEquals(300, r.scanned());
        assertEquals(299, r.dropped());
        assertTrue(r.capReached());
    }

    @Test
    void fetch_capLimitsScan_lastPageShrinks() throws Exception {
        Fake fake = new Fake(corpus(1000, i -> "s/x" + i + ".h"));
        SearchFileFilter.Fetched r = f("*.c", null, false).fetch(fake, 100, 20, 250, true);
        assertEquals(List.of(0, 100, 200), fake.calls.stream().map(c -> c[0]).toList());
        assertEquals(50, fake.calls.get(2)[1], "page size is cut to the remaining cap");
        assertEquals(250, r.scanned());
        assertTrue(r.capReached());
        assertTrue(r.accepted().isEmpty());
    }

    @Test
    void fetch_indexExhausted_isNotCapReached() throws Exception {
        Fake fake = new Fake(corpus(150, i -> "s/x" + i + ".h"));
        SearchFileFilter.Fetched r = f("*.c", null, false).fetch(fake, 100, 20, 1000, true);
        assertEquals(150, r.scanned());
        assertFalse(r.capReached(), "short page = nothing more to scan");
    }

    @Test
    void fetch_noCollapse_countsChunks() throws Exception {
        Fake fake = new Fake(corpus(300, i -> "s/same.c"));
        SearchFileFilter.Fetched r = f("*.c", null, false).fetch(fake, 100, 150, 1000, false);
        assertEquals(2, fake.calls.size());
        assertEquals(200, r.accepted().size(), "whole pages are kept; the caller truncates to limit");
    }

    // ---- footer ------------------------------------------------------------

    @Test
    void footer_nullWhenNothingDropped() throws Exception {
        Fake fake = new Fake(corpus(10, i -> "s/a" + i + ".c"));
        SearchFileFilter ff = f("*.c", null, false);
        assertNull(ff.footer(ff.fetch(fake, 100, 20, 100, true), 10, 20, true));
    }

    @Test
    void footer_countsAndGlobs_noHintWhenEnoughResults() throws Exception {
        Fake fake = new Fake(corpus(100, i -> i < 40 ? "s/a" + i + ".c" : "s/a" + i + ".h"));
        SearchFileFilter ff = f("*.c", "*test*", false);
        SearchFileFilter.Fetched r = ff.fetch(fake, 100, 20, 100, true);
        String foot = ff.footer(r, 20, 20, true);
        assertEquals("File filter: 40 of 100 scanned chunks matched (include *.c; exclude *test*)", foot);
    }

    @Test
    void footer_hintWhenCapEndedSearchWithFewerResults() throws Exception {
        Fake fake = new Fake(corpus(300, i -> i == 5 ? "s/a.c" : "s/x" + i + ".h"));
        SearchFileFilter ff = f("*.c", null, true);
        SearchFileFilter.Fetched r = ff.fetch(fake, 100, 20, 200, true);
        String foot = ff.footer(r, 1, 20, true);
        assertTrue(foot.startsWith("File filter: 1 of 200 scanned chunks matched (include *.c; case-sensitive)"), foot);
        assertTrue(foot.contains("Raise --max_chunks"), foot);
        assertFalse(ff.footer(r, 1, 20, false).contains("Raise --max_chunks"), "already at the maximum");
    }
}
