# Grep index analysis (ticket 3020): Cold cache on the BX500 (section 5)

[previous](02-candidates-and-prototype.md) | [index](../grep_index_analysis.md) | [next](04-exactness-maintenance-recommendation.md)

## 5. Cold cache on the owner's BX500 SATA SSD (model, extrapolated)

Owner measurements (all sources, 423,491 files, 4,623 MB): first call after a cold start about 50 s, warm 1.84 s. Model fitted to
that: **T_cold = files x 96 µs + MB / 500 MB/s** (per-file random-read cost plus sequential transfer; 50 s = 423k x 96 µs + 9.2 s).
A pessimistic flat model (max of files / 8,500 per s and MB / 95 MB/s) is given in brackets. Index posting lists are one random read
each (counted like a file). These are **extrapolations** from the measured file and byte counts above, not BX500 measurements.

| class (4x corpus) | today, BX500 model | with index, BX500 model | warm today / index (measured) |
|---|---|---|---|
| unscoped no hit | 51 s | **0.01 s** (0.06) | 1.62 s / 2 ms |
| unscoped rare, limit 50 | 16 s | **0.12 s** (0.39) | 0.60 s / 11 ms |
| unscoped rare `--count` | 51 s | **0.62 s** (2.06) | 1.65 s / 45 ms |
| unscoped `--ignore_case` rare / `--count` | 16 s / 51 s | **0.18 s** (0.55) / **0.88 s** (2.83) | 0.79 s / 29 ms; 2.28 s / 92 ms |
| unscoped multi-line `--fixed`, symbols, regex with literal, `--ext` | 9-51 s | **0.02-0.07 s** (0.04-0.15) | 0.40-1.63 s / 4-7 ms |
| unscoped common identifier `--count` (15k files) | 51 s | 2.6 s (6.1) | 1.90 s / 0.26 s |
| unscoped `return --count` (213k files) | 51 s | 27 s (36) | 1.96 s / 1.22 s |
| unscoped regex without literal (limit 50) | 8.4 s | 8.4 s (fallback) | 0.90 s / 0.89 s |
| unscoped alternation (until 3025) | 10.3 s | 10.3 s (fallback) | 1.79 s / 1.80 s |
| scoped rare / `--count` | 9.0 s / 22 s | **0.12 s** (0.38) / **0.31 s** (1.03) | 0.27 s / 9 ms; 0.66 s / 22 ms |
| scoped no hit, very rare, regex with literal | 22 s | **0.00-0.01 s** | 0.65 s / 1-2 ms |
| scoped `--ignore_case` rare | 9.0 s | **0.17 s** (0.55) | 0.38 s / 22 ms |
| scoped common `--count` (7.6k files) | 22 s | 1.3 s (3.0) | 0.79 s / 0.13 s |

**Candidate budget for under 1 s.** Cold on the BX500: about 3,000 candidate files (if they average 80 KB, like files holding a rare
identifier) up to about 7,500 (at the 11 KB corpus average), minus the index reads. That is 0.7-1.8% of 423k files unscoped, and
the same absolute number in a scoped call (1.6-4% of a 185k-file scope): the budget is an absolute file count, not a fraction.
Warm: about 60k candidate files that contain hits (17 µs each, measured) and about 250k files without hits; today's warm full
scan already reads 434k files in 1.6 s plus 0.8 s listing.

**Index reads cold.** One posting list = one contiguous range = one positioned read (a list of a gram that is in every file of a
92k-file source is about 90 KB). The prototype reads up to 10-15 lists per source (36-43 for long literals); production caps it at
6 per source (3022). With 8 sources a rare identifier needs about 50-80 random reads, about 5-8 ms on the BX500 model. The gram
directory (16 bytes per gram; 9 MB per 1 GB of code) and the doc table (paths, node ids) are read sequentially once and kept in
memory. A SQLite blob store reads large lists as overflow-page chains (measured 3-10x slower cold on NVMe), which is the reason
for the own file.

**What a warm-up hides.** Of the 50 s first call: today nothing can be hidden except by reading the whole corpus (50 s, and the
page cache can drop it again). With the index the corpus reads shrink to the candidates (section above); what remains cold is
the index itself: about 0.73 GB for the owner DB, of which about 90 MB (directories, doc tables) is needed before the first query
and the rest is posting pages read on demand. A background warm-up at start (3026) reads it as a few large sequential files,
which the BX500 does well (about 0.2 s for the 90 MB, about 1.5-2 s for all of it at 400-500 MB/s); after that only candidate
files are cold.

### The owner's four observations, with what the index saves (4x corpus, measured)

| cost (owner warm profile) | today (4x corpus) | with the index |
|---|---|---|
| (1) node listing SQL 0.79 s | 0.82 s warm, 1.07 s cold, plus the chunk count (60 ms at 1.37M chunks, ~0.23 s at 5.3M) | no listing: candidate paths come from the index doc table; total index time 0.2-15 ms warm (incl. source resolution without chunk count), 1-21 ms cold |
| (2) open+read 6.1 s CPU, 423k opens | 10.5 s CPU warm / 59.7 s CPU cold for 434k opens | 16-3,460 opens for literal patterns (0.004-0.8% of today); 15k for a common identifier `--count`, 213k for `return --count` |
| (3) search 2.3 s CPU | 1.9 s CPU | proportional to bytes read: 0.1-6% of today for literal patterns |
| (4) bytes read 4,623 MB | 4,667 MB | 1-268 MB for literal patterns; 581 MB common identifier `--count`; 3,413 MB `return --count` |
