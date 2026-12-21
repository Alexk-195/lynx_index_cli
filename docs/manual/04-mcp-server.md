# 04 MCP server

What you learn here: which MCP tools the server offers and how they are grouped, how to register the running HTTP server with Claude Code or another
client, and how to check end to end that an agent can use it. Start the server first ([chapter 01](01-install-and-start.md)) and index a source
([chapter 02](02-indexing-sources.md)).

lynx_index exposes its read-side tools over the [Model Context Protocol](https://modelcontextprotocol.io/) (JSON-RPC 2.0) over **HTTP** (`POST /mcp`). One long-running process owns the database and serves every agent.

## Tools

The 18 MCP tools below are exposed over HTTP. **MCP is read-only** with one exception (stored reports, ticket 2820):
every tool is a read-lane command except `report_add` and `report_remove`, which write only the `reports` table
and accept only validated SELECTs over the views `v_files` / `v_elements`; anything else that writes SQLite or Meilisearch (`index_file`, `source_add`,
`refresh`, `index_push`, `source_remove`, `index_init`, ...)
stay at the prompt/CLI. Tools are listed per command group (as in `help`; defined in
`commands/groups/*.def`), alphabetical within a group. Full generated list with all parameters: [`docs/mcp_tools_overview.md`](../mcp_tools_overview.md); concepts: [`docs/mcp_tools.md`](../mcp_tools.md).

### Search

| Tool | Description |
|------|-------------|
| `search_count(query, source?, type?, ext?)` | Matches per source, content type and extension, no snippets: orientation before `search`, most useful without `source` |
| `search_by_filename(name, source?, limit?, count?, detailed?)` | Filename search via SQLite FTS5 trigram: substring, or `*`/`?` wildcards (`Kconfig*`, `??.h`; whole filename, whole path if it contains `/`); unknown `source` is an error; returns UID (file UID `F-...`), FILENAME and PATH (`detailed=true` adds SIZE and HASH columns, `count=true` counts per source) |
| `search_by_element(name, kind?, source?, members?, limit?)` | Find where a class, function, method or field is defined by simple (`sqlFor`), partial (`HitElements.sqlFor`) or qualified name (`.` and `::` equivalent, `*` wildcard, case-sensitive); `kind` codes or `type`/`callable`/`field`; one line `path:FROM-TO kind name` per match (FROM includes the doc comment), then `read_file_lines(path, start_line=FROM, end_line=TO)`; `members=true` lists a type's members, also Go/Rust methods in other files |
| `search_regex(pattern, source?, fixed?, ignore_case?, ext?, limit?, non_utf8?, count?, index?, profile?)` | Exact, regex or case-sensitive match over file content (`fixed=true` for literals); fast through the trigram index for a literal of 3+ bytes, `index=false` scans every file on disk (index reflects the last refresh); `UID | PATH | LINE | MATCH` rows (file UID `F-...` first, as in `search_by_filename`); no profiling block unless `profile=true`; bounded by `mcp_http.grep_max_seconds` |
| `search_recent(source?, limit?)` | List recently modified indexed files, newest first, with file UID, mtime and size |
| `search(query, source?, type?, ext?, date_after?, date_before?, sort?, limit?, max_chunks?, collapse?, include_files?, exclude_files?, case_sensitive_files?)` | Keyword search in Meilisearch — ranked, token-economical hits (column `UID` = chunk UID `C-...`, input of `read_file_lines`; column `FILE_UID` = the file's UID `F-...`); `type` filters domain (code\|docs\|book\|example); `collapse` defaults to true (one hit per file, `limit` counts files, collapsed from the top `max_chunks`=100 chunks; each hit shows `matched_chunks`, the file's chunk count within that window; when more files are in the window than `limit` shows, the result line reads `20 of 34 files` (exact) or `20 of >=34 files` (window full: at least); hits in parsed code files also name the enclosing element in an `IN` column, e.g. `mth com.acme.Uploader.send(File)`); `include_files`/`exclude_files` scope results by file-name glob (`case_sensitive_files` for case-sensitive globs) |

### UIDs

Tools print and accept short readable ids with a typo-detecting check character: `F-1A2B3` for a file or folder, `C-4D5E6`
for a chunk (`search` prints chunk UIDs plus the file UID in `FILE_UID`, `search_by_filename`, `search_recent` and `list_folder` file UIDs). Pass them as `uid` to
`read_file_lines`, `read_element`, `read_outline` or `list_folder` (`read_file_lines` needs the prefix; the others also accept a plain
file number). A UID is valid only for the database it was printed from; after a refresh search again. Details: [`docs/mcp_tools.md`](../mcp_tools.md).

### Read

| Tool | Description |
|------|-------------|
| `list_folder(path?, source?, uid?, depth?)` | Folder/file graph navigation; each entry shows its UID (`F-...`) |
| `read_file_lines(path?, uid?, start_line?, end_line?, max_lines?, context_lines?, print_line_numbers?)` | Numbered lines by path or UID: a chunk UID (`C-...`) gives the hit plus context, a file path or `F-` UID the whole file (up to `max_lines`, default 500) or a line range (`start_line` alone: 21 lines); a folder shows its listing; plain numbers are rejected |
| `read_element(name, path?, uid?, kind?, source?, max_lines?, print_line_numbers?)` | Source of one class, function or method by name, doc comment included, with line numbers, in one call, after the header line `path:FROM-TO kind name` and a line `uid: F-...` (several matches: the candidates are listed under their file UID, repeat with `path`); `max_lines` default 150, `print_line_numbers` default true |
| `read_outline(path?, uid?, depth?, kind?, doc?, limit?)` | Structure of one indexed file as an indented tree after the header lines `path:` and `uid: F-...`, one line `kind name  START-END` per class, method, field or heading; `depth` limits the levels, `kind` codes or `type`/`callable`/`field`, `doc=true` adds the first doc line; then `read_file_lines(path, start_line=START, end_line=END)` |

### Sources

| Tool | Description |
|------|-------------|
| `source_list(detailed?)` | List all indexed sources with name and description (SQLite only); `detailed=true` adds path, revision, recursive flag, size limit and .h language |

### System

| Tool | Description |
|------|-------------|
| `help(skill?, reports?, topic?)` | Quick-reference: tools, path format, search→read_file_lines workflow, source rules, valid sort fields; `skill=true` returns the lynx-search agent skill, `reports=true` the report-writing guide, `topic=<name>` one help topic (the skill details: problems, limits, exact-text, structure, results, uids, migration; source `docs/help_topics.md`) |
| `status(source?, details?, tables?, exact?)` | Single health/diagnostics tool: PASS/WARN/FAIL checks with fix hints, database + schema, per-source SQLite-vs-Meilisearch sync, auto-refresh state; `details` adds node types/index states, `tables` adds table row counts (capped; `exact` for real counts). Replaces the former `doctor`, `db_info`, `db_stats` |
| `version()` | Print the application version |

### Reports

| Tool | Description |
|------|-------------|
| `report_add(name, description, sql, params?)` | Store a named report: one SELECT over the views `v_files` / `v_elements` (nothing else is readable), validated at once; values as `:name` parameters declared in `params` (write tool, exclusive lane) |
| `report_list(sql?)` | List stored reports: id, name, description, params |
| `report_run(report, params?, limit?)` | Run a stored report by id or name as a text table (200 rows default, cap 1000, 5 s); `params` JSON object |
| `report_remove(report)` | Delete a stored report (to replace a faulty one) |

## Agent skill over MCP (Skills extension)

Since 7.1.0 the server also publishes the `lynx-search` agent skill through the MCP Skills extension
(`io.modelcontextprotocol/skills`): `skills/list`, `skills/get` and `resources/read` serve
`skill://lynx-search/SKILL.md` and its supporting file `skill://lynx-search/references/reports.md` with SHA-256 digests.
Hosts that implement the extension load the skill directly; old clients see the same `initialize` result as before
(the extension is only declared to clients that opt in or speak protocol `2026-07-28`). The manual copy via
`help(skill=true)` stays the fallback. Details, protocol versions and host support: [`docs/mcp_skills.md`](../mcp_skills.md);
check a running server with `scripts/mcp_skills_check.py [URL]`.

## Migrating from the STDIO server (removed in 2.6.0)

The STDIO transport (`LynxIndexMcpServer`, `lynx-index-mcp.sh` of the package, `./run.sh run-mcp`) was
removed in 2.6.0 (ticket 1981). MCP is HTTP only now:

1. Start the HTTP server once (see [Starting the HTTP server](01-install-and-start.md); `scripts/idx.sh --headless --auto-refresh` does
   this for the standard config).
2. Replace a `"type": "stdio"` / `"command": ".../lynx-index-mcp.sh"` client entry with
   `"type": "http", "url": "http://127.0.0.1:8765/mcp"` (see [Registering with Claude Code](#registering-the-http-server-with-claude-code)). `MEILI_MASTER_KEY` now goes to the server process, not the client entry.
3. A client that can only spawn a STDIO subprocess needs a generic STDIO-to-HTTP bridge, e.g.
   `npx mcp-remote http://127.0.0.1:8765/mcp`. For remote or HTTPS access put
   a TLS-terminating reverse proxy with authentication in front of the server (an optional OAuth proxy is not part of this repository).

Quick check without a client:

```bash
curl -s -X POST http://127.0.0.1:8765/mcp -H 'Content-Type: application/json' \
  -d '{"jsonrpc":"2.0","id":1,"method":"tools/list"}'
```

## Manual verification checklist

After registration, confirm end-to-end with one agent session:

- [ ] `tools/list` returns all 18 tools
- [ ] `help()` returns the quick-reference (tools, workflow, path format)
- [ ] `search("kmalloc slab allocator", source="linux")` returns results with path + line range
- [ ] `read_file_lines(uid=<UID from above>)` returns surrounding code lines
- [ ] `list_folder(source="linux")` returns a directory tree
- [ ] `search_by_filename("spinlock.h", source="linux")` returns the header path
- [ ] `source_list()` lists indexed sources (and `source_list(detailed=true)` adds path, revision, recursive flag, size limit and .h language)

## HTTP status codes and limits

The server answers `POST /mcp` and `GET /health` (next section). Besides the normal `200`/`202` replies a client can see:

| Status | When |
|--------|------|
| `400` / `404` | A modern-protocol request with a header mismatch or an unsupported version / an unknown method |
| `401` | `mcp_http_auth_token` is set and the `Authorization: Bearer <token>` header is missing or wrong (the token is compared in constant time) |
| `403` | The request carries an `Origin` header whose host is neither loopback (`localhost`, `127.x.x.x`, `::1`) nor `mcp_http_bind_address` (protection against DNS rebinding from a web page). Requests without `Origin` (command-line clients, agents) are allowed |
| `405` / `415` | Another method than `POST` / a `Content-Type` other than `application/json` |
| `413` | The body is larger than `mcp_http_max_body_bytes` (default 1 MB, `0` = unlimited); answered with a JSON-RPC error, rejected from the `Content-Length` header or while reading when the body is chunked |
| `503` | More than `mcp_http_max_pending_requests` tool calls are queued or running (JSON-RPC error `-32000`, `server busy, retry later`) |

The threads that serve connections come from a bounded pool: `mcp_http_max_pending_requests` (64 when the limit is `0`) plus four threads for requests
that run no tool, with a queue of the same size as the limit.

## Health endpoint: GET /health

`GET /health` tells a script, the Tester or an operator without the TUI whether the server is up. It is a plain HTTP endpoint, not an MCP tool: it is not in `tools/list` and an agent never sees it.

```bash
curl -s -i http://127.0.0.1:8765/health
```

```json
{
  "state": "ok",
  "app_version": "10.15.4",
  "schema_version": 23,
  "uptime_seconds": 412,
  "meilisearch": { "reachable": true, "cache_ttl_ms": 5000 },
  "scheduler": { "running": 0, "pending": 0, "shed": 0 },
  "gate": { "active_readers": 0, "waiting_readers": 0, "writer_active": false, "waiting_writers": 0 }
}
```

- **HTTP status:** `200` when Meilisearch is reachable (`"state":"ok"`), `503` when it is not (`"state":"degraded"`, same body). `405` for a method other than `GET`, `403` for a foreign `Origin` (same rule as `/mcp`).
- **Token rule:** when `mcp_http_bind_address` is a loopback address (`127.x.x.x`, `::1`, `localhost`) no token is needed, even if `mcp_http_auth_token` is set. With any other bind address `/health` needs the same `Authorization: Bearer <token>` header as `/mcp` (`401` otherwise).
- **Fields:** `schema_version` is the database schema this build expects; `uptime_seconds` counts from the start of the HTTP server; `scheduler` counts the MCP requests running and queued right now and `shed` the tool calls answered with `503` since the server started; `gate` is the state of the database gate (readers, writer).
- **Meilisearch probe:** one request with a 1 s time limit, its result reused for 5 seconds. It runs on the connection's own thread, never in the request scheduler, so a slow or dead Meilisearch cannot hold up tool calls; at most one probe runs at a time and a second `/health` call waits for it (about 1 s at most). The endpoint reads no database content, so it answers while a refresh is writing.

For the same facts plus the environment checks and source sync from the command line, run `status --json` (chapter 05).

## Registering the HTTP server with Claude Code

Add to `.claude/settings.json` in your project:

```json
{
  "mcpServers": {
    "lynx_index": {
      "type": "http",
      "url": "http://127.0.0.1:8765/mcp"
    }
  }
}
```

Or register it with any HTTP MCP client by pointing it at `http://<host>:<port>/mcp`.

## Next

- [05 Operations](05-operations.md): keep the server running day to day.
- Generated tool list with all parameters: [`docs/mcp_tools_overview.md`](../mcp_tools_overview.md); concepts: [`docs/mcp_tools.md`](../mcp_tools.md).
- [03 CLI and TUI](03-cli-and-tui.md), [manual index](README.md).
