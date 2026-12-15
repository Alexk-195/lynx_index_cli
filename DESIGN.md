# lynx_index — Design Document

> **lynx_index** — successor to the `lynx_index_old` test project. A fast, cheap,
> offline search backend that exposes code, books and examples to AI coding
> agents over an **MCP interface**, so agents can find real examples and
> assist with coding better.

Status: **implemented.** This file holds the design rationale and the locked
decisions. Reference detail lives in `docs/` and is linked from each section.
The code is the source of truth for behaviour. Conventions: `CONTRIBUTING.md`.
Implementation history: `docs/design_history.md` and `MEMORIES.md`.

---

## 0. Orientation (read first)

- **What it is:** a Meilisearch-backed content index plus a SQLite sidecar that
  is the source of truth. It is served as 18 MCP tools over HTTP (`POST /mcp`) and as a CLI (`./run.sh`). Tool list: `docs/mcp_tools_overview.md` (generated), concepts: `docs/mcp_tools.md`.
- **Front end (2.12.0, tickets 1968/1969):** `LynxIndexCLI.main` starts the JLine 3 full-screen **TUI**
  (`tui/TuiApp`, views Search/Sources/MCP log/Tasks/Help) when stdin/stdout are a TTY and no command is
  given; with a command it runs it once; without a TTY or with `--no-tui` it uses the plain line prompt (`PlainShell`, no raw terminal mode, no line editing);
  `--headless` is HTTP MCP only. TUI, HTTP MCP threads and auto-refresh share one `AppRuntime`, one DB
  connection and one request scheduler (threading model: §9b, `docs/runtime_gate.md`, `docs/runtime_scheduler.md`).
- **Who decides:** the project owner. Confirm before large changes.
- **Locked decisions in one place:**
  - Meilisearch does content search only. **No embeddings** (§2.2).
  - **Byte-based chunking:** TARGET 1 KB, MAX 2 KB (§4).
  - **SQLite is the source of truth.** Meilisearch is a rebuildable derived index
    whose document id is `chunks.id` (§6b).
  - Filename search is **SQLite FTS5 trigram**, not Meilisearch (§5).
  - The `source` facet is the project name. Numeric and date filters use epoch
    integers and encoded versions (§6).
  - Summaries are **ingested, never generated** (§10).
  - Sources are configured in the `projects` table, not a JSON file (§8).
- **Where to look:**

| Need | Read |
|------|------|
| Tables, columns, invariants | `docs/schema.md` (DDL: `src/sql/schema.sql`) |
| Meilisearch documents, settings, ranking | `docs/search_index.md` |
| MCP tools and parameters (generated) | `docs/mcp_tools_overview.md` (registry: `commands/groups/*.def`); concepts: `docs/mcp_tools.md` |
| MCP Skills extension, protocol versions | `docs/mcp_skills.md` |
| Eval sets (retrieval eval) | `docs/evaluation.md` |
| Background refresh and git updates | `docs/auto_refresh.md` |
| DB gate, lanes, lock order, chunked commands | `docs/runtime_gate.md` |
| Request scheduler, cancellable commands, EventBus, shutdown | `docs/runtime_scheduler.md` |
| Index size and storage numbers | `docs/index_size.md` |
| Grep trigram index: segment format, writer, reader, maintenance by refresh, pending table, `index_regex` command, grep candidate selection (3024) | `docs/grep_index.md` (analysis: `docs/grep_index_analysis.md`) |
| Tree-sitter grammar libraries (build, pins, licences) | `docs/tree_sitter_libraries.md` |
| Saved reports (`report_*`, `help(reports=true)`) | `docs/reports.md` |
| Release ranking regression check | `docs/developer/03-build-test-release.md`, "Ranking regression check" |
| Superseded drafts, predecessor, prototype | `docs/design_history.md` |

---

## 1. Vision and goals

- High-quality retrieval over large corpora: source repos, books and docs, and
  curated code examples.
- Access through **MCP** tools built for agent ergonomics: token-economical,
  ranked, with drill-down.
- Fast, local, cheap to run and maintain. No heavyweight dependencies.

## 2. Core decisions

### 2.1 Backend: Meilisearch

- One engine for keyword search, typo tolerance, faceted filtering and sorting.
  Sub-millisecond on the kernel corpus (431k chunks).

### 2.2 No embeddings, no vector search *(deliberate)*

- Good embeddings need a sizeable model, which is cost and operations we do not
  want. The **agent is the semantic layer**: it chooses and expands keywords (it
  knows Infineon → Cypress → Spansion and searches for the right term).
- Compensating mechanisms without ML:
  1. **Synonyms** (Meilisearch native): manual alias lists such as
     infineon ↔ cypress ↔ spansion, alloc ↔ kmalloc ↔ kzalloc.
  2. **Typo tolerance** (on by default).
  3. **Keyword browsing**, which lets an agent explore real tokens in the corpus.
     The keyword tools were removed in ticket 1720; the principle still stands
     as a candidate if keyword discovery is needed again.
- Net: keyword, typo, synonyms, agent query expansion. Strong for code; weaker
  for fuzzy concept queries, which is accepted.

## 3. Content domains

One system serves several domains, distinguished by the `type` and `source`
facets:

| Domain   | Examples                                | Chunk unit             |
|----------|-----------------------------------------|------------------------|
| code     | repos (linux, redis, …)                 | byte-based line chunks |
| book     | PDFs, epubs, markdown converted to text | paragraphs and sections |
| example  | curated snippets, how-tos               | whole unit             |
| docs     | API docs, man pages, RFCs               | sections               |

## 4. Chunking (byte-based)

Fixed line counts are wrong: a 200-byte line is not a 10-byte line.

- Accumulate whole lines until the chunk reaches **TARGET = 1 KB**, then emit.
  The line count per chunk varies.
- **Overlap:** carry back trailing lines until the overlap is at least 1 line
  **and** at least 100 bytes, whichever needs more lines.
- **Ceiling MAX = 2 KB.**
- **Oversized line** (minified code, long prose): split mid-line with the
  priority ladder `.` `;` `}` → `,` → whitespace → hard cut at MAX. The chunk
  is marked `partial`. Only line ranges are kept, never character offsets.

Parameters and code: `docs/search_index.md` (Chunking parameters).

## 5. Document model

Each chunk is one Meilisearch document with facets (`type`, `source`, `ext`),
path and line metadata, numeric fields, and `content`. The full
field list, settings and ranking rules are in `docs/search_index.md`. Decisions:

- Document id = `chunks.id` (1:1), so the index is rebuildable from SQLite.
- Filename and path lookup is not in Meilisearch (§6d, `search_by_filename`).
- One result per file is produced in code per query (`collapse`), not by a
  global Meilisearch `distinctAttribute`.

## 6. Numeric, date and version fields

Meilisearch has numeric filterable and sortable attributes with range operators,
but no date type. Dates are therefore stored as **epoch seconds**, and filters
accept ISO dates or epoch seconds.

- Useful per domain: code uses `mtime`, `size_bytes`, `line_count`, version;
  books use publication year and page count; examples use library version and
  date added.
- Numbers **inside content** (error code 404, constant 8192) are keyword tokens.
  Range queries over them need dedicated extractors and are out of scope.

**Version encoding:** semver is compared as an integer, because `"9.0.0"` sorts
after `"18.0.0"` as a string.

```
encoded = major * 1_000_000 + minor * 1_000 + patch     18.2.1 → 18002001
```

- The string `version` is kept for display, and `version_num` is the filterable
  and sortable integer. Pre-release and build metadata are stripped. Non-semver
  forms are normalized to three components.
- Components must stay below 1000. Widen the multipliers if a project needs more.
- The `search` tool does not expose a version filter. The field is stored and
  filterable in the index.

## 6b. Storage: what lives where

Meilisearch cannot index text without storing it, so the chunk text stays in
Meilisearch. Its inverted index, not the raw text, is the main disk cost: the
kernel corpus was about 1.8 GB of documents and about 9 GB on disk.

- **Code:** the repo files are the content store. `read_file_lines` reads the file when it needs more than the chunk.
- **SQLite sidecar:** the durable source of truth for chunk boundaries, the
  element (structure) graph and the stored reports. Meilisearch is always
  rebuildable from it (`index_push`), with no re-chunking.
- Do not add a separate database just for code chunk text. It would duplicate
  the repo files.

## 6c. Line offsets

Each SQLite chunk stores `start_byte` (not in the Meilisearch document), so direct chunk retrieval can seek without an
offset table. Arbitrary line ranges read the file, which is cheap for files up
to the 512 KB default `max_file_kb`. A per-file line-offset table is deferred
to large or uncapped content such as books. Files over `max_file_kb` and non-text files (rule R7, `TextProbe`: binary signature, NUL, printable ratio >= 0.90 in the first 8 KB; ticket 2930). Content readers see `TextFileReader.readUtf8` (raw bytes for UTF-8, else the UTF-8 re-encoding of the decoded text), so UTF-16/32 and Latin-1 files are indexed and readable; the CRC stays on the raw bytes (ticket 2950)
are not chunked, but keep a name-only node (state `skipped`, column `nodes.skip_reason`,
ticket 2720) so `search_by_filename` and `list_folder` still show them.

## 6d. SQLite sidecar

The schema is documented in `docs/schema.md`. DDL: `src/sql/schema.sql`
(schema v23, `SchemaMigrations.LATEST_VERSION`; `DesignFactsTest` keeps this number equal to the code; the DDL is not repeated in this document).
Tables: `node_types`, `index_states`, `projects`, `nodes` (+ FTS5 `nodes_fts`), `chunks`, `auto_refresh`, `parsers`, `parsed_files`, `elements`,
`source_config`, `reports`, `grep_index_pending`. Decisions:

- **Chunks are rows**, not a packed blob. Rows give per-file delete, per-chunk
  updates and plain SQL for debugging. The rebuild needs no re-chunking.
- **Nodes form a tree** through `parent_id`. Each project has a root `dir` node
  (`projects.root_node_id`), the entry point for `list_folder`.
- **Filename search** uses FTS5 with the trigram tokenizer (case-insensitive
  substring, e.g. `uflash` → `sun_uflash.c`). Trigram needs at least three
  characters per term; the code has no separate short-query path.
- There is no relations table: the manual `add_relation`, `remove_relation` and `list_relations`
  commands and the table were removed in 9.0.0 (schema v22, ticket 2920); nothing read them.

## 7. Ranking

- No term-frequency ranking (a Meilisearch limitation, accepted). Agents and
  filters compensate.
- Default rules, plus content-agnostic tiebreakers `path_depth:asc` and
  `start_line:asc`: central files and earlier chunks win ties.
- Per-query `sort` overrides, for example by recency.
- Exact rules: `docs/search_index.md`.

## 8. Multi-source support

- Each source is a project in its own folder. The stored path carries the
  project prefix (`linux/fs/read_file.c`), so paths are globally unique.
- The project name is the filterable `source` facet. Several sources can share
  one database and index (`--config` picks the database, `--source` the repo).
- `source IN [...]` filters on several sources at once.

## 9. Index maintenance

- **Update a file:** delete its chunks, re-chunk, re-insert, in one transaction.
  Stale chunks cannot survive a file that shrank.
- **Remove a file:** delete its chunks and its document.
- **Refresh:** walk the tree and reconcile by mtime and hash: add changed files,
  prune deleted ones.
- **Auto-refresh** polls a schedule table every 60 s. It does not watch the
  filesystem (inotify). Polling is simpler to implement and reason about, at the
  cost of refresh latency bounded by each row's `interval_s` (or its `cron` schedule). A row can run
  `git pull --ff-only` in the source root first, and then refreshes only when
  HEAD changed. Details: `docs/auto_refresh.md`.

## 9b. Process runtime and threading model

Details live in `docs/runtime_gate.md` (DB concurrency) and `docs/runtime_scheduler.md`
(scheduling, cancellation, events). Summary of the locked decisions:

- **One process, one SQLite connection** (ticket 1963). `AppRuntime` owns the config,
  the `Database` singleton, `LynxIndexCLI` dispatch, the optional `AutoRefreshScheduler`
  and the optional HTTP MCP server; the TUI, `--headless` and HTTP MCP all share it.
- **Reader-priority `DbGate`** (ticket 1975). Every DB access holds the gate: readers
  share, a write chunk is exclusive and is one transaction, readers win, so an MCP call
  waits for at most one write chunk. A second read-only WAL connection as the general read path was rejected; the only second connections are the short-lived
  read-only ones of `ReadOnlySql` (element lookups, `db_query` at the CLI, report runs).
  Long commands are *chunked*: short `Database.read` / `Database.writeChunk` units, with
  disk walks, git and Meilisearch calls outside the gate. -> `docs/runtime_gate.md`
- **Command class:** each command declares its Java class explicitly with `class(<Name>Command)` in
  `commands/groups/*.def` (mandatory, unique, checked by `./run.sh generate`; ticket 3051); the class name is
  not derived from the hotword. -> `commands/README.md`
- **Public vs internal command name (ticket 3052):** `command(<entity>)` is the INTERNAL name (docs file, lane map, tests,
  class); the mandatory `public_name(<name>)` is what `tools/list`, `help`, usage and completion show, and the internal name
  stays a hidden alias (accepted everywhere, never listed). `Command.getHotword()` = public name, `getInternalName()` =
  entity name. The generated class `PN` (`src/lynxindex/PN.java`) holds one constant per command (identifier = internal
  name, value = public name). Public names, internal names and aliases share one collision namespace. -> `commands/README.md`
- **Lanes:** each command declares `lane(read|exclusive)` in `commands/groups/*.def`;
  anything that writes the DB or Meilisearch is exclusive. Every MCP tool is read lane except `report_add` and `report_remove`,
  which are `lane(exclusive)` MCP tools that write only the `reports` table (§11).
  Lock order: exclusive lock -> runner pause -> command lock -> gate; nobody takes a lock
  while holding the gate. -> `docs/runtime_gate.md`
- **`RequestScheduler`:** all front ends submit through `LynxIndexCLI.submit`; read lane
  has a worker pool, exclusive lane one worker; queue order by origin MCP < PROMPT < AUTO;
  queue caps and `mcp_http_max_pending_requests` shed load with HTTP 503. The HTTP transport also caps the body
  (`mcp_http_max_body_bytes`, 413), runs on a bounded handler pool, compares the token in constant time and
  answers 403 to a foreign `Origin` header. `GET /health` (not an MCP tool; no token on a loopback bind, the MCP token
  otherwise) reports version, schema, uptime, scheduler counts, gate state and a cached 1 s Meilisearch probe (200/503);
  `status --json` gives the status facts as one JSON line.
  -> `docs/runtime_scheduler.md`
- **Cancellation** (#1973) is cooperative and opt-in (`Command.isCancellable()`), polled at
  chunk boundaries; worker threads are never interrupted. The list of cancellable and
  non-cancellable commands is in `docs/runtime_scheduler.md`.
- **`EventBus`** (#1983): bounded in-process pub/sub for the TUI MCP log and Tasks views;
  secrets are redacted. -> `docs/runtime_scheduler.md`
- **Shutdown order** (`AppRuntime.close()`): HTTP MCP, services, auto-refresh timer,
  request scheduler, background task, WAL checkpoint, database.

## 10. Summaries and what came from the predecessor

- **Summaries** (per file or folder purpose) are **ingested, not generated**. An
  external pipeline would supply them in `nodes.summary` (the column and the views still carry it).
  Running an LLM to create them is out of scope; it would break the
  "no expensive model" principle. Optional input, not a built-in feature.
  The two commands for it (`summary` / `set_summary`, ticket 3100) are **disabled and no longer in `commands/groups/*.def`**:
  deprecated, nothing fills the column. Their classes `SummaryCommand` / `SetSummaryCommand` and tests remain; to re-enable, add a
  `command(...)` block with `class(...)`, `lane(...)` and `public_name(...)` again.
- Ported from the predecessor `lynx-index`: the graph and structure model,
  incremental refresh, and keyword browsing (later removed). Dropped: sqlite-vec
  and its embedding slots, and the locale-sensitive float output. History and the
  full keep/drop list: `docs/design_history.md`.

## 11. MCP tool surface

Design principle: **token economy.** Return ranked `path`, line range and chunk
UID (`C-...`; files `F-...`, ticket 2880), never 100-line blobs. The agent drills down:
`search` → `read_file_lines`. Every command that prints a file path also prints the file UID `F-...` (the one `search_by_filename`
prints, built by `Uid.format`): `search_regex` as leading `UID` column (one batched `nodes` lookup over the files with a hit, identical for
`index=true` and `index=false`), `read_element` as a `uid:` line, `read_outline` of a file as `path:`/`uid:` header lines, `search` as column `FILE_UID` after the chunk `UID` (one `chunks` lookup per result page) (ticket 3030, 10.3.0).

- The surface is generated from `commands/groups/*.def` (`mcp_tool(true)`).
- **`search_regex` through the trigram index (10.1.0, ticket 3024; query tree 10.1.1, ticket 3025):** for a source with a complete grep index and a pattern with a literal of
  3+ bytes (`GrepQuery.indexTree`: literals, AND, OR; alternation and small classes included, `docs/grep_index.md`) `GrepItemSource` feeds the unchanged `GrepScanner.scan` only the candidate files
  (index minus pending nodes, plus the pending files that exist), in UTF-8 path order; the scanner verifies every row on the
  bytes on disk, so rows, order, counts, limits, non-UTF-8 counters, time bound and cancel equal `index=false`. Locked trade-off
  (owner): the index reflects the last refresh, a new occurrence in a file edited since is found only after the next refresh, and
  `index=false` restores the full disk scan. Other sources and literal-less patterns use today's scan. Details: `docs/grep_index.md`.
- **Grep index warm-up (10.2.0, ticket 3026):** `GrepIndexWarmup` (config `grep_index_warmup`, default True) reads the index files in the background at process start and after a refresh wrote segments (opens the stores through `GrepIndexCache`, then reads the posting areas in 8 MB chunks; low-priority daemon thread, no gate, corpus files never read, stopped by `CliBase.close()`), so the first grep is not cold. grep never waits for it.
- **MCP is read-only with one exception (stored reports, ticket 2820).** Every MCP tool is a `lane(read)` command except
  `report_add` and `report_remove`, which are `lane(exclusive)` MCP tools: they write only the
  `reports` table and accept only validated SELECTs over `v_files` / `v_elements`. Indexing
  (`index_file`, `refresh`, ...) and admin writes run only at the prompt/CLI. There is no free SQL tool over MCP
  (`db_query` was removed from MCP in 10.11.0, ticket 3260; it stays a CLI command).
  Parameters, defaults and the list of CLI-only commands:
  `docs/mcp_tools_overview.md`; concepts: `docs/mcp_tools.md`.
- **Operator-only:** scheduling (`auto_refresh_*`), indexing and admin commands
  stay off MCP. Agents should not reschedule background work on their own.
- **Skills extension (7.1.0, ticket 2870):** besides the tools the server publishes the
  `lynx-search` agent skill (`io.modelcontextprotocol/skills`: `skills/list`, `skills/get`,
  `resources/read` of `skill://` URIs with SHA-256 manifest). Dual-era: legacy `initialize` stays
  `2024-11-05` with `{tools}` unless the client lists the extension; `2026-07-28` requests with
  `_meta` are served statelessly (`server/discover`). Details: `docs/mcp_skills.md`.

## 12. Evaluation

Measure every retrieval change against a fixed eval set, so the answer to "is it
better?" is a number, not a feeling. The eval set is seeded from real findings
(spansion, cypress and infineon flash; kmalloc → slab.h).

- The canonical sets are `eval_sets/` (200 query → expected-path pairs in four
  code sets, plus one prose set that is not in the regression baseline), read directly by the `eval` command.
- Method, authoring rules and flags: `docs/evaluation.md`.
- Rules: report unreachable queries as such and never change an expected path
  or query to chase the metric. Do not tune queries to the eval.
