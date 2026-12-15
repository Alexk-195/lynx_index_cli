# @file_purpose Pure helpers of the competitor benchmark (ticket 2640): eval-set parsing, rank/metric maths, term splitting, path dedup
# @keywords competitor benchmark metrics hit@k MRR percentile eval_sets parse rank collapse terms
"""Pure logic shared by the benchmark driver, the adapters and the unit tests (no I/O beyond reading eval files)."""
import json
import math
import re
import statistics

KS = (1, 5, 10)
MAX_K = 20


def parse_eval_md(path, source=None, id_prefix=None):
    """Parse an eval_sets/*.md file into [{id, source, question, keywords, expected}] (expected = source-relative paths).
    id_prefix replaces the source in the ids (`<id_prefix>-<n>`): used by sets that share a source with another set (ticket 2694)."""
    src = source
    out = []
    with open(path, encoding="utf-8") as f:
        for line in f:
            m = re.match(r"Source project: `([^`]+)`", line)
            if m and source is None:
                src = m.group(1)
            cells = [c.strip() for c in line.strip().strip("|").split("|")]
            if len(cells) >= 4 and cells[0].isdigit():
                out.append({
                    "id": "%s-%s" % (id_prefix or src, cells[0]),
                    "source": src,
                    "question": cells[1],
                    "keywords": cells[2],
                    "expected": re.findall(r"`([^`]+)`", cells[3]),
                })
    return out


# Query sets that share the corpus (and its indexes) of another corpus (ticket 2694): set name -> corpus name. The set has its own
# queries/<set>.jsonl and its own rows in the tables; the files and indexes are those of the corpus.
QUERY_SETS = {"doxygen_prose": "doxygen"}


def corpus_of(name):
    """Corpus (files, indexes, source name) a benchmark set runs on: the set itself, or its base corpus for a QUERY_SETS alias."""
    return QUERY_SETS.get(name, name)


AGENT_FORM = "agent_keywords"


def load_agent_keywords(path):
    """Frozen Haiku keyword file (ticket 2750): jsonl {id, keywords} -> {id: keywords string}. Empty keyword strings are dropped."""
    out = {}
    for r in read_jsonl(path):
        k = (r.get("keywords") or "").strip()
        if k:
            out[r["id"]] = k
    return out


def attach_agent_keywords(queries, kw):
    """Query form `agent_keywords`: copies the generated keywords into each query dict (key AGENT_FORM, None when missing).
    `question` and `keywords` are left untouched so the same ids stay comparable with the question rows."""
    for q in queries:
        q[AGENT_FORM] = kw.get(q["id"])
    return queries


def dedup_keep_order(paths):
    """First occurrence wins (collapse chunk hits to files)."""
    seen = set()
    out = []
    for p in paths:
        if p not in seen:
            seen.add(p)
            out.append(p)
    return out


def rank_of(results, expected, max_k=MAX_K):
    """1-based rank of the best expected path within the first max_k results, else None."""
    exp = set(expected)
    for i, p in enumerate(results[:max_k], 1):
        if p in exp:
            return i
    return None


def percentile(values, p):
    """Nearest-rank percentile (p in 0..100); None for an empty list."""
    if not values:
        return None
    s = sorted(values)
    k = max(1, math.ceil(p / 100.0 * len(s)))
    return s[k - 1]


def repeat_latency(samples_ms, warmup=0):
    """Latency of one query over repeated passes (ticket 2692): drops the first `warmup` passes, returns (median, spread = max - min) of the rest."""
    kept = list(samples_ms)[warmup:]
    if not kept:
        raise ValueError("warmup %d leaves no pass of %d" % (warmup, len(samples_ms)))
    return statistics.median(kept), max(kept) - min(kept)


def read_loadavg(path="/proc/loadavg"):
    """The 1/5/15 minute load average as text ('n/a' where /proc/loadavg is missing)."""
    try:
        with open(path) as f:
            return " ".join(f.read().split()[:3])
    except OSError:
        return "n/a"


def run_header(repeat, warmup, load_start, load_end=None):
    """One-line run header of a repeated run: repeat count, dropped warm-up passes, load average (quiet-machine note)."""
    return "Latency: repeat N=%d, warm-up K=%d (first K passes dropped); load average at start %s%s" % (
        repeat, warmup, load_start, "" if load_end is None else ", at end " + load_end)


def summarize(rows):
    """rows: [{rank, n_results, latency_ms}] -> metric dict (hit@k, MRR, latency, empty count)."""
    n = len(rows)
    if n == 0:
        return {"n": 0}
    ranks = [r["rank"] for r in rows]
    s = {"n": n}
    for k in KS:
        s["hit@%d" % k] = round(sum(1 for r in ranks if r is not None and r <= k) / n, 4)
    s["hit@20"] = round(sum(1 for r in ranks if r is not None) / n, 4)
    s["mrr"] = round(sum(1.0 / r for r in ranks if r is not None) / n, 4)
    lat = [r["latency_ms"] for r in rows if r.get("latency_ms") is not None]
    s["lat_median_ms"] = round(percentile(lat, 50), 2) if lat else None
    s["lat_p95_ms"] = round(percentile(lat, 95), 2) if lat else None
    s["empty"] = sum(1 for r in rows if r["n_results"] == 0)
    sp = [r["lat_spread_ms"] for r in rows if r.get("lat_spread_ms") is not None]
    if sp:  # only rows of a repeated run (--repeat N > 1) carry the spread between repeats
        s["lat_spread_median_ms"] = round(percentile(sp, 50), 2)
        s["lat_spread_max_ms"] = round(max(sp), 2)
    return s


def sample_queries(queries, n, seed):
    """Fixed-seed sample of n queries (ticket 2703): ids sorted, random.Random(seed).sample, result in the original file order.
    n <= 0 or n >= len(queries) returns all queries. Deterministic, so every system run draws the same sample."""
    import random
    if n <= 0 or n >= len(queries):
        return list(queries)
    ids = sorted(q["id"] for q in queries)
    keep = set(random.Random(seed).sample(ids, n))
    return [q for q in queries if q["id"] in keep]


def unreachable(per_system_rows):
    """per_system_rows: {system: [{id, rank}]} -> ids with no hit in the top-k of ANY system (same order as the first system)."""
    ids = [r["id"] for r in next(iter(per_system_rows.values()))]
    hit = set()
    for rows in per_system_rows.values():
        hit.update(r["id"] for r in rows if r["rank"] is not None)
    return [i for i in ids if i not in hit]


_TERM = re.compile(r"[A-Za-z0-9_]+")


def query_terms(query):
    """Whitespace/punctuation split into distinct lower-case terms of length >= 2 (order kept). No stemming, no stop words."""
    seen = []
    for t in _TERM.findall(query):
        t = t.lower()
        if len(t) >= 2 and t not in seen:
            seen.append(t)
    return seen


def rank_by_term_coverage(per_term_counts):
    """per_term_counts: {term: {path: count}} -> paths ordered by distinct terms matched desc, total count desc, path asc."""
    cov = {}
    tot = {}
    for counts in per_term_counts.values():
        for p, c in counts.items():
            cov[p] = cov.get(p, 0) + 1
            tot[p] = tot.get(p, 0) + c
    return sorted(cov, key=lambda p: (-cov[p], -tot[p], p))


# chunk UID of a `search` row (ticket 2880): C- then Crockford Base32 symbols
UID_RE = re.compile(r"^C-[0-9A-Za-z -]+$")


def parse_lynx_table(text, source):
    """Paths (source prefix removed, duplicates collapsed) of a lynx `search` MCP table: UID|PATH|LINES|...|MATCHES (UID = chunk UID C-..., older servers: a number)."""
    out = []
    prefix = source + "/"
    for line in text.splitlines()[1:]:
        if re.match(r"\d+ result\(s\)", line) or line.startswith("Next:"):
            break
        parts = re.split(r"(?<!\\)\|", line, 2)
        if len(parts) >= 2 and (parts[0].isdigit() or UID_RE.match(parts[0])):
            p = parts[1].replace("\\|", "|")
            out.append(p[len(prefix):] if p.startswith(prefix) else p)
    return dedup_keep_order(out)


# ---- tuned OR variants (ticket 2693): never part of the default run ----
TUNED = {"zoekt_or": "zoekt", "fts5_or": "sqlite_fts5"}  # tuned variant -> the default system it is shown next to


def _or_tokens(query):
    """Whitespace tokens that contain a letter, digit or underscore (as the default FTS5 adapter); no stop-word removal."""
    return [t for t in query.split() if re.search(r"\w", t)]


def zoekt_or_query(query):
    """Zoekt query text. Zoekt's query language treats a (quoted or bare) term as a regular expression, so every token is first
    regex-escaped (RE2 metacharacters get a backslash), then written as a double-quoted string (the string lexer removes one level of
    backslashes: backslash and double quote are escaped again). `or`, `-x`, `file:x`, parentheses and `+1` therefore stay literal terms,
    never syntax. Terms are joined by `or`; several terms are parenthesised so that a prefix like `repo:^x$ ` applies to the whole group.
    '' for a query without any term."""
    toks = ['"%s"' % re.sub(r"([\\.+*?()|\[\]{}^$])", r"\\\1", t).replace("\\", "\\\\").replace('"', '\\"') for t in _or_tokens(query)]
    if not toks:
        return ""
    return toks[0] if len(toks) == 1 else "(" + " or ".join(toks) + ")"


def fts5_or_query(query):
    """FTS5 MATCH text: every token double-quoted (a quote doubled, as the default adapter), joined by ` OR `. '' for no term."""
    return " OR ".join('"%s"' % t.replace('"', '""') for t in _or_tokens(query))


def write_jsonl(path, rows):
    with open(path, "w", encoding="utf-8") as f:
        for r in rows:
            f.write(json.dumps(r, ensure_ascii=False) + "\n")


def read_jsonl(path):
    with open(path, encoding="utf-8") as f:
        return [json.loads(line) for line in f if line.strip()]
