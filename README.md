# Lynx Index

Code indexing and search for agents with built-in **MCP interface**. 

- **Backend:** Meilisearch (content search only — no embeddings).
- **Source of truth:** SQLite sidecar (structure graph, chunk boundaries,
  non-file content); Meilisearch is a rebuildable derived index.
- **Filename search:** SQLite FTS5 (trigram).

The full design and all locked decisions live in **[`DESIGN.md`](DESIGN.md)**: read its **§0 "Orientation"** first.

Status: **working.** The full pipeline is implemented: byte chunker, SQLite
source of truth, Meilisearch index; read-only MCP tools over HTTP;
multi-source corpora with per-source scoping (`source` filter, `source IN [...]`,
`source_list`); incremental `refresh` with CRC32 content-change detection
(unchanged files are not re-chunked); and a retrieval-eval harness (`eval`).

![The lynx_index TUI: a search over the indexed agent sources, with the result table and the per-extension match summary](docs/lynx_index.jpg)

## Quick start (5 minutes)

Needs Java 24 or newer and a running Meilisearch (default `http://localhost:7700`; set `MEILI_MASTER_KEY` if it uses authentication).
To skip the build, take `lynx-index-dist.tar.gz` from the [Releases page](https://github.com/Alexk-195/lynx_index_cli/releases) and
follow its `INSTALL.md` (launcher `lynx-index.sh` instead of `./run.sh run`).

```bash
# 1. Build the distribution package (dist/ with lynx-index.jar and the launcher)
./run.sh package

# 2. Write a starter config and prepare the database and the Meilisearch index
./run.sh run index_init --config_out my-project.json

# 3. Index one source (a directory or git repository)
./run.sh run --config my-project.json source_add /path/to/repo --source myrepo --description "Main application code"

# 4. Search it from the command line
./run.sh run --config my-project.json search "your query" --source myrepo

# 5. Start the MCP server over HTTP (POST /mcp on 127.0.0.1:8765, no TUI)
./run.sh run --headless --config my-project.json
```

Step 5 needs `"mcp_http_enabled": "True"` in the config or the `--headless` flag as shown. Register the running server with an agent
(for example Claude Code) as described in [chapter 4](docs/manual/04-mcp-server.md). Without `--headless`, `./run.sh run` opens the TUI.
Details, the configuration file and troubleshooting are in the manual below.

## Documentation

User manual ([`docs/manual/`](docs/manual/README.md)):

1. [Install and start](docs/manual/01-install-and-start.md): prerequisites, build, package, configuration file, starting the HTTP server, `run.sh`.
2. [Indexing sources](docs/manual/02-indexing-sources.md): add, update, refresh, reindex, shrink, grep index, verify.
3. [CLI and TUI](docs/manual/03-cli-and-tui.md): running modes, TUI keys, command overview, reports.
4. [MCP server](docs/manual/04-mcp-server.md): tools by group, agent skill, registering with Claude Code, migration, verification checklist.
5. [Operations](docs/manual/05-operations.md): auto-refresh, load control, logging, index size, backup and rebuild, troubleshooting.

Developer documentation ([`docs/developer/`](docs/developer/README.md)): [Orientation and conventions](docs/developer/01-orientation-and-conventions.md);
the other chapters follow (build, test and release; commands and doc generation; data layer and logging).

Reference: [`DESIGN.md`](DESIGN.md) (design), [`docs/mcp_tools.md`](docs/mcp_tools.md) (MCP tool concepts),
[`docs/reports.md`](docs/reports.md) (reports), [`CONTRIBUTING.md`](CONTRIBUTING.md) (working on the code).

**Generated docs:** `README.md`, `DESIGN.md`, `skills/lynx-search/SKILL.md`, `docs/reports.md`, `docs/mcp_tools.md` and the user manual `docs/manual/*.md` and the developer manual `docs/developer/*.md` are generated
from the templates `docs/src/<same path>.tmpl`. Edit the template there (command names are placeholders, see the [developer manual, chapter 02](docs/developer/02-commands-and-doc-generation.md)), then run `./run.sh generate`; never edit the output.

## License

lynx_index is source-available under the **Business Source License 1.1** (SPDX `BUSL-1.1`); it is not an OSI open source licence.
The full text is in [`LICENSE`](LICENSE) (licensor: cortexit.de; the licence applies from version 8.2.2 on, earlier versions were
published without a licence). What the Additional Use Grant allows without a commercial licence:

- **Private use** by a natural person for personal, non-commercial purposes, not on behalf of an employer, client or organisation.
- **Evaluation**: use by any person or organisation solely to test whether lynx_index meets their needs, for at most one month (30 days)
  per person or organisation, not in regular business operations.
- Copying, modifying, creating derivative works, redistributing and any **non-production** use are allowed by the BSL itself.

Other production use (commercial use, use in or for an organisation's business operations, offering lynx_index or its functionality to
third parties as a hosted, managed or embedded service) needs a commercial licence. Each version converts to the Apache License 2.0
four years after it was first publicly distributed. For a commercial licence or other questions contact https://cortexit.de.
The libraries the program bundles keep their own licences: [`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md). This summary is not legal advice; the `LICENSE` text governs.
