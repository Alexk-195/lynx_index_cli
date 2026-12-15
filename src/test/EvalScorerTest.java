// @file_purpose Unit tests for EvalScorer: parse, findRank, score — no live Meilisearch required.
// @keywords EvalScorer parseEvalLines findRank score MRR hit@5 hit@10 hit@20 markdown
import lynxindex.EvalScorer;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

public class EvalScorerTest {

    // -------------------------------------------------------------------------
    // parseEvalLines
    // -------------------------------------------------------------------------

    private static final List<String> FIXTURE_LINES = List.of(
        "| # | Query | Expected path | Note |",
        "|---|-------|---------------|------|",
        "| 1 | ALSA driver for Prodigy sound card | `sound/pci/prodigy.c` | some note |",
        "| 2 | USB serial driver for Phoenix smartcard | `drivers/usb/serial/iuu.c` | |",
        "| 3 | GPIO driver for GE FPGA boards | `drivers/gpio/gpio-ge.c` | GPIO note |"
    );

    @Test
    void parseEvalLines_parsesAllPairs() {
        List<EvalScorer.EvalPair> pairs = EvalScorer.parseEvalLines(FIXTURE_LINES);
        assertEquals(3, pairs.size());
    }

    @Test
    void parseEvalLines_correctFields() {
        List<EvalScorer.EvalPair> pairs = EvalScorer.parseEvalLines(FIXTURE_LINES);
        EvalScorer.EvalPair p = pairs.get(0);
        assertEquals(1, p.number());
        assertEquals("ALSA driver for Prodigy sound card", p.query());
        assertEquals("sound/pci/prodigy.c", p.expectedPath());
        assertEquals("some note", p.note());
    }

    @Test
    void parseEvalLines_stripsBackticks() {
        List<EvalScorer.EvalPair> pairs = EvalScorer.parseEvalLines(FIXTURE_LINES);
        assertFalse(pairs.get(0).expectedPath().contains("`"), "Backticks should be stripped");
    }

    @Test
    void parseEvalLines_skipsHeaderAndSeparator() {
        // Neither header nor separator row should appear in output
        List<EvalScorer.EvalPair> pairs = EvalScorer.parseEvalLines(FIXTURE_LINES);
        assertEquals(3, pairs.size());
        assertEquals(1, pairs.get(0).number());
    }

    @Test
    void parseEvalLines_emptyInput_returnsEmpty() {
        assertTrue(EvalScorer.parseEvalLines(List.of()).isEmpty());
    }

    @Test
    void parseEvalLines_nonTableLines_ignored() {
        List<String> lines = List.of(
            "# Heading",
            "",
            "Some prose here.",
            "| 1 | Query text | `path/to/file.c` | note |"
        );
        List<EvalScorer.EvalPair> pairs = EvalScorer.parseEvalLines(lines);
        assertEquals(1, pairs.size());
        assertEquals("path/to/file.c", pairs.get(0).expectedPath());
    }

    // -------------------------------------------------------------------------
    // findRank
    // -------------------------------------------------------------------------

    @Test
    void findRank_exactMatch_rank1() {
        List<String> paths = List.of("sound/pci/prodigy.c", "drivers/net/foo.c");
        assertEquals(1, EvalScorer.findRank(paths, "sound/pci/prodigy.c"));
    }

    @Test
    void findRank_sourcePrefixed_matchesSuffix() {
        // Meilisearch stores paths as "linux/sound/pci/prodigy.c"; expected is "sound/pci/prodigy.c"
        List<String> paths = List.of("linux/sound/pci/prodigy.c", "linux/drivers/net/foo.c");
        assertEquals(1, EvalScorer.findRank(paths, "sound/pci/prodigy.c"));
    }

    @Test
    void findRank_atRank3() {
        List<String> paths = List.of("a.c", "b.c", "linux/sound/pci/prodigy.c");
        assertEquals(3, EvalScorer.findRank(paths, "sound/pci/prodigy.c"));
    }

    @Test
    void findRank_miss_returns0() {
        List<String> paths = List.of("a.c", "b.c", "c.c");
        assertEquals(0, EvalScorer.findRank(paths, "sound/pci/prodigy.c"));
    }

    @Test
    void findRank_emptyList_returns0() {
        assertEquals(0, EvalScorer.findRank(List.of(), "sound/pci/prodigy.c"));
    }

    // -------------------------------------------------------------------------
    // score — hit@5, hit@10, MRR
    // -------------------------------------------------------------------------

    @Test
    void score_allHitsAtRank1_perfectScore() {
        List<EvalScorer.EvalPair> pairs = List.of(
            new EvalScorer.EvalPair(1, "q1", "a.c", ""),
            new EvalScorer.EvalPair(2, "q2", "b.c", "")
        );
        // Searcher always returns the expected path first
        EvalScorer.EvalSummary s = EvalScorer.score(pairs, q -> {
            if (q.equals("q1")) return List.of("a.c", "x.c");
            return List.of("b.c", "y.c");
        });
        assertEquals(2, s.total());
        assertEquals(2, s.hitsAt5());
        assertEquals(2, s.hitsAt10());
        assertEquals(2, s.hitsAt20());
        assertEquals(1.0, s.hitRate5(),  1e-9);
        assertEquals(1.0, s.hitRate10(), 1e-9);
        assertEquals(1.0, s.hitRate20(), 1e-9);
        assertEquals(1.0, s.mrr(),       1e-9);  // (1/1 + 1/1) / 2
    }

    @Test
    void score_allMisses_zeroMRR() {
        List<EvalScorer.EvalPair> pairs = List.of(
            new EvalScorer.EvalPair(1, "q1", "a.c", ""),
            new EvalScorer.EvalPair(2, "q2", "b.c", "")
        );
        EvalScorer.EvalSummary s = EvalScorer.score(pairs, q -> List.of("x.c", "y.c"));
        assertEquals(0, s.hitsAt5());
        assertEquals(0, s.hitsAt10());
        assertEquals(0, s.hitsAt20());
        assertEquals(0.0, s.mrr(), 1e-9);
    }

    @Test
    void score_mixedHitMiss_correctMRR() {
        // Pair 1: found at rank 1 → rr = 1.0
        // Pair 2: MISS             → rr = 0.0
        // MRR = (1.0 + 0.0) / 2 = 0.5
        List<EvalScorer.EvalPair> pairs = List.of(
            new EvalScorer.EvalPair(1, "q1", "a.c", ""),
            new EvalScorer.EvalPair(2, "q2", "b.c", "")
        );
        EvalScorer.EvalSummary s = EvalScorer.score(pairs, q -> {
            if (q.equals("q1")) return List.of("a.c");
            return List.of("x.c"); // miss for q2
        });
        assertEquals(1, s.hitsAt5());
        assertEquals(1, s.hitsAt10());
        assertEquals(1, s.hitsAt20());
        assertEquals(0.5, s.mrr(), 1e-9);
    }

    @Test
    void score_hitAtRank6_countsAt10ButNotAt5() {
        // Found at rank 6 → hit@10 yes, hit@5 no, hit@20 yes
        List<String> resultPaths = List.of("1.c","2.c","3.c","4.c","5.c","target.c","7.c");
        List<EvalScorer.EvalPair> pairs = List.of(
            new EvalScorer.EvalPair(1, "q1", "target.c", "")
        );
        EvalScorer.EvalSummary s = EvalScorer.score(pairs, q -> resultPaths);
        assertFalse(s.results().get(0).hitAt5());
        assertTrue(s.results().get(0).hitAt10());
        assertTrue(s.results().get(0).hitAt20());
        assertEquals(6, s.results().get(0).rank());
        assertEquals(0, s.hitsAt5());
        assertEquals(1, s.hitsAt10());
        assertEquals(1, s.hitsAt20());
        assertEquals(1.0 / 6.0, s.mrr(), 1e-9);
    }

    @Test
    void score_hitAtRank15_countsAt20ButNotAt10() {
        // Rank 15: hit@5 no, hit@10 no, hit@20 yes
        List<String> resultPaths = new java.util.ArrayList<>();
        for (int i = 1; i <= 14; i++) resultPaths.add("other" + i + ".c");
        resultPaths.add("target.c");
        List<EvalScorer.EvalPair> pairs = List.of(
            new EvalScorer.EvalPair(1, "q1", "target.c", "")
        );
        EvalScorer.EvalSummary s = EvalScorer.score(pairs, q -> resultPaths);
        assertFalse(s.results().get(0).hitAt5());
        assertFalse(s.results().get(0).hitAt10());
        assertTrue(s.results().get(0).hitAt20());
        assertEquals(15, s.results().get(0).rank());
        assertEquals(0, s.hitsAt5());
        assertEquals(0, s.hitsAt10());
        assertEquals(1, s.hitsAt20());
        assertEquals(1.0 / 15.0, s.mrr(), 1e-9);
    }

    @Test
    void score_hitAtRank20_countsAt20() {
        // Rank 20: the boundary — still counts for @20
        List<String> resultPaths = new java.util.ArrayList<>();
        for (int i = 1; i <= 19; i++) resultPaths.add("other" + i + ".c");
        resultPaths.add("target.c");
        List<EvalScorer.EvalPair> pairs = List.of(
            new EvalScorer.EvalPair(1, "q1", "target.c", "")
        );
        EvalScorer.EvalSummary s = EvalScorer.score(pairs, q -> resultPaths);
        assertTrue(s.results().get(0).hitAt20());
        assertEquals(20, s.results().get(0).rank());
        assertEquals(1, s.hitsAt20());
    }

    @Test
    void score_trueMissBeyond20_rank0() {
        // Target not in returned list at all → rank 0, MISS for all buckets
        List<String> resultPaths = new java.util.ArrayList<>();
        for (int i = 1; i <= 20; i++) resultPaths.add("other" + i + ".c");
        List<EvalScorer.EvalPair> pairs = List.of(
            new EvalScorer.EvalPair(1, "q1", "target.c", "")
        );
        EvalScorer.EvalSummary s = EvalScorer.score(pairs, q -> resultPaths);
        assertEquals(0, s.results().get(0).rank());
        assertFalse(s.results().get(0).hitAt5());
        assertFalse(s.results().get(0).hitAt10());
        assertFalse(s.results().get(0).hitAt20());
        assertEquals(0, s.hitsAt20());
        assertEquals(0.0, s.mrr(), 1e-9);
    }

    @Test
    void score_hitAtRank2_mrrIsHalf() {
        List<EvalScorer.EvalPair> pairs = List.of(
            new EvalScorer.EvalPair(1, "q1", "target.c", "")
        );
        EvalScorer.EvalSummary s = EvalScorer.score(pairs, q -> List.of("other.c", "target.c"));
        assertEquals(2, s.results().get(0).rank());
        assertEquals(0.5, s.mrr(), 1e-9);
    }

    @Test
    void score_emptyPairs_zeroSummary() {
        EvalScorer.EvalSummary s = EvalScorer.score(List.of(), q -> List.of());
        assertEquals(0, s.total());
        assertEquals(0.0, s.mrr(), 1e-9);
    }

    @Test
    void score_sourcePrefixedPaths_matchCorrectly() {
        // Searcher returns "linux/sound/pci/prodigy.c"; expected is "sound/pci/prodigy.c"
        List<EvalScorer.EvalPair> pairs = List.of(
            new EvalScorer.EvalPair(1, "query", "sound/pci/prodigy.c", "")
        );
        EvalScorer.EvalSummary s = EvalScorer.score(pairs, q -> List.of("linux/sound/pci/prodigy.c"));
        assertEquals(1, s.results().get(0).rank());
        assertTrue(s.results().get(0).hitAt5());
    }

    // -------------------------------------------------------------------------
    // optional Keywords column (ticket 1630)
    // -------------------------------------------------------------------------

    private static final List<String> KEYWORD_LINES = List.of(
        "| # | Query | Keywords | Expected path | Note |",
        "|---|-------|----------|---------------|------|",
        "| 1 | long natural language query | futex requeue pi | `kernel/futex/core.c` | n |",
        "| 2 | another query | | `fs/x.c` | |"
    );

    @Test
    void parseEvalLines_keywordsColumnIsParsed() {
        List<EvalScorer.EvalPair> pairs = EvalScorer.parseEvalLines(KEYWORD_LINES);
        assertEquals(2, pairs.size());
        assertEquals("futex requeue pi", pairs.get(0).keywords());
        assertEquals("kernel/futex/core.c", pairs.get(0).expectedPath());
        assertEquals("n", pairs.get(0).note());
        assertEquals("futex requeue pi", pairs.get(0).keywordsOrQuery());
    }

    @Test
    void parseEvalLines_emptyKeywordsFallBackToQuery() {
        EvalScorer.EvalPair p = EvalScorer.parseEvalLines(KEYWORD_LINES).get(1);
        assertEquals("", p.keywords());
        assertEquals("another query", p.keywordsOrQuery());
        assertEquals("fs/x.c", p.expectedPath());
    }

    @Test
    void parseEvalLines_legacyFormatHasNoKeywords() {
        EvalScorer.EvalPair p = EvalScorer.parseEvalLines(FIXTURE_LINES).get(0);
        assertEquals("", p.keywords());
        assertEquals(p.query(), p.keywordsOrQuery());
    }

    @Test
    void scorePairs_searcherSeesKeywords() {
        List<EvalScorer.EvalPair> pairs = EvalScorer.parseEvalLines(KEYWORD_LINES);
        List<String> seen = new java.util.ArrayList<>();
        EvalScorer.scorePairs(pairs, p -> { seen.add(p.keywordsOrQuery()); return List.of(); });
        assertEquals(List.of("futex requeue pi", "another query"), seen);
    }

    // -------------------------------------------------------------------------
    // multi-expected paths, source header, stats, aggregate (ticket 1660)
    // -------------------------------------------------------------------------

    private static final List<String> MULTI_LINES = List.of(
        "Source project: `cgal` (some text)",
        "| # | Query | Keywords | Expected path | Note |",
        "|---|-------|----------|---------------|------|",
        "| 1 | q one | k1 | `a/x.h`; `b/y.cpp` | two answers |",
        "| 2 | q two | k2 | `c/z.h` | |",
        "| 3 | q three | k3 | `p/q.h; r/s.h` | whole cell in one pair of backticks |"
    );

    @Test
    void parse_multiExpectedPaths() {
        List<EvalScorer.EvalPair> pairs = EvalScorer.parseEvalLines(MULTI_LINES);
        assertEquals(3, pairs.size());
        assertEquals(List.of("a/x.h", "b/y.cpp"), pairs.get(0).expectedPaths());
        assertEquals("a/x.h", pairs.get(0).expectedPath());
        assertEquals(List.of("c/z.h"), pairs.get(1).expectedPaths());
        assertEquals(List.of("p/q.h", "r/s.h"), pairs.get(2).expectedPaths());
    }

    @Test
    void findRank_multiExpected_bestRankWins() {
        List<String> paths = List.of("x", "src/b/y.cpp", "z", "a/x.h");
        assertEquals(2, EvalScorer.findRank(paths, List.of("a/x.h", "b/y.cpp")));
        assertEquals(4, EvalScorer.findRank(paths, List.of("a/x.h", "nope")));
        assertEquals(0, EvalScorer.findRank(paths, List.of("nope", "nada")));
    }

    @Test
    void score_multiExpected_anyHitCounts() {
        EvalScorer.EvalPair p = EvalScorer.parseEvalLines(MULTI_LINES).get(0);
        EvalScorer.EvalSummary s = EvalScorer.scorePairs(List.of(p), pair -> List.of("q", "b/y.cpp"));
        assertEquals(2, s.results().get(0).rank());
        assertEquals(1, s.hitsAt5());
        assertEquals("a/x.h; b/y.cpp", s.results().get(0).expectedPath());
    }

    @Test
    void parseSource_readsHeader() {
        assertEquals("cgal", EvalScorer.parseSource(MULTI_LINES));
        assertEquals("linux", EvalScorer.parseSource(List.of("Source: `linux`")));
        assertNull(EvalScorer.parseSource(KEYWORD_LINES));
    }

    @Test
    void stats_meanMinMaxStd() {
        EvalScorer.Stats st = EvalScorer.Stats.of(new double[]{0.5, 0.7, 0.9});
        assertEquals(0.7, st.mean(), 1e-9);
        assertEquals(0.5, st.min(), 1e-9);
        assertEquals(0.9, st.max(), 1e-9);
        assertEquals(Math.sqrt(0.08 / 3), st.std(), 1e-9);
        assertEquals(0.0, EvalScorer.Stats.of(new double[]{}).mean(), 1e-9);
    }

    @Test
    void aggregate_poolsAcrossFiles() {
        EvalScorer.EvalSummary a = EvalScorer.score(
            List.of(new EvalScorer.EvalPair(1, "q", "a.c", "")), q -> List.of("a.c"));        // 1/1, mrr 1
        EvalScorer.EvalSummary b = EvalScorer.score(
            List.of(new EvalScorer.EvalPair(1, "q", "b.c", ""),
                    new EvalScorer.EvalPair(2, "q", "c.c", "")), q -> List.of("x", "b.c"));    // b at rank 2, c miss
        EvalScorer.EvalSummary all = EvalScorer.aggregate(List.of(a, b));
        assertEquals(3, all.total());
        assertEquals(2, all.hitsAt5());
        assertEquals(2.0 / 3, all.hitRate20(), 1e-9);
        assertEquals((1.0 + 0.5) / 3, all.mrr(), 1e-9);
        assertEquals(3, all.results().size());
    }
}
