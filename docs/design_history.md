# Design history — superseded notes, predecessor and prototype

Historical material moved out of `DESIGN.md` during the cleanup in ticket 1810.
Nothing here is a current decision; the current decisions are in `DESIGN.md`,
and the current behaviour is in the code. Implementation history per feature
lives in `MEMORIES.md` and the commit history.

## Predecessor and prototype (design phase)

- **Predecessor:** `lynx-index`, a Java + SQLite + sqlite-vec project in
  `~/linux_kernel_index/linux-7.0.6/dist/`, launched by `lynx-index.sh` and
  `lynx-index-mcp.sh` / `lynx-index-mcp-http.sh`. Its command set (`search`,
  `find_file`, `node_explore`, `node_cat`, `keyword_list`, `keyword_search`)
  shaped the MCP surface. Its vector slot needed `RB_API_KEY`, which was not set,
  so only keyword and spelling search were used.
- **Prototype:** `~/meilisearch-selfhosted/`, a Meilisearch v1.46.0 instance with
  a data directory of about 9 GB, plus `index_kernel.py` (line-based chunks, a
  separate `kernel_files` index), the `kgrep` CLI and the `stt-venv/` venv. Its
  live indexes `kernel` (431k chunks) and `kernel_files` (88k) were the
  calibration corpus. The prototype is superseded: byte-based chunks, SQLite as
  source of truth, and filenames in SQLite, not Meilisearch. Do not mistake it
  for the design. The master key is not recorded here.
- **Voice transcription:** `~/voice-transcribe/` (`transcribe.sh`) is unrelated
  to lynx_find; it is listed only because the design notes mentioned it.
- **Repo location:** during the design phase the repo was `~/agent-code-search/`
  (package `lynxindex`, deliberately not renamed). The current checkout and its
  build instructions are in `README.md` and `CONTRIBUTING.md`.

## Environment gotcha (predecessor)

German locale: float formatting used a comma, which broke the JSON of vectors.
The predecessor was fixed by exporting `LC_NUMERIC=C` in its launchers. The
lynx_find formats floats with `String.format(Locale.ROOT, ...)` where the output
matters (for example the eval report, `EvalCommand`). Any new float formatting
that reaches JSON, the database or a tool result must pass `Locale.ROOT` too.

## Keep and drop list from the predecessor (section 10 of the old design)

Kept (real value-adds):

- Graph and structure model (`node_explore` → `explore_structure`): files and
  folders, and their relations. Stored as metadata plus a dedicated tool.
- Summaries (file and folder purpose): ingest only. Generation is out of scope.
- Incremental refresh by mtime reconciliation.
- Keyword browsing (`keyword_list`, `keyword_search`). **Removed later** (ticket
  1720): the keyword vocabulary and `list_keywords` no longer exist in the code.

Dropped:

- sqlite-vec search and the dual embedding slots. Replaced by nothing; see
  `DESIGN.md` §2.2.
- The locale-sensitive float serialization (see the gotcha above).

## Superseded design drafts

- **"Document schema (unified, draft)"**: the first Meilisearch document sketch.
  The current fields and settings are in `docs/search_index.md`. Differences
  from the draft: no global `distinctAttribute` (per-query collapse in code),
  the Meili document has `end_line` and `version`, and `end_byte` is SQLite-only.
- **SQLite DDL in the old design section 6d:** superseded. The DDL is
  `src/sql/schema.sql` (schema v12). The old text lacked `relations`,
  `auto_refresh`, `summary`, `version`, `max_file_kb` and the composite path index.
  Tables and invariants are in `docs/schema.md`.
- **Blob vs table for chunk offsets:** decided in favour of the table (rows).
  Rationale is in `DESIGN.md` §6b-6c.
- **Storage question (old section 6b, "should chunks live in a separate DB?"):**
  answered: Meilisearch holds the chunk text because it must store it anyway,
  and SQLite holds the graph, summaries and non-file content.
- **Line-to-offset index (old section 6c):** not built. Revisit only for large
  or uncapped content (books, big generated files).

## Resolved open questions (old section 13)

All resolved; each answer is now in `DESIGN.md`:

- Chunking parameters: target 1 KB, max 2 KB, `partial` flag, punctuation
  ladder (`DESIGN.md` §4).
- Embedder: none (`DESIGN.md` §2.2). Revisit only if the eval set demands it.
- Storage: content in Meilisearch, repo files for code, one SQLite sidecar for
  the graph, summaries and non-file content (`DESIGN.md` §6b).
- Summaries: generation out of scope; ingest externally supplied ones (§10).
- Version encoding: semver to comparable integer plus string (§6).
- Product name: lynx_find.
- Repo layout: stayed in its checkout, package `lynxindex` (`CONTRIBUTING.md`).
- `explore_structure`: walks `nodes.parent_id` from `projects.root_node_id`,
  bounded and paginated output.
- Eval set: `eval_sets/`, 117 pairs, 4 sources (`docs/evaluation.md`).

## Session-handoff facts that went stale

The old "Resolved since the design phase" list said the MCP surface had 8 tools
and that `doctor`, `db_info` and `db_stats` were separate commands. Current
state: 12 MCP tools (`docs/mcp_tools.md`), and `status` replaced `doctor`,
`db_info` and `db_stats` (ticket 1730).

## `exact_match` command (version 1.5.x, removed)

Ticket 1880 added a separate `exact_match` command (whole-buffer byte search, multi-line needles, `--count`,
`--non_utf8`, profile block). It measured no faster than `grep --fixed`, so ticket 1890 merged all of its features
into `grep` (one scan engine, one line-splitting rule: LF only) and removed the command.
