# Project Memory - lasting decisions and constraints

Short list of decisions and constraints that are not obvious from the code. Architecture and locked decisions: `DESIGN.md`; conventions: `CONTRIBUTING.md`
and the [developer manual](docs/developer/README.md).

## Storage and indexing
- SQLite is the source of truth, Meilisearch is the search index. A new column or table goes into BOTH an idempotent migration (`DatabaseSchema`, guarded by `columnExists`/`tableExists`)
  and `src/sql/schema.sql`, so fresh and upgraded databases converge.
- "Indexed" means: after the Meilisearch queue is drained, each source's Meilisearch facet count equals its SQLite chunk count. A search that returns hits proves nothing;
  use `index_verify` (the command names are in the user manual).
- Index-wide Meilisearch tasks (settings, index creation, reindex) must not use a fixed deadline: a backlogged instance reports false failures.
- Change detection hashes the raw file bytes with CRC32 (`nodes.hash`); every reader must hash identically or files are reported falsely as updated.

## Commands, docs and code generation
- Commands live in `commands/groups/*.def` (format: `commands/README.md`); edit there and run `./run.sh generate`. Configuration keys come only from `configs/config.def`. Never hand-edit generated files.
- `command(<entity>)` is the internal command name; `public_name(...)` is what users see. Docs use `{{placeholders}}` for command names.
- MCP exposure is opt-in per command; MCP is read-only except for stored reports.

## Tests
- Tests never clear an index that holds real data: use throw-away configuration and index names and source-scoped cleanup. `./run.sh test` starts a throw-away Meilisearch itself.
- The Meilisearch sample master key `aSampleMasterKey123456` is a well-known development value for a loopback-only instance; never use it for a reachable Meilisearch (user manual chapter 01).
- Wait for conditions with `TestWait.waitUntil`, never with a fixed sleep; tests with a time limit carry `@Tag("serial")`.

## Search ranking
- Keyword ranking is at its ceiling on the project's eval sets. Do not tune queries or expected paths to chase a metric (an earlier attempt overfit and was reverted).
- No AI-based rescoring in search or benchmarks; non-AI rescoring (BM25, signals, heuristics) is allowed.
- There is no `symbols` field (rejected); `search_by_element` covers definition lookups.
