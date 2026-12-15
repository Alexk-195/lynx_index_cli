# Lynx Index - Installation Guide

## Overview
Lynx Index is a fast, offline search backend for code, books, and examples. It exposes search capabilities over an MCP (Model Context Protocol) interface for use with AI coding agents.

## Prerequisites

### System Requirements
- Java Runtime Environment (JRE) 24 or later
- Meilisearch server running (default: `http://localhost:7700`)
- ~1-2 GB of free disk space (varies by indexed corpus size)
- Bash shell

### Dependencies to Install
1. **Java/JRE** - Required to run the JAR
2. **Meilisearch** - The search backend (https://www.meilisearch.com/docs/learn/self_hosted/installation)

## Installation Steps

### 1. Extract the Package
```bash
tar -xzf lynx-index-dist.tar.gz
cd dist
```

### 2. Verify Java Installation
```bash
java -version
```
Ensure you have Java 24 or later (the launcher scripts refuse to start on older versions).

To see which build you have: `java -jar lynx-index.jar version` (second line: git revision and build date) or
`unzip -p lynx-index.jar META-INF/MANIFEST.MF` (`Implementation-Version`, `Build-Revision`, `Build-Date`). The manifest sets
`Enable-Native-Access: ALL-UNNAMED`, so `java -jar lynx-index.jar` starts without the SQLite native-access warning on current JDKs.

The package also contains the native Tree-sitter libraries for its build platform in `external/tree-sitter/<os>-<arch>/`; the launcher scripts pass that directory to the JVM (`LYNX_TREESITTER_DIR` overrides it). On another platform they are missing, element indexing is disabled with one log line, and indexing and search still work. Element parsing runs in a child JVM (`element_parse_mode=process`, default) started from the same jar and library directory, so a native parser crash costs one file and not the server; `element_parse_mode=inprocess` turns that off.

### 3. Set Up Meilisearch (if not already running)

Start Meilisearch:
```bash
# With optional master key authentication
MEILI_MASTER_KEY=your-secure-key meilisearch --db-path ./data.ms
```

Or use an existing Meilisearch instance and ensure:
- It's accessible at `http://localhost:7700` (or your configured host)
- `MEILI_MASTER_KEY` environment variable is set if authentication is enabled

### 4. Create a Configuration File

Create a JSON configuration file (e.g., `myproject.json`):
```json
{
  "database_name": "myproject",
  "meili_index_name": "myproject_search",
  "meili_master_key": "your-master-key-if-needed",
  "mcp_http_enabled": false
}
```

Configuration options:
- `database_name` - SQLite database name for this project
- `meili_index_name` - Meilisearch index name for this project
- `meili_master_key` - Optional; required only if Meilisearch auth is enabled
- `mcp_http_enabled` - Set to `true` to enable HTTP transport (optional)
- `mcp_http_bind_address` - HTTP bind address (default: `127.0.0.1`)
- `mcp_http_port` - HTTP server port (default: `8765`)

### 5. Index Your First Source

Index a repository or directory with the CLI (`java -jar lynx-index.jar`):
```bash
export MEILI_MASTER_KEY=your-master-key
java -jar lynx-index.jar --config myproject.json source_add /path/to/repo --source myrepo
```

Then start the MCP server without a TUI (HTTP), or just open the TUI which serves MCP too:
```bash
./lynx-index.sh --headless --config myproject.json
```

Add `--auto-refresh` to the command to run the background auto-refresh scheduler in
that process (see `auto_refresh_add`/`auto_refresh_list` for managing the schedule, e.g. `auto_refresh_add --source x --interval 3600` or `--cron "0 1/6 * * *"`).

MCP is served over HTTP only (`POST http://<host>:<port>/mcp`). The STDIO launcher
(`lynx-index-mcp.sh`) was removed in 2.6.0; a client entry that still uses `"command": ".../lynx-index-mcp.sh"` must become `"type": "http", "url": "http://127.0.0.1:8765/mcp"`. The former `lynx-index-mcp-http.sh` is now `./lynx-index.sh --headless --config <file>`. A client
that can only spawn a STDIO subprocess needs a generic STDIO-to-HTTP bridge (for example the
`mcp-remote` npm package); for remote or HTTPS access put a TLS-terminating reverse proxy (with authentication) in front of the server; an optional OAuth proxy is not part of this repository.

## Usage

### TUI (default)
`./lynx-index.sh --config myproject.json` (no command, on a terminal) opens the full-screen TUI: output
pane with a prompt at the bottom plus Sources, MCP log, Tasks and Help views. HTTP MCP runs inside it when
`mcp_http_enabled` is `true` in the config (the port is shown in the status bar). Add `--auto-refresh` for the
background refresh scheduler. Other modes:

```bash
./lynx-index.sh --config myproject.json search "query"   # one-shot command
./lynx-index.sh --no-tui --config myproject.json         # plain line prompt
./lynx-index.sh --headless --config myproject.json       # HTTP MCP only, no TUI
```

Without a TTY (pipe, CI, `TERM=dumb`, `LYNX_INDEX_PLAIN=1`) the plain prompt is used automatically.

TUI keys:

| Key | Action |
|-----|--------|
| `F1` / `Alt+1` | Help |
| `F2` / `Alt+2` | Search (default) |
| `F3` / `Alt+3` | Sources |
| `F4` / `Alt+4` | MCP log |
| `F5` / `Alt+5` | Tasks |
| `F10` / `Alt+0` | Exit |
| `Tab` | Command completion and help card |
| `Ctrl+C` | Cancel running request; twice (or `Ctrl+D` on an empty prompt) quits |

### CLI Usage
```bash
# List all indexed sources (add --detailed for file/chunk counts)
java -jar lynx-index.jar --config myproject.json source_list

# Search across all sources
java -jar lynx-index.jar --config myproject.json search "query string"

# Search in a specific source
java -jar lynx-index.jar --config myproject.json search "query" --source myrepo
```

### With Claude Code

1. Start the HTTP server (`./lynx-index.sh --headless --config myproject.json`).
2. Add to `.claude/settings.json` in your project:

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

3. Claude Code will auto-detect the server on next session start

### Other MCP clients

Point any HTTP MCP client at `http://<host>:<port>/mcp`. A client that can only spawn
STDIO servers needs a generic STDIO-to-HTTP bridge (e.g. `npx mcp-remote http://127.0.0.1:8765/mcp`);
there is no STDIO launcher.

## Available Commands

Grouped like `help` (command groups from `commands/groups/*.def`, alphabetical within a group).
This list is maintained by hand and shows the common commands only; run `help` for all of them.

### Search
- `search <query> [--source <name>] [--type <type>] [--limit <n>]` - Keyword search
- `search_by_filename <name> [--source <name>]` - Filename search

### Read
- `read_duplicates [--source <name>]` - List groups of identical files (same CRC32 and size), biggest waste first

### Sources
- `source_add <directory> --source <name> [--skip_index true]` - Index a new source (or only register it)
- `source_list [--detailed]` - Show all indexed sources; `--detailed` adds file/chunk counts (slower)
- `refresh <directory> --source <name>` - Index/update a directory

### Index
- `index_file <filepath> --source <name> [--push false]` - Index a single file (pushes to Meilisearch unless `--push false`)
- `index_push` - Rebuild Meilisearch index from SQLite

### System
- `help` - Show tool reference and path format
- `version` - Show application version

## Environment Variables

- `MEILI_MASTER_KEY` - Meilisearch master key (required if auth is enabled)
- `LC_NUMERIC=C` - Recommended for consistency (already set in launcher scripts)

## Troubleshooting

### Meilisearch Connection Error
**Error**: "Failed to connect to Meilisearch"
**Solution**: Ensure Meilisearch is running and accessible:
```bash
curl http://localhost:7700/health
```

### Authentication Failed
**Error**: "Authentication error" or "Invalid master key"
**Solution**: Verify `MEILI_MASTER_KEY` matches your Meilisearch configuration:
```bash
export MEILI_MASTER_KEY=your-actual-key
java -jar lynx-index.jar --config myproject.json source_list
```

### Database Locked
**Error**: "Database is locked"
**Solution**: Ensure only one instance is accessing the database file at a time.

### Out of Memory
**Error**: Java OutOfMemoryError
**Solution**: Increase Java heap size:
```bash
export JAVA_OPTS="-Xmx4g"
java -jar lynx-index.jar --config myproject.json search "query"
```

## Files Included

- `lynx-index.jar` - Main application JAR
- `lynx-index.sh` - the one launcher: full-screen TUI on a terminal, one-shot command with arguments, `--headless` for the HTTP MCP server without a TUI
- `INSTALL.md` - This installation guide
- `LICENSE` - Business Source License 1.1 of lynx_index (also inside the jar as `META-INF/LICENSE`)
- `THIRD_PARTY_NOTICES.md` - list of the bundled third-party libraries with their licences (also `META-INF/THIRD_PARTY_NOTICES.md` in the jar)
- `third-party/` - licence and notice texts of the bundled libraries: JLine, sqlite-jdbc (with SQLite), Jackson (also in the jar as `META-INF/third-party/`)
- `external/tree-sitter/` - the Tree-sitter native libraries; `external/tree-sitter/licenses/` holds their licence texts
- Agent skill (no separate file): the skill for using the MCP tools (search best practice) is built
  into the jar. Hosts that support the MCP Skills extension (`io.modelcontextprotocol/skills`) load it
  directly from the server as `skill://lynx-search/SKILL.md` (with `references/reports.md`); nothing to
  install. For other hosts (fallback): an agent gets it with the MCP tool `help(skill=true)`, at the prompt with
  `help --skill true`. Save the output as `SKILL.md` in a folder `~/.claude/skills/lynx-search/` (or a
  project's `.claude/skills/lynx-search/`) to install it. The skill tells the agent to compare its
  front-matter `version` with the `version` tool and to reload it when they differ.
- `data/` - Optional auxiliary data files, present only if a `data/` directory existed at
  build time. Paths inside it are relative, so run from this directory if anything you add
  refers to them.

## Support & Documentation

For more details, see:
- Meilisearch documentation: https://www.meilisearch.com/docs
- Model Context Protocol: https://modelcontextprotocol.io/
- Project repository, issues and releases: https://github.com/Alexk-195/lynx_index_cli

## License & Acknowledgments

lynx_index is licensed under the **Business Source License 1.1** (full text: `LICENSE`, licensor cortexit.de). Without a commercial
licence you may use it privately (personal, non-commercial use by a natural person), evaluate it for up to one month (30 days) per
person or organisation, and use it for any non-production purpose. Other production use (commercial use, use in an organisation's
business operations, offering it to third parties as a service) needs a commercial licence: https://cortexit.de.
Each version becomes available under the Apache License 2.0 four years after its first public distribution.
This summary is not legal advice; the text in `LICENSE` governs.

The package bundles third-party libraries that keep their own licences: JLine (BSD-3-Clause), sqlite-jdbc and SQLite (Apache-2.0,
BSD-2-Clause, public domain), Jackson (Apache-2.0, with MIT and BSD parts) and Tree-sitter with its grammars (MIT, ICU Unicode licence).
See `THIRD_PARTY_NOTICES.md`, `third-party/` and `external/tree-sitter/licenses/`.
