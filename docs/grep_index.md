# Grep trigram index: segment format, writer, reader, maintenance and warm-up (tickets 3022, 3023, 3025, 3026)

Status (version 10.2.0): refresh keeps the index current and `index_regex` administers it (ticket 3023, schema v23); `search_regex` reads it
(tickets 3024 and 3025, section "grep through the index"). Background, measurements and the exactness argument: `docs/grep_index_analysis.md` (ticket 3020).

## Maintenance (ticket 3023)

**Exactness rule.** A file node whose index entry may be wrong is listed in `grep_index_pending` (`docs/schema.md`), by triggers on
`nodes`, in the same transaction that changed it. Grep scans pending files in full and ignores their index entries, so the index
never decides anything for a node it may not describe. Everything below only has to keep this rule true; speed comes from how few
nodes are pending. An index entry is also only trusted while the manifest says `complete`; a source without a complete index is scanned.

**Refresh** (`GrepIndexMaintainer`, one instance per refresh, per-source in-process lock): `Reconciler` hands the raw bytes it already
read for every added or changed file to the writer (grams from `TextFileReader.grepView`, no second read), after that file's
transaction. After the reconcile and prune passes `sync()` does, in this order: flush a delta segment (the manifest keeps state
`complete`: `GrepIndexWriter.append`), mark the superseded and removed entries deleted in the older segments (deletion bitsets), then
clear the pending rows it dealt with. A pending row is cleared by compare-and-delete: only while the node still has the hash, size,
state and type it had when its entry was written (`GrepPending.clear`); a node changed in between stays pending. Pending nodes this
run did not see are handled by the same pass: removed, skipped (state `skipped`) or no-longer-file nodes lose their entry; error-state
or unreadable files get an empty entry (they match nothing, as in grep); every other one is read from disk (`addFile`). That covers
leftovers of a crash, `index_file`, `index_remove` (both call the same pass for their source after their write) and nodes changed
behind the refresh's back. The gate is taken per short unit (page read, clear chunk of `db_gate_write_chunk_rows` rows) and never held
across index file IO. `source_remove` drops the directory and the pending rows; `source_set --name` changes nothing (paths are
relative). Background runs (auto-refresh, `verbose` false) also merge the segments when the policy asks (more than 8 segments or 20%
deleted).

**Crash safety.** The pending rows are cleared last. A crash after the SQLite commit, after a segment flush or after the deletion
files leaves pending rows; grep stays exact, and the next refresh indexes them again (the newest entry wins: older entries of the
node are deleted). Index IO or SQL errors in `sync` are logged and printed as a warning; the refresh itself still succeeds.

**First index.** A new source (no file nodes before the run, unscoped) writes its whole index from the same reads: the manifest is
`building` until the end of the run (cancelled or crashed: it stays `building`, grep scans). A source that has no usable index, or an
unfinished or corrupt one, gets `GrepIndexAdmin.build` after an unscoped refresh (one full read of the source). A scoped refresh
(`--folder`) never builds; it only updates a complete index.

**`index_regex` command** (admin, CLI/TUI only, not an MCP tool; `commands/docs/grep_index.txt`):

| Call | What it does |
|------|--------------|
| `index_regex status [--source S]` | per source: state (none, building, complete, corrupt), scannable files, live docs, segments, deleted docs and share, pending, size on disk, last build |
| `index_regex build [--source S]` | full build from disk: nodes in pages of 2000 (one short read unit each), files read and indexed on up to 8 threads outside the gate, pending reset at the start, final `sync()` for what changed meanwhile; cancellable between pages |
| `index_regex drop [--source S]` | deletes the index directory and the pending rows |
| `index_regex merge [--source S]` | merges the segments of a complete index into one |
| `index_regex verify [--source S] [--deep] [--fix]` | per source with a complete index: every scannable file node (state not skipped) has exactly one live doc with its hash, or is pending; every live doc belongs to such a node or is pending. Prints missing, stale, duplicate and hash mismatch counts; exit code 1 on a mismatch; `--deep` also checks every posting list (full read); `--fix` rebuilds that source and verifies again |

Equality test: for every literal, the files read through the candidates of the index plus the pending files equal the files found by
reading every file (`GrepIndexMaintenanceTest`, including a random sequence of add, change and delete refreshes).

## grep through the index (ticket 3024)

`search_regex` (parameter `index`, default true) builds its file list per source in `GrepItemSource` and hands it to the unchanged
`GrepScanner.scan`:

1. The query is `GrepQuery.indexTree` (ticket 3025, `GrepQueryTree`): for `--fixed` the literal itself (may contain newlines; ASCII
   only with `--ignore_case`), for a regex a tree of literals built from it (next section). A tree that reduces to ANY (no literal of
   3+ bytes that every match needs) scans that source.
2. A source whose manifest is `complete` takes its candidates from `GrepIndexCache.lookup` (the opened store is kept per directory and
   reopened when the manifest or a deletion file changed), minus the node ids in `grep_index_pending`, plus the pending nodes that still
   exist as scannable files (`state_id <> 5`), merged by path in UTF-8 byte order, `--ext` applied with `NodeItemIterator.fileExt`.
   Any other source (no index, building, corrupt, `index=false`) lists its nodes as before.
3. The scanner decides every row on the bytes on disk, so rows, order, `--count`, `--limit`, `non_utf8` counters, the MCP time bound
   and cancel are identical to `index=false` for a source whose pending set is correct.

The pending rows are read before the index state: refresh flushes the index before it clears pending rows, so a node whose pending
row was cleared is described by the index the lookup then sees. A damaged or half-written index is reported as unavailable (one retry
for a merge in between) and that source is scanned; the index never makes grep fail.

**Freshness (the one semantic difference).** The index reflects the last refresh. A file edited on disk after it is still verified on
its current bytes (no false rows, a deleted file is skipped as unreadable), but a new occurrence in a file whose indexed content did not
contain the literal is found only after the next refresh (auto-refresh bounds the window). `index=false` scans every file on disk.

`--profile` prints per source `index <source> yes (segments, candidates, pending files)` or `no: <reason>`, the literal's grams and the
posting lists read, candidates, pending files and the lookup time.

### Regex to query tree (ticket 3025)

`GrepQueryTree.extract(regex, ignoreCase)` parses the Java regex itself (as Russ Cox's codesearch does) into: a literal (3+ UTF-8
bytes, the AND of its grams), AND, OR, or ANY ("no restriction"). Concatenated literal runs, small classes (`[ab]`, `[0-9]`, up to 16
strings together) and alternations are kept as a set of whole strings and joined with their neighbours (`(foo|bar)baz` is
`OR(foobaz, barbaz)`); when a set would exceed 16 strings the parts become an AND. `?` adds the empty string, `+` and `{m,n}` keep
the required repetitions as a prefix, `*`, `{0,n}`, `.`, `\d`, big or negated classes, back references and `\p{..}` are unknown
atoms that end a literal run. `^ $ \b` and look-around are zero-width and transparent. Lazy and possessive forms are the greedy form.
A string under 3 bytes makes its OR (and an unknown atom its AND branch) ANY; an OR with an ANY branch is ANY.

**Exactness rule: the tree must be implied by every match (weaker is fine, stronger never).** When in doubt the answer is ANY:
`\Q..\E`, surrogate pairs, an inline flag other than `i` (`(?s)`, `(?x)`, `(?-i)`, ...), a leading `]` in a class and anything the
parser does not recognise (including an internal failure) give ANY for the whole regex. `(?i)` anywhere, like `--ignore_case`, makes
the whole tree case-insensitive (weaker); folding is ASCII only as in the scanner, so a non-ASCII character in a case-insensitive
regex is an unknown atom. `GrepQueryTreeTest` checks the rule with a seeded random-regex property test (a regex match implies the
tree on the line's grams) and `GrepIndexedTest` compares alternation patterns with `index=false`.

Evaluation (`GrepIndexReader.candidates(tree, maxLists)`): a literal as below, OR = union, AND = intersection of the children rarest
first (by directory counts), stopping once 16 or fewer docs remain. Alternation is therefore fast: `kmalloc_node|kzalloc_node` reads the
lists of both branches instead of the whole source.

## Purpose and exactness

The index answers one question: which files can contain this literal? It stores, per file, the set of distinct 3-byte windows
("grams") of **exactly the bytes grep searches**: `TextFileReader.grepView(raw)`, which is the raw file bytes, or the UTF-8 view
of a file with a UTF-16/32 BOM. `BufferSearch`, `GrepLineScanner` and `GrepIndexWriter` all take their bytes from that one function
(a test asserts it), so the scanner and the index cannot diverge. No case folding, no tokenizing: every byte value counts (symbols,
CR, LF, NUL, bytes >= 0x80). A file whose grams do not contain all grams of the literal cannot match; every other file is a candidate.
The index never changes a result: the scanner still verifies each candidate on the real bytes. A literal shorter than 3 bytes
has no grams, so the reader says "not applicable" (null) and the caller scans.

## Directory layout

One directory per source: `<database_name>.grepidx/<project_id>/`

| File | Content |
|------|---------|
| `manifest.json` | `format` (1), `state` (`building` or `complete`), `next_segment`, `segments` (live segment files in creation order). Replaced by write-to-temp, fsync, atomic rename. |
| `seg-<n>.lgti` | Immutable segment. |
| `seg-<n>.del` | Deletion bitset of the segment (optional, absent = nothing deleted). Rewritten atomically. |

Files that the manifest does not list (`*.tmp`, `*.post`, unlisted `seg-*.lgti`/`.del`) are leftovers of an interrupted flush or
merge: readers ignore them and the next `GrepIndexWriter` deletes them. A segment is renamed into place before the manifest lists it,
so a crash never exposes a partial segment.

## Segment file (all integers little endian)

```
[0   .. 128)  header
[128 .. )     gram directory   gramCount x 16 bytes
              doc table        docCount x (8 + 8 + 4 + pathLen) bytes
              postings         the posting lists, back to back
```

Header (128 bytes):

| Offset | Size | Field |
|--------|------|-------|
| 0 | 4 | magic `LGTI` (bytes 4c 47 54 49) |
| 4 | 4 | format version (1) |
| 8 | 4 | project id |
| 12 | 4 | doc count |
| 16 | 4 | gram count |
| 20 | 4 | flags (0) |
| 24 | 8 | directory offset (always 128) |
| 32 | 8 | doc table offset |
| 40 | 8 | doc table length |
| 48 | 8 | postings offset |
| 56 | 8 | postings length |
| 64 | 8 | total file length (detects truncation) |
| 72 | 4 | CRC32 of the directory |
| 76 | 4 | CRC32 of the doc table |
| 80 | 4 | CRC32 of the postings |
| 84 | 40 | reserved, zero |
| 124 | 4 | CRC32 of bytes 0..123 (header CRC) |

- **Gram directory**, sorted by gram: gram (u32, `b0<<16 | b1<<8 | b2`), doc count (u32), offset (u64, relative to the postings
  section; the list ends where the next one begins). It is read in one sequential read and kept in memory (about 9 MB per GB of code text).
- **Doc table**, in path order where path order is the **UTF-8 byte order** of the path (SQLite `BINARY`), not `String.compareTo`
  (a supplementary character such as U+10000 sorts after U+E000 in bytes, before it in Java): node id (i64), content hash
  (i64, `nodes.hash` at index time, -1 for none), path length (u32), path (UTF-8, relative to the project root so
  `source_set --name` does not invalidate it). Files with fewer than 3 bytes have no grams but are listed: they are indexed.
- **Postings**: per gram the ordinals of the docs containing it (index into the doc table) as delta varints, the first value being
  `ordinal + 1`, then the differences. One list is one contiguous range, so reading a list is one positioned read.
- Open checks: magic, version, header CRC, file length against the header, section bounds, directory and doc table CRC. The
  postings CRC and every list are checked by `verify()` (a full read, not done on open); a damaged list found while decoding also
  throws `GrepIndexFormat.CorruptException`.

## Deletion file

`LGTD` magic (u32), version (u32), doc count (u32), `ceil(docCount/64)` little-endian 64-bit words (bit = ordinal no longer valid),
CRC32 of everything before it (u32).

## Classes (package `lynxindex`)

| Class | Role |
|-------|------|
| `TextFileReader.grepView` | The single function returning the searched bytes. |
| `GrepGrams` | Distinct-gram `Extractor` (per thread, 2^24-bit seen set, window feeding), query grams, ASCII case variants, path order. |
| `GrepIndexWriter` | `add(nodeId, hash, relPath, grepView)` and `addFile(..., streamThreshold, windowBytes)`; buffers the grams of docs and flushes a path-sorted segment at 256 MB of input text, 50k docs or 40M (gram, doc) pairs; `finish()` marks the manifest `complete`. Files above `lynx.grep.stream_threshold` (no wide BOM) are read in windows with a 2-byte overlap; wide-BOM files are read whole and converted. |
| `GrepIndexReader` | One segment: directory and doc table in memory, one positioned read per list (`readCount()`), `candidates(literal, asciiIgnoreCase, maxLists)` and `candidates(tree, maxLists)`. |
| `GrepQueryTree` | Regex to query tree (ticket 3025): AND / OR / literal / ANY, `extract`, `matches` (reference evaluation on a gram set). |
| `GrepIndexStore` | A source's directory: manifest, readers, deletion bitsets, candidates across segments in path order, `markDeleted`, `needsMerge()`, `merge()`. |
| `GrepIndexFormat` | Constants, deletion file, manifest, CRC helpers, `CorruptException`. |

## Candidate selection

`candidates` takes the distinct grams of the literal; with ASCII ignore case the literal is folded to lower case first and each
gram stands for the union of its case variants (at most 8; the scanner folds ASCII only, so bytes >= 0x80 are never varied). Each
gram is estimated by its directory count; the rarest are applied first and intersected. It stops after `maxLists` lists (default 6)
or once 16 or fewer candidates remain; stopping early only leaves extra candidates (still a superset). A gram absent from the directory
returns an empty result without reading any list.

## Merge

`GrepIndexStore.merge()` (policy `needsMerge()`: more than 8 segments or more than 20% deleted docs) k-way merges the live docs by
path (ties in segment order), drops deleted ones, remaps ordinals and rewrites the directory in one new segment. The new segment is
renamed into place, the manifest is replaced atomically, then the old files are removed; a crash before the manifest replace leaves the
old index intact. Memory is the doc tables plus one gram's lists.

## Measured (ticket 3022, scratch copy, 8 threads)

| Corpus | Text | Index | Share | Build | Open |
|--------|------|-------|-------|-------|------|
| `/usr/src/amdgpu-6.16.13` (3293 files) | 216.9 MB | 8.7 MB | 4.0% | 0.6 s | 31 ms |
| Linux 6.17 headers (17197 files) | 78.0 MB | 21.1 MB | 27.0% | 1.1 s | 38 ms |

Candidate lookup 0.1 to 8 ms warm for 9 patterns (case-sensitive and ignore case), always a superset of the files containing the
literal. Index size varies with how much distinct code a file holds; the analysis measured 15-19% on the kernel.

## Warm-up (ticket 3026)

On a cold OS page cache the first grep through the index pays for reading the index files (gram directory, doc table, postings) from
a disk that has not seen them: random reads, one per posting list. `GrepIndexWarmup` reads them once in the background instead, as
large sequential reads, which is the access pattern an SSD is good at (`docs/grep_index_analysis/03-cold-cache.md`).

- **When.** At the start of the process (`AppRuntime.start`: HTTP MCP server, `--headless` and the TUI) for every source under
  `<database_name>.grepidx/`, and for one source after a refresh wrote segments (delta, first build, full build after refresh, merge). One queued task at a time on a single daemon thread of minimum priority.
- **What.** Per source `GrepIndexCache.open` opens the store like a lookup would (gram directory and doc table are read into memory
  and kept, so the first grep reuses the opened store), then every segment's posting area is read in 8 MB chunks into a scratch
  buffer to fill the page cache. The corpus files are never read (that is the 50 s of the cold unscoped grep, and the page cache may
  drop them again). A missing, `building` or damaged index is skipped.
- **No waiting.** No database gate is held, and the cache lock only while a store is opened (the same cost the first grep would pay).
  grep never waits for the warm-up; before it finishes grep simply works cold.
- **Stop.** `CliBase.close()` (runtime shutdown) cancels it between chunks and joins the thread. One INFO line per run
  (`grep index warm-up: N source(s), M segment(s), X MB in Y s`, logger `grep_index_warmup`).
- **Config.** `grep_index_warmup` (group `grep_index`, setting `warmup`, default `True`); `False` skips every warm-up.
