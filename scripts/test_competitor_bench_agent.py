# @file_purpose Unit tests of the agent keywords form of the competitor benchmark: keyword file loading, attaching, report columns (split from test_competitor_bench.py)
# @keywords competitor benchmark unittest agent keywords question form attach load jsonl report bench
import os
import tempfile
import unittest

from test_competitor_bench_support import HERE
import common  # noqa: E402
import report2750  # noqa: E402


class AgentKeywordsTest(unittest.TestCase):
    def test_load_and_attach_keeps_question_and_marks_missing(self):
        with tempfile.TemporaryDirectory() as d:
            p = os.path.join(d, "k.jsonl")
            common.write_jsonl(p, [{"id": "a-1", "keywords": " rare word "}, {"id": "a-2", "keywords": ""}])
            kw = common.load_agent_keywords(p)
            self.assertEqual(kw, {"a-1": "rare word"})
            qs = common.attach_agent_keywords([{"id": "a-1", "question": "Q1?", "keywords": None}, {"id": "a-2", "question": "Q2?", "keywords": None},
                                               {"id": "a-3", "question": "Q3?", "keywords": None}], kw)
            self.assertEqual([q["agent_keywords"] for q in qs], ["rare word", None, None])
            self.assertEqual([q["question"] for q in qs], ["Q1?", "Q2?", "Q3?"])
            self.assertTrue(all(q["keywords"] is None for q in qs))

    def test_frozen_keyword_files_cover_all_dataset_queries(self):
        n = {}
        for c in ("scifact", "squad", "narrativeqa", "finqa", "legalquad"):
            kw = common.load_agent_keywords(os.path.join(HERE, "competitor_bench", "keywords", c + ".jsonl"))
            self.assertTrue(all(k.startswith(c + "-") for k in kw))
            n[c] = len(kw)
        self.assertEqual(sum(n.values()), 1400)

    def test_run_queries_uses_only_queries_with_agent_keywords(self):
        import bench

        class Fake:
            def __init__(self):
                self.seen = []

            def search(self, q):
                self.seen.append(q)
                return ["x.txt"]
        qs = common.attach_agent_keywords([{"id": "a-1", "question": "Q1?", "expected": ["x.txt"]}, {"id": "a-2", "question": "Q2?", "expected": ["y.txt"]}],
                                          {"a-1": "kw one"})
        ad = Fake()
        rows = bench.run_queries(ad, qs, common.AGENT_FORM)
        self.assertEqual([r["id"] for r in rows], ["a-1"])
        self.assertEqual(rows[0]["query"], "kw one")
        self.assertEqual(rows[0]["rank"], 1)
        self.assertNotIn("Q1?", ad.seen)

    def test_repeat_latency_median_spread_and_warmup(self):
        self.assertEqual(common.repeat_latency([10.0, 30.0, 20.0]), (20.0, 20.0))
        self.assertEqual(common.repeat_latency([100.0, 10.0, 12.0, 14.0], warmup=1), (12.0, 4.0))
        self.assertEqual(common.repeat_latency([4.0, 8.0]), (6.0, 4.0))
        with self.assertRaises(ValueError):
            common.repeat_latency([1.0, 2.0], warmup=2)

    def test_median_of_medians_and_p95_over_repeated_rows(self):
        import bench
        # 20 queries, query i has passes [100 (cold), i, i+2, i+4]; with warmup 1 the median of the kept passes is i+2
        passes = {i: [100.0, float(i), i + 2.0, i + 4.0] for i in range(1, 21)}

        class Fake:
            def search(self, q):
                return ["x.txt"]
        qs = [{"id": "q%d" % i, "keywords": str(i), "expected": ["x.txt"]} for i in range(1, 21)]
        # fixed clock: two reads per timed pass (start 0, end = the pass latency); the unmeasured warm-up searches read no clock
        seq = []
        for i in range(1, 21):
            for ms in passes[i]:
                seq += [0.0, ms / 1000.0]
        real = bench.time.perf_counter
        it = iter(seq)
        bench.time.perf_counter = lambda: next(it)
        try:
            rows = bench.run_queries(Fake(), qs, "keywords", repeat=4, warmup=1)
        finally:
            bench.time.perf_counter = real
        self.assertEqual([r["latency_ms"] for r in rows], [i + 2.0 for i in range(1, 21)])
        self.assertEqual({r["lat_spread_ms"] for r in rows}, {4.0})
        self.assertEqual(rows[0]["latencies_ms"], [100.0, 1.0, 3.0, 5.0])
        m = common.summarize(rows)
        self.assertEqual(m["lat_median_ms"], 12.0)  # nearest-rank median of 3..22
        self.assertEqual(m["lat_p95_ms"], 21.0)
        self.assertEqual((m["lat_spread_median_ms"], m["lat_spread_max_ms"]), (4.0, 4.0))

    def test_single_pass_rows_keep_their_shape_and_header_text(self):
        import bench

        class Fake:
            def search(self, q):
                return ["x.txt"]
        rows = bench.run_queries(Fake(), [{"id": "a", "keywords": "k", "expected": ["x.txt"]}], "keywords")
        self.assertEqual(set(rows[0]), {"id", "query", "expected", "top", "rank", "n_results", "latency_ms", "error"})
        self.assertNotIn("lat_spread_median_ms", common.summarize(rows))
        self.assertEqual(common.run_header(3, 1, "0.5 0.4 0.3", "0.6 0.5 0.4"),
                         "Latency: repeat N=3, warm-up K=1 (first K passes dropped); load average at start 0.5 0.4 0.3, at end 0.6 0.5 0.4")

    def test_same_id_comparison_drops_ids_without_both_rows(self):
        q = [{"id": "i1", "rank": 1}, {"id": "i2", "rank": None}, {"id": "i3", "rank": 2}]
        a = [{"id": "i3", "rank": 1}, {"id": "i1", "rank": 3}]
        x, y = report2750.same_ids(q, a)
        self.assertEqual([r["id"] for r in x], ["i1", "i3"])
        self.assertEqual([r["id"] for r in y], ["i3", "i1"])

    def test_report_loader_reads_agent_keywords_rows(self):
        import report
        with tempfile.TemporaryDirectory() as d:
            common.write_jsonl(os.path.join(d, "rows_finqa_rg_rank_agent_keywords.jsonl"), [{"id": "f-1", "rank": 1}])
            rows, _ = report.load([d])
            self.assertIn(("finqa", "rg_rank", "agent_keywords"), rows)
