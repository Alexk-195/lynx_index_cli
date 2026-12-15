# SQLite sidecar schema — reference

SQLite is the **source of truth**; Meilisearch is a derived, rebuildable index
(see `DESIGN.md` §6b). The DDL itself lives only in
[`src/sql/schema.sql`](../src/sql/schema.sql) — read that file for exact column
types and constraints. This page explains what the tables mean. Current schema
version: **23** (`DatabaseSchema.SCHEMA_VERSION`; `status` reports it). Older
versions are migrated in `DatabaseSchema`.

## Row ids are never reused (v21, ticket 2881)

`nodes.id` and `chunks.id` are `INTEGER PRIMARY KEY AUTOINCREMENT`. Without it SQLite gives a new row `max(id)+1`, so the
id of a deleted highest row would come back for a different file or chunk, and an id kept from an earlier answer (the UID
of ticket 2880, the Meilisearch document id of a chunk) could point to the wrong data. With `AUTOINCREMENT` SQLite keeps the
high-water mark of each table in the internal table `sqlite_sequence` (`name`, `seq`), and a new id is always `seq + 1` or
higher, also after `DELETE FROM chunks` of all rows or after a source is removed. Ids therefore only grow and are sparse; no
code may assume they are dense or restart at 1. An id is only valid for the database it was printed from: a deleted and
recreated database starts at 1 again.

`elements` stays a plain `INTEGER PRIMARY KEY` on purpose: its ids are already unstable (a changed file is deleted and
reinserted on reparse), nothing hands an element id out as a stable reference, and rebuilding the largest table (millions
of rows) for no gain was not worth it. If a stable element UID is ever needed it is a separate migration.

## Grep index pending table (v23, ticket 3023)

`grep_index_pending(node_id PRIMARY KEY, project_id)` lists every file node (`type_id = 1`) whose entry in the sidecar grep
trigram index (`<database_name>.grepidx/<project_id>/`, `docs/grep_index.md`) may be wrong. It is filled only by three triggers on
`nodes`, in the transaction that changed the node, so no writer (refresh, `index_file`, `index_remove`, `source_remove`, tests) can
forget it: `grep_pending_ins` (new file), `grep_pending_upd` (an `UPDATE OF hash, state_id, size_bytes, type_id` that really changes
one of them; writing the same value, and metadata-only updates of `parent_id` and `mtime`, do not fire) and `grep_pending_del`
(delete). `project_id` is stored because a deleted node leaves no row to ask; there is no foreign key, the row outlives the node.
Grep scans pending files in full and ignores their index entries; the index flush after a refresh clears the rows (compare-and-delete,
see `GrepPending`). Migration v22 to v23 (`MigrationV22toV23`) creates the table, `idx_grep_pending_project` and the triggers with
the same SQL text as `schema.sql` (each only when missing, so it is idempotent) and adds no rows: a source without an index is
scanned and gets a full build by its first refresh or `index_regex build`. Fresh and migrated databases have the same schema.

## Relations table removed (v22, ticket 2920)

The `relations` table (manually asserted edges between node paths, schema v5 to v6) and its indexes `idx_relations_src`,
`idx_relations_dst`, `idx_relations_unique` are gone together with the `add_relation`, `remove_relation` and `list_relations`
commands. Migration v21 to v22 (`MigrationV21toV22`) runs `DROP TABLE IF EXISTS relations` (idempotent). It does not lose
anything silently: when the table held rows, a WARNING with the row count and the count per kind is logged before the drop.
Fresh and migrated databases have the same schema.

Migration v20 to v21 (`MigrationV20toV21`): SQLite cannot add `AUTOINCREMENT` in place, so `nodes` and then `chunks` are
rebuilt (`<t>_new` created, all rows copied with their ids, old table dropped, renamed, indexes recreated) in one
transaction with `PRAGMA foreign_keys = OFF` (restored afterwards) and a clean `PRAGMA foreign_key_check` before the commit
(a violation rolls everything back). `nodes_fts` is keyed by the unchanged node ids and is left untouched. The views
`v_nodes`, `v_chunks`, `v_files`, `v_elements` are dropped and recreated. The copy seeds `sqlite_sequence` with the current
`max(id)` of each table. Ids that were freed before the migration cannot be known, so one of them can still be handed out
again once after the upgrade; from then on ids are never reused. The guard is the stored `CREATE TABLE` text (contains
`AUTOINCREMENT`), so a re-run does nothing. Take a copy of the database first (`<db>.bak-v20`): measured on a synthetic v20 database of 977 MB (3.0 M elements, 154 k nodes, 450 k chunks, 150 k `nodes_fts` rows) the migration took 1.9 s and the WAL peaked at about 50 MB (the rewritten `nodes` and `chunks` with their indexes; `elements` is not touched). Plan free disk space of the size of `nodes` + `chunks` + their indexes (a few percent of the database, 50 MB there) plus the backup copy; the database file itself grows by about the same amount only until the freed pages are reused.

## Tables

| Table | Purpose |
|-------|---------|
| `node_types` | Lookup: `file`, `dir`, `book`, `example`, `docs`. |
| `index_states` | Lookup: `pending`, `indexed`, `stale`, `error`, `skipped`. |
| `projects` | One row per indexed source (`name` = Meilisearch `source` facet). Holds `path`, `recursive`, `root_node_id` (entry point for `list_folder`), `source_revision` (git HEAD provenance, `-dirty` suffix when the tree was dirty), `max_file_kb` (size limit reused by refreshes), `description` (optional free text, max 300 chars, shown by `source_list`; set by `source_add`/`source_set --description`). |
| `nodes` | Files and folders. `id` is `AUTOINCREMENT` since v21 (see "Row ids are never reused"). `parent_id` gives the structure tree; `path` is project-prefixed and globally unique. Also `hash`, `size_bytes`, `mtime` (epoch seconds), `version` (semver string, nullable), `summary` (externally supplied, nullable), `skip_reason` (v17, ticket 2720: `BINARY` or `TOO_LARGE` when `state` is `skipped`, else `NULL`). A file the walk skips on `source_add`/`refresh`/`refresh_all`/auto-refresh (not text in the first 8 KB per `TextProbe`: binary signature, NUL character or printable ratio below 90% (BINARY); or larger than `max_file_kb`) keeps a file node with state `skipped`, `hash` NULL, a `nodes_fts` row and no chunks, so `search_by_filename` and `list_folder` can show it while `search`, `grep` and `verify` never see its content (verify compares chunk counts only). A skipped node is re-examined on every refresh: when the file becomes indexable (edited, `--max_file_kb` raised) it is chunked normally; an indexed file that turns binary or too large loses its chunks and elements. VCS directories and `.do_not_index` subtrees are pruned whole and get no nodes. |
| `grep_index_pending` | v23, ticket 3023: file nodes whose grep index entry may be wrong (see "Grep index pending table"). Written by triggers only. |
| `chunks` | One row per chunk: `file_id`, `start_byte`, `end_byte`, `start_line`, `end_line`, `partial`. The chunk `id` is also the Meilisearch document id. `id` is `AUTOINCREMENT` since v21 (see "Row ids are never reused"). |
| `nodes_fts` | FTS5 `trigram` virtual table over `filename` and `path` (filename substring search, `search_by_filename`). `rowid` = `nodes.id`. |
| `auto_refresh` | Background refresh schedule rows: `source_id`, `folder`, exactly one of `interval_s` (>= 60) and `cron` (5-field expression or `@` shortcut; enforced by a `CHECK`), `next_run_at` (epoch seconds; the row is due when `now >= next_run_at`), `enabled`, run status and progress, `update_type` (`NULL` or `git`), `last_revision`. See `docs/auto_refresh.md`. |
| `source_config` | Per-source settings as key/value rows (`project_id` references `projects(id)`, cascade, so removing a source removes its settings; primary key `(project_id, key)`). Internal: only the typed `SourceConfig` accessors write it, validating known keys. Known key `h_language` (`c` or `cpp`, set by `source_add`/`source_set --h_language`, shown by `source_list --detailed`): which language the source's `.h` files are. Absent means `c`; `cpp` makes `.h` resolve to the C++ parser (`cpp@<version>`) instead of C; the next refresh re-parses those files. Decision (#2434): there is no automatic fallback from C to C++ for a `.h` file whose C parse has errors. A C++ header read as C gives junk (`fn if(start && c == ' ' &&)`) or misses its classes, because the C grammar has no classes; a source with C++ headers must be set with `source_set --h_language cpp`, a fallback would make the `parsers` id of one file depend on its content and break the one-id-per-extension rule of the refresh/backfill. |
| `reports` | Stored reports (v19, ticket 2820): `id`, `name` (unique, `[a-z][a-z0-9_-]*`), `description`, `sql` (one SELECT over `v_files` / `v_elements`), `params` (declared named parameters, e.g. `source,min_size:int`), `created` (epoch s). Written only by `report_add` / `report_remove` after `ReportSql` validation; at most 200 rows. Not readable by report SQL itself. |
| `parsers` | Parser identity for structural indexing: `name` is `<language>@<n>` (for example `java@1`), unique; `<n>` is bumped when the grammar build or extraction logic changes, so a changed parser gets a new id and triggers a reparse. No version column. |
| `parsed_files` | One row per file the indexer has handled: `file_id` (primary key, references `nodes(id)`, cascade), `parser_id`, `error` (`NULL` on success, message on failure). A failed parse is recorded and the file has no `elements` rows. Crash marker (#2451): `ElementIndexer` commits `error = 'parsing in progress'` (`ElementIndexer.IN_PROGRESS`) before the native parse and overwrites it with the result; a marker still there at the start of the next refresh means the process died while parsing, so `Reconciler.convertCrashMarkers` turns it into the final crash error (`ElementIndexer.CRASHED`, same `parser_id`, elements dropped) and the file is not retried until it changes or the parser version moves. Input bounds (#2453, `docs/tree_sitter_libraries.md`): a file over the size or line-length limit, a parse or extraction that exceeds its deadline, or a too deeply nested tree is recorded as a failure (`file too large for element parsing`, `line too long`, `parse timed out after N ms`, `nesting too deep for element extraction`). Staleness is decided from `nodes.hash`. |
| `elements` | Structural elements of a file (`file_id` references `nodes(id)`, cascade; `parent_id` references `elements(id)`, cascade). `kind` is a short code (`cls` class, `ifc` interface, `st` struct, `enm` enum, `ev` enum value, `mth` method, `fn` free function, `ctor` constructor, `fld` field, `prp` property, `ns` namespace/package, `hdg` Markdown heading, `cb` Markdown code block). `qualified_name` includes the signature for callables; `return_type`; `start_line`..`end_line` is the declaration only (doc excluded); the attached doc is in `doc_text`, `doc_start_line`, `doc_end_line` (full span for every language: `MIN(start_line, COALESCE(doc_start_line, start_line))`..`end_line`; a Python docstring lies inside the body, which the `MIN` covers). JavaScript (`.js .mjs .cjs .jsx`, parser `javascript@1`) uses the TypeScript kinds `cls`, `fn`, `mth`, `ctor`, `prp`, `fld` with parameter names instead of types and `return_type` NULL (except `ctor`, which holds the class name); its doc is a `/** */` comment above the declaration, as in TypeScript. Kotlin (`.kt .kts`, parser `kotlin@1`) uses `ns` (package), `cls` (class, object, companion object), `ifc`, `enm`, `ev`, `ctor`, `fn` (top-level), `mth` and `prp` (property; no `fld`); an extension function or property is named by its receiver (`String.shout(Int)`), `return_type` is the declared type as written and NULL when inferred, the doc is a KDoc `/** */` above the declaration. `simple_name` (v20, ticket 2860) is a VIRTUAL generated column, the last segment of the name without its signature (`Widget_Clock` for `gui::Widget_Clock`, `startRun` for `gui::Widget_Clock::startRun(int)`, `TEST` for `TEST(Suite, Name)`; `::` read as `.`, `(anonymous)` and `operator()` kept whole), indexed by `idx_elements_simple` so `search_by_element` looks a plain name up instead of scanning; writers never set it. Unique on `(file_id, kind, qualified_name, start_line)` within one parse; elements are deleted and reinserted on reparse, so `id` is not stable. Only a `nodes` row of type `file` may own elements (checked by the indexer, not by a FK). |

Helper views: `v_nodes` (nodes with type/state/project names resolved) and
`v_chunks` (chunks with their file path, ordered for rebuild/inspection).

## Report views (stable contract, v18, ticket 2810)

`v_files` and `v_elements` are the **only** tables reports (tickets 2820/2830, guide `docs/reports.md`) may read. Their names and columns are a
contract: any change (rename, removal, type or meaning change) needs a schema version bump, a new migration and an update
here. New columns are appended at the end only. DDL: `src/sql/schema.sql`, migration `MigrationV17toV18` (drop and recreate;
a test compares the stored definitions of a fresh and a migrated database). Both views are plain SQL over existing tables;
they store nothing. Filter on `source` and/or `path` (equality or a `path >= ... AND path < ...` prefix range) so SQLite uses
`projects.name`, `idx_nodes_project(_path)` and the `path` unique index (EXPLAIN QUERY PLAN checked in
`DatabaseSchemaV17toV18Test`). `chunk_count`/`element_count` are per-row lookups: select them only when needed.
`path` is source-prefixed (`source/dir/file`); the root folder row has `path = source`.

**`v_files`**: one row per file or folder (including `skipped` files, which have no chunks).

| Column | Meaning |
|--------|---------|
| `id` | `nodes.id` |
| `source` | project name (the Meilisearch `source` facet) |
| `path` | source-prefixed path, unique |
| `name` | last path segment (file or folder name) |
| `ext` | lower-case text after the last `.` of `name`; NULL for folders, names without a dot and dot-files (`.gitignore`) |
| `top_dir` | first folder below the source root; NULL for the root and for entries directly in the root |
| `depth` | 0 = source root folder, 1 = direct child, and so on |
| `parent_path` | `path` of the containing folder; NULL for the root |
| `type` | `file`, `dir`, `book`, `example`, `docs` (`node_types.name`) |
| `state` | `pending`, `indexed`, `stale`, `error`, `skipped` (`index_states.name`) |
| `skip_reason` | `BINARY` or `TOO_LARGE` when `state` is `skipped`, else NULL |
| `size_bytes` | file size in bytes; NULL for folders |
| `hash` | CRC32 of the raw bytes as 8 hex digits (`000000ff`); NULL when unknown (folders, skipped files) |
| `mtime` | epoch seconds |
| `summary` | externally supplied purpose summary, nullable |
| `version` | semver string set at ingest, nullable |
| `chunk_count` | number of chunk rows |
| `element_count` | number of structural element rows |
| `parser` | parser id (`java@1`); NULL when the file was never handled by the element indexer |
| `parse_error` | message of a failed parse, NULL on success (also NULL when no parser row) |

**`v_elements`**: one row per structural element, joined to its file.

| Column | Meaning |
|--------|---------|
| `id` | `elements.id` (not stable across reparses) |
| `source`, `path` | as in `v_files` (the file the element lives in) |
| `kind` | short code (`cls ifc st enm ev mth fn ctor fld prp ns hdg cb`) |
| `kind_name` | readable kind: `class interface struct enum enum_value method function constructor field property namespace heading code_block` |
| `name` | simple name: `qualified_name` without the signature (text from the first `(`) and without the qualifier (text up to the last `.` or `::`). Best effort: C++ `operator()` style names lose their suffix. For `hdg`/`cb` it equals `qualified_name` |
| `qualified_name` | as stored (callables include the signature) |
| `parent_id` | `elements.id` of the enclosing element, NULL at top level (Go/Rust methods are not linked to their type) |
| `parent_name` | `qualified_name` of the parent, NULL at top level |
| `top_level` | 1 when `parent_id` is NULL, else 0 |
| `start_line`, `end_line` | 1-based inclusive declaration span (doc excluded) |
| `line_count` | `end_line - start_line + 1` |
| `return_type` | as stored; NULL for non-callables |
| `has_doc` | 1 when a doc comment is attached, else 0 |
| `doc_text` | the doc comment, NULL when none |
| `ext` | extension of the file (same rule as `v_files.ext`) |
| `language` | parser language (`java c cpp go rust python kotlin javascript typescript tsx ...`), the part of the parser id before `@` |

### Stored reports (ticket 2820)

A report is a named, validated `SELECT` over `v_files` / `v_elements` kept in the `reports` table and run by id or name
(`report_add`, `report_list`, `report_run`, `report_remove`; CLI and MCP). Agents may add reports, so the SQL is untrusted:
`ReportSql` validates it at add and again at every run (one statement; only the two views; no other table including
`reports`, `nodes`, `elements`, `sqlite_master`; no PRAGMA, ATTACH, extension, write, virtual table or recursive CTE; only a
fixed list of functions), binds values as SQLite parameters (`:name`), and runs it on a read-only connection with a 5 s timeout,
tighter SQLite limits and a row cap (default 200, max 1000). sqlite-jdbc has no authorizer API, so the guard compiles
`EXPLAIN` and inspects the opcodes (details in `ReportSql`). Guide for writing reports (views, parameters, limits, rejections, examples): `docs/reports.md`, served by `help --reports true`. Built-in examples: `ReportExamples`, installed by the owner command `report_add_examples` (not an MCP tool).

## Invariants and conventions

- **Chunk order** is `ORDER BY start_byte` within a file. `start_byte` is unique
  per file even when a mid-line split gives two chunks the same `start_line`.
- **Chunks are rows, not a blob.** Rebuilding Meilisearch needs no re-chunking:
  read chunk rows, slice the raw file by byte range, push.
- **Per-file update** = delete the file's chunks, re-chunk, re-insert, in one
  transaction (`Chunks`, `Database.inTransaction`).
- **Line offsets** are not stored. Each chunk stores `start_byte`, which is
  enough for direct seeks; arbitrary line ranges read the file (`DESIGN.md` §6c).
- **Foreign keys are enforced** (`PRAGMA foreign_keys = ON`); `auto_refresh`
  rows cascade-delete with their project.
- **`projects.root_node_id` is nullable** to break the projects/nodes cycle: the
  indexer inserts the project, creates the root `dir` node, then back-fills it.

## Where code touches each table

DAL classes in `src/lynxindex/`: `Projects`, `Nodes`, `Chunks`, `NodesFts`,
`AutoRefresh`, `Reports` (+ `ReportSql` for the SQL guard), `Parsers`, `SourceConfig`, `Elements` (elements + parsed_files, written by `parsing.ElementIndexer`). The CLI/TUI command `db_query` (not exposed over MCP since 10.11.0) queries all tables read-only (`ReadOnlySql`, ticket 2480; one SELECT, row limit, timeout). Transaction rules are in `docs/developer/04-data-layer-and-logging.md`
("Data-access layer").
