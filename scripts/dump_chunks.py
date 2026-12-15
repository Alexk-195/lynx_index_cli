#!/usr/bin/env python3
# @file_purpose Ticket 1700: dumps deep chunk-level Meili results (ranking scores + details) for every eval_sets query, as JSONL
# @keywords eval dump chunks showRankingScore ranking score details distinct collapse aggregation offline Meilisearch ticket 1700
"""Collects the chunk-level data for the aggregation experiments of ticket 1700 (plain `search` only).

  MEILI_MASTER_KEY=... scripts/dump_chunks.py [--out analysis_data/chunk_dump.jsonl] [--index lynx_find_kernel] [--depth 500]

Same query as `eval` (keywords column, source filter, matchingStrategy=frequency). Per query one JSON line with:
  query, keywords, source, expected[], chunks (no distinct, up to --depth, rank order, with score + details),
  collapsed (distinct=path, top 100: path/rank/score/chunk id), chunks_last / chunks_all (matchingStrategy variants,
  depth 200), file_chunks (path -> number of chunks of that file in the index, for paths seen in the dump).
Output stays out of git (analysis_data/ is gitignored, kept for future analysis). Offline analysis: scripts/analyze_aggregation.py.
Uses the Meili HTTP API directly. Standard library only.
"""
import argparse, glob, json, os, re, sys, urllib.request

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
FIELDS = ["id", "path", "path_depth", "start_line", "end_line", "partial", "size_bytes"]


def parse_eval_file(path):
    """Parses one eval_sets/*.md golden file into a list of pair dicts (source, query, keywords, expected)."""
    text = open(path, encoding="utf-8").read()
    m = re.search(r"Source project:\s*`([^`]+)`", text)
    source = m.group(1) if m else os.path.basename(path)[:-3]
    pairs = []
    for line in text.splitlines():
        if not line.startswith("|"):
            continue
        cells = [c.strip() for c in line.strip().strip("|").split("|")]
        if len(cells) < 5 or not cells[0].isdigit():
            continue
        expected = re.findall(r"`([^`]+)`", cells[3])
        if expected:
            pairs.append({"source": source, "num": int(cells[0]), "query": cells[1],
                          "keywords": cells[2], "expected": expected})
    return pairs


class Meili:
    def __init__(self, host, key, index):
        self.url = f"{host.rstrip('/')}/indexes/{index}/search"
        self.key = key

    def search(self, body):
        req = urllib.request.Request(self.url, data=json.dumps(body).encode(), method="POST",
                                     headers={"Content-Type": "application/json",
                                              **({"Authorization": f"Bearer {self.key}"} if self.key else {})})
        with urllib.request.urlopen(req, timeout=60) as r:
            return json.load(r)

    def deep(self, q, flt, depth, strategy, distinct=None, details=True):
        hits, off = [], 0
        while off < depth:
            n = min(100, depth - off)
            body = {"q": q, "filter": flt, "limit": n, "offset": off, "matchingStrategy": strategy,
                    "attributesToRetrieve": FIELDS, "showRankingScore": True,
                    "showRankingScoreDetails": details}
            if distinct:
                body["distinct"] = distinct
            page = self.search(body)["hits"]
            hits += page
            if len(page) < n:
                break
            off += n
        return hits


def slim(h, rank, details=True):
    d = {"rank": rank, "id": h["id"], "path": h["path"], "start": h.get("start_line"), "end": h.get("end_line"),
         "score": h["_rankingScore"], "size": h.get("size_bytes"), "depth": h.get("path_depth"),
         "partial": h.get("partial")}
    if details:
        d["details"] = h.get("_rankingScoreDetails")
    return d


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", default=os.path.join(ROOT, "analysis_data", "chunk_dump.jsonl"))
    ap.add_argument("--index", default="lynx_find_kernel")
    ap.add_argument("--host", default="http://localhost:7700")
    ap.add_argument("--depth", type=int, default=500)
    ap.add_argument("--eval_dir", default=os.path.join(ROOT, "eval_sets"))
    a = ap.parse_args()
    m = Meili(a.host, os.environ.get("MEILI_MASTER_KEY"), a.index)
    os.makedirs(os.path.dirname(a.out), exist_ok=True)
    count_cache = {}

    def file_chunks(path):
        if path not in count_cache:
            r = m.search({"q": "", "filter": f'path = "{path}"', "limit": 0})
            count_cache[path] = r.get("estimatedTotalHits", 0)
        return count_cache[path]

    n = 0
    with open(a.out, "w", encoding="utf-8") as out:
        for f in sorted(glob.glob(os.path.join(a.eval_dir, "*.md"))):
            for p in parse_eval_file(f):
                kw = p["keywords"] or p["query"]
                flt = f'source = "{p["source"]}"'
                chunks = m.deep(kw, flt, a.depth, "frequency")
                paths = {h["path"] for h in chunks}
                rec = {"file": os.path.basename(f), "num": p["num"], "source": p["source"], "query": p["query"],
                       "keywords": kw, "expected": p["expected"],
                       "chunks": [slim(h, i + 1) for i, h in enumerate(chunks)],
                       "collapsed": [slim(h, i + 1, False) for i, h in
                                     enumerate(m.deep(kw, flt, 100, "frequency", "path", False))],
                       "chunks_last": [slim(h, i + 1, False) for i, h in
                                       enumerate(m.deep(kw, flt, 200, "last", None, False))],
                       "chunks_all": [slim(h, i + 1, False) for i, h in
                                      enumerate(m.deep(kw, flt, 200, "all", None, False))]}
                for key in ("chunks_last", "chunks_all", "collapsed"):
                    paths |= {c["path"] for c in rec[key]}
                rec["file_chunks"] = {x: file_chunks(x) for x in sorted(paths)}
                out.write(json.dumps(rec) + "\n")
                n += 1
                print(f"{rec['file']} #{p['num']}: {len(chunks)} chunks", file=sys.stderr)
    print(f"wrote {n} queries to {a.out}", file=sys.stderr)


if __name__ == "__main__":
    main()
