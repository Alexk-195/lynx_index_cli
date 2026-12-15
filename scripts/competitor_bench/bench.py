# @file_purpose Driver of the competitor benchmark (ticket 2640): runs queries through adapters, writes per-query rows, metric tables and unreachable lists under analysis_data/
# @keywords competitor benchmark driver hit@k MRR latency index build size unreachable table rows jsonl one command run
"""Usage: bench.py --work DIR [--corpora a,b] [--systems lynx,rg_rank,...] [--forms keywords,question] [--out DIR]
Needs the services of run_benchmark.sh (scratch Meilisearch + lynx MCP server, Zoekt webserver, Typesense) for the systems
that use them. One result row per query: top-k paths, rank of the expected path, latency."""
import argparse
import json
import os
import sys
import time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import adapters as A  # noqa: E402
import common  # noqa: E402

ROOT = os.path.abspath(os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", ".."))
CODE = ("opencv", "doxygen", "linux", "cgal")
WARMUP = 10


def make_adapters(a, names):
    out = {}
    for n in names:
        if n == "lynx":
            out[n] = lambda c: A.LynxAdapter(a.lynx_url, ROOT, a.lynx_cfg, 512 if c in CODE else 0, a.meili_url, limit=a.lynx_limit)
        elif n in ("rg_rank", "rg_all"):
            out[n] = lambda c, n=n: A.RgAdapter(a.rg, n[3:])
        elif n == "zoekt":
            out[n] = lambda c: A.ZoektAdapter(a.zoekt_bin, a.zoekt_index, a.zoekt_url)
        elif n == "zoekt_or":
            out[n] = lambda c: A.ZoektOrAdapter(a.zoekt_bin, a.zoekt_index, a.zoekt_url)
        elif n == "fts5_or":
            out[n] = lambda c: A.Fts5OrAdapter()
        elif n == "zoekt_ctags":
            out[n] = lambda c: A.ZoektAdapter(a.zoekt_bin, a.zoekt_index + "_ctags", a.zoekt_ctags_url, "zoekt_ctags", a.ctags_dir)
        elif n == "tantivy":
            out[n] = lambda c: A.TantivyAdapter(a.tantivy_py)
        elif n == "sqlite_fts5":
            out[n] = lambda c: A.Fts5Adapter()
        elif n == "typesense":
            out[n] = lambda c: A.TypesenseAdapter(a.typesense_url, a.typesense_key, a.typesense_data)
        else:
            raise SystemExit("unknown system " + n)
    return out


def run_queries(ad, queries, form, repeat=1, warmup=0):
    """Warm-up on the first WARMUP queries (unmeasured), then `repeat` measured passes over every query (ticket 2692). Returns rows.
    repeat=1 is the single pass of before (rows unchanged). With repeat>1 `latency_ms` is the median of the passes after dropping the first
    `warmup` ones, `lat_spread_ms` is max-min of those passes and `latencies_ms` lists all passes; the results (top, rank) are those of the last pass."""
    qs = [(q, q.get(form)) for q in queries if q.get(form)]
    for q, s in qs[:WARMUP]:
        try:
            ad.search(s)
        except Exception:
            pass
    rows = []
    for q, s in qs:
        samples = []
        for _ in range(repeat):
            err = None
            t = time.perf_counter()
            try:
                res = ad.search(s)
            except Exception as e:  # a failing query is an empty answer, counted and flagged
                res, err = [], str(e)[:200]
            samples.append((time.perf_counter() - t) * 1000.0)
        ms = samples[0]
        row = {"id": q["id"], "query": s, "expected": q["expected"], "top": res[:common.MAX_K],
               "rank": common.rank_of(res, q["expected"]), "n_results": len(res), "latency_ms": round(ms, 3), "error": err}
        if repeat > 1:
            med, spread = common.repeat_latency(samples, warmup)
            row.update({"latency_ms": round(med, 3), "lat_spread_ms": round(spread, 3), "latencies_ms": [round(x, 3) for x in samples]})
        rows.append(row)
    return rows


def fmt_size(b):
    return "n/a" if b is None else ("%.1f MB" % (b / 1048576.0))


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--work", required=True)
    ap.add_argument("--corpora", default="doxygen,opencv")
    ap.add_argument("--systems", default="lynx,rg_rank,rg_all,zoekt,zoekt_ctags,tantivy,sqlite_fts5,typesense")
    ap.add_argument("--variants", default="", choices=["", "tuned"], help="tuned: also run the OR variants zoekt_or and fts5_or (ticket 2693), shown in a separate table next to the default rows of the same tools; default: none")
    ap.add_argument("--forms", default="keywords,question")
    ap.add_argument("--keywords_dir", default=os.path.join(ROOT, "scripts", "competitor_bench", "keywords"), help="frozen agent keyword files <corpus>.jsonl for form agent_keywords (ticket 2750)")
    ap.add_argument("--out", default=None)
    ap.add_argument("--repeat", type=int, default=1, help="every query runs N times per tool; latency = median of the passes, table adds the spread (ticket 2692); 1 = single pass, output unchanged")
    ap.add_argument("--warmup", type=int, default=0, help="with --repeat N: drop the first K passes of every query from the latency (default 0: all N passes count); K < N")
    ap.add_argument("--limit_queries", type=int, default=0)
    ap.add_argument("--sample", type=int, default=0, help="fixed-seed sample of N queries for the corpora in --sample_corpora (ticket 2703); ids go to sample_<corpus>.json")
    ap.add_argument("--sample_seed", type=int, default=2703)
    ap.add_argument("--sample_corpora", default="scifact,squad,narrativeqa,finqa,legalquad")
    ap.add_argument("--lynx_url", default="http://127.0.0.1:7745/mcp")
    ap.add_argument("--lynx_cfg", default=None)
    ap.add_argument("--lynx_limit", type=int, default=common.MAX_K, help="lynx search `limit` (chunks, collapsed to files, then cut to 20); ticket 2710 sensitivity run uses a larger value")
    ap.add_argument("--meili_url", default="http://127.0.0.1:7740")
    ap.add_argument("--rg", default=None)
    ap.add_argument("--zoekt_bin", default=None)
    ap.add_argument("--zoekt_index", default=None)
    ap.add_argument("--zoekt_url", default="http://127.0.0.1:7748")
    ap.add_argument("--zoekt_ctags_url", default="http://127.0.0.1:7742")
    ap.add_argument("--ctags_dir", default=None)
    ap.add_argument("--tantivy_py", default=None)
    ap.add_argument("--typesense_url", default="http://127.0.0.1:7747")
    ap.add_argument("--typesense_key", default="tskey")
    ap.add_argument("--typesense_data", default=None)
    a = ap.parse_args()
    w = a.work
    if a.repeat < 1 or a.warmup < 0 or a.warmup >= a.repeat:
        raise SystemExit("need --repeat N >= 1 and 0 <= --warmup K < N")
    load_start = common.read_loadavg()
    if a.repeat > 1:
        print(common.run_header(a.repeat, a.warmup, load_start), flush=True)
    a.rg = a.rg or os.path.join(w, "..", "tools", "rg", "rg")
    a.zoekt_bin = a.zoekt_bin or os.path.join(w, "..", "tools", "gobin")
    a.zoekt_index = a.zoekt_index or os.path.join(w, "idx", "zoekt")
    a.ctags_dir = a.ctags_dir or os.path.join(w, "..", "tools", "ctagsbin")
    a.tantivy_py = a.tantivy_py or os.path.join(w, "..", "tools", "py")
    a.typesense_data = a.typesense_data or os.path.join(w, "..", "ts_run", "data")
    a.lynx_cfg = a.lynx_cfg or os.path.join(w, "..", "lynx", "cfg.json")
    out = a.out or os.path.join(ROOT, "analysis_data", "competitor_bench", time.strftime("%Y%m%d-%H%M%S"))
    os.makedirs(out, exist_ok=True)
    state = os.path.join(w, "idx")
    os.makedirs(state, exist_ok=True)
    names = a.systems.split(",")
    if a.variants == "tuned":
        names += [n for n in common.TUNED if n not in names]
    factories = make_adapters(a, names)
    forms = a.forms.split(",")
    summary = []
    for corpus in a.corpora.split(","):
        base = common.corpus_of(corpus)  # a query set such as doxygen_prose runs on the files and indexes of its base corpus (ticket 2694)
        cdir = os.path.join(w, "corpora", base)
        queries = common.read_jsonl(os.path.join(w, "queries", corpus + ".jsonl"))
        if common.AGENT_FORM in forms:
            kwf = os.path.join(a.keywords_dir, corpus + ".jsonl")
            if os.path.exists(kwf):
                common.attach_agent_keywords(queries, common.load_agent_keywords(kwf))
        if a.limit_queries:
            queries = queries[:a.limit_queries]
        if a.sample and corpus in a.sample_corpora.split(","):
            queries = common.sample_queries(queries, a.sample, a.sample_seed)
            with open(os.path.join(out, "sample_%s.json" % corpus), "w") as f:
                json.dump({"corpus": corpus, "seed": a.sample_seed, "n": len(queries), "ids": [q["id"] for q in queries]}, f)
        nfiles = sum(1 for _ in A.iter_files(cdir))
        per_form_rows = {f: {} for f in forms}
        for sysname, fac in factories.items():
            ad = fac(base)
            try:
                b = ad.build(cdir, base, state)
            except Exception as e:
                print("[%s/%s] BUILD FAILED: %s" % (corpus, sysname, e), flush=True)
                summary.append({"corpus": corpus, "system": sysname, "form": "-", "error": "build failed: %s" % str(e)[:300]})
                continue
            print("[%s/%s] built: %s" % (corpus, sysname, b), flush=True)
            for form in forms:
                rows = run_queries(ad, queries, form, a.repeat, a.warmup)
                if not rows:
                    continue
                per_form_rows[form][sysname] = rows
                common.write_jsonl(os.path.join(out, "rows_%s_%s_%s.jsonl" % (corpus, sysname, form)), rows)
                s = common.summarize(rows)
                s.update({"corpus": corpus, "system": sysname, "form": form, "files": nfiles, "errors": sum(1 for r in rows if r["error"])})
                s.update({"build_s": b["build_s"], "index_bytes": b["size_bytes"], "build_note": b["note"]})
                summary.append(s)
                print("[%s/%s/%s] %s" % (corpus, sysname, form, {k: s[k] for k in ("n", "hit@1", "hit@5", "hit@10", "hit@20", "mrr", "lat_median_ms", "empty")}), flush=True)
        for form, per in per_form_rows.items():
            per = {k: v for k, v in per.items() if k not in common.TUNED}  # tuned variants never change the default unreachable list
            if per:
                un = common.unreachable(per)
                qtext = {q["id"]: q.get(form) for q in queries}
                summary.append({"corpus": corpus, "form": form, "system": "_unreachable", "ids": un, "queries": [qtext[i] for i in un]})
    with open(os.path.join(out, "summary.json"), "w") as f:
        json.dump(summary, f, indent=1)
    header = None
    if a.repeat > 1:
        header = common.run_header(a.repeat, a.warmup, load_start, common.read_loadavg())
        with open(os.path.join(out, "run_meta.json"), "w") as f:
            json.dump({"repeat": a.repeat, "warmup": a.warmup, "load_start": load_start, "load_end": common.read_loadavg(), "header": header}, f)
    write_tables(out, summary, header)
    print("results in", out)


def _table_rows(rs):
    lines = []
    rep = any("lat_spread_median_ms" in s for s in rs)  # repeated run: median of the per-query medians, p95 of them, spread between repeats
    lines.append("| system | hit@1 | hit@5 | hit@10 | hit@20 | MRR | median ms | p95 ms |%s empty | errors | build s | index size |" % (" spread med/max ms |" if rep else ""))
    lines.append("|---|---|---|---|---|---|---|---|%s---|---|---|---|" % ("---|" if rep else ""))
    for s in rs:
        sp = (" %s / %s |" % (s.get("lat_spread_median_ms"), s.get("lat_spread_max_ms"))) if rep else ""
        lines.append("| %s | %.3f | %.3f | %.3f | %.3f | %.3f | %s | %s |%s %d | %d | %s | %s |" % (
            s["system"], s["hit@1"], s["hit@5"], s["hit@10"], s["hit@20"], s["mrr"], s["lat_median_ms"], s["lat_p95_ms"], sp, s["empty"],
            s["errors"], s["build_s"], fmt_size(s["index_bytes"])))
    return lines


def write_tables(out, summary, header=None):
    lines = [header, ""] if header else []
    for corpus in dict.fromkeys(s["corpus"] for s in summary):
        for form in ("keywords", "question", common.AGENT_FORM):
            allrs = [s for s in summary if s["corpus"] == corpus and s.get("form") == form and s["system"] != "_unreachable" and "hit@1" in s]
            rs = [s for s in allrs if s["system"] not in common.TUNED]  # tuned variants never share the default table (ticket 2693)
            tuned = [s for s in allrs if s["system"] in common.TUNED]
            if not allrs:
                continue
            if rs:
                lines.append("### %s, query form: %s (%d queries, %d files)\n" % (corpus, form, rs[0]["n"], rs[0]["files"]))
                lines.extend(_table_rows(rs))
            if tuned:
                lines.append("")
                lines.append("### %s, query form: %s: Tuned variants (not comparable to the default table) (%d queries)\n" % (corpus, form, tuned[0]["n"]))
                pairs = []
                for t in tuned:
                    pairs += [s for s in rs if s["system"] == common.TUNED[t["system"]]] + [t]
                lines.extend(_table_rows(pairs))
            u = [s for s in summary if s["corpus"] == corpus and s.get("form") == form and s["system"] == "_unreachable"]
            if u:
                lines.append("\nUnreachable by every system (top 20): %d: %s\n" % (len(u[0]["ids"]), ", ".join(u[0]["ids"])))
            lines.append("")
    with open(os.path.join(out, "tables.md"), "w") as f:
        f.write("\n".join(lines))
    print("\n".join(lines))


if __name__ == "__main__":
    main()
