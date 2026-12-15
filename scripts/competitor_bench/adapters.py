# @file_purpose Search-system adapters of the competitor benchmark (ticket 2640): lynx (MCP search), ripgrep (two modes), Zoekt, Tantivy, SQLite FTS5, Typesense
# @keywords competitor benchmark adapter lynx ripgrep rg zoekt tantivy sqlite fts5 typesense build search latency index size default configuration
"""Every adapter: build(corpus, name, ...) -> {build_s, size_bytes, note}; search(query) -> ranked file paths relative to
the corpus root (duplicates already collapsed, at most MAX_K). No adapter rewrites the query except documented syntax
escaping (the escaping of each adapter is in its code below)."""
import json
import os
import re
import sqlite3
import subprocess
import sys
import time
import urllib.error
import urllib.parse
import urllib.request

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import common  # noqa: E402

MEILI_KEY = os.environ.get("MEILI_MASTER_KEY", "aSampleMasterKey123456")


def dir_size(path):
    total = 0
    for dp, _, fns in os.walk(path):
        for fn in fns:
            try:
                total += os.path.getsize(os.path.join(dp, fn))
            except OSError:
                pass
    return total


def iter_files(corpus):
    for dp, _, fns in os.walk(corpus):
        for fn in sorted(fns):
            p = os.path.join(dp, fn)
            yield os.path.relpath(p, corpus), p


def read_text(p):
    with open(p, "rb") as f:
        return f.read().decode("utf-8", "replace")


def http_json(url, body=None, headers=None, method=None, timeout=300):
    data = None if body is None else (body if isinstance(body, bytes) else json.dumps(body).encode())
    h = {"Content-Type": "application/json"}
    h.update(headers or {})
    req = urllib.request.Request(url, data, h, method=method)
    with urllib.request.urlopen(req, timeout=timeout) as r:
        return json.loads(r.read().decode("utf-8", "replace") or "null")


class Adapter:
    name = "?"

    def build(self, corpus, name, state_dir):
        return {"build_s": None, "size_bytes": None, "note": ""}

    def search(self, query):
        raise NotImplementedError


class LynxAdapter(Adapter):
    """lynx_index through its MCP HTTP `search` tool: only query, source and limit are sent (defaults otherwise)."""
    name = "lynx"
    LIMIT = common.MAX_K

    def __init__(self, url, repo_root, cfg, max_kb, meili_host, mcp_url=None, limit=None):
        self.LIMIT = limit or common.MAX_K
        self.url, self.repo_root, self.cfg, self.max_kb, self.meili = url, repo_root, cfg, max_kb, meili_host
        self._id = 0
        self.source = None

    def _rpc(self, method, params):
        self._id += 1
        return http_json(self.url, {"jsonrpc": "2.0", "id": self._id, "method": method, "params": params}, timeout=120)

    def _call(self, tool, args):
        d = self._rpc("tools/call", {"name": tool, "arguments": args})
        if "error" in d:
            raise RuntimeError(json.dumps(d["error"]))
        res = d["result"]
        return "\n".join(c.get("text", "") for c in res.get("content", [])), bool(res.get("isError"))

    def _meili_bytes(self):
        try:
            return http_json(self.meili + "/stats", headers={"Authorization": "Bearer " + MEILI_KEY}, timeout=30).get("usedDatabaseSize", 0)
        except Exception:
            return 0

    def _db_bytes(self):
        db = json.load(open(self.cfg))["database_name"]
        return sum(os.path.getsize(db + s) for s in ("", "-wal") if os.path.exists(db + s))

    def build(self, corpus, name, state_dir):
        self.source = name
        txt, err = self._call("search", {"query": "x", "source": name, "limit": 1})
        if not (err and "Unknown source" in txt):
            return {"build_s": None, "size_bytes": None, "note": "source already indexed; build time not measured in this run"}
        m0, d0 = self._meili_bytes(), self._db_bytes()
        env = dict(os.environ, MEILI_MASTER_KEY=MEILI_KEY)
        t = time.perf_counter()
        r = subprocess.run(["./run.sh", "run", "--config", self.cfg, "add_source", corpus, "--source", name,
                            "--max_file_kb", str(self.max_kb)], cwd=self.repo_root, env=env, capture_output=True, text=True)
        dt = time.perf_counter() - t
        if r.returncode != 0:
            raise RuntimeError("add_source failed: " + r.stdout[-500:] + r.stderr[-500:])
        time.sleep(2)
        size = (self._meili_bytes() - m0) + (self._db_bytes() - d0)
        last = [l for l in r.stdout.splitlines() if "indexed" in l][-1:]
        return {"build_s": round(dt, 2), "size_bytes": size, "note": "sqlite delta + meili usedDatabaseSize delta (approximate); " + " ".join(last)}

    def search(self, query):
        txt, err = self._call("search", {"query": query, "source": self.source, "limit": self.LIMIT})
        if err:
            raise RuntimeError(txt[:200])
        return common.parse_lynx_table(txt, self.source)[:common.MAX_K]


class RgAdapter(Adapter):
    """ripgrep 15 with default flags (no index). One `rg -c -i -F` per query term (terms = alphanumeric tokens, no stop-word
    removal). mode 'rank': files ordered by distinct terms matched, then match count (OR semantics, scripted ranking).
    mode 'all': only files containing every term, in rg path order (what an agent gets from chained `rg -l`)."""

    def __init__(self, rg, mode):
        self.rg, self.mode = rg, mode
        self.name = "rg_" + mode
        self.corpus = None

    def build(self, corpus, name, state_dir):
        self.corpus = corpus
        return {"build_s": 0.0, "size_bytes": 0, "note": "no index"}

    def _count(self, term):
        r = subprocess.run([self.rg, "-c", "-i", "-F", "--no-heading", "--color", "never", "--sort", "path", "-e", term, "."],
                           cwd=self.corpus, capture_output=True, text=True, stdin=subprocess.DEVNULL)
        counts = {}
        for line in r.stdout.splitlines():
            p, _, c = line.rpartition(":")
            counts[p[2:] if p.startswith("./") else p] = int(c)
        return counts

    def search(self, query):
        terms = common.query_terms(query)
        if not terms:
            return []
        per = {t: self._count(t) for t in terms}
        ranked = common.rank_by_term_coverage(per)
        if self.mode == "all":
            ranked = sorted(p for p in ranked if all(p in per[t] for t in terms))
        return ranked[:common.MAX_K]


class ZoektAdapter(Adapter):
    """Zoekt (webserver JSON API). Default query language: whitespace = AND of substrings. Only the characters ( ) " and
    backslash, which are query-language syntax and would make a natural-language question a parse error, are replaced by spaces."""
    name = "zoekt"

    def __init__(self, bin_dir, index_dir, url, name="zoekt", ctags_dir=None):
        """ctags_dir: a directory holding a `universal-ctags` executable put first on PATH for zoekt-index (symbol ranking)."""
        self.bin, self.index, self.url, self.name, self.ctags_dir = bin_dir, index_dir, url, name, ctags_dir
        self.repo = None

    def build(self, corpus, name, state_dir):
        self.repo = name
        t = time.perf_counter()
        os.makedirs(self.index, exist_ok=True)
        env = dict(os.environ)
        if self.ctags_dir:
            env["PATH"] = self.ctags_dir + os.pathsep + env.get("PATH", "")
        cmd = [os.path.join(self.bin, "zoekt-index")] + (["-require_ctags"] if self.ctags_dir else []) + ["-index", self.index, corpus]
        r = subprocess.run(cmd, capture_output=True, text=True, env=env)
        dt = time.perf_counter() - t
        if r.returncode != 0:
            raise RuntimeError(r.stderr[-500:])
        size = sum(os.path.getsize(os.path.join(self.index, f)) for f in os.listdir(self.index) if f.startswith(name + "_"))
        time.sleep(3)
        note = " ".join(l.strip() for l in (r.stderr or "").splitlines() if "finished shard" in l)[-160:]
        return {"build_s": round(dt, 2), "size_bytes": size, "note": note}

    def _query(self, query):
        return re.sub(r'[()"\\]', " ", query).strip()

    def search(self, query):
        q = self._query(query)
        if not q:
            return []
        body = {"Q": "repo:^%s$ %s" % (re.escape(self.repo), q), "Opts": {"MaxDocDisplayCount": common.MAX_K}}
        d = http_json(self.url + "/api/search", body, timeout=120)
        if d.get("Error"):
            raise RuntimeError(str(d["Error"])[:200])
        files = (d.get("Result") or {}).get("Files") or []
        return common.dedup_keep_order([f["FileName"] for f in files])[:common.MAX_K]


class ZoektOrAdapter(ZoektAdapter):
    """Tuned variant (ticket 2693, never in the default run): the same Zoekt index and API, but the terms are ORed
    (common.zoekt_or_query) instead of ANDed. Stop words stay in the query."""
    name = "zoekt_or"

    def __init__(self, bin_dir, index_dir, url):
        super().__init__(bin_dir, index_dir, url, "zoekt_or")

    def _query(self, query):
        return common.zoekt_or_query(query)


class TantivyAdapter(Adapter):
    """tantivy-py 0.27, one text field with the default tokenizer, default query parser (OR of terms, BM25), lenient parsing so
    punctuation in a question is not a syntax error."""
    name = "tantivy"

    def __init__(self, py_path):
        sys.path.insert(0, py_path)
        import tantivy  # noqa: E402
        self.tv = tantivy
        self.index = None
        self.searcher = None

    def build(self, corpus, name, state_dir):
        tv = self.tv
        idx_dir = os.path.join(state_dir, "tantivy_" + name)
        os.makedirs(idx_dir, exist_ok=True)
        sb = tv.SchemaBuilder()
        sb.add_text_field("path", stored=True, tokenizer_name="raw")
        sb.add_text_field("body", stored=False)
        schema = sb.build()
        t = time.perf_counter()
        self.index = tv.Index(schema, path=idx_dir)
        w = self.index.writer(heap_size=500_000_000)
        for rel, p in iter_files(corpus):
            w.add_document(tv.Document(path=rel, body=read_text(p)))
        w.commit()
        w.wait_merging_threads()
        dt = time.perf_counter() - t
        self.index.reload()
        self.searcher = self.index.searcher()
        return {"build_s": round(dt, 2), "size_bytes": dir_size(idx_dir), "note": "tantivy %s" % getattr(tv, "__version__", "")}

    def search(self, query):
        q, _errs = self.index.parse_query_lenient(query, ["body"])
        hits = self.searcher.search(q, common.MAX_K).hits
        return [self.searcher.doc(a)["path"][0] for _, a in hits]


class Fts5Adapter(Adapter):
    """SQLite FTS5 (stdlib sqlite3), default unicode61 tokenizer, ORDER BY bm25(). Each whitespace token that contains a letter or
    digit is wrapped in double quotes (escaping so punctuation is no FTS5 syntax); tokens are ANDed (the FTS5 default)."""
    name = "sqlite_fts5"

    def __init__(self):
        self.db = None

    def build(self, corpus, name, state_dir):
        path = os.path.join(state_dir, "fts5_%s.db" % name)
        if os.path.exists(path):
            os.remove(path)
        t = time.perf_counter()
        self.db = sqlite3.connect(path)
        self.db.execute("CREATE VIRTUAL TABLE docs USING fts5(path UNINDEXED, body)")
        self.db.executemany("INSERT INTO docs(path, body) VALUES (?, ?)", ((rel, read_text(p)) for rel, p in iter_files(corpus)))
        self.db.commit()
        dt = time.perf_counter() - t
        return {"build_s": round(dt, 2), "size_bytes": os.path.getsize(path), "note": "sqlite %s" % sqlite3.sqlite_version}

    def _match(self, query):
        return " ".join('"%s"' % t.replace('"', '""') for t in query.split() if re.search(r"\w", t))

    def search(self, query):
        m = self._match(query)
        if not m:
            return []
        rows = self.db.execute("SELECT path FROM docs WHERE docs MATCH ? ORDER BY bm25(docs) LIMIT ?", (m, common.MAX_K)).fetchall()
        return [r[0] for r in rows]


class Fts5OrAdapter(Fts5Adapter):
    """Tuned variant (ticket 2693, never in the default run): FTS5 with the terms joined by OR (common.fts5_or_query), bm25 as before."""
    name = "fts5_or"

    def _match(self, query):
        return common.fts5_or_query(query)


class TypesenseAdapter(Adapter):
    """Typesense 30.2 server, one collection per corpus, one string field, default search parameters (typo tolerance 2, prefix
    on, drop_tokens_threshold 1). Only response-shaping parameters (include_fields, highlight_fields, per_page) are set."""
    name = "typesense"

    def __init__(self, url, key, data_dir):
        self.url, self.key, self.data_dir = url, key, data_dir
        self.coll = None

    def _h(self):
        return {"X-TYPESENSE-API-KEY": self.key}

    def build(self, corpus, name, state_dir):
        self.coll = name
        try:
            http_json("%s/collections/%s" % (self.url, name), headers=self._h(), method="DELETE", timeout=60)
        except urllib.error.HTTPError:
            pass
        for _ in range(60):  # a fresh server answers 503 until its single-node raft group has a leader
            try:
                http_json(self.url + "/collections", headers=self._h(), timeout=10)
                break
            except urllib.error.HTTPError as e:
                if e.code != 503:
                    raise
                time.sleep(1)
        s0 = dir_size(self.data_dir)
        t = time.perf_counter()
        http_json(self.url + "/collections", {"name": name, "fields": [{"name": "path", "type": "string", "index": False},
                                                                          {"name": "content", "type": "string"}]}, self._h(), timeout=60)
        batch, size = [], 0
        failed = 0

        def flush():
            nonlocal batch, size, failed
            if not batch:
                return
            req = urllib.request.Request("%s/collections/%s/documents/import?action=create" % (self.url, name),
                                         ("\n".join(batch)).encode(), dict(self._h(), **{"Content-Type": "text/plain"}))
            with urllib.request.urlopen(req, timeout=900) as r:
                failed += sum(1 for l in r.read().decode().splitlines() if '"success":false' in l)
            batch, size = [], 0

        for rel, p in iter_files(corpus):
            line = json.dumps({"path": rel, "content": read_text(p)})
            batch.append(line)
            size += len(line)
            if len(batch) >= 100 or size > 8_000_000:
                flush()
        flush()
        dt = time.perf_counter() - t
        time.sleep(2)
        return {"build_s": round(dt, 2), "size_bytes": dir_size(self.data_dir) - s0, "note": "import failures: %d (data dir delta incl. WAL)" % failed}

    def search(self, query):
        qs = urllib.parse.urlencode({"q": query, "query_by": "content", "per_page": common.MAX_K, "include_fields": "path",
                                     "highlight_fields": "none"})
        d = http_json("%s/collections/%s/documents/search?%s" % (self.url, self.coll, qs), headers=self._h(), timeout=120)
        return common.dedup_keep_order([h["document"]["path"] for h in d.get("hits", [])])[:common.MAX_K]
