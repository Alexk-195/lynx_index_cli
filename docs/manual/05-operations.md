# 05 Operations and troubleshooting

**What you learn here:** how to keep a running server fresh and healthy (auto-refresh, load limits, logging, index size), how to back up and
rebuild an index, what a new version means for your data, and what to do when something does not work. Details live in the topic documents
linked in each section; this chapter only tells you what to do.

## Daily health check

Run `status` first. It prints environment checks (PASS, WARN or FAIL), the database, the sources, the Meilisearch sync and the auto-refresh rows:

```bash
./run.sh run --config /path/to/my-project.json status
./run.sh run --config /path/to/my-project.json status --auto-refresh   # one line per auto-refresh row
./run.sh run --config /path/to/my-project.json index_verify                  # SQLite and Meilisearch counts agree?
```

`status --json` prints the same facts as one JSON object on a single line (version, database and schema, checks, Meilisearch sync, element rows, auto-refresh; `--details` and `--tables` add their parts) for scripts; the exit code is the same, and the text output without `--json` does not change.
For a running MCP server, `GET /health` answers with 200 or 503 without the TUI (chapter 04, "Health endpoint").

"Indexed" means: after the Meilisearch queue is drained, each source has the same number of chunks in Meilisearch as in SQLite.
A search that returns hits does not prove it. `index_verify --source <name>` checks one source, `--fix` re-pushes only the sources that differ.
Meilisearch commits a bulk load at the end, so its count can stay flat mid-flight and then jump: do not judge a running push.

## Auto-refresh (keep sources fresh)

The server updates sources in the background when you start it with `--auto-refresh` (see [chapter 01](01-install-and-start.md)).
Without that flag nothing runs, and adding a row does not start the scheduler or update anything at once.

- Each row names a source (optionally a folder inside it) and a schedule: `--interval <seconds>` (at least 60) or `--cron "<expression>"`, never both.
  Cron uses 5 fields in the server's local time zone; quote the expression in the shell, for example `--cron "0 1/6 * * *"`.
- Manage rows with the CLI-only commands `auto_refresh_add`, `auto_refresh_list`, `auto_refresh_set` (change schedule, enable or disable),
  `auto_refresh_remove` and `auto_refresh_trigger` (run a row on the next scheduler tick).
- Read the result in `auto_refresh_list` or `status --auto-refresh`: `last_status` is `ok`, `ok (unchanged)`, `folder_missing` or `error: <message>`.
- Git sources are pulled with `git pull --ff-only` (never asks for credentials) and updated only when HEAD changed; a failed pull still updates
  from the local files and reads `ok (git pull failed: <message>)`.
- Slots missed while the scheduler was off collapse into one run.

Reference: [auto refresh](../auto_refresh.md).

## Load: runtime gate and request scheduler

One process runs the TUI, the CLI commands, auto-refresh and the HTTP MCP server on one SQLite connection. You normally do not tune anything, but
it helps to know the rules:

- Searches (reads) have priority. An MCP call waits for at most one short write step of a running update, never for a whole update.
- Updates are done file by file. If a refresh is interrupted or cancelled, every file is fully old or fully new, and the next `refresh` finishes the rest.
- Requests queue by origin: MCP before the prompt before auto-refresh. When more than `mcp_http_max_pending_requests` (default 16, 0 = unlimited)
  requests are queued or running, the MCP server answers `server busy, retry later` (JSON-RPC error -32000, HTTP 503).
- Only one write command runs at a time; commands that write are not exposed over MCP.
- A refresh uses `refresh_parallel` (default 2) extra parse-worker JVMs, about 250 to 275 MB of RAM each while it runs; set it to `0` on a small machine ([indexing sources](02-indexing-sources.md)).
- Warnings in the log tell you about contention: a write waited longer than `db_gate_writer_wait_warn_ms` (default 5000) for readers, or held the
  database longer than `db_gate_write_hold_warn_ms` (default 2000). Set a value to 0 to switch its warning off.
- A running `refresh`, `refresh_all`, `source_add`, `index_verify`, `search_regex` search or `eval` can be cancelled; other commands (for example `index_push`
  and `source_remove`) always run to their end.

References: [runtime gate](../runtime_gate.md), [runtime scheduler](../runtime_scheduler.md).

## Logging

Records go to stderr and to a rotating file, by default `lynx_index.log` next to the database file (older files are `lynx_index.0.log`, `lynx_index.1.log`, ...).
If the file cannot be opened you get a warning on stderr and the program continues with console output only. Settings in the configuration file:

| Key | Default | Meaning |
|---|---|---|
| `log_enabled` | `True` | `False` switches off the file (stderr is unaffected) |
| `log_file` | `lynx_index.log` | path; a relative path is resolved against the directory of the database file |
| `log_level` | `INFO` | `SEVERE`, `WARNING`, `INFO`, `CONFIG`, `FINE`, `FINER`, `FINEST` or `OFF` |
| `log_max_bytes` | `5000000` | size of one log file before it rotates |
| `log_max_files` | `5` | number of rotated files kept |

`SEVERE` means an operation failed, `WARNING` a degraded mode or fallback, `INFO` lifecycle events and one line per external call, `FINE` detail.
Look for `SEVERE` and `WARNING` lines first when something fails. Fatal start errors are also printed on stderr, even when the file is disabled.
How developers add log lines is described in [developer manual, chapter 04](../developer/04-data-layer-and-logging.md#logging).

## Configuration check

At start-up every value of the configuration file is checked against its type (whole number, range, True/False, one of a fixed list). A value that does not fit is **not** fatal: the server uses the built-in default for that key and logs one warning naming the key, the value and the default it uses. A key that is not part of the configuration (for example a typo) is reported once when the file is read and ignored; keys of removed features (`question_search_*`) are ignored with their own single warning.
`status` shows the result in a "Config" line (all valid, or the list of problems; a problem is a warning and does not change the exit code); `status --json true` has the same facts in the `config` object (`ok`, `keys`, `issues` with key, value, problem and fallback). The file format is unchanged: every value is a string; a bare number or true/false is accepted too.

## Configuration file permissions

The configuration file holds the MCP bearer token, so every write of it (first start, `write_config`, `index_init`) sets the mode `rw-------` (best effort, skipped on file systems without POSIX permissions); the token is never printed by status, logs or errors.

The Meilisearch master key is a second secret kept in the same file (`meili_master_key`). The sample value `aSampleMasterKey123456` is for a loopback-only
scratch instance and must not protect a reachable Meilisearch; to rotate a real key restart Meilisearch with the new `--master-key` and update
`meili_master_key` (or `MEILI_MASTER_KEY`); the index data stays valid. See [chapter 01](01-install-and-start.md#the-meilisearch-master-key-and-the-sample-key).

## Index size and disk

SQLite is small and holds no chunk text (only byte ranges); the text lives in Meilisearch documents and in your files. After a bulk load the
Meilisearch file is larger than the space it uses.

- `index_push` of all sources and large updates shrink the file automatically; for an index loaded earlier run `index_compact` once (CLI only,
  needs free disk of about one index, search results do not change). `status` shows the file size and the used size.
- Most of the size is Meilisearch's word-proximity database, the stored documents and the facet data. Measured size levers and their cost in search
  quality are in [index size](../index_size.md); change the Meilisearch settings only after reading it.
- If the Meilisearch task wait (`meili_task_timeout_minutes`, default 240) is too short for a very large index, raise it.

## Backup and rebuild from SQLite

SQLite (the file named by `database_name`) is the source of truth; Meilisearch is a derived index that can be rebuilt at any time
([schema](../schema.md)). The sidecar grep index next to the database (`<database_name>.grepidx/`) is derived too.

- **Back up:** stop the server and copy the SQLite database file (also the `-wal` and `-shm` files next to it if they exist; the database runs in WAL mode). Also copy the configuration file. The
  Meilisearch data directory is optional, it can be rebuilt.
- **Rebuild a lost or broken Meilisearch index:** start Meilisearch, then run `index_push` (all sources) or `index_push --source <name>`. It creates and
  configures the index, pushes every chunk from SQLite and removes documents that no longer exist. It does not read your files again. Afterwards
  run `index_verify`.
- **Rebuild only what differs:** `index_verify --fix`.
- **Changed files on disk:** `refresh --source <name>` (see [chapter 02](02-indexing-sources.md)); `refresh` without a working Meilisearch key skips
  the push, run `index_push` after you fixed the key.
- **Grep index:** `index_regex status` and `index_regex verify --fix` inspect and repair it; it is derived and rebuilt by `refresh`.

## Upgrading to a new version

The version is `MAJOR.MINOR.PATCH` (shown by `version`):

| Part | Changes when | What it means for you |
|---|---|---|
| MAJOR | the database schema changes | the database is migrated by itself on the next start; take a copy of it first |
| MINOR | behaviour visible to users changes (tools, parameters, output format, search results) | read what changed; the agent skill text may be outdated, reload it |
| PATCH | refactoring, docs, tests, build and internal fixes | nothing to do |

To upgrade: stop the server, copy the database, unpack or build the new package ([chapter 01](01-install-and-start.md)), start it with the same
configuration file and run `status` (it reports the schema version) and `index_verify`. Migrations are idempotent. The schema reference
([schema](../schema.md)) lists the migrations and, for the larger ones, their time and free-disk needs. A MAJOR upgrade that adds a derived
structure (for example the grep index) fills it with the next `refresh`.

## Troubleshooting

| Symptom | Cause and action |
|---|---|
| `status` shows FAIL or WARN in the environment checks | Fix the item it names first, then run `status` again. |
| Search finds nothing for a source that was just added | The Meilisearch queue may still be draining, or the push failed. Run `index_verify --source <name>`; use `--fix` to re-push. |
| Counts differ between SQLite and Meilisearch | `index_verify --fix`, or `index_push --source <name>`. Wait until the queue is drained before you compare. |
| Meilisearch was wiped, moved or is a new instance | `index_push` (all sources) rebuilds it from SQLite; then `index_verify`. |
| Push is skipped after `refresh` | The Meilisearch key does not authenticate. Fix `meili_master_key` or the `MEILI_MASTER_KEY` variable, then run `index_push`. |
| A warning about a legacy index `lynx_find` | An index of the old name exists but the default `lynx_index` is missing. Set `meili_index_name` to the index you want, or build the new one with `index_push`. |
| MCP clients get `server busy, retry later` | More than `mcp_http_max_pending_requests` requests are queued or running (often during a big update). Retry later or raise the limit. |
| `Database already open in this process` | One process owns the database. Use the running process (TUI or server) instead of starting a second runtime on the same database. |
| Auto-refresh does nothing | The server was not started with `--auto-refresh`, or the row is disabled or not due. Check `auto_refresh_list`; `auto_refresh_trigger` runs it at once. |
| An auto-refresh row says `folder_missing` | The row's `folder` does not exist inside the source path. Fix it with `auto_refresh_set`. |
| A new text is not found by regex search | The grep index reflects the last `refresh`. Run `refresh`, or search with `--index false` to scan the files on disk. |
| Files are missing from search | Folders with a `.do_not_index` marker, version-control folders, binary files and files over `max_file_kb` are not content-indexed (the last two keep a name-only entry marked `skipped`); see [chapter 02](02-indexing-sources.md). |
| A lookup stops with a message naming `database_query_timeout_seconds` | The element lookup hit its time limit (default 5 s); raise that key for very large element tables. |
| The Meilisearch file is much larger than the data | Freed pages after a bulk load. Run `index_compact`. |
| No log file appears | `log_enabled` is `False`, or the file could not be opened (a warning went to stderr). Check `log_file`. |
| The agent skill text seems outdated | Its MAJOR.MINOR.PATCH differs from `version`; reload the skill ([chapter 04](04-mcp-server.md)). |

## Next

Back to the [manual index](README.md). Developers continue with [CONTRIBUTING](../../CONTRIBUTING.md).
