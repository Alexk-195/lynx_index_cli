// @file_purpose Unit tests for VerifyScorer: pure count-diff logic, no live Meili or SQLite.
// @keywords VerifyScorer compare allOk mismatches statusLabel delta count-diff SourceResult
import lynxindex.VerifyScorer;
import org.junit.jupiter.api.*;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

public class VerifyScorerTest {

    // -------------------------------------------------------------------------
    // compare — basic cases
    // -------------------------------------------------------------------------

    @Test
    void compare_allMatch_allResultsOk() {
        Map<String, Long> sqlite = Map.of("linux", 1000L, "opencv", 500L);
        Map<String, Long> meili  = Map.of("linux", 1000L, "opencv", 500L);

        List<VerifyScorer.SourceResult> results = VerifyScorer.compare(sqlite, meili);
        assertEquals(2, results.size());
        assertTrue(results.stream().allMatch(VerifyScorer.SourceResult::ok));
    }

    @Test
    void compare_mismatch_singleSource() {
        Map<String, Long> sqlite = Map.of("linux", 1000L);
        Map<String, Long> meili  = Map.of("linux", 800L);

        List<VerifyScorer.SourceResult> results = VerifyScorer.compare(sqlite, meili);
        assertEquals(1, results.size());
        VerifyScorer.SourceResult r = results.get(0);
        assertFalse(r.ok());
        assertEquals(1000L, r.sqliteCount());
        assertEquals(800L,  r.meiliCount());
        assertEquals(-200L, r.delta());
    }

    @Test
    void compare_sourceAbsentInMeili_countsAsMismatch() {
        Map<String, Long> sqlite = Map.of("linux", 5000L);
        Map<String, Long> meili  = Map.of(); // source not in Meili yet

        List<VerifyScorer.SourceResult> results = VerifyScorer.compare(sqlite, meili);
        assertEquals(1, results.size());
        VerifyScorer.SourceResult r = results.get(0);
        assertFalse(r.ok(), "Source absent from Meili must be a mismatch");
        assertEquals(0L, r.meiliCount());
        assertEquals(-5000L, r.delta());
    }

    @Test
    void compare_meiliHasMoreThanSqlite_mismatch() {
        Map<String, Long> sqlite = Map.of("qt", 3000L);
        Map<String, Long> meili  = Map.of("qt", 3001L);

        List<VerifyScorer.SourceResult> results = VerifyScorer.compare(sqlite, meili);
        assertEquals(1, results.size());
        VerifyScorer.SourceResult r = results.get(0);
        assertFalse(r.ok());
        assertEquals(1L, r.delta());
    }

    @Test
    void compare_sourceOnlyInMeili_ignoredByCompare() {
        Map<String, Long> sqlite = Map.of("linux", 100L);
        Map<String, Long> meili  = Map.of("linux", 100L, "phantom", 999L);

        List<VerifyScorer.SourceResult> results = VerifyScorer.compare(sqlite, meili);
        // Only SQLite sources drive the comparison
        assertEquals(1, results.size());
        assertEquals("linux", results.get(0).source());
        assertTrue(results.get(0).ok());
    }

    @Test
    void compare_multiSource_mixedResults() {
        Map<String, Long> sqlite = Map.of("linux", 100L, "opencv", 200L, "boost", 300L);
        Map<String, Long> meili  = Map.of("linux", 100L, "opencv", 199L);

        List<VerifyScorer.SourceResult> results = VerifyScorer.compare(sqlite, meili);
        assertEquals(3, results.size());

        // Results are alphabetically ordered by TreeSet
        VerifyScorer.SourceResult boost = results.stream()
            .filter(r -> r.source().equals("boost")).findFirst().orElseThrow();
        VerifyScorer.SourceResult linux = results.stream()
            .filter(r -> r.source().equals("linux")).findFirst().orElseThrow();
        VerifyScorer.SourceResult opencv = results.stream()
            .filter(r -> r.source().equals("opencv")).findFirst().orElseThrow();

        assertFalse(boost.ok(), "boost absent from Meili → mismatch");
        assertTrue(linux.ok());
        assertFalse(opencv.ok());
    }

    // -------------------------------------------------------------------------
    // allOk / mismatches
    // -------------------------------------------------------------------------

    @Test
    void allOk_emptyResults_returnsTrue() {
        assertTrue(VerifyScorer.allOk(List.of()));
    }

    @Test
    void allOk_allMatch_returnsTrue() {
        Map<String, Long> sqlite = Map.of("a", 10L, "b", 20L);
        Map<String, Long> meili  = Map.of("a", 10L, "b", 20L);
        assertTrue(VerifyScorer.allOk(VerifyScorer.compare(sqlite, meili)));
    }

    @Test
    void allOk_anyMismatch_returnsFalse() {
        Map<String, Long> sqlite = Map.of("a", 10L, "b", 20L);
        Map<String, Long> meili  = Map.of("a", 10L, "b", 21L);
        assertFalse(VerifyScorer.allOk(VerifyScorer.compare(sqlite, meili)));
    }

    @Test
    void mismatches_returnsOnlyMismatched() {
        Map<String, Long> sqlite = Map.of("linux", 100L, "opencv", 200L);
        Map<String, Long> meili  = Map.of("linux", 100L, "opencv", 199L);

        List<VerifyScorer.SourceResult> all = VerifyScorer.compare(sqlite, meili);
        List<VerifyScorer.SourceResult> bad = VerifyScorer.mismatches(all);
        assertEquals(1, bad.size());
        assertEquals("opencv", bad.get(0).source());
    }

    // -------------------------------------------------------------------------
    // statusLabel
    // -------------------------------------------------------------------------

    @Test
    void statusLabel_ok_returnsOk() {
        VerifyScorer.SourceResult r = new VerifyScorer.SourceResult("src", 100L, 100L, true);
        assertEquals("ok", r.statusLabel());
    }

    @Test
    void statusLabel_mismatchNegative_showsNegativeDelta() {
        VerifyScorer.SourceResult r = new VerifyScorer.SourceResult("src", 100L, 80L, false);
        assertTrue(r.statusLabel().contains("MISMATCH"), "Should contain MISMATCH");
        assertTrue(r.statusLabel().contains("-20"), "Should contain delta -20; got: " + r.statusLabel());
    }

    @Test
    void statusLabel_mismatchPositive_showsPlusDelta() {
        VerifyScorer.SourceResult r = new VerifyScorer.SourceResult("src", 80L, 100L, false);
        assertTrue(r.statusLabel().contains("+20"), "Should contain +20; got: " + r.statusLabel());
    }

    @Test
    void statusLabel_missingInMeili_showsNegativeDelta() {
        VerifyScorer.SourceResult r = new VerifyScorer.SourceResult("src", 500L, 0L, false);
        assertTrue(r.statusLabel().contains("-500"), "Should contain -500; got: " + r.statusLabel());
    }
}
