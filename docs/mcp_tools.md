# MCP tool surface: concepts

How the MCP tools of lynx_index fit together and what they have in common. The tools are served over HTTP (`POST /mcp`).
This page does not list them: every tool with its description and parameters (name, type, required, default) is in the
generated [`docs/mcp_tools_overview.md`](mcp_tools_overview.md); a LaTeX variant of the same list is `docs/mcp_tools_overview.tex`
(`./run.sh mcp-overview-pdf` builds a PDF from it, needs xelatex). The design principles (token economy, ranked paths with
line ranges, drill-down) are in `DESIGN.md` §11.

## How the tools fit together

The tools form three groups that are used in this order:

- **Search** finds where something is: keyword search over chunks (`search`), exact or regex text match on the files
  (`search_regex`), file names (`search_by_filename`), code elements such as classes and methods (`search_by_element`), recently changed
  files (`search_recent`) and counts per source (`search_count`). A hit names a path, a line range and a UID.
- **Read** drills down into a hit: a line range or chunk of a file (`read_file_lines`), one element (`read_element`),
  the outline of a file (`read_outline`) or a folder listing (`list_folder`).
- **Sources, reports and system** give orientation and diagnostics: the indexed sources, the health check, the version, the quick
  reference (`help`) and stored report queries.

Typical flow:

1. `search` with 3-6 keywords (identifiers, API names, domain terms; not paths). `search_count` first when it is unclear which source holds a term.
2. `read_file_lines(uid=C-...)` on a hit's chunk UID to read around it.
3. `read_file_lines(path, start_line, end_line)` for an exact range, or `read_outline` and `read_element` to read a single declaration.
4. `search_by_filename` when the name is known but not the content, `search_regex` for an exact string, `list_folder` to see what sits next to a file.

There is no free SQL tool over MCP (removed in 10.11.0, ticket 3260): the narrow tools answer structure questions, stored reports cover the rest. Free read-only SQL stays a CLI/TUI command.

## Paths and sources

A path is project-prefixed: the first segment is the source name, then the path inside it (`linux/fs/open.c`). Parameters named
`source` accept one source, a comma list or a JSON array; an unknown source is an error that lists the available ones.
Line numbers are 1-based. A range for a code element runs from its doc comment (if any) to its last line, so reading
it shows the comment too.

## UIDs: file and chunk ids

Tools print and accept **UIDs**, short readable ids with a check character that detects typos, instead of bare numbers.

- Shape: `F-<payload><check>` for a file or folder, `C-<payload><check>` for a chunk, e.g. `F-1A2B3`. The payload is the numeric
  id as shortest big-endian bytes in Crockford Base32 plus one Luhn mod 32 check character (class `Uid`). Output is upper case.
  Input accepts lower case, the lookalikes `I` `L` `O`, `-` and blanks inside the payload, and any case of the prefix.
  Elements have no UID.
- Tools print only the UID, never the number. Search and file-listing results carry a UID column (a chunk UID for chunk
  hits, with the file UID of the hit beside it; a file UID otherwise), file and element reads print a `uid:` header line.
  reports keep plain numbers.
- A tool parameter `uid` takes a UID instead of `path` (give one of the two). `read_file_lines` takes both kinds: `C-` gives
  the chunk with context, `F-` the whole file. `read_outline`, `read_element` and `list_folder` work on files and
  folders: a `C-` UID is replaced by its file and the first output line says so (`Hint: C-... is a chunk; showing its file F-...`).
- Rejected: wrong check character, invalid character, empty payload, too large, unknown prefix (`invalid UID (probable typo) ...`).
  A valid UID without a row answers `Unknown chunk UID ...` with the hint to search again.
- Stability: ids are never reused, so a UID never returns another file's data. A file UID is stable across edits. A chunk UID
  follows the chunk rows of its file: after an edit and refresh it can show moved text of the same file or be unknown. A UID is
  valid only for the database it was printed from. Search again after a refresh.

## Output conventions

Results are compact plain text made for agents, not JSON:

- Tables have a header row; columns are separated by ` | `. Hits are ranked (keyword search) or in index order (name and
  element lookups); the output says which.
- A footer reports the count and whether a limit was hit (`(N rows; limit L hit, ...)`). A cut result ends with a line that
  says how to get the rest (`Truncated at E of T lines. Use ... start_line=E+1 for more.`).
- `Next:` and `Hint:` lines name the follow-up call with its public tool name. A weak or empty search adds the counts without
  the filters so the agent can widen the query.
- File reads print `path:`, `uid:` and `lines: S-E of T` header lines and numbered source lines. Text is read from disk, so it
  can be stale after an edit that was not refreshed yet.
- A file skipped at indexing time (binary, or over `max_file_kb`) is still found by name, marked `[skipped: BINARY]` or
  `[skipped: TOO_LARGE]`; its content is not searchable and reads answer `file not indexed: <reason>`.

## Limits

Every list-like tool has a default `limit` and a hard cap (stated in its parameter description in the overview); reads have a
`max_lines`. Queries on the database run on a second read-only connection bounded by `database.query_timeout_seconds`
(default 5 s); `search_regex` is bounded over MCP by `mcp_http.grep_max_seconds` (default 60 s, 0 = unbounded) and returns the
matches found so far with a notice. Cells of report results are cut at 200 characters. Long names are cut at 120
characters.

## Errors and unknown arguments

- A failing call returns `isError` with a one-line message that names the problem and the valid choices (unknown source,
  invalid UID, folder where a file is needed, no element of that name, ...).
- An argument the tool's schema does not declare is ignored; the result starts with one line
  `Note: ignored unknown argument 'x' (valid: ...)`, the call still runs and `isError` is unchanged. On the CLI the same mistake
  is an error with exit code 1.
- A command may declare aliases: `tools/list` shows only the canonical name, `tools/call` also accepts an alias.

## Read-only by design

Every exposed tool is a `lane(read)` command; nothing that writes SQLite or Meilisearch is an MCP tool (`CommandLaneTest`
enforces this). The one owner-approved exception are the report tools that store and remove an agent's own reports: they write
only the `reports` table, and the stored SQL is validated by `ReportSql` (views `v_files` and `v_elements` only; a report cannot
write or read other tables).

Operator work stays at the prompt or CLI: adding, changing, refreshing and removing sources, indexing and index maintenance,
auto-refresh scheduling, configuration, evaluation. The overview names these CLI-only commands at the end of each group.

## How the tool set is generated

- A command is an MCP tool when its block in `commands/groups/*.def` contains `mcp_tool(true)`; a commented-out marker,
  `mcp_tool(false)` or no marker means CLI-only. Tool name, description, parameters and aliases come from the same block.
- `./run.sh generate` turns the `.def` files into the registry `src/lynxindex/McpToolRegistrar.java` (JSON schemas and dispatch;
  never edit it), the command classes, the public-name constants and the two overview files `docs/mcp_tools_overview.md` and
  `docs/mcp_tools_overview.tex` (templates `commands/mcp_tools_overview_md.jtl` and `commands/mcp_tools_overview.jtl`). Group
  order in the overview is the order of `help` and of `tools/list`.
- Tool names in all generated texts are PUBLIC names; doc sources write the internal command name in double braces, which the generator replaces by the public name (see `commands/README.md`).
- Tests: `DocRegistryConsistencyTest` and `DocRegistryGeneratorTest` (overview and tool count against the `.def` files),
  `McpProtocolHandlerTest` (JSON-RPC handler, transport independent) and `LynxIndexHttpMcpServerTest` (HTTP).

## For agents

- Start with the `lynx-search` skill (`skills/lynx-search/SKILL.md`): `help(skill=true)` returns it, and the server also
  publishes it through the MCP Skills extension (`skills/list`, `skills/get`, `resources/read`; details in `docs/mcp_skills.md`).
- `help` without arguments is the compact quick reference; `help(reports=true)` returns the guide for writing reports (`docs/reports.md`); `help(topic="problems")` (also `limits`, `exact-text`, `structure`, `results`, `uids`, `migration`) returns the details the skill leaves out (`docs/help_topics.md`).
- How to add an MCP server to a CLI/REPL application (generic guide): `docs/adding-mcp-to-cli-repl.md`.
