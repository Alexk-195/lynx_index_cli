# lynx_index user manual

**What you learn here:** what lynx_index is, which chapter to read for which task, and what the recurring terms mean.

## What is lynx_index

lynx_index is a Meilisearch-backed search service for AI agents over code, books and examples. You index directories or git clones
("sources") with the CLI or TUI; the text is cut into chunks, stored in a SQLite sidecar (the source of truth, which also holds the
structure of the code) and in Meilisearch (a rebuildable search index). Agents query it through MCP tools over HTTP (search, read,
outline, list, count, regex and filename search); you operate it with the same commands from the shell.

## Chapters (reading order)

| Chapter | Read it to ... |
|---|---|
| [01 Install and start](01-install-and-start.md) | install Java and Meilisearch, build or unpack the package, write the configuration, start the server, smoke test, `run.sh` |
| [02 Indexing sources](02-indexing-sources.md) | add, update, refresh, reindex, compact, verify and list sources |
| [03 CLI and TUI](03-cli-and-tui.md) | use the TUI, one-shot commands, headless mode, command groups and reports |
| [04 MCP server](04-mcp-server.md) | know the MCP tools, register the server with Claude Code and other clients |
| [05 Operations](05-operations.md) | run it day to day: auto refresh, gate and scheduler, logging, index size, backups, troubleshooting |

New to the project: read 01, 02 and 04 in this order; 03 and 05 when you work with the CLI or run the server permanently.

## Other documents

- [Project README](../../README.md): short landing page and license.
- [Design](../../DESIGN.md): architecture and locked decisions (start with section 0 "Orientation").
- [MCP tool overview](../mcp_tools_overview.md) and [concepts](../mcp_tools.md): the generated tool list and what the tools share.
- [Reports](../reports.md): writing stored SELECT reports over the index.
- Topic documents: [auto refresh](../auto_refresh.md), [runtime gate](../runtime_gate.md), [runtime scheduler](../runtime_scheduler.md),
  [index size](../index_size.md), [schema](../schema.md), [grep index](../grep_index.md), [MCP skills](../mcp_skills.md).
- Developers: [CONTRIBUTING](../../CONTRIBUTING.md) and the [developer manual](../developer/README.md).

## Glossary

| Term | Meaning |
|---|---|
| Source | One indexed directory tree or git clone, named by `--source`; searches can be scoped to one or several sources. |
| Chunk | A byte-bounded piece of a file (or of non-file content) that is stored and searched as one unit; chunk boundaries live in SQLite. |
| UID | The stable identifier of a chunk, file or element that search results return and the read tools accept. |
| Element | A code structure unit (class, method, function) found by the Tree-sitter parser; outlines and `read_element` work on elements. |
| Meili | Meilisearch, the full-text search engine holding the derived content index; it can be rebuilt from SQLite at any time. |
| Sidecar | The SQLite database next to the index: source of truth for chunks, structure graph, filename search (FTS5 trigram), schedules and reports. |
| Refresh | Incremental update of a source: only files whose content changed (CRC32) are re-chunked. |
| Reindex | Rebuilding the Meilisearch index of a source from SQLite, without reading the files again. |
| Grep index | A trigram index that makes regex search over file content fast. |
| Headless | Running the runtime and HTTP MCP server without the TUI. |
