# Meilisearch index — documents, settings, ranking

Reference for the content index. The decisions behind it are in `DESIGN.md`
§2 (backend), §4 (chunking), §5 (document model), §6 (numeric and version
fields) and §7 (ranking). Source: `src/lynxindex/MeiliClient.java`
(`buildSettingsJson`), `src/lynxindex/commands/ReindexCommand.java`
(document map), `src/lynxindex/Chunker.java`, `src/lynxindex/VersionEncoder.java`.

## Documents (one per chunk)

The Meilisearch primary key is the chunk id (`chunks.id`), so the mapping is 1:1
and the index can be rebuilt from SQLite at any time (`index_push`).

| Field | Type | Notes |
|-------|------|-------|
| `id` | int | `chunks.id` |
| `type` | string | Facet: `code`, `docs`, `book`, `example` (`index_file --type`). |
| `source` | string | Facet: the project name. |
| `path` | string | Project-prefixed, e.g. `linux/fs/read_file.c`. |
| `filename` | string | Basename of `path`. |
| `ext` | string | Extension, e.g. `.c`. |
| `path_depth` | int | Number of components in `path` (including the project name); ranking tiebreaker. |
| `start_line`, `end_line` | int | Line range of the chunk. |
| `partial` | bool | True when a mid-line split produced the chunk. Stored, not filterable (read by `scripts/dump_chunks.py`). |
| `size_bytes` | int | File size. |
| `line_count` | int | Line count of the whole file. |
| `mtime` | int | File modification time, epoch seconds. |
| `version` | string | Semver string from ingest, nullable. Display only. |
| `version_num` | int | Encoded `version`, nullable (see below). |
| `content` | string | Chunk text. Searchable. |

Ticket 2800: `top_dir` and `start_byte` are no longer written (nothing read them; `start_byte` stays in SQLite). An index built
before keeps them in its stored documents until `index_push` of each source; the settings mismatch check re-configures the
filterable list of an existing index on its own.

## Settings (applied by `index_push` / index creation)

- **searchable:** `content`, `filename`, `path` (content first, highest weight).
- **filterable:** `type`, `source`, `path`, `ext`, `filename`,
  `path_depth`, `start_line`, `mtime`, `size_bytes`, `line_count`, `version_num`.
- **sortable:** `path_depth`, `start_line`, `mtime`, `size_bytes`, `line_count`,
  `version_num`.
- **rankingRules:** `words`, `typo`, `proximity`, `attribute`, `sort`,
  `exactness`, then the content-agnostic tiebreakers `path_depth:asc`,
  `start_line:asc`.
- **No identifier splitting.** A derived `content_words` field (camelCase and snake_case split into lowercase
  words) was measured and not adopted (ticket 2550): +16% index size, +24% reindex time, and rank-1
  regressions on the eval sets at every field position. `IdentifierSplitter` stays as unused pure logic.
- **No stop words.** A stop-word list was tried and reverted (ticket 1310): it
  overfit the eval queries and dropped real technical tokens.
- **No global `distinctAttribute`.** One result per file is produced in code by
  `search` (`collapse=true`, default): the first chunk per path in rank order,
  within a `max_chunks` window (ticket 1710). A global distinct would also
  hide useful multi-chunk hits from the same file.

## Facets (`facetDistribution`)

`search` asks for the facets `source` and `ext` in its first request (ticket 2590, `facets=true` by default) and
`search_count` asks for `source`, `type`, `ext`; both use `matchingStrategy: "frequency"`, so they see the same candidates.
`faceting` settings stay at Meilisearch's defaults: `maxValuesPerFacet` 100 and `sortFacetValuesBy` `alpha`.
Meili cuts the value list after sorting, so with more than 100 values the top values by count could be missing.
Checked on 2026-11-23: the largest available corpus (413k chunks) has 3 sources and 39 extensions. No kernel
index existed, so the kernel's extension count is not verified. Because no checked corpus reaches 100, `sortFacetValuesBy: count` is not set (it would be a settings change, and Meili documents it
as slower). As a guard the search facet line leaves out a facet that returns 100 values. If a corpus ever
reaches 100 extensions, set `faceting.sortFacetValuesBy` to `{"source":"count","ext":"count"}` in
`buildSettingsJson` and add it to `settingsMatch` so existing indexes are re-configured.

Cost (2590, 30 queries, live index 413k chunks): Meili `processingTimeMs` median 15 ms without and 16 ms with
facets, p95 20 ms both; end-to-end median 19 / 20 ms, p95 25 / 24 ms; per-query overhead p95 2.5 ms. The facet
counts are bitmap intersections per value, so even a query matching 399k chunks added 0 ms.

## File-name glob filters (`include_files`, `exclude_files`)

`search` takes `include_files` / `exclude_files` (one string,
comma-separated, or a JSON array) and `case_sensitive_files` (default false). Meilisearch has no
glob or `ENDS WITH` filter, so this is done in two layers (tickets 2280-2282):

1. **Pushdown.** `FileGlobPushdown.includeClause/excludeClause` add conservative clauses (`ext = ".c"`,
   `filename = "x"`, exact `ext != ".md"` excludes) to the filter with AND, next to
   source/type/ext/date. `STARTS WITH` and per-source `path STARTS WITH` pushdowns are switched off
   (`STARTS_WITH_PUSHDOWN`, `PATH_PREFIX_PUSHDOWN`): the case behaviour of `STARTS WITH` is unverified,
   and `FileGlob` follows `search_by_filename`, where any number of leading directories may be omitted.
2. **Exact check + paging** (`SearchFileFilter`). Chunks are fetched page by page (`offset`/`limit`,
   100 per page), each chunk's path is checked with `FileGlob.matches` (include any, exclude none,
   exclude wins), then the usual per-file collapse runs. The loop stops at `limit` results or when
   `max_chunks` chunks were scanned (max 1000). `matched_chunks` counts chunks inside the scanned window.
   If chunks were dropped, a `File filter: N of M scanned chunks matched (...)` line is added, with a
   hint to raise `--max_chunks` when the cap ended the search before `limit` results were found.

`case_sensitive_files` only affects the glob check; the query stays case-insensitive. Case-sensitive
content matching is `search_regex`. `search_count` does not accept these parameters. Without globs nothing changes.

## Chunking parameters

`Chunker`: target 1024 bytes, max 2048 bytes (UTF-8 bytes), overlap at least
100 bytes **and** at least 1 line, whichever needs more lines. A line longer
than max is split mid-line with the ladder: `.` `;` `}` → `,` → whitespace →
hard cut at max (`partial = true`).

## Numeric, date and version fields

- Meilisearch has no date type. `mtime` is epoch seconds. Date filters in
  `search` accept ISO 8601 dates or epoch seconds.
- **Version encoding** (`VersionEncoder`): `major * 1_000_000 + minor * 1_000 +
  patch`, so `18.2.1` becomes `18002001`. Pre-release and build metadata are
  stripped. Non-semver forms are normalized (`2024.1` → `2024.1.0`, `18` →
  `18.0.0`). Components must stay below 1000, or the multipliers must be widened.
- Both `version` (string, display) and `version_num` (filterable and sortable)
  are stored. The `search` MCP tool does not expose a version filter (removed in
  ticket 1399); the fields remain in the index.

## Rebuilding

`index_push` reads chunk rows from SQLite, slices the raw files by byte range, and
pushes documents; no re-chunking is needed. `index_file` and `refresh` keep
the index in step per file (delete the file's documents by `path`, then add).
Both are prompt/CLI commands; MCP is read-only and never writes the index.
`status` compares SQLite chunk counts with Meilisearch document counts per source and shows the
Meilisearch file size and used size.

Compaction (ticket 2790): after a bulk load Meilisearch keeps freed LMDB pages, so the file is larger than
`usedDatabaseSize`. `index_push` (all sources, or a push over 10% of the index) and `refresh`/`source_add`
(push over 10% of the index documents) create a compaction task (`POST /indexes/<uid>/compact`), wait for
it and log `preCompactionSize -> postCompactionSize` from the task details. A failure only warns. The
`index_compact` command (CLI only) does it on demand. It needs free disk of about one index and does not change
documents or search results (`MeiliCompactionTest`).
