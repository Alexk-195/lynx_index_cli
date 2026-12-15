# Guide for contributing to the project. Read this before modifying or creating new files and folders

This is the entry point. The full rules are in the [developer manual](docs/developer/README.md) (chapters below); the rules in this file apply to every change.

## Rules every contributor must know

- **Orientation first:** run `./context.py` and read its output; it must exit with code 0. Architecture and locked decisions: `DESIGN.md`, section 0 "Orientation".
- **File purposes:** every folder has a `.folder_purpose.md`; every new file starts with `@file_purpose` (and `@keywords` where the file type allows it). Naming and code style: chapter 01.
- **Generated docs, never edit the output:** `README.md`, `DESIGN.md`, `skills/lynx-search/SKILL.md`, `docs/reports.md`, `docs/help_topics.md`, `docs/mcp_tools.md`, `docs/manual/*.md` and `docs/developer/*.md`
  are generated from `docs/src/<same path>.tmpl`. Edit the template, then run `./run.sh generate`; generation and a test fail on a hand edit. Command names in templates are `{{entity}}` placeholders (chapter 02).
- **Version bump** (`LynxIndexCLI.VERSION`, `MAJOR.MINOR.PATCH`): MAJOR for a database schema change, MINOR for any change visible to the user (tools, parameters, output, search results),
  PATCH for everything else (refactoring, docs, tests, build). A bump resets the lower numbers to 0. Details: chapter 03. The JTL commit is pinned in `external/jtl.pin`.
- **Tests:** run `./run.sh prepare-repo` once in a fresh clone (it fetches the pinned JTL dependency into `external/jtl`; without it the tests that use JTL fail with "JTL not found"), then `./run.sh test-summary` (everything), `./run.sh test-one <Class>` / `test-fast` (quick); a throw-away Meilisearch is started by the script; never two test runs at once. Details and load-sensitive tests: chapter 03.
- **Live server rule:** a running server uses the `build/` folder of the checkout it was started from. Do not run `clean`, `build`, `test` or `generate` there; work in a git worktree and link the untracked `external/jtl`. Details: chapter 03.
- **DB access:** SQLite is the source of truth; DAL classes never call `setAutoCommit`/`commit`/`rollback`, only the outermost caller opens `Database.inTransaction(...)`; use `Log` instead of `System.err.println` in new code. Details: chapter 04.
- **Ticket numbers:** numbers such as `ticket 3330` in comments and docs are version markers from the project's earlier work log (they say in which change something appeared); you do not need the tickets to read the code.
- **Never rename the Java package** `lynxindex`.

## Contributions and licence

lynx_index is source-available under the Business Source License 1.1 (see [LICENSE](LICENSE) and the licence section of the [README](README.md)). By submitting a contribution (for example a pull request)
you agree that it is made available under the project licence, and that the maintainer may relicense it, including under a commercial licence or under the Apache License 2.0 into which each version converts (see LICENSE).
There is no contributor licence agreement to sign. This paragraph is a plain-language statement of how the project accepts contributions, not legal advice.

## Where to read more

| Document | Content |
|---|---|
| [Developer manual index](docs/developer/README.md) | reading order, where is what |
| [01 Orientation and conventions](docs/developer/01-orientation-and-conventions.md) | folders and files, naming, code style, outline tool, commits |
| [02 Commands and doc generation](docs/developer/02-commands-and-doc-generation.md) | adding, naming and renaming CLI commands, generated Markdown docs, hand-edit guard |
| [03 Build, test, release](docs/developer/03-build-test-release.md) | `run.sh`, tests, worktrees, licences, packaging, versioning, ranking regression check |
| [04 Data layer and logging](docs/developer/04-data-layer-and-logging.md) | DAL, transactions, single-connection constraint, logging |
| [User manual index](docs/manual/README.md) | using the product |
| [01 Install and start](docs/manual/01-install-and-start.md) | installation and first start |
| [02 Indexing sources](docs/manual/02-indexing-sources.md) | adding and refreshing sources |
| [03 CLI and TUI](docs/manual/03-cli-and-tui.md) | the command line and the terminal UI |
| [04 MCP server](docs/manual/04-mcp-server.md) | the MCP server and its tools |
| [05 Operations](docs/manual/05-operations.md) | operation and troubleshooting |
| [DESIGN.md](DESIGN.md), [MEMORIES.md](MEMORIES.md), [CLAUDE.md](CLAUDE.md), [commands/README.md](commands/README.md) | architecture, lasting decisions, rules for AI coding agents, command definition format |
