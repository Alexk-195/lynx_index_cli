# @file_purpose Hit@1/5/10/20 + MRR tables for the plain benchmark rows, per corpus and pooled (ticket 2710), plus top-k length check
# @keywords competitor benchmark report hit@20 plain rows pooled code datasets top-k length
"""Usage: report2710.py <out.md> --plain dir1,dir2. No API calls; reads stored rows only."""
import argparse
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import common  # noqa: E402
import report  # noqa: E402

CODE = ("opencv", "doxygen", "linux", "cgal")
DATA = ("scifact", "squad", "narrativeqa", "finqa", "legalquad")
SYS = ["lynx", "rg_rank", "rg_all", "tantivy", "sqlite_fts5"]
HEAD = ["| %s | queries | hit@1 | hit@5 | hit@10 | hit@20 | MRR |", "|---|---|---|---|---|---|---|"]


def cells(m):
    return "%.3f | %.3f | %.3f | %.3f | %.3f" % (m["hit@1"], m["hit@5"], m["hit@10"], m["hit@20"], m["mrr"])


def block(title, rows, corpora, form, systems):
    out = ["#### " + title, "", HEAD[0] % "system", HEAD[1]]
    for s in systems:
        rs = [r for c in corpora for r in rows.get((c, s, form), [])]
        if rs:
            out.append("| %s | %d | %s |" % (s, len(rs), cells(common.summarize(rs))))
    return out + [""]


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("out")
    ap.add_argument("--plain", required=True)
    a = ap.parse_args()
    rows, _ = report.load(a.plain.split(","))
    L = []
    for c in CODE + DATA:
        for form in ("keywords", "question"):
            if (c, "lynx", form) in rows and (c in CODE or form == "question"):
                L += block("%s, %s" % (c, form), rows, [c], form, SYS)
    L += block("Pooled code (opencv, doxygen, linux, cgal), keywords", rows, CODE, "keywords", SYS)
    L += block("Pooled code, questions", rows, CODE, "question", SYS)
    L += block("Pooled datasets (scifact, squad, narrativeqa, finqa, legalquad), questions", rows, DATA, "question", SYS)
    L += ["#### Top-k length check (rows whose result list has fewer than 20 paths / all rows)", "", "| corpus | form | system | short | rows |", "|---|---|---|---|---|"]
    for (c, s, f), rs in sorted(rows.items()):
        short = sum(1 for r in rs if len(r["top"]) < 20)
        if short:
            L.append("| %s | %s | %s | %d | %d |" % (c, f, s, short, len(rs)))
    L.append("")
    open(a.out, "w").write("\n".join(L) + "\n")
    print("\n".join(L))


if __name__ == "__main__":
    main()
