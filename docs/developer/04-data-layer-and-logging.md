# Developer manual, chapter 04: data layer and logging

**What you learn here:** how the data-access classes and `Database` transactions must be used, why there is exactly one shared connection and what that means for threads,
and how to log in new code. Architecture background is in [DESIGN.md](../../DESIGN.md) (sections 6b storage, 6c line offsets, 6d SQLite sidecar, 9b threading model).

## Data-access layer (DAL)

The DAL classes are `Projects`, `Nodes`, `Chunks`, `NodesFts`, `Elements`
(in `src/lynxindex/`), each constructed with a `Connection`. **SQLite is the
source-of-truth** (the schema in `docs/schema.md`: `projects` / `nodes` / `chunks`);
Meilisearch and `nodes_fts` (filename trigram FTS5) are **derived**
indexes rebuilt from it.

Every connection opened by `DatabaseSchema.openConnection` has `busy_timeout` 5000 ms (`DatabaseSchema.BUSY_TIMEOUT_MS`), so a second
connection waits for a lock holder instead of failing with SQLITE_BUSY. Never swallow an exception on a write path: log a warning with
the path and the exception, and count it where the result type has a counter (for example `error_state_failures` of a refresh).

### Transactions

Wrap multi-step DB writes in the outermost CLI command / ingest step with
`Database.inTransaction(...)`:

```java
Database.inTransaction(() -> {
    // node upsert + chunk writes + FTS/keyword maintenance, all-or-nothing
});
```

DAL classes must **never** call `setAutoCommit`, `commit`, or `rollback` — only the
outermost caller opens the transaction boundary. Nested `inTransaction` calls are
safe: the inner call is a no-op and the outer caller owns the boundary. See
`Database.TxAction` / `Database.TxVoid` for the functional interfaces.

### Single-connection constraint

`Database` exposes a single shared `Connection` singleton, so only one transaction
can be active at a time. One process (`AppRuntime`: prompt, HTTP MCP, auto-refresh)
shares that one connection. Every DB access from any thread must hold the
reader-priority `Database` gate (ticket 1975): read-lane commands get the shared read
side from `CommandRegistry`; writes happen in short **write chunks**
(`Database.writeChunk(...)`, one transaction each; background: `BackgroundTaskRunner.withGate`).
A long exclusive command overrides `isChunked()` to return true (in its helpers section) and
then takes its own units: `Database.read(...)` for lookups, `Database.writeChunk(...)` for
writes, never holding the gate across file IO, git or Meilisearch calls. If such a command can stop
safely between its units, it also overrides `isCancellable()` and polls `CancelToken.current()`
there (ticket 1973; anything else runs shielded and ignores a cancel). Any other exclusive
command runs as one write chunk, so keep it short. Open and close a transaction inside one
write hold; readers never open transactions. Test new DB code with
`Database.setGateCheck(true)` (see `ChunkedExclusiveCommandsTest`). Threading model and lock
order: DESIGN.md §9b (details: `docs/runtime_gate.md`, `docs/runtime_scheduler.md`).

## Logging

Use the `Log` helper (`src/lynxindex/Log.java`, a thin wrapper on `java.util.logging`) instead of
`System.err.println` for diagnostics in new code:

```java
private static final Logger LOG = Log.get("my_component"); // logger "lynxindex.my_component"
LOG.info("candidates=" + n);
LOG.log(Level.SEVERE, "request failed", e);
```

- **Naming:** `lynxindex.<component>` via `Log.get("<component>")`; one logger per component.
- **Levels:** SEVERE = operation failed; WARNING = degraded/fallback; INFO = lifecycle and one line per
  external call; FINE = detail.
- **Never log** secrets (API keys, Authorization headers) or full chunk contents/question text above FINE.
- **Where:** `Log.init(config)` runs once in `LynxIndexCLI.initialize()` (also used by the HTTP/MCP server).
  Records go to stderr and to a rotating file, default `lynx_index.log` next to the database file
  (rotated as `lynx_index.0.log`, `lynx_index.1.log`, ...). A log file that cannot be opened only produces a
  stderr warning; the application continues console-only.
- **Config** (`configs/config.def`, section `log`): `log_enabled` (file on/off), `log_file`, `log_level`
  (default INFO), `log_max_bytes`, `log_max_files`. `*.log` is git-ignored.
- **Intentionally kept on `System.err`** (not logged; ticket 1850): user-facing CLI output and usage/argument
  errors (`LynxIndexCLI`, `LynxIndexHttpMcpServer` argument errors), `Fatal:` lines the
  operator must see even if logging is disabled, and everything in `LynxIndexConfiguration` (it loads before
  `Log.init` supplies the log settings), plus the logger's own "cannot open log file" fallback in `Log`.
  Fatal startup errors are both logged and kept on stderr.

## Next

- Storage layout: [DESIGN.md](../../DESIGN.md) sections 6b, 6c, 6d; schema in [docs/schema.md](../schema.md).
- Threading model and lock order: DESIGN.md section 9b, [docs/runtime_gate.md](../runtime_gate.md), [docs/runtime_scheduler.md](../runtime_scheduler.md).
- Back to [chapter 03](03-build-test-release.md) or the [developer manual index](README.md).

## Element extractors

The nine Tree-sitter extractors in `src/lynxindex/parsing/` (`JavaElementExtractor`, `PythonElementExtractor` and so on) share one base,
`AbstractElementExtractor` (ticket 3350). It holds the single `ExtractionException` (each extractor inherits it, so
`JavaElementExtractor.ExtractionException` stays a valid name) and `Walk`, the state of one pass over a tree: source bytes, the `ParseDeadline`,
the element list, node text, `add(...)` and the uniqueness check. A new language extends `Walk` in its private `Run` class, calls
`deadline.check()` once per loop iteration and keeps only its node-kind mapping and naming rules. C and C++ also share `CFamilyWalk`
(preprocessor branches and `extern "C"` blocks). Any change of the output of an extractor bumps its `PARSER_VERSION`; a pure refactoring does not.
