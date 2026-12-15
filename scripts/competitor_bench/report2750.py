# @file_purpose Tables for the agent_keywords query form against the question form on the same ids, per dataset and pooled (ticket 2750), plus lynx miss list
# @keywords competitor benchmark report agent_keywords question same ids pooled datasets lynx misses tantivy gap
"""Usage: report2750.py <out.md> --question dir1[,dir2] --agent dir[,dir]. Reads stored rows only, no API calls."""
import argparse
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import common  # noqa: E402
import report  # noqa: E402

DATA = ("scifact", "squad", "narrativeqa", "finqa", "legalquad")
SYS = ["lynx", "rg_rank", "rg_all", "tantivy", "sqlite_fts5"]


def same_ids(q_rows, a_rows):
    """Restrict the question rows to the ids that have an agent_keywords row (and vice versa), file order of the agent rows."""
    ids = {r["id"] for r in a_rows} & {r["id"] for r in q_rows}
    return [r for r in q_rows if r["id"] in ids], [r for r in a_rows if r["id"] in ids]


def cells(m):
    return "%.3f | %.3f | %.3f | %.3f | %.3f" % (m["hit@1"], m["hit@5"], m["hit@10"], m["hit@20"], m["mrr"])


def block(title, qrows, arows, corpora, systems=SYS):
    out = ["#### " + title, "", "| system | form | queries | hit@1 | hit@5 | hit@10 | hit@20 | MRR |", "|---|---|---|---|---|---|---|---|"]
    for s in systems:
        q, a = [], []
        for c in corpora:
            if (c, s, "question") in qrows and (c, s, common.AGENT_FORM) in arows:
                x, y = same_ids(qrows[(c, s, "question")], arows[(c, s, common.AGENT_FORM)])
                q += x
                a += y
        if a:
            out.append("| %s | question | %d | %s |" % (s, len(q), cells(common.summarize(q))))
            out.append("| %s | agent_keywords | %d | %s |" % (s, len(a), cells(common.summarize(a))))
    return out + [""]


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("out")
    ap.add_argument("--question", required=True)
    ap.add_argument("--agent", required=True)
    a = ap.parse_args()
    qrows, _ = report.load(a.question.split(","))
    arows, _ = report.load(a.agent.split(","))
    L = []
    for c in DATA:
        L += block(c, qrows, arows, [c])
    L += block("Pooled datasets (scifact, squad, narrativeqa, finqa, legalquad)", qrows, arows, DATA)
    open(a.out, "w").write("\n".join(L) + "\n")
    print("\n".join(L))


if __name__ == "__main__":
    main()
