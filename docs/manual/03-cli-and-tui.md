# 03 CLI and TUI

**What you learn here:** the three running modes (TUI, one-shot command, headless server), the TUI keys, how to get help, which commands exist
(by group) and where reports fit in.

## Running: TUI, one-shot commands, headless

One process, one database connection. `./run.sh run` (source tree) or `./lynx-index.sh` (package) with
no command on a terminal opens the full-screen **TUI**; with a command it runs that command once and exits;
without a TTY (pipe, CI, `TERM=dumb`, `LYNX_INDEX_PLAIN=1`, terminal smaller than 40x10) it uses the plain line prompt (one command per input line, no line editing).

```bash
./run.sh run --config my-project.json                 # TUI (HTTP MCP is on iff mcp_http_enabled=True, port in the status bar)
./run.sh run --config my-project.json --auto-refresh  # + background auto-refresh scheduler
./run.sh run --config my-project.json search "query"  # one-shot command
./run.sh run --no-tui                                 # force the plain line prompt
./run.sh run --headless --config my-project.json      # HTTP MCP server only, no TUI (servers, tmux)
```

HTTP MCP settings are the usual `mcp_http_*` config keys (see [chapter 01](01-install-and-start.md)).

## TUI keys

| Key | Action |
|-----|--------|
| `F1` / `Alt+1` | Help (opens on the command under the cursor; the overview lists the commands grouped like `help`) |
| `F2` / `Alt+2` | Search (default view: output pane, prompt at the bottom) |
| `F3` / `Alt+3` | Sources |
| `F4` / `Alt+4` | MCP log (live tool calls) |
| `F5` / `Alt+5` | Tasks (scheduler lanes, auto-refresh) |
| `F10` / `Alt+0` | Exit (always asks first: `Enter` or `y` confirms, `Esc` or `n` cancels) |
| `Tab` | Command completion and help card in the prompt |
| `Up` / `Down`, `PgUp` / `PgDn`, mouse wheel | History / scroll |
| `Ctrl+C` | Cancel the running request; a second `Ctrl+C` or `Ctrl+D` on an empty prompt asks to exit |
| `Esc` | Close a popup; double `Esc` clears the input line |

The top bar shows the views and, right-aligned, the version and `F10 Exit` (narrow terminals drop the version, then the word `Exit`, then tabs); the bottom row is the status bar. `F9`/`Alt+9` is reserved for a menu (not shown in the bar). Bindings can be overridden in the config (`tui_keys`). Mouse capture
breaks terminal text selection: use `/mouse off` or Shift+drag.

## Getting help

- In the TUI press `F1` (or `Alt+1`): the help view opens on the command under the cursor, the overview lists all commands grouped as below.
- In the prompt or as a one-shot command: `help` prints the quick reference; `help <command>` shows the parameters of one command
  (the table below deliberately does not list flags). `Tab` completes a command and shows its help card.
- From the shell: `./run.sh run --config my-project.json help`.

## Command overview by group

The commands are defined in `commands/groups/*.def`; the groups below are the same as in `help`. Each command takes `--name value`
parameters; a first positional argument is allowed where `help <command>` shows one.

### Search

| Command | Purpose |
|---|---|
| `search` | Full-text search with ranked hits (chunk UID, file UID, path, lines, enclosing element). |
| `search_by_filename` | Filename search (substring or wildcards). |
| `search_by_element` | Find a class, function or method by name. |
| `search_regex` | Exact or regex text search over file content. |
| `search_recent` | Recently modified files, newest first. |
| `search_count` | Count matches by source, type and extension. |

### Read

| Command | Purpose |
|---|---|
| `read_file_lines` | Numbered lines of a file or of a hit by path or UID. |
| `read_outline` | Structural table of contents of one file. |
| `read_element` | Source text of one element by name. |
| `list_folder` | Walk the folder and file graph. |
| `read_duplicates` | Groups of identical files. |

### Sources

| Command | Purpose |
|---|---|
| `source_add` | Index a directory as a new source. |
| `source_add_git` | Clone a git repository, register it and index it. |
| `source_remove` | Delete a source with all its data. |
| `source_set` | Change name, path, size limit, description or `.h` language. |
| `source_list` | List sources (`--detailed` for details). |
| `refresh` | Update a source: new, changed and deleted files. |
| `refresh_all` | Update every source. |

### Index

| Command | Purpose |
|---|---|
| `index_file` | Ingest a single file. |
| `index_push` | Push the SQLite chunks to Meilisearch again. |
| `index_compact` | Shrink the Meilisearch files after bulk loads. |
| `index_regex` | Administer the grep trigram index (CLI only). |
| `index_remove` | Remove one file from the index. |
| `index_verify` | Compare Meilisearch and SQLite counts per source. |
| `index_init` | Bootstrap: create the index, check the database, optionally write a config. |

These are described in [chapter 02](02-indexing-sources.md).

### Auto-refresh

| Command | Purpose |
|---|---|
| `auto_refresh_add` | Add a schedule row for a source or one of its folders. |
| `auto_refresh_list` | List schedule rows with last run and due time. |
| `auto_refresh_remove` | Remove a schedule row. |
| `auto_refresh_trigger` | Run a row on the next scheduler tick. |
| `auto_refresh_set` | Change interval, cron, folder, enabled flag or update type. |

### Reports

| Command | Purpose |
|---|---|
| `report_add` | Store a named SELECT report over the index views. |
| `report_list` | List stored reports (`--sql true` shows the SQL). |
| `report_run` | Run a report by id or name and print a table. |
| `report_remove` | Delete a report. |
| `report_add_examples` | Install the built-in example reports. |

Reports are read-only SQL over the views `v_files` and `v_elements`, with declared `:parameters`. How to write them, the views and the
built-in examples: [Reports](../reports.md). `db_query` runs a one-off SELECT without storing it.

### System

| Command | Purpose |
|---|---|
| `version` | Print the application version. |
| `help` | Quick reference and per-command help. |
| `status` | Health check: environment, database, sources, Meilisearch sync, auto-refresh. |
| `set_mode` | Switch the output mode of the session (default or plain). |
| `write_config` | Export the current configuration to a JSON file. |
| `db_query` | Read-only SQL over the index database. |
| `eval` | Retrieval eval harness against the golden set. |

## Next

- [04 MCP server](04-mcp-server.md): the same read commands as MCP tools for agents.
- [02 Indexing sources](02-indexing-sources.md) and [01 Install and start](01-install-and-start.md).
- [Reports](../reports.md), [manual index](README.md).
