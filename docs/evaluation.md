# Evaluation — retrieval eval sets

Reference for measuring retrieval quality. The principle (measure every
retrieval change against a fixed eval set, never tune queries or expected paths
to chase the metric) is in `DESIGN.md` §12.

## Retrieval eval sets (`eval_sets/`)

The sets are the canonical, machine-readable files in
[`eval_sets/`](../eval_sets/), one per corpus. The harness reads them directly;
do not copy pairs into other documents.

| File | Source | Pairs |
|------|--------|-------|
| `eval_sets/linux.md` | `linux` (kernel 7.0.6): 25 niche driver/arch files and 25 core-subsystem files | 50 |
| `eval_sets/opencv.md` | `opencv` (code and samples) | 50 |
| `eval_sets/doxygen.md` | `doxygen` (C++ plus the manual in `doc/*.dox`) | 50 |
| `eval_sets/cgal.md` | `cgal` (headers, examples, manual texts) | 50 |
| `eval_sets/doxygen_prose.md` | `doxygen` (manual prose only: `doc/*.dox`, `.md`, `.txt`; concept and configuration questions) | 64 |

Total: **200 pairs** in the four code sets; `doxygen_prose.md` (ticket 2694, 64 pairs, seed `2694`)
is a separate technical-prose set that runs in the competitor benchmark harness as set `doxygen_prose` (corpus `doxygen`) and
is not part of the regression baseline. Target: every source at least 50 pairs (one query moves hit@1 by 2 points), the whole
set at least 100. Ticket 2691 raised the code sets from 117 to 200 pairs (opencv 24 to 50, doxygen 26 to 50, cgal 27 to 50,
linux 40 to 50); the added pairs are marked in the header of each file and were authored under the rules below with the
seed `2691`.
The sources live in the kernel config's database (`--config configuration.kernel.json`).

**File format.** A header line `Source project: \`name\`` selects the source for
the file (`--source` overrides it). Then the table
`| # | Query | Keywords | Expected path | Note |`. The Expected path cell may
list several acceptable files separated by `;` (each in backticks). Any hit
counts, and the rank is the best one. Use this only when a question has
several legitimate answer files, e.g. a `.simd.hpp` and its `.dispatch.cpp`.

**Authoring new pairs.** (1) Sample files of the source at random (seeded),
skipping tests, third-party code and tiny or huge files. (2) Read each file and
write the question an AI coding agent would ask about it: natural language, no
path hints. (3) Write 3-6 keywords an agent would type (identifiers, API names,
domain terms; never the path). (4) Run `eval`. A query not found in the top 20
gets one honest retry as an agent would reformulate it; the committed keywords
are the retried ones, and the Note column says so. A query still unreachable
stays in the set and is flagged in the change description, never silently changed.

**Running.**

```bash
./run.sh run --config configuration.kernel.json eval
```

`--eval_file` takes a single file, a comma-separated list or a directory
(default `eval_sets`). Output: per-file and pooled Hit@5/10/20 and MRR, plus the
missed queries. Other flags:

- `--repeat N`: run each file N times and report mean [min-max] and sd.
- `--keywords true|false` (default true): use the Keywords column as the Meili
  query. `false` reproduces the pre-1630 behaviour.
- `--json true`: adds `*_stats` and a per-file breakdown.

Baselines and noise: ticket 1660. Keywords: 1630.

**History: AI rescoring (removed in 10.12.0, ticket 3270).** The eval used to have a second mode that fetched keyword
candidates and rescored each chunk against the question with an external relevance model (the CLI-only command
`search_with_question`). It showed no reliable gain over plain keyword search, cost one paid API call per candidate chunk
and sent query and chunk text to a third party. The owner decided against AI rescoring, so the command, its configuration
keys, the status section, the API key handling and the eval mode were deleted. Old configuration files that still carry the
`question_search_*` keys load normally; the keys are ignored with one warning.

## Competitor benchmark (ticket 2640)

How lynx_index compares with open search tools (ripgrep, Zoekt, Tantivy, SQLite FTS5, Typesense) on the same
queries, plus non-programming datasets (SciFact, SQuAD, NarrativeQA, FinQA, LegalQuAD). Harness and one-command
runner: `scripts/competitor_bench/run_benchmark.sh`. It reads `eval_sets/` unchanged and never touches the live
index.

## Chunk dumps and aggregation experiments (ticket 1700)

`scripts/dump_chunks.py` writes a chunk-level dump with Meilisearch ranking
scores (`analysis_data/chunk_dump.jsonl`, gitignored).
`scripts/analyze_aggregation.py` compares file-aggregation functions offline.
Result: max (equal to per-query collapse by path) beats the alternatives.
