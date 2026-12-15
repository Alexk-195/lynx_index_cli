# Grep index analysis (ticket 3020): Candidates and prototype (sections 3-4)

[previous](01-today-and-baseline.md) | [index](../grep_index_analysis.md) | [next](03-cold-cache.md)

## 3. Candidates

| approach | exact? | size (share of text) | maintenance | query cost | verdict |
|---|---|---|---|---|---|
| **Trigram postings, own file per source** (prototype) | yes: raw-byte grams, candidates only, verification on disk | **15.4-19.3%** (kernel 15.4%, CGAL 19.3%, solid_works 15.7%, 4x corpus 15.8%) | per changed file at refresh (bytes already in memory for the CRC); segments + deletion bitsets | warm 0.2-15 ms index time; one positioned read per posting list cold | **recommended** |
| Trigram postings as SQLite blobs (`gram INTEGER PRIMARY KEY, file_count, ids BLOB`) | yes | 16.6% (kernel), 16.9% (4x) | inside the DB transaction, but big blobs rewritten under the write gate; DB file grows by the index | warm as above; **cold index time 3-10x higher** (5-48 ms vs 0.7-17 ms on NVMe: large lists are overflow-page chains) | fallback option |
| SQLite FTS5 `trigram` (`case_sensitive 1`, `detail=none`, contentless) | candidate filter only if queried as an AND of 3-character tokens; **characters, not bytes** (invalid UTF-8 is replaced, 11 CGAL files); phrase queries are rejected with `detail=none`; under 3 characters it **silently returns no rows** (`->` gave 0 candidates, 2,945 files contain it) | 14.0% (CGAL, 19.5 MB) | in-DB, needs `contentless_delete`; second index for case folding or OR-of-variants queries | ms (CGAL) | possible but riskier for byte exactness; no gain over own file |
| Per-file gram bitmap / bloom (4096 bits = 512 B per file) | yes (superset) | 4.5% | per file | must test **every** file's bitmap (O(files)) and still list all nodes; candidates 10x more (rare ident 5,833 vs 585), 45x more with `--ignore_case` (38,845 vs 865), no-hit 714 vs 4 | rejected: at 423k files the extra candidates alone cost seconds cold |
| Non-index: single open per file, no chunk count | yes | 0 | none | warm full scan about -0.25 s listing and -40% open+read wall; cold almost unchanged | **do anyway** (3021), not enough |
| Non-index: more RAM / page cache, mmap | yes | 0 | none | only helps warm (1.6-1.9 s warm already misses 1 s unscoped); cold first call stays 50 s | no |
| Non-index: SIMD byte search | yes | 0 | none | search is 1.9 s of 12.4 s CPU warm, about 0 of the cold wall | no |
| Non-index: skip vendor/generated folders by default | **no** (changes results) | 0 | none | proportional | rejected under the hard requirement (could be an opt-in parameter) |
| Non-index: `--source`/`--ext` hints in the tool text | yes | 0 | none | scoped cold is still 4.2 s NVMe, about 22 s on the BX500 (model) for two large sources | helpful, not enough |
| Meilisearch | **no** | | | | not a candidate: it tokenizes into words, folds case, is typo- and prefix-tolerant and returns ranked top-k; it cannot answer byte substrings such as `->ops->` or `__init` and does not promise completeness |

Zoekt for comparison (index build and size, measured with `scripts/competitor_bench`): opencv 228.8 MB for about 100 MB of text (2.2x; Zoekt stores the content
and positions and answers without the files). The lynx index stores no content and no positions because the files on disk are
the verifier, so it is about 14 times smaller relative to the text.

## 4. Prototype

`scripts/grep_index/GrepIndexProto.java` (package `lynxindex` only to reuse the real scanner):
- **Build:** the file list from `NodeItemIterator` (same order as grep), each file read as grep reads it (`hasWideBom` -> UTF-8
  view, else raw bytes), distinct 3-byte grams via a 2^24-bit seen set, posting lists of file ordinals as delta varints, one file
  per source: header, sorted gram directory (gram, count, offset), postings; plus the path list.
- **Query:** the literal is `q.needle` (case-sensitive `--fixed`) or `q.preBytes` (regex required literal, or `--ignore_case`);
  none or under 3 bytes = today's full scan. Grams of the literal, rarest first by directory count, intersected; stop once 16 or
  fewer candidates remain (still a superset). With `--ignore_case` each gram is the union of its ASCII case variants (at most 8),
  because the scanner folds ASCII only. Candidates (in path order) go to the unchanged `GrepScanner.scan`. The index path resolves
  sources with `Projects.listAll()` (no chunk count, the 3021 fix).
- **Identity check:** every bench run executes today's grep and the index path and compares the rows (path, line, text) and their
  order, per-source counts, total lines, truncation, files with hits and non-UTF-8 skips.

### 4.1 Result identity

**156 of 156 pattern runs identical** (rows, order, counts): edge corpus 34 (all encodings above, `->`, `::`, `__init`, CJK,
`€`, multi-line `--fixed` over LF and CRLF, lone CR, a needle containing `\r`, `--ignore_case` incl. non-ASCII, short patterns,
regex without literal, alternation, `--ext`, `--count`, the late-NUL and Latin-1 files), kernel+CGAL 28, 4x corpus warm 28 + 26,
4x corpus cold 26, solid_works 14. A deliberate staleness test (a file edited after the build, no refresh) differs as expected
(section 6.3).

### 4.2 Build and size

| corpus | text | (gram, file) pairs | pairs per byte | distinct grams | index file | share | SQLite variant | cold build (8 threads, NVMe) | peak RSS |
|---|---|---|---|---|---|---|---|---|---|
| linux | 1,085 MB | 147.9M | 0.136 | 548,080 | 166.8 MB | 15.4% | 180.6 MB | 5.1 s grams | |
| cgal | 139 MB | 15.5M | 0.112 | 571,400 | 26.7 MB | 19.3% | 26.5 MB | 0.8 s | |
| kernel+CGAL | 1,223 MB | 163.4M | | | 193.5 MB | 15.8% | 207.1 MB | 11.1 s total | 1.85 GB |
| 4x corpus | 4,893 MB | 653.5M | | | 773.8 MB | 15.8% | 828.4 MB | 40.1 s total | 2.69 GB |
| solid_works | 429 MB | 64.0M | 0.149 | 107,882 | 67.5 MB | 15.7% | | | |

Postings cost 1.07 bytes per (gram, file) pair. Warm builds take as long as cold ones and 1 thread is as fast as 8: the prototype
is bound by its single-threaded posting append (about 230 MB/s, 4.5 ns per byte); a writer that builds per-thread partial lists
by doc range and concatenates them parallelises this. The prototype holds a whole source in memory (1.85 GB RSS for the kernel);
production flushes segments of bounded size (3022).

### 4.3 Latency, 4x corpus (owner DB size), p50 / p95 in ms, 5 reps warm, 3 reps cold (NVMe), identical results in all rows

"files" = files the scanner opened (index path: candidates, fewer with early stop). Index ms includes source resolution,
posting reads, intersection and the scan of the candidates.

| class | pattern | today warm | index warm | today cold | index cold | files today / index | MB today / index |
|---|---|---|---|---|---|---|---|
| unscoped rare identifier (limit 50) | `kmalloc_node` | 600 / 797 | **11 / 26** | 3,015 / 3,062 | **41 / 59** | 139,016 / 425 | 1,383 / 36 |
| unscoped rare, `--count` | `kmalloc_node` | 1,648 / 1,682 | **45 / 45** | 8,728 / 9,655 | **151 / 152** | 434,236 / 2,340 | 4,667 / 194 |
| unscoped no hit (regex / fixed) | `zzqx_nosuch_ident` | 1,623 / 1,635 | **2 / 3** | 8,785 / 9,334 | **13 / 14** | 434,236 / 16 | 4,667 / 6 |
| unscoped common identifier | `spin_lock_irqsave` | 366 / 368 | **11 / 12** | 2,230 / 2,375 | **22 / 33** | 73,089 / 34 | 573 / 4 |
| unscoped common identifier `--count` | `spin_lock_irqsave` | 1,902 / 1,918 | 259 / 264 | 9,202 / 9,235 | 645 / 646 | 434,236 / 15,136 | 4,667 / 581 |
| unscoped common word | `return` | 125 / 125 | 36 / 42 | 756 / 758 | 43 / 54 | 42 / 12 | 0 / 0 |
| unscoped common word `--count` | `return` | 1,961 / 2,024 | **1,219 / 1,292** | 8,970 / 9,641 | **5,018 / 5,200** | 434,236 / 213,464 | 4,667 / 3,413 |
| regex with literal | `copy_from_user\(.*sizeof` | 403 / 405 | **6 / 7** | 1,957 / 2,433 | **18 / 31** | 83,438 / 83 | 643 / 3 |
| regex without literal (fallback) | `[A-Z]{4}_[0-9]{4}_[A-Z]` | 896 / 972 | 893 / 901 | 2,796 / 2,828 | 2,382 / 2,420 | 74,637 (same) | 584 |
| regex alternation (fallback until 3025) | `kmalloc_node\|kzalloc_node` | 1,791 / 1,802 | 1,797 / 1,809 | 3,322 / 3,639 | 3,219 / 3,226 | 92,631 (same) | 699 |
| `--ignore_case` rare | `kmalloc_node` | 785 / 824 | **29 / 47** | 2,789 / 2,941 | **68 / 107** | 139,016 / 665 | 1,383 / 52 |
| `--ignore_case --count` | `kmalloc_node` | 2,276 / 2,277 | **92 / 95** | 9,329 / 9,729 | **237 / 238** | 434,236 / 3,460 | 4,667 / 268 |
| multi-line `--fixed` | `MODULE_LICENSE("GPL");\nMODULE_AUTHOR("Linus` | 1,624 / 1,651 | **7 / 7** | 9,188 / 9,233 | **24 / 47** | 434,236 / 192 | 4,667 / 11 |
| symbols `--fixed --count` | `->ops->ndo_open` | 1,628 / 1,631 | **4 / 4** | 8,544 / 8,635 | **21 / 28** | 434,236 / 112 | 4,667 / 13 |
| `--ext .h --count` | `kmalloc_node` | 709 / 719 | **5 / 5** | 3,130 / 3,215 | **19 / 20** | 129,316 / 100 | 1,014 / 8 |
| **scoped** (2 large sources) rare | `kmalloc_node` | 268 / 270 | **9 / 9** | 1,464 / 1,464 | **32 / 32** | 75,812 / 425 | 854 / 36 |
| scoped rare `--count` | `kmalloc_node` | 657 / 659 | **22 / 22** | 3,787 / 3,862 | **75 / 76** | 185,516 / 1,170 | 2,069 / 97 |
| scoped no hit | `zzqx_nosuch_ident` | 646 / 651 | **0.6 / 0.6** | 3,798 / 4,152 | **5 / 5** | 185,516 / 2 | 2,069 / 1 |
| scoped very rare | `kvmalloc_node_noprof` | 648 / 652 | **2 / 2** | 3,735 / 4,400 | **8 / 9** | 185,516 / 32 | 2,069 / 5 |
| scoped common `--count` | `spin_lock_irqsave` | 786 / 788 | 129 / 130 | 4,062 / 4,355 | 316 / 318 | 185,516 / 7,560 | 2,069 / 289 |
| scoped regex with literal | `TODO\(security\)` | 649 / 658 | **1 / 1** | 3,760 / 4,034 | **6 / 6** | 185,516 / 18 | 2,069 / 1 |
| scoped regex without literal | `[A-Z]{4}_[0-9]{4}_[A-Z]` | 98 / 99 | 98 / 101 | 261 / 261 | 260 / 261 | 12,983 (same) | 65 |
| scoped `--ignore_case` rare | `kmalloc_node` | 380 / 384 | **22 / 22** | 1,540 / 1,554 | **53 / 53** | 75,812 / 665 | 854 / 52 |
| scoped `--ext .c` rare | `kmalloc_node` | 154 / 154 | **11 / 11** | 822 / 824 | **34 / 34** | 29,155 / 448 | 567 / 39 |

Kernel+CGAL (1.2 GB) and solid_works (0.44 GB) behave the same at a smaller scale: rare identifier 390 -> 85 ms (kernel+CGAL,
of which 75 ms was the chunk count of `listAllWithCounts`, removed in the 4x runs) and 234 -> 2 ms (solid_works), no hit
264 -> 0.6 ms (solid_works). Raw tables (every run, incl. the identity column) were kept in the work log of ticket 3020 (not part of this repository): edge, kc_warm, big_kcpatterns_warm, big_warm, big_cold, sw_warm, store_compare, the CLI
profiles, the build log and the BX500 model table.

The cold index rows keep the gram directories and path tables in the heap (loaded once, as a server would); posting pages,
candidate files and the DB are cold. Loading the directories and path tables of the 4x corpus (94 MB) takes 1.09 s cold and
0.41 s warm on NVMe; this is what the warm-up in 3026 hides.
