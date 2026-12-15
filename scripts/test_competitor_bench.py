# @file_purpose Unit tests of the pure logic of the competitor benchmark (scripts/competitor_bench/common.py): eval parsing, ranks, metrics, term ranking, lynx table parsing; also runs the sibling test_competitor_bench_*.py modules
# @keywords competitor benchmark unittest metrics hit@k MRR percentile unreachable term coverage parse eval lynx table ticket 2640
import os
import sys
import unittest

from test_competitor_bench_support import EVAL
import common  # noqa: E402
import adapters  # noqa: E402
import report2710  # noqa: E402


class CommonTest(unittest.TestCase):
    def test_sample_queries_is_deterministic_and_keeps_file_order(self):
        qs = [{"id": "d-%d" % i} for i in range(100)]
        a, b = common.sample_queries(qs, 20, 2703), common.sample_queries(list(reversed(qs)), 20, 2703)
        self.assertEqual(len(a), 20)
        self.assertEqual({q["id"] for q in a}, {q["id"] for q in b})
        self.assertEqual([q["id"] for q in a], sorted((q["id"] for q in a), key=lambda i: int(i[2:])))
        self.assertNotEqual({q["id"] for q in a}, {q["id"] for q in common.sample_queries(qs, 20, 1)})
        self.assertEqual(len(common.sample_queries(qs, 0, 1)), 100)
        self.assertEqual(len(common.sample_queries(qs, 500, 1)), 100)

    def test_doxygen_prose_set_parses_with_own_ids_and_alternatives(self):
        path = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "eval_sets", "doxygen_prose.md")
        rows = common.parse_eval_md(path, id_prefix="doxygen_prose")
        self.assertGreaterEqual(len(rows), 60)
        self.assertEqual(rows[0]["id"], "doxygen_prose-1")
        self.assertEqual(len({r["id"] for r in rows}), len(rows))
        self.assertEqual({r["source"] for r in rows}, {"doxygen"})
        self.assertEqual(rows[0]["expected"], ["BUILD.txt", "doc/install.dox"])  # `;` lists several acceptable files
        self.assertTrue(all(r["keywords"] and r["expected"] for r in rows))
        self.assertEqual(common.parse_eval_md(path)[0]["id"], "doxygen-1")  # default ids unchanged

    def test_query_set_alias_uses_base_corpus(self):
        self.assertEqual(common.corpus_of("doxygen_prose"), "doxygen")
        self.assertEqual(common.corpus_of("doxygen"), "doxygen")
        self.assertEqual(common.corpus_of("scifact"), "scifact")

    def test_parse_eval_md_reads_source_keywords_and_expected(self):
        rows = common.parse_eval_md(EVAL)
        self.assertGreaterEqual(len(rows), 20)
        r = rows[0]
        self.assertEqual(r["source"], "opencv")
        self.assertEqual(r["id"], "opencv-1")
        self.assertEqual(r["expected"], ["modules/photo/src/denoising.cpp"])
        self.assertIn("fastNlMeansDenoising", r["keywords"])
        self.assertTrue(r["question"].startswith("How does OpenCV"))

    def test_rank_of_best_expected_within_top_k(self):
        self.assertEqual(common.rank_of(["a", "b", "c"], ["c", "b"]), 2)
        self.assertIsNone(common.rank_of(["a", "b"], ["z"]))
        self.assertIsNone(common.rank_of(["x"] * 25 + ["z"], ["z"]))  # beyond the top 20

    def test_percentile_nearest_rank(self):
        v = list(range(1, 101))
        self.assertEqual(common.percentile(v, 50), 50)
        self.assertEqual(common.percentile(v, 95), 95)
        self.assertEqual(common.percentile([7], 95), 7)
        self.assertIsNone(common.percentile([], 50))

    def test_summarize_hits_mrr_latency_and_empty(self):
        rows = [{"rank": 1, "n_results": 3, "latency_ms": 10}, {"rank": 5, "n_results": 3, "latency_ms": 20},
                {"rank": 12, "n_results": 3, "latency_ms": 30}, {"rank": None, "n_results": 0, "latency_ms": 40}]
        s = common.summarize(rows)
        self.assertEqual(s["n"], 4)
        self.assertEqual(s["hit@1"], 0.25)
        self.assertEqual(s["hit@5"], 0.5)
        self.assertEqual(s["hit@10"], 0.5)
        self.assertEqual(s["hit@20"], 0.75)
        self.assertAlmostEqual(s["mrr"], (1 + 0.2 + 1 / 12) / 4, places=4)
        self.assertEqual(s["lat_median_ms"], 20)
        self.assertEqual(s["lat_p95_ms"], 40)
        self.assertEqual(s["empty"], 1)

    def test_unreachable_is_counted_over_all_systems(self):
        per = {"a": [{"id": "q1", "rank": 1}, {"id": "q2", "rank": None}, {"id": "q3", "rank": None}],
               "b": [{"id": "q1", "rank": None}, {"id": "q2", "rank": 4}, {"id": "q3", "rank": None}]}
        self.assertEqual(common.unreachable(per), ["q3"])

    def test_query_terms_split_lowercase_distinct_no_stopword_removal(self):
        self.assertEqual(common.query_terms("FileName FileDef base-name the The a x"), ["filename", "filedef", "base", "name", "the"])
        self.assertEqual(common.query_terms("?!"), [])

    def test_rank_by_term_coverage_orders_by_distinct_terms_then_count_then_path(self):
        per = {"a": {"p1": 5, "p2": 1, "p3": 1}, "b": {"p2": 1, "p3": 1, "p4": 9}, "c": {"p3": 4}}
        # p3 has 3 terms; p2 has 2 (total 2); p1 has 1 (5); p4 has 1 (9)
        self.assertEqual(common.rank_by_term_coverage(per), ["p3", "p2", "p4", "p1"])

    def test_dedup_keep_order(self):
        self.assertEqual(common.dedup_keep_order(["a", "b", "a", "c", "b"]), ["a", "b", "c"])

    def test_parse_lynx_table_strips_source_and_collapses(self):
        txt = ("UID|PATH|LINES|IN|SNIPPET|MATCHES\nC-14|doxygen/src/a.h|1-3||x|1\nC-2Z|doxygen/src/b\\|h.cpp|4-9||y|2\n"
               "3|doxygen/src/a.h|7-9||z|1\n3 result(s) (MATCHES = matched chunks in fetched window)\nNext: read_file_lines(uid=<UID>)")
        self.assertEqual(common.parse_lynx_table(txt, "doxygen"), ["src/a.h", "src/b|h.cpp"])
        self.assertEqual(common.parse_lynx_table("no results", "x"), [])


class Hit20Test(unittest.TestCase):
    def test_pooled_block_shows_all_four_cutoffs(self):
        rows = {("a", "x", "question"): [{"rank": 1, "n_results": 20, "latency_ms": 1}, {"rank": 15, "n_results": 20, "latency_ms": 1}],
                ("b", "x", "question"): [{"rank": None, "n_results": 0, "latency_ms": 1}, {"rank": 7, "n_results": 20, "latency_ms": 1}]}
        out = report2710.block("t", rows, ["a", "b"], "question", ["x", "y"])
        self.assertIn("| system | queries | hit@1 | hit@5 | hit@10 | hit@20 | MRR |", out[2])
        self.assertEqual(out[4], "| x | 4 | 0.250 | 0.250 | 0.500 | 0.750 | %.3f |" % ((1 + 1 / 15.0 + 1 / 7.0) / 4))
        self.assertEqual(len(out), 6)  # system y has no rows

    def test_lynx_adapter_limit_defaults_to_top_20(self):
        self.assertEqual(adapters.LynxAdapter("u", "r", "c", 0, "m").LIMIT, 20)
        self.assertEqual(adapters.LynxAdapter("u", "r", "c", 0, "m", limit=100).LIMIT, 100)


if __name__ == "__main__":
    # one run covers every test_competitor_bench_*.py module (the original 43 tests plus the agent keywords tests)
    names = ["test_competitor_bench_tuned", "test_competitor_bench_agent"]
    suite = unittest.TestSuite([unittest.defaultTestLoader.loadTestsFromModule(sys.modules[__name__])] +
                               [unittest.defaultTestLoader.loadTestsFromName(n) for n in names])
    sys.exit(0 if unittest.TextTestRunner().run(suite).wasSuccessful() else 1)
