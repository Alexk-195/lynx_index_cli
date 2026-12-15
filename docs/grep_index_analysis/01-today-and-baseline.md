# Grep index analysis (ticket 3020): Today's grep and baseline (sections 1-2)

[index](../grep_index_analysis.md) | [next](02-candidates-and-prototype.md)

## 1. How grep works today (verified in the code)

- `GrepCommand` compiles the query (`GrepQuery.compile`), resolves the sources (`NodeItemIterator.resolveTargets`: with no
  `--source` it calls `Projects.listAllWithCounts()`, which **counts the chunks of every project** and then uses only the names),
  and streams the file nodes of each source with `SELECT path FROM nodes WHERE project_id=? AND type_id=1 AND state_id<>5 ORDER BY path`.
- `GrepScanRunner` / `OrderedParallelScan`: 8 worker threads (`lynx.grep.threads`, default min(8, cores)), results consumed in
  input order, early stop at `--limit` rows, MCP deadline `mcp_http.grep_max_seconds`.
- Per file (`GrepScanner.scanFile`): `readAttributes`, then `TextFileReader.hasWideBom` (**opens the file and reads 4 bytes**),
  then `Files.readAllBytes` (**opens it again**). UTF-16/32 BOM files are searched through their UTF-8 view; every other file
  (also Latin-1) as raw bytes. Case-sensitive `--fixed` goes to `BufferSearch` (whole buffer, `needle` bytes, may span lines);
  everything else to `GrepLineScanner`: a raw-byte pre-filter on `GrepQuery.preBytes` (the longest required literal of 3+ chars;
  ASCII-folded for `--ignore_case`, only when the literal is ASCII), then strict UTF-8 decode and the regex per line.
- Skipped nodes (binary, too large; `state_id = 5`) are never scanned. Files over 16 MB are streamed.

The key fact for exactness: **today's scanner already rejects any file whose searched bytes do not contain `needle` /
`preBytes`.** An index of all 3-byte grams of exactly those bytes, asked for the grams of exactly that literal, returns a superset
of the files the scanner would not reject. The scanner then decides every row on the bytes on disk. Results are identical by
construction; the prototype checks it on every run.

## 2. Baseline (today's grep)

### 2.1 Corpora

| corpus | sources | files | text | chunks | role |
|---|---|---|---|---|---|
| kernel 7.0.6 + CGAL 6.2.1 (copy of the 2701 DB) | 2 | 108,559 | 1.22 GB | 1.37M | large code corpus |
| **4x corpus**: the above plus 3 real copies on disk (8 sources) | 8 | 434,236 | 4.89 GB (4.67 GB scanned) | (5.5M equivalent) | **the size of the owner's DB** (423,491 files, 4.6 GB, 5.3M chunks) |
| solid_works (copy of `lynx_index_local.db`, files read-only) | 3 | 73,850 | 0.44 GB | 0.41M | production-like docs corpus |
| edge corpus (synthetic, 14 files) | 1 | 13 indexed | 32 KB | | UTF-16LE/BE, UTF-32 BOM, UTF-8 BOM, Latin-1, CRLF, lone CR, NUL after 8 KB, binary (skipped), long line, non-ASCII, symbols |

The 4x corpus reproduces the owner's warm profile closely: CLI `grep zzqx_nosuch_ident --profile true` 1.90 s total, listing
0.82 s, open+read 10.5 s CPU, 4,667 MB, 434k files (owner: 1.84 s, 0.79 s, 6.1 s CPU, 4,623 MB, 423k files).

### 2.2 Profile split (CLI `--profile true`, 4x corpus)

Cold = file data pages evicted with `posix_fadvise(DONTNEED)` before the run (corpus and DB). Without root, directory and inode
caches stay warm, so a real cold start is slower; the owner's BX500 measurement is the reference for that (section 5).

| pattern (all sources unless noted) | cache | wall total | node listing (SQL) | open+read CPU | search CPU | files opened | MB read | MB/s | early stop |
|---|---|---|---|---|---|---|---|---|---|
| no hit `zzqx_nosuch_ident` | warm | 1.90 s | 0.82 s | 10.5 s | 1.9 s | 434,236 | 4,667 | 2,733 | no |
| no hit | cold | 8.66 s | 1.07 s | 59.7 s | 1.3 s | 434,236 | 4,667 | 596 | no |
| rare `kmalloc_node` (limit 50) | warm | 0.88 s | 0.32 s | 3.8 s | 0.8 s | 139,016 | 1,382 | 2,007 | after 139k files |
| rare | cold | 2.82 s | 0.40 s | 14.3 s | 0.6 s | 139,016 | 1,382 | 690 | after 139k files |
| rare `--count` | warm | 1.97 s | 0.82 s | 10.5 s | 2.0 s | 434,236 | 4,667 | 2,616 | no |
| rare `--count` | cold | 9.26 s | 1.06 s | 59.3 s | 1.4 s | 434,236 | 4,667 | 554 | no |
| `--ignore_case --count` | warm | 2.55 s | 0.76 s | 9.6 s | 6.5 s | 434,236 | 4,667 | 1,979 | no |
| `--ignore_case --count` | cold | 10.0 s | 1.07 s | 58.8 s | 5.7 s | 434,236 | 4,667 | 508 | no |
| regex without literal `[A-Z]{4}_[0-9]{4}_[A-Z]` | warm | 1.24 s | 0.16 s | 1.8 s | 3.1 s (+0.7 decode) | 74,637 | 584 | 555 | after 75k files |
| regex without literal | cold | 2.78 s | 0.26 s | 9.8 s | 2.8 s | 74,637 | 584 | 298 | after 75k files |
| scoped no hit, `--source linux2,linux3` | warm | 0.89 s | 0.42 s | 5.1 s | 1.1 s | 185,516 | 2,069 | 2,377 | no |
| scoped no hit | cold | 4.24 s | 1.02 s | 29.3 s | 0.7 s | 185,516 | 2,069 | 491 | no |
| scoped rare `--count` | warm | 0.91 s | 0.42 s | 5.0 s | 1.0 s | 185,516 | 2,069 | 2,326 | no |
| scoped rare `--count` | cold | 3.93 s | 1.02 s | 28.9 s | 0.7 s | 185,516 | 2,069 | 529 | no |

What dominates:
- **Warm: per-file overhead and the listing.** Open+read is 10.5 s CPU for 434k files (24 µs CPU per file, three syscalls
  rounds per file), search only 1.9 s. The node listing alone is 0.82 s and runs on the consumer thread.
- **Cold: the number of files read.** 8.7 s on NVMe (about 50k files/s); on the owner's BX500 SATA QLC SSD the same scan took
  about 50 s (8,500 files/s, owner measurement), the ~15 s cold case was a source-scoped grep.
- Early stop helps only when the pattern is common: a rare identifier still reads 139k files before the 50th hit; a no-hit,
  `--count`, or a pattern with fewer than 50 matching lines reads everything in scope.
- `--ignore_case` adds search CPU (ASCII-folding pre-filter, 6.5 s CPU), the line-based regex path adds UTF-8 decode.
- Two costs do no useful work: the chunk count in `listAllWithCounts` (60 ms on 1.37M chunks, measured with sqlite3; about
  0.23 s expected at 5.3M chunks) and the second open per file (scratch probe, 434k files, 8 threads, warm: stat + 4-byte open +
  `readAllBytes` 1.18 s wall, `readAllBytes` alone 0.70 s, **-40%**; cold the difference is small, 7.1 s vs about 8 s).
