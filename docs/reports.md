# Writing reports

A **report** is a named, stored `SELECT` over two read-only views, `v_files` and `v_elements`. It answers a recurring
question about an index (largest files, parse errors, undocumented methods, ...) and is run by id or name. This guide is
everything you need to write one. Using reports (list, run, add) is in the lynx-search skill (`help --skill true`); this
guide is served by `help --reports true` (MCP: `help(reports=true)`). Ticket history: 2810 (views), 2820 (storage and guard), 2830 (this guide).

## Quick start

```
report_list                                   # id | name | description | params
report_run largest_files --params source=linux
report_add my_big_c --description "C files over N bytes" \
    --sql "SELECT path, size_bytes FROM v_files WHERE source = :source AND ext = 'c' AND size_bytes > :min ORDER BY size_bytes DESC LIMIT 50" \
    --params "source,min:int"
report_run my_big_c --params '{"source":"linux","min":100000}'
report_remove my_big_c                         # there is no update: delete, then add again
```

`report_add` validates at once and answers `Rejected: <reason>` when the report is not allowed; nothing is stored then.
The same validation runs again at every `report_run`.

## The two views

Only `v_files` and `v_elements` may be read. Their names and columns are a stable contract (they change only with a
schema version bump; new columns are appended at the end). `docs/schema.md` ("Report views") holds the definition.
`path` is source-prefixed (`source/dir/file`); the root folder of a source has `path = source`.

### v_files: one row per file or folder

Includes `skipped` files (name kept, no content). Folders have `type = 'dir'`.

| Column | Meaning |
|--------|---------|
| `id` | node id |
| `source` | project name (the `source` facet used by search) |
| `path` | source-prefixed path, unique |
| `name` | last path segment |
| `ext` | lower-case text after the last `.` of `name`; NULL for folders, names without a dot and dot-files (`.gitignore`) |
| `top_dir` | first folder below the source root; NULL for the root and for entries directly in the root |
| `depth` | 0 = source root folder, 1 = direct child, ... |
| `parent_path` | `path` of the containing folder; NULL for the root |
| `type` | `file`, `dir`, `book`, `example`, `docs` |
| `state` | `pending`, `indexed`, `stale`, `error`, `skipped` |
| `skip_reason` | `BINARY` or `TOO_LARGE` when `state = 'skipped'`, else NULL |
| `size_bytes` | file size in bytes; NULL for folders |
| `hash` | CRC32 of the raw bytes, 8 hex digits; NULL for folders and skipped files |
| `mtime` | modification time, epoch seconds (use `datetime(mtime, 'unixepoch')`) |
| `summary` | externally supplied purpose summary, nullable |
| `version` | semver string set at ingest, nullable |
| `chunk_count` | number of content chunks (a per-row lookup, see performance) |
| `element_count` | number of structural elements (a per-row lookup) |
| `parser` | parser id such as `java@1`; NULL when the element indexer never handled the file |
| `parse_error` | message of a failed parse; NULL on success and when there is no parser row |

### v_elements: one row per structural element

Classes, methods, headings and so on, joined to their file.

| Column | Meaning |
|--------|---------|
| `id` | element id (not stable across reparses) |
| `source`, `path` | as in `v_files`: the file the element lives in |
| `kind` | code: `cls ifc st enm ev mth fn ctor fld prp ns hdg cb` |
| `kind_name` | `class interface struct enum enum_value method function constructor field property namespace heading code_block` |
| `name` | simple name: `qualified_name` without the signature (text from the first `(`) and without the qualifier (up to the last `.` or `::`). Best effort; for `hdg` and `cb` it equals `qualified_name` |
| `qualified_name` | as stored; callables include the signature |
| `parent_id` | id of the enclosing element; NULL at top level (Go and Rust methods are not linked to their type) |
| `parent_name` | `qualified_name` of the parent; NULL at top level |
| `top_level` | 1 when `parent_id` is NULL, else 0 |
| `start_line`, `end_line` | 1-based inclusive declaration span, doc comment excluded |
| `line_count` | `end_line - start_line + 1` |
| `return_type` | as stored; NULL for non-callables |
| `has_doc` | 1 when a doc comment is attached, else 0 |
| `doc_text` | the doc comment; NULL when none |
| `ext` | extension of the file (same rule as `v_files.ext`) |
| `language` | parser language: `java c cpp go rust python kotlin javascript typescript tsx ...` |

The index does not store visibility (public/private) or file-level facts such as the license; a report cannot filter on them.

## Parameters

Write a value as a named parameter `:name` and declare it in `params`: a comma separated list of `name` or
`name:type` with type `text` (default), `int` or `real`. Example: `source,min_size:int,ratio:real`.

- Names match `[a-z_][a-z0-9_]*`, at most 10 parameters.
- Every declared parameter must be used in the SQL and every `:name` used must be declared.
- At run time give a value for each declared one: `report_run id --params '{"source":"linux","min_size":1000}'` (JSON object; this is
  the form to use over MCP) or on the CLI `--params source=linux,min_size=1000` (no commas inside values; use JSON for those).
  Unknown or missing parameters, and a non-number for an `int`/`real`, are rejected. A value is at most 500 characters.
- Values are **bound** to the statement, never pasted into the SQL, so quotes or SQL in a value are harmless.
- `?`, `@name`, `$name` and `#` are not accepted, only `:name`. A parameter can appear several times.
- Patterns: `path LIKE :prefix || '%'`, `name = :name`, `size_bytes >= :min`. `LIKE` patterns are at most 200 characters.

## Limits

| Limit | Value |
|-------|-------|
| SQL length | 8000 characters |
| Name | `[a-z][a-z0-9_-]*`, at most 64 characters, unique, never a plain number (a number is read as an id) |
| Description | required, at most 300 characters |
| Parameters | 10 |
| Stored reports | 200 |
| Rows returned | 200 by default, `limit` up to 1000 (a `LIMIT` in the SQL applies too) |
| Run time | 5 seconds, then the statement is interrupted |
| Engine | one read-only connection per run; value length 1 MB, compound selects 5, columns 40 |

## What is accepted

One `SELECT` (or `WITH ... SELECT`) with joins between the two views, subqueries, aggregates (`count sum avg min max total
group_concat`), window functions (`row_number rank dense_rank lag lead ntile ...`), `CASE`, `UNION`, and these scalar functions:
`abs coalesce ifnull nullif iif instr length lower upper substr trim ltrim rtrim replace printf format round sign
ceil floor hex quote char unicode typeof like glob date time datetime julianday strftime unixepoch`.
Comments are dropped and one trailing `;` is fine.

## What is rejected, and why

Agents can add reports, so the SQL is untrusted and every rule exists to keep a report a harmless read of the two views.

| Rejected | Why |
|----------|-----|
| Any other table or view (`nodes`, `elements`, `chunks`, `projects`, `reports`, `v_nodes`, `sqlite_master`, ...) | the views are the stable contract; the other tables are internal and may change |
| Schema qualifiers (`main.`, `temp.`), `INDEXED BY`, quoted names that spell a forbidden table | ways around the name check |
| `pragma_*`, `json_each`, `generate_series`, FTS and every other table-valued function; `PRAGMA` | they read the schema or other storage |
| `ATTACH`, `DETACH`, `VACUUM`, `EXPLAIN`, `RETURNING` | other databases, side effects, program inspection |
| `INSERT UPDATE DELETE REPLACE CREATE DROP ALTER`, writes of any kind | a report is read only |
| `load_extension`, `readfile`, `writefile`, `randomblob`, `zeroblob`, `random`, `sqlite_version` and every function not in the list above | file access, native code, memory blow-up or non-repeatable results |
| **Recursive CTEs** (`WITH RECURSIVE`) | a recursive query can run forever or build huge results inside the time limit and the engine has no step budget; non-recursive `WITH` works. To walk a hierarchy use `parent_id`/`parent_name`, `depth`, `top_dir` and `parent_path`, or join the view to itself a fixed number of times |
| More than one statement | one report is one question |
| Literal `?`, `@`, `$`, `#` parameters | only `:name` is bound safely |
| SQL over 8000 characters, more than 10 parameters, a declared parameter that is unused (or the reverse) | limits and typo protection |

The guard checks the text, the names, and finally the compiled program of the statement (opcodes, functions, which
btrees are read), so it does not depend on how the SQL is spelled. The message of a rejection says which rule failed.

## Performance tips

- **Always filter on `source`** (`WHERE source = :source`). It uses the project index and reads only that source. A report
  without it reads every source and may hit the 5 second limit on a large index.
- To limit to a folder use equality on `path` or a prefix range: `path >= :dir AND path < :dir || '0'` (`'0'` is the character after `/`), or filter on `top_dir`. These use the path index.
  `path LIKE 'x/%'` also works but is less predictable.
- `chunk_count` and `element_count` are looked up per row: select them only when you need them, and only after the rows are
  narrowed (a `LIMIT` after an `ORDER BY` still computes them for every candidate row).
- `v_elements` is large (millions of rows on a big source). Filter on `source` plus `kind` or `ext` or `language`.
- Aggregate in SQL instead of returning many rows: `GROUP BY` plus `LIMIT` is cheaper than 1000 rows to read.
- `doc_text` can be long; select `has_doc` unless you need the text. Long cells are truncated in the table output.
- Add `ORDER BY` for a stable result and `LIMIT` for the rows you really want.

## Examples

The built-in examples below are installed by `report_add_examples` (owner command; each is a normal report that `report_remove` removes; re-running the
command re-adds only missing names). Each takes `source`.

| Name | Answers | Parameters |
|------|---------|------------|
| `largest_files` | 50 biggest files of a source | `source` |
| `files_per_extension` | files and bytes per extension | `source` |
| `skipped_files` | files kept by name only (binary or too large) | `source` |
| `parse_errors` | files whose structural parse failed, with the error | `source` |
| `source_overview` | files, folders, bytes, skipped, parse errors, elements | `source` |
| `element_kinds` | elements per language and kind | `source` |
| `undocumented_elements` | classes, functions, methods without a doc comment, at least N lines | `source`, `min_lines:int` |
| `longest_functions` | 50 longest functions, methods, constructors | `source` |

Their SQL is in `report_list --sql true` and in `src/lynxindex/ReportExamples.java`. More patterns:

```sql
-- methods of one class (join the view to itself)
SELECT m.name, m.start_line FROM v_elements m JOIN v_elements c ON c.id = m.parent_id
WHERE m.source = :source AND c.kind = 'cls' AND c.name = :class AND m.kind = 'mth' ORDER BY m.start_line

-- files per top-level folder with total size
SELECT top_dir, count(*) AS files, sum(size_bytes) AS bytes FROM v_files
WHERE source = :source AND type = 'file' GROUP BY top_dir ORDER BY bytes DESC LIMIT 50

-- most recently changed files (mtime is epoch seconds)
SELECT path, datetime(mtime, 'unixepoch') AS changed FROM v_files
WHERE source = :source AND type = 'file' ORDER BY mtime DESC LIMIT 30

-- return types used most often (non-recursive WITH)
WITH t AS (SELECT return_type FROM v_elements WHERE source = :source AND kind = 'mth' AND return_type IS NOT NULL)
SELECT return_type, count(*) AS n FROM t GROUP BY return_type ORDER BY n DESC LIMIT 20
```

For a one-off question that no stored report covers, use the narrow tools (`search_by_element`, `read_outline`, `read_element`, `search_count`) instead of storing a report.
