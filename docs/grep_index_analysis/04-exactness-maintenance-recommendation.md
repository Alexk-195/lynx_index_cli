# Grep index analysis (ticket 3020): Exactness, maintenance, recommendation, reproduce (sections 6-9)

[previous](03-cold-cache.md) | [index](../grep_index_analysis.md)

## 6. Exactness details

1. **Raw-byte grams, case preserved, symbols included.** Every byte value counts (`->`, `::`, `__init`, `\r`, `\n`, NUL, UTF-8
   continuation bytes). No tokenizing, no folding in the index.
2. **The searched view.** Grams are taken from exactly the bytes the scanner searches: UTF-8 view for UTF-16/32 BOM files (2950),
   raw bytes for everything else, including Latin-1 files (grep searches them raw; a hit in an invalid-UTF-8 file is skipped unless
   `non_utf8`, unchanged). 3022 introduces one shared "grep view" function so the scanner and the indexer cannot diverge.
3. **Which literal.** Only the bytes the scanner already pre-filters on (`needle`, `preBytes`), so the index never assumes more than
   the scanner does. A regex literal containing U+FFFD would behave as today's pre-filter does.
4. **Short literals (under 3 bytes), regexes without a required literal, alternation/groups/classes** (`requiredLiteral` gives up):
   today's full scan, unchanged. 3025 adds AND/OR trigram queries for alternation and small classes.
5. **`--ignore_case`:** same index, each gram is the union of its ASCII case variants (at most 8 lists). Exact because Java's
   `CASE_INSENSITIVE` without `UNICODE_CASE` folds ASCII only; a non-ASCII literal with `--ignore_case` has no pre-filter today and
   falls back to the scan (no second, case-folded index is needed; measured 29 ms warm / 68 ms cold for the rare identifier).
6. **Multi-line `--fixed`:** grams over the whole file include the ones that span `\n` and `\r\n`, so multi-line needles work
   (verified with LF, CRLF and lone-CR files).
7. **Binary files:** nodes skipped at refresh are neither scanned nor indexed; files with a NUL after 8 KB are indexed and scanned.
8. **Order:** candidates are fed in path order per source (sources by name), so rows come out in today's order. Production must sort
   in UTF-8 byte order (SQLite `BINARY`), not Java `String.compareTo` (they differ for supplementary characters).

### 6.3 Freshness (the one semantic difference)

Today grep reads every file as it is on disk now. The index reflects the content at the last refresh. Verification on the real
bytes means **no false rows**, but a **new** occurrence in a file edited after the last refresh is missed until the next refresh
(demonstrated: a line appended to a file after the build was found by today's grep and not by the index path). A per-file
`stat` check would remove that, but costs one `stat` per file in scope (the 423k-file walk that we want to avoid). Proposal: accept
and document it (auto-refresh bounds the window, like Meilisearch search), plus `index=false` for an exact disk scan. Inside the
database state the index is exact: every node changed by refresh, `index_file` or a removal is listed in a pending table in the
same transaction and scanned in full until the index is flushed (3023). **This needs the owner's decision.**

## 7. Maintenance, scale, schema

- **Refresh:** `Reconciler` already reads the raw bytes of every new or changed file (CRC32 step) and skips files whose size and mtime
  are unchanged. Grams are computed from those bytes (no second read), written to a delta segment after the source's refresh;
  superseded and deleted docs go to a deletion bitset; segments are merged in the background. Cost per changed file: about
  4.5 ns per byte (prototype, single-threaded append).
- **Exactness link to SQLite:** table `grep_index_pending(node_id)` filled by triggers on `nodes` (insert, delete, update of
  `hash`, `state_id`, `size_bytes`) in the same transaction; grep scans pending files in full and ignores their index entries;
  the flush clears them. A crash leaves pending rows and grep stays exact.
- **Schema:** the new table and triggers are a **MAJOR** bump (migration step plus `schema.sql`). The postings live in a sidecar
  directory `<database_name>.grepidx/<project_id>/` (derived and rebuildable, like Meilisearch; own format version).
  `reindex` (Meilisearch) is not affected; `verify` gets a per-source consistency check and `--fix` rebuilds that source's index;
  a database without an index file works as today (scan).
- **First build:** one full read of the corpus. Owner DB (4.6 GB, 423k files) on the BX500: about 50 s IO (the cold scan) plus about
  20 s CPU at the prototype rate, less with a parallel writer; 100 GB (about 9M files at the kernel average size): about 15-18 min
  IO-bound on the BX500 (9M x 96 µs + 100 GB / 500 MB/s), index about 16 GB. Built by `grep_index build` or by refresh for a source
  without an index; grep scans that source until it is complete.
- **Memory:** query side about 9 MB of gram directory per 1 GB of code plus the doc tables (4x corpus: 72 MB + 22 MB on the heap
  in the prototype; can be memory-mapped instead), posting pages in the OS page cache (0.77 GB for the 4x corpus when fully warm).
  Build side bounded by the segment flush size (target under 400 MB).
- **Disk:** about 16% of the text (owner DB about 0.73 GB; 100 GB corpus about 16 GB).

## 8. Recommendation

**Go**, with the own-file trigram index, in this order (all proposed, awaiting owner approval; each ticket is self-contained):

| ticket | content | effort | version |
|---|---|---|---|
| 3021 | quick wins without index: `listAll()` instead of `listAllWithCounts()` in grep, one open per file | S (3 h) | PATCH |
| 3022 | segment format, writer, reader, shared grep-view function (library, not wired) | M-L (1-1.5 d) | PATCH |
| 3023 | maintenance: pending table + triggers, refresh / `index_file` / removals, `grep_index` command, `verify` | L (2 d) | **MAJOR** |
| 3024 | grep uses the index (candidates + pending, path order, `index` parameter, profile lines, tool text) | M (1 d) | MINOR |
| 3025 | regex to trigram AND/OR query (alternation, groups, small classes) | M (1 d) | PATCH |
| 3026 | warm the index at server start | S (3 h) | MINOR |

Expected on the owner DB (extrapolated from the 4x corpus): literal patterns (identifiers, symbols, `--fixed` incl. multi-line,
regex with a literal, `--ignore_case` with an ASCII literal, `--ext`, scoped or not) **under 50 ms warm and about 0.01-0.9 s cold**
(two-term model; up to 2.8 s with the pessimistic flat model for `--ignore_case --count`); index about 0.73 GB; first build about
1 min. The 50 s and 15 s cold calls drop to well under a second for these patterns.

**Still over 1 s** (named, with what they do):
- `--count` of a term found in many files: `spin_lock_irqsave --count` (15k files) 0.26 s warm, about 2.6 s cold BX500;
  `return --count` (213k files, 49% of the corpus) 1.2 s warm, about 27 s cold. The index cannot help when the candidates are the
  matches. Without `--count` the same patterns stop at `--limit` within milliseconds.
- Regex without a required literal of 3+ bytes (`[A-Z]{4}_[0-9]{4}_[A-Z]`): today's scan, 0.9 s warm, about 8 s cold (limit 50).
- Alternation until 3025 (`kmalloc_node|kzalloc_node`): today's scan, 1.8 s warm, about 10 s cold; with 3025 expected like a
  rare identifier.
- Literal under 3 bytes, non-ASCII literal with `--ignore_case`: today's scan.
- The first query after a cold start until the warm-up (3026) has read the directories: plus about 0.2-1 s.

What changes for agents: grep gets fast for identifiers and literals, so the tool text can say so and steer away from patterns
without a literal; new parameter `index` (default true; false = full disk scan, which also sees edits since the last refresh);
`--profile` shows index use, candidates and pending files. No change to rows, order, counts or limits.

**Risks:** freshness (section 6.3, owner decision); scanner and indexer drifting apart (one shared grep-view function and an
identity test suite in CI); path order (UTF-8 byte order); index corruption or version mismatch (format version and header CRC,
fall back to the scan and log); disk use (+16%); refresh time (+gram extraction on changed files, target under 10%); the trigger
approach must not fire on metadata-only updates.

## 9. Reproduce

Scratch layout used (not in the repo): repository copy built in its own directory (the live server runs from `./build`), DB copies,
three corpus copies for the 4x corpus. Commands:

```bash
export LYNX_BUILD=<repo copy>/build PROTO_OUT=<scratch>/cls
scripts/grep_index/run_bench.sh build --db <copy.db> --out <scratch>/idx [--bitmap 4096] [--sqlite true]
scripts/grep_index/run_bench.sh bench --db <copy.db> --out <scratch>/idx --patterns scripts/grep_index/patterns_big.tsv \
    --reps 5 [--cold true --evict "python3 scripts/grep_index/evict.py <files.txt> <scratch>/idx <copy.db>"] [--store sqlite] --tsv out.tsv
python3 scripts/grep_index/fts5_trigram_check.py <copy.db> cgal <scratch>/fts5.db 'pattern' ...
```

`files.txt` = one absolute path per indexed file (`SELECT p.path || substr(n.path, length(p.name)+1) FROM nodes n JOIN projects p ...`).
