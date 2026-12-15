# MCP tools overview: all 18 tools with their parameters (generated)

Generated from `commands/groups/*.def` by `commands/mcp_tools_overview_md.jtl`. Do not edit manually; regenerate with `./run.sh generate`.
Tools are listed per command group in the order of `tools/list`. The concepts (UIDs, paths, limits, errors) are in `docs/mcp_tools.md`.
Parameters marked `(positional)` may be given as the first plain argument on the CLI. Commands that are not MCP tools are named at the end of their group.

## Search

### `search`

Full-text search over indexed content

| Parameter | Type | Required | Default | Description |
|-----------|------|----------|---------|-------------|
| `query` (positional) | string | yes | - | Full-text search query (typo tolerance on) |
| `source` | string \| array | no | - | Filter by source/project name — single string "linux", comma-separated "linux,myrepo", or JSON array ["linux","myrepo"] |
| `type` | string | no | - | Filter by content type: code\|docs\|book\|example (omit = all types) |
| `ext` | string | no | - | Filter by file extension (e.g. .c or .py) |
| `date_after` | string | no | - | Filter: modified on or after this date (ISO 8601 e.g. 2024-01-01 or Unix epoch seconds) |
| `date_before` | string | no | - | Filter: modified on or before this date (ISO 8601 or Unix epoch seconds) |
| `sort` | string | no | - | Sort field:asc or field:desc; valid fields: mtime, size_bytes, line_count, version_num, path_depth, start_line (e.g. sort=mtime:desc) |
| `limit` | integer | no | `20` | Maximum number of final results: files if collapse=true, chunks if collapse=false (default 20) |
| `max_chunks` | integer | no | `100` | Chunks fetched from the index before collapsing to files (default 100, max 1000, must be >= limit); ignored when collapse=false. matched_chunks counts chunks within this window |
| `collapse` | boolean | no | `true` | Collapse results to one (top-ranked) hit per file (default true; pass false for every matching chunk) |
| `include_files` | string \| array | no | - | Keep only files whose name matches at least one of these globs — string, comma-separated or JSON array; * = any run of characters (also /), ? = one character, no / = filename, with / = whole path (leading directories may be omitted); case-insensitive; combines with the other filters by AND |
| `exclude_files` | string \| array | no | - | Drop files whose name matches any of these globs (same dialect and input forms as include_files); exclude wins over include |
| `case_sensitive_files` | boolean | no | `false` | Match include_files/exclude_files case-sensitively (default false); content matching stays case-insensitive — use search_regex for case-sensitive content search |
| `facets` | boolean | no | `true` | Add a line with the matching chunks per source and ext over ALL matches, not only the listed ones (default true; false = no line); act on it with source= or ext=; also the counts without the filters on a weak scoped result (under 3 files) |

### `search_by_filename`

Filename search (substring or * ? wildcards)

| Parameter | Type | Required | Default | Description |
|-----------|------|----------|---------|-------------|
| `name` (positional) | string | yes | - | Filename substring, or glob with * (any run of characters) and ? (one character), case-insensitive; a glob matches the whole filename (whole path if it contains '/') |
| `source` | string \| array | no | - | Limit results to this source/project — single string "linux", comma-separated "linux,myrepo", or JSON array ["linux","myrepo"]; unknown names are an error |
| `limit` | integer | no | `20` | Maximum number of results (default 20, 1 to 1000); ignored with count |
| `count` | boolean | no | `false` | Return only the number of matching files per source plus a total (no paths); limit is ignored |
| `detailed` | boolean | no | `false` | Add columns SIZE (stored bytes) and HASH (stored CRC32, 8 hex digits; - for a skipped file); ignored with count |

### `search_by_element`

Find a structural element (class, function, method, field) by simple, partially qualified or qualified name

| Parameter | Type | Required | Default | Description |
|-----------|------|----------|---------|-------------|
| `name` (positional) | string | yes | - | Simple name (sqlFor), partially qualified (HitElements.sqlFor) or qualified name; . and :: are equivalent; case-sensitive; * is a wildcard; a name with parentheses (sqlFor(int)) matches that exact signature, otherwise all overloads match |
| `kind` | string | no | - | Element kinds: codes (mth,fn) or the words type (cls ifc st enm), callable (mth fn ctor), field (fld prp ev); default every kind except ns (namespace only with kind=ns) |
| `source` | string \| array | no | - | Filter by source/project name — single string "linux", comma-separated "linux,myrepo", or JSON array ["linux","myrepo"]; unknown names are an error |
| `members` | boolean | no | `false` | Under each type-like match (class, interface, struct, enum, namespace) list its members one level deep, also Go and Rust methods defined in other files (cap 100 per match) |
| `limit` | integer | no | `20` | Maximum number of matches (default 20, max 200) |

### `search_regex`

Exact/regex text search, like grep, over indexed file content

| Parameter | Type | Required | Default | Description |
|-----------|------|----------|---------|-------------|
| `pattern` (positional) | string | yes | - | Regular expression (or literal substring with --fixed, which may contain newlines) to match against each line |
| `source` | string \| array | no | - | Limit to this source/project — single "linux", comma-separated "linux,myrepo", or JSON array |
| `fixed` | boolean | no | `false` | Treat pattern as a literal substring instead of a regex (may span lines unless --ignore_case) |
| `ignore_case` | boolean | no | `false` | Case-insensitive matching |
| `limit` | integer | no | `50` | Maximum number of matching lines to return (default 50) |
| `ext` | string | no | - | Filter by file extension (e.g. .c or .py) |
| `non_utf8` | boolean | no | `false` | Also search files that are not valid UTF-8 (default false: skipped and counted) |
| `count` | boolean | no | `false` | Only print per-source and total matching-line counts, no lines (ignores --limit) |
| `index` | boolean | no | `true` | Use the trigram index to pick candidate files (default true); false scans every file on disk, which also finds text in files changed since the last refresh |
| `profile` | boolean | no | `false` | Print the profiling block after the results (default false) |

### `search_recent`

List recently modified indexed files, newest first, with mtime and size

| Parameter | Type | Required | Default | Description |
|-----------|------|----------|---------|-------------|
| `source` | string \| array | no | - | Limit to this source/project — single "linux", comma-separated "linux,myrepo", or JSON array |
| `limit` | integer | no | `20` | Maximum number of files to return (default 20) |

### `search_count`

Count search matches and break them down by source, type, and extension — token-cheap triage before pulling snippets

| Parameter | Type | Required | Default | Description |
|-----------|------|----------|---------|-------------|
| `query` (positional) | string | yes | - | Full-text search query to count matches for |
| `source` | string \| array | no | - | Filter by source/project — single, comma-separated, or JSON array |
| `type` | string | no | - | Filter by content type: code\|docs\|book\|example |
| `ext` | string | no | - | Filter by file extension (e.g. .c or .py) |

## Read

### `read_file_lines`

Read numbered lines of an indexed file by project-prefixed path or UID: a chunk UID (C-..., from search) gives the hit plus context_lines, a …

| Parameter | Type | Required | Default | Description |
|-----------|------|----------|---------|-------------|
| `path` (positional) | string | no | - | Project-prefixed file path (e.g. linux/fs/open.c); a prefixed UID (F-..., C-...) given here is used as uid. Give path or uid, not both |
| `uid` | string | no | - | File or folder UID (F-...) or chunk UID (C-..., from search); the prefix is required, a plain number is rejected. Give path or uid, not both |
| `start_line` | integer | no | - | First line (1-based, inclusive, >= 1); without end_line: 21 lines from here |
| `end_line` | integer | no | - | Last line (1-based, inclusive, >= start_line, clamped to the file length); without start_line: the 21 lines ending here |
| `max_lines` | integer | no | `500` | Maximum number of lines printed on every route (default 500; 0 = no limit) |
| `context_lines` | integer | no | - | Lines added above and below the chunk or the explicit range (default 10 around a chunk without range, else 0; ignored for the whole file) |
| `print_line_numbers` | boolean | no | `true` | Prefix every line with its 1-based line number, e.g. '120: text' (default true; pass false for raw text) |

### `read_outline`

Show the structural table of contents of one indexed file (classes, methods, fields, headings) as an indented tree with line ranges, from …

| Parameter | Type | Required | Default | Description |
|-----------|------|----------|---------|-------------|
| `path` (positional) | string | no | - | Project-prefixed node path (e.g. lynx/lynxindex/HitElements.java) — use paths from search or search_by_filename; give path or uid |
| `uid` | string | no | - | Alternative to path: file UID (F-..., as printed by search_by_filename, list_folder or read_file_lines) or a plain file number; a chunk UID (C-...) from search reads its file and says so in a Hint line first. Give path or uid |
| `depth` | integer | no | - | Maximum depth shown (0 = only the top level; default: all levels) |
| `kind` | string | no | - | Only these kinds: codes (mth,fn) or the words type (cls ifc st enm), callable (mth fn ctor), field (fld prp ev); a hidden parent is replaced by its children |
| `doc` | boolean | no | `false` | Append the first line of each element's doc comment (at most 80 characters) |
| `limit` | integer | no | `300` | Maximum number of lines (default 300, max 1000) |

### `read_element`

Resolve one element (class, function, method, field) by simple, partially qualified or qualified name like search_by_element and return its …

| Parameter | Type | Required | Default | Description |
|-----------|------|----------|---------|-------------|
| `name` (positional) | string | yes | - | Simple name (sqlFor), partially qualified (HitElements.sqlFor) or qualified name; . and :: are equivalent; case-sensitive; * is a wildcard; a name with parentheses (sqlFor(int)) matches that exact signature, otherwise all overloads match |
| `path` | string | no | - | Only elements of this exact project-prefixed file path (e.g. lynx/lynxindex/HitElements.java); use it when several elements match |
| `uid` | string | no | - | Alternative to path: restrict to the file with this UID (F-...) or plain file number; a chunk UID (C-...) uses the chunk's file and says so in a Hint line first; a folder is an error |
| `kind` | string | no | - | Element kinds: codes (mth,fn) or the words type (cls ifc st enm), callable (mth fn ctor), field (fld prp ev); default every kind except ns (namespace only with kind=ns) |
| `source` | string | no | - | Filter by source/project name — single string "linux", comma-separated "linux,myrepo", or JSON array ["linux","myrepo"]; unknown names are an error |
| `max_lines` | integer | no | `150` | Maximum number of lines (default 150, max 1000); a longer element is cut with a footer |
| `print_line_numbers` | boolean | no | `true` | Prefix every line with its 1-based line number (default true); false prints the raw lines |

### `list_folder`

Navigate the folder/file graph using project-prefixed paths (e.g. linux or linux/fs)

| Parameter | Type | Required | Default | Description |
|-----------|------|----------|---------|-------------|
| `path` (positional) | string | no | - | Project-prefixed path to explore (e.g. linux or linux/fs); omit to start at source root |
| `source` | string | no | - | Project/source name (single string only); required when no path and no uid is given |
| `uid` | string | no | - | Alternative to path: UID (F-...) of a folder or file, or a plain number; a chunk UID (C-...) uses the chunk's file and says so in a Hint line first |
| `depth` | integer | no | `1` | Depth of subtree to show (default 1) |

CLI only: `read_duplicates`

## Sources

### `source_list`

List all indexed sources with name and description

| Parameter | Type | Required | Default | Description |
|-----------|------|----------|---------|-------------|
| `detailed` | boolean | no | `false` | Also show path, revision, recursive flag, size limit and .h language for each source |

CLI only: `source_add`, `source_add_git`, `source_remove`, `source_set`, `refresh`, `refresh_all`

## Index

CLI only: `index_file`, `index_push`, `index_compact`, `index_regex`, `index_remove`, `index_verify`, `index_init`

## Auto-refresh

CLI only: `auto_refresh_add`, `auto_refresh_list`, `auto_refresh_remove`, `auto_refresh_trigger`, `auto_refresh_set`

## Reports

### `report_add`

Store a named report (one SELECT over v_files / v_elements, with description and declared :parameters)

| Parameter | Type | Required | Default | Description |
|-----------|------|----------|---------|-------------|
| `name` (positional) | string | yes | - | Report name: [a-z][a-z0-9_-]*, at most 64 characters, unique |
| `description` | string | yes | - | What the report answers (at most 300 characters) |
| `sql` | string | yes | - | One SELECT or WITH ... SELECT that reads only v_files and v_elements; values as :name parameters |
| `params` | string | no | - | Declared parameters, comma separated: name or name:int or name:real (default type text); each must be used as :name in the SQL |

### `report_list`

List stored reports (id, name, description, params)

| Parameter | Type | Required | Default | Description |
|-----------|------|----------|---------|-------------|
| `sql` | boolean | no | `false` | Also print the SQL of every report |

### `report_run`

Run a stored report by id or name and print the rows as a text table (row cap and timeout apply)

| Parameter | Type | Required | Default | Description |
|-----------|------|----------|---------|-------------|
| `report` (positional) | string | yes | - | Report id (number) or unique name |
| `params` | string | no | - | JSON object (or name=value,name2=value2 on the CLI) with a value for every declared parameter, e.g. {"source":"linux","min_size":1000} |
| `limit` | integer | no | `200` | Maximum rows returned (default 200, hard cap 1000) |

### `report_remove`

Delete a stored report by id or name

| Parameter | Type | Required | Default | Description |
|-----------|------|----------|---------|-------------|
| `report` (positional) | string | yes | - | Report id (number) or unique name |

CLI only: `report_add_examples`

## System

### `version`

Print the application version

No parameters.

### `help`

Return a compact quick-reference: tools, project-prefixed path format, search->read_file_lines workflow, source parameter rules, and valid …

| Parameter | Type | Required | Default | Description |
|-----------|------|----------|---------|-------------|
| `skill` | boolean | no | `false` | Return the full lynx-search agent skill (SKILL.md, verbatim, YAML front matter included) instead of the quick reference |
| `reports` | boolean | no | `false` | Return the guide for writing reports (docs/reports.md, verbatim): views and columns, parameters, limits, what is rejected, examples, performance tips |
| `topic` | string | no | - | Return one help topic (the details the lynx-search skill leaves out): problems, limits, exact-text, structure, results, uids, migration; an unknown name lists the topics |

### `status`

Single health/diagnostics command: environment checks (PASS/WARN/FAIL), database, sources, Meilisearch sync, auto-refresh

| Parameter | Type | Required | Default | Description |
|-----------|------|----------|---------|-------------|
| `source` | string | no | - | Scope the source list and sync comparison to one or a CSV subset of sources (omit = all) |
| `details` | boolean | no | `false` | Also show SQLite version, source paths, node types and index states |
| `tables` | boolean | no | `false` | Also list every application table with its row count (capped, fast) |
| `exact` | boolean | no | `false` | With --tables: exact COUNT(*) per table instead of capped counts (slow on huge DBs) |
| `json` | boolean | no | `false` | Print the facts as one JSON object instead of text (version, database, checks, config, sync, elements, auto-refresh; same exit code) |

CLI only: `set_mode`, `write_config`, `db_query`, `eval`
