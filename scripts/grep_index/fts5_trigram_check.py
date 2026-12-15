#!/usr/bin/env python3
# @file_purpose Ticket 3020: measures an SQLite FTS5 trigram index (case_sensitive, detail=none, contentless) over the files of one source as a grep candidate index: build time, size, candidate counts and phrase semantics.
# @keywords FTS5 trigram tokenizer case_sensitive detail none contentless grep candidate size phrase query LIKE short pattern invalid UTF-8 ticket 3020
"""Usage: fts5_trigram_check.py DB SOURCE OUT_DB PATTERN...
DB is a lynx database (opened read-only); files of SOURCE are read from disk. OUT_DB is created (scratch only).
Prints build time, size, bytes of text, files that are not valid UTF-8 (FTS5 indexes text, not bytes) and per pattern the
number of candidate rows of MATCH of the AND of its 3-character tokens next to the number of files that really contain the bytes."""
import os, sqlite3, sys, time

db, source, out, *pats = sys.argv[1:]
src = sqlite3.connect(f"file:{db}?mode=ro", uri=True)
root, pid = src.execute("select path, id from projects where name=?", (source,)).fetchone()
paths = [r[0] for r in src.execute(
    "select path from nodes where project_id=? and type_id=1 and state_id<>5 order by path", (pid,))]
if os.path.exists(out):
    os.remove(out)
o = sqlite3.connect(out)
o.execute("pragma journal_mode=off")
o.execute("create virtual table t using fts5(c, tokenize='trigram case_sensitive 1', content='', detail='none')")
t0 = time.time()
raw, bad, total = {}, 0, 0
with o:
    for i, p in enumerate(paths):
        b = open(os.path.join(root, p.split('/', 1)[1]), 'rb').read()
        total += len(b)
        try:
            s = b.decode('utf-8')
        except UnicodeDecodeError:
            bad += 1
            s = b.decode('utf-8', 'replace')  # FTS5 sees text: invalid bytes cannot be indexed as they are
        raw[i + 1] = b
        o.execute("insert into t(rowid, c) values (?, ?)", (i + 1, s))
o.execute("insert into t(t) values ('optimize')")
o.commit()
dt = time.time() - t0
o.execute("vacuum")
size = os.path.getsize(out)
print(f"sqlite {sqlite3.sqlite_version} files={len(paths)} bytes={total} invalid_utf8={bad} build_s={dt:.1f} "
      f"size={size} share={size / total:.3f}")
for p in pats:
    pb = p.encode()
    truth = sum(1 for b in raw.values() if pb in b)
    try:
        t1 = time.time()
        # detail=none has no phrase queries: AND of the overlapping 3-character tokens (characters, not bytes)
        q = ' AND '.join('"' + p[i:i + 3].replace('"', '""') + '"' for i in range(len(p) - 2)) or '""'
        n = o.execute("select count(*) from t where t match ?", (q,)).fetchone()[0]
        res = f"candidates={n} ms={(time.time() - t1) * 1000:.1f}"
    except sqlite3.Error as e:
        res = f"error={e}"
    print(f"pattern={p!r} files_with_bytes={truth} {res}")
