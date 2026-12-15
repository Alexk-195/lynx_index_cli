#!/usr/bin/env python3
# @file_purpose Ticket 1700: offline analysis of the chunk dump - failure table, file-aggregation functions vs max, robustness checks
# @keywords aggregation max sum top-k RRF density path_depth leave-one-source-out Hit@10 MRR failure analysis offline dump ticket 1700
"""Offline experiments on analysis_data/chunk_dump.jsonl (made by scripts/dump_chunks.py). No Meili access needed.

  scripts/analyze_aggregation.py [--dump analysis_data/chunk_dump.jsonl] [failures|compare|loso|levers|all]

A file ranking is built from the chunk list (rank order, ranking score) by an aggregation function; ties are broken by the
best chunk rank, like Meili's distinct. Metrics: Hit@1/5/10/20 and MRR on the top-20 file ranking (expected may list several
acceptable files; the best rank counts). Standard library only.
"""
import argparse, json, math, os, random, sys
from collections import defaultdict

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))


def load(path):
    return [json.loads(l) for l in open(path, encoding="utf-8")]


def is_expected(rec, p):
    rel = p.split("/", 1)[1] if "/" in p else p
    return rel in rec["expected"] or p in rec["expected"]


def rank_of(rec, files):
    for i, f in enumerate(files[:20]):
        if is_expected(rec, f):
            return i + 1
    return 0


def by_file(chunks):
    d = defaultdict(list)
    for c in chunks:
        d[c["path"]].append(c)
    return d


# ---- aggregation functions: (rec, chunks_of_file(sorted by rank), ) -> score (higher = better)
def f_max(rec, cs): return cs[0]["score"]
def sum_k(k): return lambda rec, cs: sum(c["score"] for c in cs[:k])
def mean_k(k): return lambda rec, cs: sum(c["score"] for c in cs[:k]) / min(k, len(cs))
def max_log(a): return lambda rec, cs: cs[0]["score"] + a * math.log(1 + len(cs))
def max_extra(a, k=3):  # max + a * (second..k-th chunk scores)
    return lambda rec, cs: cs[0]["score"] + a * sum(c["score"] for c in cs[1:k])
def density(a):
    return lambda rec, cs: cs[0]["score"] + a * len(cs) / max(1, rec["file_chunks"].get(cs[0]["path"], 1))
def rrf(k): return lambda rec, cs: sum(1.0 / (k + c["rank"]) for c in cs)
def depth_pen(a): return lambda rec, cs: cs[0]["score"] - a * (cs[0]["depth"] or 0)
def depth_bonus(a): return lambda rec, cs: cs[0]["score"] + a * (cs[0]["depth"] or 0)
def generic_pen(a):  # penalise files with many chunks matching nothing special: big files
    return lambda rec, cs: cs[0]["score"] - a * math.log(1 + rec["file_chunks"].get(cs[0]["path"], 1))


def rank_files(rec, fn, chunks=None):
    chunks = rec["chunks"] if chunks is None else chunks
    groups = by_file(chunks)
    scored = [(-fn(rec, cs), cs[0]["rank"], p) for p, cs in groups.items()]
    scored.sort()
    return [p for _, _, p in scored]


def metrics(recs, fn, chunks_key="chunks"):
    ranks = [rank_of(r, rank_files(r, fn, r[chunks_key])) for r in recs]
    return summarize(ranks), ranks


def summarize(ranks):
    n = len(ranks)
    h = lambda k: sum(1 for r in ranks if 0 < r <= k) / n * 100
    return {"n": n, "h1": h(1), "h5": h(5), "h10": h(10), "h20": h(20),
            "mrr": sum(1 / r for r in ranks if r) / n}


def fmt(s):
    return f"{s['h1']:5.1f} {s['h5']:5.1f} {s['h10']:5.1f} {s['h20']:5.1f} {s['mrr']:.4f}"


FUNCS = [
    ("max (today)", None, f_max),
    ("sum top2", None, sum_k(2)), ("sum top3", None, sum_k(3)),
    ("mean top2", None, mean_k(2)), ("mean top3", None, mean_k(3)),
    ("max+a*log(1+n)", [0.0005, 0.001, 0.002, 0.005, 0.01, 0.02, 0.05], max_log),
    ("max+a*(2nd+3rd)", [0.01, 0.03, 0.1, 0.3], max_extra),
    ("max+a*n/file_chunks", [0.01, 0.03, 0.1, 0.3, 1.0], density),
    ("RRF k", [10, 30, 60], rrf),
    ("max-a*path_depth", [0.0005, 0.001, 0.003, 0.01], depth_pen),
    ("max+a*path_depth", [0.0005, 0.001, 0.003, 0.01], depth_bonus),
    ("max-a*log(file_chunks)", [0.001, 0.003, 0.01, 0.03], generic_pen),
]


def variants():
    for name, params, mk in FUNCS:
        if params is None:
            yield name, mk
        else:
            for p in params:
                yield f"{name} {p}", mk(p)


def sources(recs): return sorted({r["source"] for r in recs})


def baseline_check(recs):
    bad = 0
    for r in recs:
        mine = rank_of(r, rank_files(r, f_max))
        real = rank_of(r, [c["path"] for c in r["collapsed"]])
        if mine != real:
            bad += 1
    return bad


def cmd_failures(recs):
    print(f"## Baseline consistency: queries where offline max rank != Meili distinct rank: {baseline_check(recs)} / {len(recs)}\n")
    miss_chunk = [r for r in recs if not any(is_expected(r, c["path"]) for c in r["chunks"])]
    print(f"Expected file absent from the {len(recs[0]['chunks'])}-chunk dump: {len(miss_chunk)} queries\n")
    rows = []
    for r in recs:
        coll = [c["path"] for c in r["collapsed"]]
        rk = rank_of(r, coll)
        rk_deep = next((i + 1 for i, p in enumerate(coll) if is_expected(r, p)), 0)
        if 0 < rk <= 5:
            continue
        g = by_file(r["chunks"])
        exp_files = [p for p in g if is_expected(r, p)]
        best = min((g[p][0] for p in exp_files), key=lambda c: c["rank"], default=None)
        # chunk-level (collapse=false) rank of the first chunk of the expected file
        chunk_rank = best["rank"] if best else 0
        fr = rank_files(r, f_max)
        print(f"### {r['file']} #{r['num']}  [{r['source']}]  collapsed rank {rk or 'MISS'} (deep distinct rank {rk_deep or '>100'})")
        print(f"query keywords: `{r['keywords']}`   expected: {r['expected']}")
        if not best:
            print("  expected file not in chunk dump\n")
            rows.append((r, rk, rk_deep, 0, None, 0, 0))
            continue
        n_exp = len(g[best["path"]])
        top5 = fr[:5]
        det = best.get("details") or {}
        print(f"  expected best chunk: chunk-rank {chunk_rank}, score {best['score']:.4f}, chunks of file in dump {n_exp} "
              f"(file has {r['file_chunks'].get(best['path'])} chunks), path_depth {best['depth']}")
        print("  details: " + ", ".join(f"{k}={v.get('score', v.get('value'))!s:.6}" for k, v in det.items()))
        kwt = [t.lower() for t in r["keywords"].split()]
        inpath = [t for t in kwt if t in best["path"].lower()]
        print(f"  query terms in path: {inpath or '-'}")
        crowd = sum(1 for c in r["chunks"] if c["rank"] < chunk_rank and not is_expected(r, c["path"]))
        distinct_above = len({c["path"] for c in r["chunks"] if c["rank"] < chunk_rank and not is_expected(r, c["path"])})
        print(f"  chunks of other files above it: {crowd} (from {distinct_above} distinct files)")
        print("  files above (path, max score, #chunks in dump, differing rules vs expected):")
        for p in fr:
            if is_expected(r, p):
                break
            c0 = g[p][0]
            d0 = c0.get("details") or {}
            diffs = [k for k in det if (d0.get(k, {}).get("score", d0.get(k, {}).get("value")) !=
                                        det[k].get("score", det[k].get("value")))]
            print(f"    {p}  {c0['score']:.4f}  n={len(g[p])}  diff: {','.join(diffs) or 'none'}")
            if len([1 for _ in fr[:fr.index(p)+1]]) >= 12: break
        print()
        rows.append((r, rk, rk_deep, chunk_rank, best, n_exp, crowd))
    print("## Summary table (collapsed rank > 5)\n")
    print("| set | # | collapsed rank | best chunk rank (no collapse) | best chunk score | #chunks of expected | chunks of other files above | in path |")
    print("|---|---|---|---|---|---|---|---|")
    for r, rk, rkd, cr, b, n, crowd in rows:
        kwt = [t.lower() for t in r["keywords"].split()]
        ip = ",".join(t for t in kwt if b and t in b["path"].lower()) or "-"
        print(f"| {r['file'][:-3]} | {r['num']} | {rk or 'MISS'} | {cr or '-'} | {b['score']:.4f} | {n} | {crowd} | {ip} |" if b else
              f"| {r['file'][:-3]} | {r['num']} | {rk or 'MISS'} | - | - | 0 | - | - |")


def cmd_compare(recs):
    print("## Overall (n=%d): Hit@1 Hit@5 Hit@10 Hit@20 MRR\n" % len(recs))
    base_ranks = None
    results = {}
    for name, fn in variants():
        s, ranks = metrics(recs, fn)
        results[name] = (s, ranks)
        if base_ranks is None: base_ranks = ranks
        gain = sum(1 for a, b in zip(ranks, base_ranks) if (0 < a <= 10) and not (0 < b <= 10))
        lost = sum(1 for a, b in zip(ranks, base_ranks) if (0 < b <= 10) and not (0 < a <= 10))
        g5 = sum(1 for a, b in zip(ranks, base_ranks) if (0 < a <= 5) and not (0 < b <= 5))
        l5 = sum(1 for a, b in zip(ranks, base_ranks) if (0 < b <= 5) and not (0 < a <= 5))
        print(f"{name:32s} {fmt(s)}   @10 +{gain}/-{lost}  @5 +{g5}/-{l5}")
    print("\n## Per source (best/representative variants)\n")
    for src in sources(recs):
        sub = [r for r in recs if r["source"] == src]
        print(f"[{src}] n={len(sub)}")
        for name, fn in variants():
            if name in ("max (today)", "sum top2", "sum top3", "mean top2", "max+a*log(1+n) 0.002", "max+a*log(1+n) 0.01",
                        "max+a*n/file_chunks 0.1", "RRF k 60", "max-a*path_depth 0.001"):
                print(f"  {name:30s} {fmt(metrics(sub, fn)[0])}")
    return results


def cmd_loso(recs):
    print("## Leave-one-source-out: for each parametrised family pick the parameter maximising (Hit@10, Hit@5, MRR) on the"
          " other sources, then score it on the held-out source; pooled over held-out sources vs max.\n")
    srcs = sources(recs)
    fams = [(n, p, mk) for n, p, mk in FUNCS if p is not None] + [(n, None, mk) for n, p, mk in FUNCS if p is None and n != "max (today)"]
    base_ranks = []
    for s in srcs:
        base_ranks += metrics([r for r in recs if r["source"] == s], f_max)[1]
    b = summarize(base_ranks)
    print(f"{'max (today)':32s} {fmt(b)}")
    for name, params, mk in fams:
        ranks_all = []; picks = []
        for held in srcs:
            train = [r for r in recs if r["source"] != held]
            test = [r for r in recs if r["source"] == held]
            cands = [(None, mk)] if params is None else [(p, mk(p)) for p in params]
            def key(c):
                s = metrics(train, c[1])[0]
                return (s["h10"], s["h5"], s["mrr"])
            best = max(cands, key=key)
            picks.append(best[0])
            ranks_all += metrics(test, best[1])[1]
        s = summarize(ranks_all)
        print(f"{name:32s} {fmt(s)}   picks {picks}")
    print("\n## Random 50/50 splits (200x): pick best parameter on train half, report test-half delta (Hit@10 pp, MRR) vs max\n")
    rnd = random.Random(1700)
    for name, params, mk in fams:
        d10 = []; dm = []; d5 = []
        for _ in range(200):
            idx = list(range(len(recs))); rnd.shuffle(idx)
            tr = [recs[i] for i in idx[:len(idx)//2]]; te = [recs[i] for i in idx[len(idx)//2:]]
            cands = [mk] if params is None else [mk(p) for p in params]
            best = max(cands, key=lambda f: (lambda s: (s["h10"], s["h5"], s["mrr"]))(metrics(tr, f)[0]))
            a = metrics(te, best)[0]; bb = metrics(te, f_max)[0]
            d10.append(a["h10"] - bb["h10"]); d5.append(a["h5"] - bb["h5"]); dm.append(a["mrr"] - bb["mrr"])
        m = lambda x: sum(x) / len(x)
        print(f"{name:32s} dHit@5 {m(d5):+.2f}  dHit@10 {m(d10):+.2f} (>0 in {sum(1 for x in d10 if x>0)}, <0 in {sum(1 for x in d10 if x<0)} of 200)  dMRR {m(dm):+.4f}")


def cmd_levers(recs):
    print("## Lever: dump depth. Rank of expected in file ranking when only the first N chunks are visible (max aggregation)\n")
    for depth in (20, 50, 100, 200, 500):
        ranks = [rank_of(r, rank_files(r, f_max, r["chunks"][:depth])) for r in recs]
        print(f"chunks<= {depth:3d}: {fmt(summarize(ranks))}")
    print("\n## Lever: matchingStrategy (max over deduped chunk lists of depth 200; 'frequency' = committed default, from 500-chunk dump cut to 200)\n")
    for name, key in (("frequency", "chunks"), ("last", "chunks_last"), ("all", "chunks_all")):
        recs2 = recs
        ranks = [rank_of(r, rank_files(r, f_max, r[key][:200])) for r in recs2]
        print(f"{name:10s} {fmt(summarize(ranks))}")
    print("\n## Lever: collapse true vs false (distinct list as Meili returns it vs raw chunk list read as files, first 20 results)\n")
    raw = []
    for r in recs:
        files = [c["path"] for c in r["chunks"][:20]]
        raw.append(rank_of(r, files))
    print(f"collapse=false (raw first 20 chunks): {fmt(summarize(raw))}")
    dist = [rank_of(r, [c["path"] for c in r["collapsed"]]) for r in recs]
    print(f"collapse=true  (distinct path)        : {fmt(summarize(dist))}")
    avg = sum(len({c['path'] for c in r['chunks'][:20]}) for r in recs) / len(recs)
    print(f"mean distinct files among first 20 chunks: {avg:.1f}")
    print("\n## Signal check: matching chunks (in dump) of the expected file vs the file ranked first by max (when different)\n")
    ne, nt, k, more, less = 0, 0, 0, 0, 0
    for r in recs:
        g = by_file(r["chunks"]); fr = rank_files(r, f_max)
        e = [p for p in fr if is_expected(r, p)]
        if not e or fr[0] == e[0]: continue
        k += 1; ne += len(g[e[0]]); nt += len(g[fr[0]])
        more += len(g[e[0]]) > len(g[fr[0]]); less += len(g[e[0]]) < len(g[fr[0]])
    print(f"queries where expected is not rank 1: {k}; mean #chunks expected {ne/k:.1f} vs rank-1 file {nt/k:.1f}; "
          f"expected has more: {more}, fewer: {less}")
    print("\n## Lever: score saturation: share of queries whose top-20 file scores are all within 0.01 / 0.05 of the best\n")
    for eps in (0.001, 0.01, 0.05):
        c = 0
        for r in recs:
            fs = [cs[0]["score"] for cs in by_file(r["chunks"]).values()]
            fs.sort(reverse=True)
            if len(fs) > 20 and fs[0] - fs[19] <= eps: c += 1
        print(f"  top1 - top20 file score <= {eps}: {c}/{len(recs)}")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--dump", default=os.path.join(ROOT, "analysis_data", "chunk_dump.jsonl"))
    ap.add_argument("what", nargs="?", default="all")
    a = ap.parse_args()
    recs = load(a.dump)
    for name, fn in (("failures", cmd_failures), ("compare", cmd_compare), ("loso", cmd_loso), ("levers", cmd_levers)):
        if a.what in (name, "all"):
            print(f"\n######## {name}\n")
            fn(recs)


if __name__ == "__main__":
    main()
