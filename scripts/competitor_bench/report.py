# @file_purpose Merges the result rows of one or more competitor benchmark runs into combined metric tables, unreachable lists and the doxygen prose subset (ticket 2640)
# @keywords competitor benchmark report merge tables unreachable prose subset hit@k MRR markdown analysis_data
"""Usage: report.py <out.md> <run_dir> [<run_dir> ...]   (later run dirs add systems; the same system in two runs: later wins)."""
import glob
import json
import os
import re
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import common  # noqa: E402

ORDER = ["lynx", "rg_rank", "rg_all", "zoekt", "zoekt_ctags", "tantivy", "sqlite_fts5", "typesense"]
PROSE = ("dox", "md", "markdown", "txt", "rst")


def load(run_dirs):
    rows, builds = {}, {}
    for d in run_dirs:
        for f in glob.glob(os.path.join(d, "rows_*.jsonl")):
            m = re.match(r"rows_(.+?)_(lynx|rg_rank|rg_all|zoekt_ctags|zoekt|tantivy|sqlite_fts5|typesense)_(keywords|question|agent_keywords)\.jsonl", os.path.basename(f))
            if not m:  # e.g. the tuned variants zoekt_or / fts5_or (ticket 2693) never enter the default tables
                continue
            rows[(m[1], m[2], m[3])] = common.read_jsonl(f)
        s = os.path.join(d, "summary.json")
        if os.path.exists(s):
            for e in json.load(open(s)):
                if "build_s" in e and e["build_s"] is not None or e.get("index_bytes"):
                    builds[(e["corpus"], e["system"])] = (e["build_s"], e["index_bytes"], e.get("files"))
    return rows, builds


def mb(b):
    return "n/a" if b is None else "%.1f" % (b / 1048576.0)


def table(rows, corpus, form, subset=None):
    systems = [s for s in ORDER if (corpus, s, form) in rows]
    if not systems:
        return [], None
    per = {}
    for s in systems:
        rs = rows[(corpus, s, form)]
        per[s] = [r for r in rs if subset is None or subset(r)]
    n = len(per[systems[0]])
    ms = {s: common.summarize(per[s]) for s in systems}
    rep = any("lat_spread_median_ms" in m for m in ms.values())  # rows of a --repeat N > 1 run: median/p95 are over the per-query medians
    out = ["| system | hit@1 | hit@5 | hit@10 | hit@20 | MRR | median ms | p95 ms |%s empty |" % (" spread med/max ms |" if rep else ""), "|---|---|---|---|---|---|---|---|%s---|" % ("---|" if rep else "")]
    for s in systems:
        m = ms[s]
        sp = (" %s / %s |" % (m.get("lat_spread_median_ms", "n/a"), m.get("lat_spread_max_ms", "n/a"))) if rep else ""
        out.append("| %s | %.3f | %.3f | %.3f | %.3f | %.3f | %s | %s |%s %d |" % (s, m["hit@1"], m["hit@5"], m["hit@10"], m["hit@20"], m["mrr"], m["lat_median_ms"], m["lat_p95_ms"], sp, m["empty"]))
    return out, (n, per)


def main():
    out_path, run_dirs = sys.argv[1], sys.argv[2:]
    rows, builds = load(run_dirs)
    corpora = list(dict.fromkeys(c for c, _, _ in rows))
    lines = []
    for d in run_dirs:  # header of repeated runs (ticket 2692): N, K, load average at start and end
        mf = os.path.join(d, "run_meta.json")
        if os.path.exists(mf):
            lines += ["%s: %s\n" % (os.path.basename(os.path.normpath(d)), json.load(open(mf))["header"])]
    full = []
    for c in corpora:
        for form in ("keywords", "question"):
            t, info = table(rows, c, form)
            if not t:
                continue
            lines.append("#### %s, query form `%s` (%d queries)\n" % (c, form, info[0]))
            lines += t
            un = common.unreachable({s: [{"id": r["id"], "rank": r["rank"]} for r in v] for s, v in info[1].items()})
            q = {r["id"]: r["query"] for r in next(iter(info[1].values()))}
            lines.append("\nUnreachable by every system (top 20): %d of %d%s\n" % (len(un), info[0], (": " + "; ".join("%s `%s`" % (i, q[i][:70]) for i in un)) if un and len(un) <= 12 else (" (ids in the appendix)" if un else "")))
            if len(un) > 12:
                full.append("- %s `%s` (%d): %s" % (c, form, len(un), ", ".join(i.split("-", 1)[1] for i in un)))
        if c == "doxygen":
            for form in ("keywords", "question"):
                t, info = table(rows, c, form, subset=lambda r: r["expected"][0].rsplit(".", 1)[-1] in PROSE)
                if t:
                    lines.append("#### doxygen prose subset (expected file is .dox/.md/.txt), query form `%s` (%d queries)\n" % (form, info[0]))
                    lines += t + [""]
    lines.append("#### Index build and size per corpus (build seconds / index MB)\n")
    systems = [s for s in ORDER if any(k[1] == s for k in builds)]
    lines.append("| corpus | files | " + " | ".join(systems) + " |")
    lines.append("|---|---|" + "---|" * len(systems))
    for c in corpora:
        files = next((v[2] for (cc, s), v in builds.items() if cc == c and v[2]), "")
        lines.append("| %s | %s | " % (c, files) + " | ".join(("%s s / %s MB" % (builds[(c, s)][0], mb(builds[(c, s)][1]))) if (c, s) in builds else "n/a" for s in systems) + " |")
    if full:
        lines += ["", "#### Appendix: unreachable query ids (prefix = corpus name)\n"] + full
    with open(out_path, "w") as f:
        f.write("\n".join(lines) + "\n")
    print("\n".join(lines))


if __name__ == "__main__":
    main()
