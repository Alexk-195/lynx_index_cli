# @file_purpose Materializes benchmark corpora (one file per document) and query sets (jsonl) from repos and pinned public datasets for the competitor benchmark (ticket 2640)
# @keywords competitor benchmark prepare dataset scifact squad narrativeqa finqa legalquad corpus copy fetch pinned sha256 BEIR
"""Usage: prepare.py <work_dir> <name> [<name> ...]   (names: opencv doxygen doxygen_prose linux cgal scifact squad narrativeqa finqa legalquad)

Writes <work>/corpora/<name>/... and <work>/queries/<name>.jsonl, and appends url/sha256/bytes of every download to
<work>/downloads.json. Nothing under the source repos is modified (files are copied). Sampling is seeded (SEED)."""
import csv
import hashlib
import io
import json
import os
import random
import re
import shutil
import subprocess
import sys
import urllib.request
import zipfile

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import common  # noqa: E402

SEED = 2640
N_SAMPLE = 300
HF = "https://huggingface.co/datasets"
REPOS_DIR = os.path.expanduser(os.environ.get("LYNX_REPOS_DIR", "~/repos"))  # checkouts of the code corpora (env LYNX_REPOS_DIR)
REPOS = {"opencv": os.path.join(REPOS_DIR, "opencv"), "doxygen": os.path.join(REPOS_DIR, "doxygen"),
         "linux": os.path.join(REPOS_DIR, "linux-7.0.6"), "cgal": os.path.join(REPOS_DIR, "cgal-v6.2.1")}  # linux, cgal: ticket 2701 checkouts
CODE_MAX_KB = 512
VCS = {".git", ".svn", ".hg", ".bzr", "CVS", "SCCS"}
PINS = {
    "scifact_corpus": HF + "/BeIR/scifact/resolve/b3b5335604bf5ee3c4447671af975ea25143d4f5/corpus/corpus-00000-of-00001.parquet",
    "scifact_queries": HF + "/BeIR/scifact/resolve/b3b5335604bf5ee3c4447671af975ea25143d4f5/queries/queries-00000-of-00001.parquet",
    "scifact_qrels": HF + "/BeIR/scifact-qrels/resolve/2938d17dc3b09882fdb8c12bbbe2e2dc0e75a029/test.tsv",
    "squad_dev": HF + "/rajpurkar/squad/resolve/7b6d24c440a36b6815f21b70d25016731768db1f/plain_text/validation-00000-of-00001.parquet",
    "nqa_master": HF + "/deepmind/narrativeqa/resolve/2e643e7363944af1c33a652d1c87320d0871c4e4/data/narrativeqa-master.zip",
    "nqa_fulltext": HF + "/deepmind/narrativeqa/resolve/2e643e7363944af1c33a652d1c87320d0871c4e4/data/narrativeqa_full_text.zip",
    "finqa_test": "https://raw.githubusercontent.com/czyssrs/FinQA/0f16e2867befa6840783e58be38c9efb9229d742/dataset/test.json",
    "legalquad_corpus": HF + "/mteb/LegalQuAD/resolve/63d19df8936de92ea3583207354233d92f065604/corpus.jsonl",
    "legalquad_queries": HF + "/mteb/LegalQuAD/resolve/63d19df8936de92ea3583207354233d92f065604/queries.jsonl",
    "legalquad_qrels": HF + "/mteb/LegalQuAD/resolve/63d19df8936de92ea3583207354233d92f065604/qrels/test.jsonl",
}


def fetch(work, key):
    url = PINS[key]
    dest = os.path.join(work, "downloads", key + os.path.splitext(url)[1])
    os.makedirs(os.path.dirname(dest), exist_ok=True)
    if not os.path.exists(dest):
        with urllib.request.urlopen(url, timeout=600) as r, open(dest, "wb") as f:
            shutil.copyfileobj(r, f)
    h = hashlib.sha256(open(dest, "rb").read()).hexdigest()
    man = os.path.join(work, "downloads.json")
    d = json.load(open(man)) if os.path.exists(man) else {}
    d[key] = {"url": url, "sha256": h, "bytes": os.path.getsize(dest)}
    json.dump(d, open(man, "w"), indent=1)
    return dest


def safe(i):
    return re.sub(r"[^A-Za-z0-9._-]+", "_", str(i))


def write_docs(work, name, docs):
    """docs: {doc_id: text} -> corpora/<name>/<safe id>.txt ; returns {doc_id: relpath}."""
    root = os.path.join(work, "corpora", name)
    shutil.rmtree(root, ignore_errors=True)
    os.makedirs(root)
    rel = {}
    for i, t in docs.items():
        rel[i] = safe(i) + ".txt"
        with open(os.path.join(root, rel[i]), "w", encoding="utf-8") as f:
            f.write(t)
    return rel


def write_queries(work, name, rows):
    os.makedirs(os.path.join(work, "queries"), exist_ok=True)
    common.write_jsonl(os.path.join(work, "queries", name + ".jsonl"), rows)


def sample(rows, n=N_SAMPLE):
    rows = list(rows)
    random.Random(SEED).shuffle(rows)
    return sorted(rows[:n], key=lambda r: r["id"])


def prep_code(work, name):
    src = REPOS[name]
    dst = os.path.join(work, "corpora", name)
    shutil.rmtree(dst, ignore_errors=True)
    n = 0
    for dp, dns, fns in os.walk(src):
        dns[:] = [d for d in dns if d not in VCS]
        for fn in fns:
            p = os.path.join(dp, fn)
            if os.path.islink(p) or not os.path.isfile(p) or os.path.getsize(p) > CODE_MAX_KB * 1024:
                continue
            with open(p, "rb") as f:
                if b"\0" in f.read(8192):
                    continue
            q = os.path.join(dst, os.path.relpath(p, src))
            os.makedirs(os.path.dirname(q), exist_ok=True)
            shutil.copy2(p, q)
            n += 1
    evalfile = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "..", "eval_sets", name + ".md")
    rows = common.parse_eval_md(evalfile)
    write_queries(work, name, rows)
    print("%s: %d files copied, %d queries" % (name, n, len(rows)))


def prep_doxygen_prose(work):
    """Query set only (ticket 2694): the technical-prose pairs of eval_sets/doxygen_prose.md run on the corpus `doxygen`
    (prepare it first; its source name in the eval file is `doxygen`). No files are copied."""
    evalfile = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "..", "eval_sets", "doxygen_prose.md")
    rows = common.parse_eval_md(evalfile, id_prefix="doxygen_prose")
    write_queries(work, "doxygen_prose", rows)
    print("doxygen_prose: %d queries (corpus: doxygen)" % len(rows))


def prep_scifact(work):
    import pandas as pd
    c = pd.read_parquet(fetch(work, "scifact_corpus"))
    q = pd.read_parquet(fetch(work, "scifact_queries"))
    qrels = {}
    with open(fetch(work, "scifact_qrels"), encoding="utf-8") as f:
        for row in csv.reader(f, delimiter="\t"):
            if row[0] == "query-id":
                continue
            if float(row[2]) > 0:
                qrels.setdefault(str(row[0]), []).append(str(row[1]))
    rel = write_docs(work, "scifact", {str(r["_id"]): (r["title"] + "\n\n" + r["text"]) for r in c.to_dict("records")})
    qt = {str(r["_id"]): r["text"] for r in q.to_dict("records")}
    rows = [{"id": "scifact-" + k, "question": qt[k], "keywords": None, "expected": [rel[d] for d in v]} for k, v in sorted(qrels.items())]
    write_queries(work, "scifact", rows)
    print("scifact: %d docs, %d queries" % (len(rel), len(rows)))


def prep_squad(work):
    import pandas as pd
    d = pd.read_parquet(fetch(work, "squad_dev"))
    ctx = {}
    for r in d.itertuples():
        ctx.setdefault(r.context, r.title)
    ids = {c: "%04d" % i for i, c in enumerate(ctx)}
    rel = write_docs(work, "squad", {ids[c]: ctx[c].replace("_", " ") + "\n\n" + c for c in ctx})
    rows = [{"id": "squad-" + r.id, "question": r.question, "keywords": None, "expected": [rel[ids[r.context]]]} for r in d.itertuples()]
    rows = sample(rows)
    write_queries(work, "squad", rows)
    print("squad: %d docs (paragraphs), %d queries sampled of %d" % (len(rel), len(rows), len(d)))


def prep_narrativeqa(work):
    m = zipfile.ZipFile(fetch(work, "nqa_master"))
    docs = list(csv.DictReader(io.TextIOWrapper(m.open("narrativeqa-master/documents.csv"), encoding="utf-8")))
    test_books = {r["document_id"] for r in docs if r["set"] == "test" and r["kind"] == "gutenberg"}
    full = zipfile.ZipFile(fetch(work, "nqa_fulltext"))
    texts = {}
    for i in sorted(test_books):
        try:
            texts[i] = full.read(i + ".content").decode("utf-8", "replace")
        except KeyError:
            pass
    rel = write_docs(work, "narrativeqa", texts)
    qaps = csv.DictReader(io.TextIOWrapper(m.open("narrativeqa-master/qaps.csv"), encoding="utf-8"))
    rows = [{"id": "narrativeqa-%d" % n, "question": r["question"], "keywords": None, "expected": [rel[r["document_id"]]]}
            for n, r in enumerate(qaps) if r["document_id"] in rel]
    rows = sample(rows)
    write_queries(work, "narrativeqa", rows)
    print("narrativeqa: %d books (test, gutenberg), %d queries sampled" % (len(rel), len(rows)))


def prep_finqa(work):
    d = json.load(open(fetch(work, "finqa_test"), encoding="utf-8"))
    docs = {}
    for x in d:
        if x["filename"] not in docs:
            tab = "\n".join(" | ".join(r) for r in x["table_ori"])
            docs[x["filename"]] = "\n".join(x["pre_text"]) + "\n\n" + tab + "\n\n" + "\n".join(x["post_text"])
    rel = write_docs(work, "finqa", docs)
    rows = [{"id": "finqa-" + x["id"], "question": x["qa"]["question"], "keywords": None, "expected": [rel[x["filename"]]]} for x in d]
    rows = sample(rows)
    write_queries(work, "finqa", rows)
    print("finqa: %d filing pages, %d queries sampled of %d" % (len(rel), len(rows), len(d)))


def prep_legalquad(work):
    corpus = common.read_jsonl(fetch(work, "legalquad_corpus"))
    queries = {q["_id"]: q["text"] for q in common.read_jsonl(fetch(work, "legalquad_queries"))}
    qrels = {}
    for r in common.read_jsonl(fetch(work, "legalquad_qrels")):
        if float(r["score"]) > 0:
            qrels.setdefault(str(r["query-id"]), []).append(str(r["corpus-id"]))
    rel = write_docs(work, "legalquad", {str(c["_id"]): (c.get("title", "") + "\n\n" + c["text"]) for c in corpus})
    rows = [{"id": "legalquad-" + k, "question": queries[k], "keywords": None, "expected": [rel[d] for d in v]} for k, v in sorted(qrels.items())]
    write_queries(work, "legalquad", rows)
    print("legalquad: %d docs, %d queries" % (len(rel), len(rows)))


def main(argv):
    work = argv[1]
    for name in argv[2:]:
        if name in REPOS:
            prep_code(work, name)
        else:
            globals()["prep_" + name](work)


if __name__ == "__main__":
    main(sys.argv)
