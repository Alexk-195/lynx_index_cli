# Grep index analysis: exact trigram candidate index (ticket 3020)

Question: can an index bring `grep` under 1 s (p95) on large code databases, cold and warm, with **exactly** the results of
today's grep? Answer: **yes for every pattern with a literal of 3 or more bytes**, measured on a corpus the size of the owner's
5.3M-chunk database, with an index of about 16% of the text size. Not for counts of a term found in most files and not for regexes
without a literal; both stay a scan. Recommendation: **go**, as a per-source trigram posting file next to the database, built and
kept current by refresh, with the existing scanner verifying every row. Sub-tickets 3021-3026 (proposed, awaiting approval).

Run date 2026-12-03, HEAD `1df536c` (9.11.0), Java 24, 12 cores, 58 GB RAM, NVMe SSDs. All work on copies in a scratch directory;
no live server, database or port was touched. Scripts: `scripts/grep_index/` (prototype `GrepIndexProto.java`, `run_bench.sh`,
pattern sets `patterns_*.tsv`, `evict.py`, `fts5_trigram_check.py`).

## Recommendation in short

1. **Go** with a per-source trigram posting file next to the database, built and kept current by refresh; the existing scanner verifies every row.
2. Literal patterns (3+ bytes) run under 50 ms warm and about 0.01-0.9 s cold on the owner database; the index is about 16% of the text.
3. Still a scan: `--count` of a term in most files, regex without a literal of 3+ bytes, literals under 3 bytes.
4. One semantic difference: freshness (edits since the last refresh), see section 6.3.
5. Sub-tickets 3021-3026 in the order given in section 8; implemented as `docs/grep_index.md` describes.

## Chapters

| chapter | sections |
|---|---|
| [01-today-and-baseline.md](grep_index_analysis/01-today-and-baseline.md) | 1 How grep works today, 2 Baseline |
| [02-candidates-and-prototype.md](grep_index_analysis/02-candidates-and-prototype.md) | 3 Candidates, 4 Prototype (identity, build and size, latency) |
| [03-cold-cache.md](grep_index_analysis/03-cold-cache.md) | 5 Cold cache on the owner's BX500 SATA SSD |
| [04-exactness-maintenance-recommendation.md](grep_index_analysis/04-exactness-maintenance-recommendation.md) | 6 Exactness, 7 Maintenance, 8 Recommendation, 9 Reproduce |

Implementation reference: [grep_index.md](grep_index.md).
