# Instructions for AI coding agents

**IMPORTANT**: For an overview of the whole project run `./context.py` and read its output. Make sure it returns exit code 0.

This is **lynx_index** — a Meilisearch-backed, MCP-exposed search service for AI agents over code, books and examples (a SQLite sidecar is the
source of truth). The design lives in `DESIGN.md`; read its **section 0 "Orientation"** first.

**Generated docs:** `README.md`, `DESIGN.md`, `skills/lynx-search/SKILL.md`, `docs/reports.md`, `docs/help_topics.md`, `docs/mcp_tools.md`, `docs/manual/*.md` and `docs/developer/*.md` are generated from
`docs/src/<same path>.tmpl` (command names there are `{{entity}}` placeholders). Edit the template in `docs/src/`, then run `./run.sh generate`;
never edit the output (generation and a test fail on a hand edit).

**Build and test:** `./run.sh prepare-repo` (once: clones the pinned JTL into `external/jtl`), `./run.sh build`, `./run.sh test-summary` (everything), `./run.sh test-one <Class>` (one class).
Tests start a throw-away Meilisearch; never run two test runs at once. Never rename the Java package `lynxindex`.

**Manuals:** user manual `docs/manual/README.md` (install, indexing, CLI/TUI, MCP server, operations); developer manual `docs/developer/README.md` (conventions, commands and doc generation, build/test/release, data layer);
`CONTRIBUTING.md` is the short entry point with the rules for every change, `MEMORIES.md` lists lasting decisions and constraints.
