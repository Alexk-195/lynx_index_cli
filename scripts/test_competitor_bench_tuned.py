# @file_purpose Unit tests of the tuned OR-query variants (zoekt_or, fts5_or) and the regression verdict of the competitor benchmark (split from test_competitor_bench.py)
# @keywords competitor benchmark unittest tuned OR query zoekt_or fts5_or regress verdict forbidden ports ticket 2693
import json
import os
import tempfile
import unittest

import test_competitor_bench_support  # noqa: F401  (puts scripts/competitor_bench on sys.path)
import adapters  # noqa: E402
import common  # noqa: E402


class TunedOrQueryTest(unittest.TestCase):
    """Ticket 2693: OR query construction of the tuned variants zoekt_or and fts5_or."""

    def test_several_terms_are_ored_and_stop_words_stay(self):
        self.assertEqual(common.fts5_or_query("how does the denoising work"), '"how" OR "does" OR "the" OR "denoising" OR "work"')
        self.assertEqual(common.zoekt_or_query("how does the denoising work"), '("how" or "does" or "the" or "denoising" or "work")')

    def test_single_term_has_no_operator_and_no_parentheses_for_zoekt(self):
        self.assertEqual(common.fts5_or_query("denoising"), '"denoising"')
        self.assertEqual(common.zoekt_or_query("denoising"), '"denoising"')

    def test_empty_blank_and_punctuation_only_queries_give_no_query(self):
        for q in ("", "   ", " ? - ", "() ."):
            self.assertEqual(common.fts5_or_query(q), "")
            self.assertEqual(common.zoekt_or_query(q), "")

    def test_special_characters_are_quoted_not_syntax(self):
        # operator words, field prefixes, negation and parentheses are literal terms
        self.assertEqual(common.zoekt_or_query('a or -b file:x f(y)'), '("a" or "or" or "-b" or "file:x" or "f\\\\(y\\\\)")')
        self.assertEqual(common.fts5_or_query('a OR -b col:x f(y)'), '"a" OR "OR" OR "-b" OR "col:x" OR "f(y)"')
        # Zoekt reads a term as a regex: metacharacters are escaped (regex level), then backslash and quote again for the string lexer
        self.assertEqual(common.zoekt_or_query('(E. +1 c++'), '("\\\\(E\\\\." or "\\\\+1" or "c\\\\+\\\\+")')
        self.assertEqual(common.zoekt_or_query('say "hi" a\\b'), '("say" or "\\"hi\\"" or "a\\\\\\\\b")')
        self.assertEqual(common.fts5_or_query('say "hi"'), '"say" OR """hi"""')

    def test_fts5_or_matches_more_than_the_and_default(self):
        import sqlite3
        db = sqlite3.connect(":memory:")
        db.execute("CREATE VIRTUAL TABLE docs USING fts5(path UNINDEXED, body)")
        db.executemany("INSERT INTO docs VALUES (?, ?)", [("a", "red apple"), ("b", "green pear"), ("c", "red pear")])
        ad = adapters.Fts5OrAdapter()
        ad.db = db
        self.assertEqual(sorted(ad.search("red pear banana")), ["a", "b", "c"])
        self.assertEqual(adapters.Fts5Adapter._match(ad, "red pear"), '"red" "pear"')
        self.assertEqual(ad.search("   "), [])

    def test_tuned_rows_stay_out_of_the_default_table(self):
        import bench
        base = {"corpus": "c", "form": "question", "n": 2, "files": 5, "hit@1": 0.5, "hit@5": 0.5, "hit@10": 0.5, "hit@20": 0.5, "mrr": 0.5,
                "lat_median_ms": 1, "lat_p95_ms": 2, "empty": 0, "errors": 0, "build_s": 1, "index_bytes": 1}
        summary = [dict(base, system="zoekt"), dict(base, system="zoekt_or", **{"hit@1": 0.9}), dict(base, system="sqlite_fts5")]
        with tempfile.TemporaryDirectory() as d:
            import io
            import contextlib
            with contextlib.redirect_stdout(io.StringIO()):
                bench.write_tables(d, summary)
            text = open(os.path.join(d, "tables.md")).read()
        head, _, tail = text.partition("Tuned variants (not comparable to the default table)")
        self.assertIn("| zoekt |", head)
        self.assertNotIn("zoekt_or", head)
        self.assertIn("| zoekt |", tail)
        self.assertIn("| zoekt_or |", tail)
        self.assertNotIn("sqlite_fts5", tail)

    def test_default_system_list_has_no_tuned_variant(self):
        import bench
        self.assertTrue(set(common.TUNED).isdisjoint("lynx,rg_rank,rg_all,zoekt,zoekt_ctags,tantivy,sqlite_fts5,typesense".split(",")))
        self.assertIn("zoekt_or", common.TUNED)


class RegressVerdictTest(unittest.TestCase):
    BASE = {"alpha": {"hit@1": 0.80, "hit@5": 0.95, "mrr": 0.86}, "beta": {"hit@1": 0.40, "hit@5": 0.55, "mrr": 0.47}}

    def test_identical_numbers_are_ok(self):
        import regress
        v, code, rows = regress.verdict(dict(self.BASE), self.BASE)
        self.assertEqual((v, code), ("OK", 0))
        self.assertTrue(all(r["delta"] == {"hit@1": 0.0, "hit@5": 0.0, "mrr": 0.0} for r in rows))

    def test_drop_at_the_margin_is_ok_beyond_it_is_look(self):
        import regress
        at = {"alpha": {"hit@1": 0.76, "hit@5": 0.95, "mrr": 0.83}}      # exactly 4 points and 0.03: not more than
        self.assertEqual(regress.verdict(at, self.BASE)[:2], ("OK", 0))
        hit = {"alpha": {"hit@1": 0.7599, "hit@5": 0.95, "mrr": 0.86}}   # hit@1 drop above 0.04
        self.assertEqual(regress.verdict(hit, self.BASE)[:2], ("LOOK", 1))
        mrr = {"alpha": {"hit@1": 0.80, "hit@5": 0.95, "mrr": 0.829}}    # MRR drop above 0.03
        self.assertEqual(regress.verdict(mrr, self.BASE)[:2], ("LOOK", 1))

    def test_hit5_drop_alone_and_improvements_do_not_trigger(self):
        import regress
        cur = {"alpha": {"hit@1": 0.90, "hit@5": 0.60, "mrr": 0.95}}
        self.assertEqual(regress.verdict(cur, self.BASE)[:2], ("OK", 0))

    def test_one_bad_set_makes_the_run_look_and_missing_baseline_is_reported(self):
        import regress
        cur = {"alpha": dict(self.BASE["alpha"]), "beta": {"hit@1": 0.30, "hit@5": 0.55, "mrr": 0.47}, "gamma": {"hit@1": 0.1, "hit@5": 0.1, "mrr": 0.1}}
        v, code, rows = regress.verdict(cur, self.BASE)
        self.assertEqual((v, code), ("LOOK", 1))
        self.assertEqual([r["look"] for r in rows], [False, True, False])
        self.assertIsNone(rows[2]["delta"])
        txt = regress.format_report(v, rows, [("delta", "prepared data missing")])
        self.assertIn("VERDICT: LOOK", txt)
        self.assertIn("delta", txt)
        self.assertIn("no baseline", txt)

    def test_shipped_baseline_covers_the_sets_and_never_uses_live_ports(self):
        import regress
        b = json.load(open(regress.BASELINE))
        self.assertEqual(set(b["sets"]), set(regress.SETS))
        for p in (7700, 7701, 7815, 8765):
            self.assertIn(p, regress.FORBIDDEN_PORTS)
            with self.assertRaises(SystemExit):
                regress.check_ports([p])
