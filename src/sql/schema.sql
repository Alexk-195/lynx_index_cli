-- @file_purpose lynx_index SQLite sidecar schema (source-of-truth). See docs/schema.md.
-- @keywords sqlite fts5 trigram nodes_fts full-text-search user_version journal_mode auto_refresh source_revision node_types
-- Applied once on a fresh DB by DatabaseSchema (gated on PRAGMA user_version).
-- DDL is the source of truth (explained in docs/schema.md); seed rows for the lookup tables follow.

PRAGMA journal_mode = WAL;
PRAGMA foreign_keys = ON;

-- Lookup tables for enums (normalized): nodes reference them by FK.
-- Compact (int FK vs repeated text), referentially safe, and extensible.
CREATE TABLE node_types (
  id   INTEGER PRIMARY KEY,
  name TEXT NOT NULL UNIQUE     -- 'file' | 'dir' | 'book' | 'example' | 'docs' | …
);

CREATE TABLE index_states (
  id   INTEGER PRIMARY KEY,
  name TEXT NOT NULL UNIQUE     -- 'pending' | 'indexed' | 'stale' | 'error' | 'skipped'
);

-- Projects: each indexed root (a repo, book collection, examples set, …).
-- The project name IS the Meilisearch `source` facet (DESIGN.md §8). Replaces repos.json.
CREATE TABLE projects (
  id              INTEGER PRIMARY KEY,
  name            TEXT NOT NULL UNIQUE,   -- 'linux', 'redis', … → Meili `source`
  path            TEXT NOT NULL,          -- root folder on disk
  recursive       INTEGER NOT NULL DEFAULT 1, -- descend into subfolders?
  root_node_id    INTEGER REFERENCES nodes(id), -- the project's root folder node; the
                                          -- entry point for list_folder. NULL until
                                          -- the indexer creates the root node on traversal.
  source_revision TEXT,                   -- git HEAD SHA at last index time (e.g.
                                          -- "a3f1c2d" or "a3f1c2d-dirty"); NULL for
                                          -- non-git sources or if git is unavailable.
                                          -- "-dirty" suffix: working tree had uncommitted
                                          -- changes at index time (git status --porcelain).
                                          -- Refreshed on every `refresh` run.
  max_file_kb     INTEGER,                -- size limit (KB, 0 = none) last passed as
                                          -- --max_file_kb; reused by refreshes that omit
                                          -- it. NULL = never given → the 512 KB default.
  description     TEXT                    -- optional free text (<= 300 chars) saying what
                                          -- the source contains; shown by list_sources.
                                          -- NULL = none. Set via add_source/change_source.
);

-- Nodes: files AND folders (parent_id gives the structure graph for free).
-- AUTOINCREMENT (v21, ticket 2881): the id of a deleted row is never given to a new row (sqlite_sequence keeps the
-- high-water mark), so an id kept elsewhere (the UID of ticket 2880) can never point to a different file later.
-- Keep in sync with MigrationV20toV21.
CREATE TABLE nodes (
  id         INTEGER PRIMARY KEY AUTOINCREMENT,
  project_id INTEGER NOT NULL REFERENCES projects(id),
  parent_id  INTEGER REFERENCES nodes(id),        -- containing folder; NULL at root
  type_id    INTEGER NOT NULL REFERENCES node_types(id),
  state_id   INTEGER NOT NULL REFERENCES index_states(id),
  path       TEXT NOT NULL UNIQUE,                -- project-prefixed, globally unique
  hash       INTEGER,                             -- CRC32 of the raw file bytes (java.util.zip.CRC32, unsigned 32 bit) for change detection
  size_bytes INTEGER,                             -- file size in bytes
  mtime      INTEGER,
  summary    TEXT,                                -- externally-provided purpose summary (DESIGN.md §10); nullable, no generation
  version    TEXT,                                -- semver string set at ingest time (e.g. "18.2.0"); nullable
  skip_reason TEXT                                -- BINARY or TOO_LARGE when state is 'skipped' (name kept, no chunks); else NULL
);
CREATE INDEX idx_nodes_project ON nodes(project_id);
CREATE INDEX idx_nodes_parent  ON nodes(parent_id);
CREATE INDEX idx_nodes_state   ON nodes(state_id);
-- Composite (project_id, path): without it, SQLite's query planner prefers the plain
-- idx_nodes_project equality index over the path UNIQUE index for a combined
-- "project_id = ? AND path >= ? AND path < ?" prefix range scan (confirmed via
-- EXPLAIN QUERY PLAN — see Nodes.listFilesByProjectUnderPrefix, #1592), which would scan
-- every node in the project instead of just the prefix range. This index makes the planner
-- do the range scan directly, bounding the cost to the subfolder instead of the whole project.
CREATE INDEX idx_nodes_project_path ON nodes(project_id, path);

-- One row per chunk. Holds everything needed to rebuild the Meili doc.
-- AUTOINCREMENT as for nodes (v21): a chunk id is never reused. Keep in sync with MigrationV20toV21.
CREATE TABLE chunks (
  id         INTEGER PRIMARY KEY AUTOINCREMENT,  -- THIS is the Meilisearch doc id too (1:1)
  file_id    INTEGER NOT NULL REFERENCES nodes(id),
  start_byte INTEGER NOT NULL,    -- monotonic within a file → chunk order
  end_byte   INTEGER NOT NULL,
  start_line INTEGER NOT NULL,
  end_line   INTEGER NOT NULL,
  partial    INTEGER NOT NULL DEFAULT 0
);
CREATE INDEX idx_chunks_file ON chunks(file_id);

-- Nodes with type/state names resolved (human-readable, joinable).
CREATE VIEW v_nodes AS
SELECT n.id, p.name AS project, n.parent_id, t.name AS type, s.name AS state,
       n.path, n.hash, n.size_bytes, n.mtime, n.summary, n.version
FROM nodes n
JOIN projects     p ON p.id = n.project_id
JOIN node_types   t ON t.id = n.type_id
JOIN index_states s ON s.id = n.state_id;

-- Chunks with their owning file's path (for rebuild / inspection).
CREATE VIEW v_chunks AS
SELECT c.id, n.path, c.start_byte, c.end_byte,
       c.start_line, c.end_line, c.partial
FROM chunks c
JOIN nodes n ON n.id = c.file_id
ORDER BY n.path, c.start_byte;

-- Filename/path search (no duplication with Meilisearch). Trigram tokenizer gives
-- case-insensitive substring matching. rowid = nodes.id; maintained by the indexer.
CREATE VIRTUAL TABLE nodes_fts USING fts5(
  filename, path,
  tokenize = 'trigram'
);

-- Auto-refresh schedule: one row = one thing to keep auto-refreshed in the background
-- (see DESIGN.md / #1590). A source may have multiple rows (different subfolders,
-- different intervals); overlapping folder ranges are allowed, no uniqueness constraint.
-- ON DELETE CASCADE is required: PRAGMA foreign_keys is ON and RemoveSourceCommand ends
-- with projects.delete(projectId), which would otherwise fail once a schedule row exists.
CREATE TABLE auto_refresh (
  id          INTEGER PRIMARY KEY,
  source_id   INTEGER NOT NULL REFERENCES projects(id) ON DELETE CASCADE,
  folder      TEXT,               -- normalized path relative to projects.path; NULL/'' = root
  interval_s  INTEGER,            -- seconds between refreshes (interval row); NULL for a cron row; DAL enforces >= 60
  cron        TEXT,               -- 5-field cron expression or @shortcut, verbatim (cron row); NULL for an interval row
  next_run_at INTEGER,            -- epoch seconds the row is next due (scheduler: now >= next_run_at)
  enabled     INTEGER NOT NULL DEFAULT 1,
  last_run_at INTEGER,            -- epoch seconds; NULL until first run
  last_status TEXT,               -- NULL until first run; 'ok' | 'error: <msg>' | 'folder_missing'
  progress    TEXT,               -- live phase + percentage while a background run is in flight; else NULL
  progress_at INTEGER,            -- epoch seconds of the last progress update; NULL when idle
  update_type TEXT,               -- NULL/'' = none; 'git' = git pull --ff-only in the source root before refreshing
  last_revision TEXT,             -- git HEAD this row last refreshed successfully (update_type 'git'); NULL = next run counts as changed
  CHECK ((interval_s IS NULL) <> (cron IS NULL))  -- exactly one of interval_s and cron
);
CREATE INDEX idx_auto_refresh_source ON auto_refresh(source_id);

-- Structural indexing storage (ticket 2370; parsing, extraction and MCP tools are separate tickets).
-- The nodes row of a file is the reference target. Keep in sync with MigrationV14toV15.
-- Parser identity: '<language>@<n>' (e.g. 'java@1'); <n> is bumped when the grammar build or the
-- extraction logic changes, so a changed parser gets a new id and triggers a reparse.
CREATE TABLE parsers (
  id   INTEGER PRIMARY KEY,
  name TEXT NOT NULL UNIQUE          -- '<language>@<n>', e.g. 'java@1'
);

-- One row per file the indexer has handled. A failed parse is recorded (error set, no elements rows).
CREATE TABLE parsed_files (
  file_id   INTEGER PRIMARY KEY REFERENCES nodes(id) ON DELETE CASCADE,
  parser_id INTEGER NOT NULL REFERENCES parsers(id),
  error     TEXT                     -- NULL on success; message when parse/extract failed
);

-- Structural elements. The key is unique within one parse of a file only; a changed file is
-- reparsed in full (delete + insert), so neither the key nor the integer id is stable across reparses.
-- Kind codes: cls ifc st enm ev mth fn ctor fld prp ns hdg cb.
CREATE TABLE elements (
  id             INTEGER PRIMARY KEY,
  file_id        INTEGER NOT NULL REFERENCES nodes(id) ON DELETE CASCADE,
  parent_id      INTEGER REFERENCES elements(id) ON DELETE CASCADE,
  kind           TEXT NOT NULL,      -- short code, see Kind codes
  qualified_name TEXT NOT NULL,      -- callables include the signature, no return type
  return_type    TEXT,               -- NULL for non-callables; 'void' when void; constructor: the class
  start_line     INTEGER NOT NULL,   -- inclusive, 1-based; first annotation/modifier, doc excluded
  end_line       INTEGER NOT NULL,
  doc_text       TEXT,               -- attached doc comment; NULL when none
  doc_start_line INTEGER,            -- NULL when doc_text is NULL
  doc_end_line   INTEGER,
  -- v20 (ticket 2860): last segment of the name without signature, for the find_element index lookup
  -- (Widget_Clock for gui::Widget_Clock::startRun(int)): '::' read as '.', cut at the first '(' with the
  -- tokens (anonymous) and operator() protected, then the text after the last '.'. Keep in sync with
  -- MigrationV19toV20 (same expression) and ElementQueries.simpleName (Java form).
  simple_name    TEXT GENERATED ALWAYS AS (replace(replace(substr(substr(replace(replace(replace(qualified_name, '(anonymous)', '~anon~'), 'operator()', 'operator~'), '::', '.'), 1, instr(replace(replace(replace(qualified_name, '(anonymous)', '~anon~'), 'operator()', 'operator~'), '::', '.') || '(', '(') - 1), length(rtrim(substr(replace(replace(replace(qualified_name, '(anonymous)', '~anon~'), 'operator()', 'operator~'), '::', '.'), 1, instr(replace(replace(replace(qualified_name, '(anonymous)', '~anon~'), 'operator()', 'operator~'), '::', '.') || '(', '(') - 1), replace(substr(replace(replace(replace(qualified_name, '(anonymous)', '~anon~'), 'operator()', 'operator~'), '::', '.'), 1, instr(replace(replace(replace(qualified_name, '(anonymous)', '~anon~'), 'operator()', 'operator~'), '::', '.') || '(', '(') - 1), '.', ''))) + 1), '~anon~', '(anonymous)'), 'operator~', 'operator()')) VIRTUAL,
  UNIQUE (file_id, kind, qualified_name, start_line)
);
CREATE INDEX idx_elements_parent ON elements(parent_id);
CREATE INDEX idx_elements_qname  ON elements(qualified_name);
CREATE INDEX idx_elements_kind   ON elements(kind);
CREATE INDEX idx_elements_simple ON elements(simple_name);

-- Generic per-source key/value settings (ticket 2381). Internal: only typed accessors (SourceConfig)
-- write it; known keys are validated there (h_language: 'c' | 'cpp'). Keep in sync with MigrationV15toV16.
CREATE TABLE source_config (
  project_id INTEGER NOT NULL REFERENCES projects(id) ON DELETE CASCADE,
  key        TEXT NOT NULL,
  value      TEXT NOT NULL,
  PRIMARY KEY (project_id, key)
);

-- Stored reports (ticket 2820, v19): a named SELECT over v_files / v_elements. Agents may add rows (MCP report_add), so the
-- text is validated by ReportSql at add AND at run; nothing else reads this table as SQL. Keep in sync with MigrationV18toV19.
CREATE TABLE reports (
  id          INTEGER PRIMARY KEY AUTOINCREMENT,
  name        TEXT NOT NULL UNIQUE,   -- [a-z][a-z0-9_-]*, not all digits (a report is addressed by id or name)
  description TEXT NOT NULL,          -- what the report answers, <= 300 chars
  sql         TEXT NOT NULL,          -- one SELECT over v_files / v_elements, <= 8000 chars, named parameters :name
  params      TEXT NOT NULL DEFAULT '', -- declared parameters, comma list of name[:int|:real|:text]
  created     INTEGER NOT NULL        -- epoch seconds
);

-- Grep trigram index maintenance (ticket 3023, v23). A file node whose entry in the sidecar grep index
-- (<database_name>.grepidx/<project_id>/, docs/grep_index.md) may be wrong is listed here, in the same transaction that
-- changed it (triggers, so no writer can forget): new file, content (hash or size), state or type change, delete.
-- grep scans these files in full and ignores their index entries; the refresh flush clears them. project_id is stored
-- because a deleted node has no row to ask. No foreign key on purpose: the row must outlive the node.
-- Metadata-only updates (parent_id, mtime) do not fire. Keep in sync with MigrationV22toV23.
CREATE TABLE grep_index_pending (node_id INTEGER PRIMARY KEY, project_id INTEGER NOT NULL);
CREATE INDEX idx_grep_pending_project ON grep_index_pending(project_id);
CREATE TRIGGER grep_pending_ins AFTER INSERT ON nodes WHEN NEW.type_id = 1 BEGIN INSERT OR IGNORE INTO grep_index_pending(node_id, project_id) VALUES (NEW.id, NEW.project_id); END;
CREATE TRIGGER grep_pending_upd AFTER UPDATE OF hash, state_id, size_bytes, type_id ON nodes WHEN (NEW.type_id = 1 OR OLD.type_id = 1) AND (OLD.hash IS NOT NEW.hash OR OLD.state_id <> NEW.state_id OR OLD.size_bytes IS NOT NEW.size_bytes OR OLD.type_id <> NEW.type_id) BEGIN INSERT OR IGNORE INTO grep_index_pending(node_id, project_id) VALUES (NEW.id, NEW.project_id); END;
CREATE TRIGGER grep_pending_del AFTER DELETE ON nodes WHEN OLD.type_id = 1 BEGIN INSERT OR IGNORE INTO grep_index_pending(node_id, project_id) VALUES (OLD.id, OLD.project_id); END;

-- Report views (ticket 2810, v18). STABLE CONTRACT: the only tables reports (2820) may read; a column
-- change needs a schema version bump. Documented in docs/schema.md. Keep in sync with MigrationV17toV18.
-- v_files: one row per file or folder (builds on nodes; the per-file counts are correlated lookups).
CREATE VIEW v_files AS
SELECT x.id, x.source, x.path, x.name,
       CASE WHEN x.type = 'dir' OR instr(x.name, '.') <= 1 THEN NULL
            ELSE lower(substr(x.name, length(rtrim(x.name, replace(x.name, '.', ''))) + 1)) END AS ext,
       CASE WHEN instr(x.rel, '/') > 0 THEN substr(x.rel, 1, instr(x.rel, '/') - 1) END AS top_dir,
       CASE WHEN x.rel = '' THEN 0 ELSE length(x.rel) - length(replace(x.rel, '/', '')) + 1 END AS depth,
       x.parent_path, x.type, x.state, x.skip_reason, x.size_bytes,
       CASE WHEN x.hash IS NULL THEN NULL ELSE printf('%08x', x.hash) END AS hash,
       x.mtime, x.summary, x.version,
       (SELECT count(*) FROM chunks c WHERE c.file_id = x.id) AS chunk_count,
       (SELECT count(*) FROM elements e WHERE e.file_id = x.id) AS element_count,
       pr.name AS parser, pf.error AS parse_error
FROM (SELECT n.id, p.name AS source, n.path, n.hash, n.size_bytes, n.mtime, n.summary, n.version,
             n.skip_reason, t.name AS type, s.name AS state, pn.path AS parent_path,
             CASE WHEN n.path = p.name THEN '' ELSE substr(n.path, length(p.name) + 2) END AS rel,
             replace(n.path, rtrim(n.path, replace(n.path, '/', '')), '') AS name
      FROM nodes n
      JOIN projects     p ON p.id = n.project_id
      JOIN node_types   t ON t.id = n.type_id
      JOIN index_states s ON s.id = n.state_id
      LEFT JOIN nodes  pn ON pn.id = n.parent_id) x
LEFT JOIN parsed_files pf ON pf.file_id = x.id
LEFT JOIN parsers      pr ON pr.id = pf.parser_id;

-- v_elements: one row per structural element, joined to its file (ext/language as in v_files).
CREATE VIEW v_elements AS
SELECT x.id, x.source, x.path, x.kind,
       CASE x.kind WHEN 'cls' THEN 'class' WHEN 'ifc' THEN 'interface' WHEN 'st' THEN 'struct'
                   WHEN 'enm' THEN 'enum' WHEN 'ev' THEN 'enum_value' WHEN 'mth' THEN 'method'
                   WHEN 'fn' THEN 'function' WHEN 'ctor' THEN 'constructor' WHEN 'fld' THEN 'field'
                   WHEN 'prp' THEN 'property' WHEN 'ns' THEN 'namespace' WHEN 'hdg' THEN 'heading'
                   WHEN 'cb' THEN 'code_block' ELSE x.kind END AS kind_name,
       CASE WHEN x.kind IN ('hdg', 'cb') THEN x.qualified_name
            ELSE substr(x.norm, length(rtrim(x.norm, replace(x.norm, '.', ''))) + 1) END AS name,
       x.qualified_name, x.parent_id, x.parent_name,
       CASE WHEN x.parent_id IS NULL THEN 1 ELSE 0 END AS top_level,
       x.start_line, x.end_line, x.end_line - x.start_line + 1 AS line_count,
       x.return_type,
       CASE WHEN x.doc_text IS NULL THEN 0 ELSE 1 END AS has_doc,
       x.doc_text,
       CASE WHEN instr(x.fname, '.') <= 1 THEN NULL
            ELSE lower(substr(x.fname, length(rtrim(x.fname, replace(x.fname, '.', ''))) + 1)) END AS ext,
       x.language
FROM (SELECT e.id, p.name AS source, n.path, e.kind, e.qualified_name, e.parent_id, pe.qualified_name AS parent_name,
             e.start_line, e.end_line, e.return_type, e.doc_text,
             replace(CASE WHEN instr(e.qualified_name, '(') > 0
                          THEN substr(e.qualified_name, 1, instr(e.qualified_name, '(') - 1)
                          ELSE e.qualified_name END, '::', '.') AS norm,
             replace(n.path, rtrim(n.path, replace(n.path, '/', '')), '') AS fname,
             substr(pr.name, 1, instr(pr.name, '@') - 1) AS language
      FROM elements e
      JOIN nodes n ON n.id = e.file_id
      JOIN projects p ON p.id = n.project_id
      LEFT JOIN elements pe ON pe.id = e.parent_id
      LEFT JOIN parsed_files pf ON pf.file_id = e.file_id
      LEFT JOIN parsers pr ON pr.id = pf.parser_id) x;

-- Seed lookup rows (stable ids). OR IGNORE keeps this idempotent.
INSERT OR IGNORE INTO node_types (id, name) VALUES
  (1, 'file'), (2, 'dir'), (3, 'book'), (4, 'example'), (5, 'docs');

INSERT OR IGNORE INTO index_states (id, name) VALUES
  (1, 'pending'), (2, 'indexed'), (3, 'stale'), (4, 'error'), (5, 'skipped');
