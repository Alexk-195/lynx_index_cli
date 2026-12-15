# Process runtime, DB gate and command lanes (DESIGN.md §9b, part 1)

Detail for DESIGN.md §9b. Companion: `docs/runtime_scheduler.md` (request scheduler,
cancellation, submit path, event bus, shutdown).

One process runs every front end on **one SQLite connection** (ticket 1963).
`AppRuntime` loads the config, opens the `Database` singleton and owns the
`LynxIndexCLI` dispatch, the `BackgroundTaskRunner`, the optional
`AutoRefreshScheduler` and the optional HTTP MCP server. `--headless` is the
runtime plus HTTP MCP with no interactive front end (the flag itself enables
HTTP MCP; `mcp_http_enabled=True` is not needed; the former `run-mcp-http` target was removed in 2981). The TUI (`TuiLauncher.runDefault`, the default on a TTY
with no command, ticket 1968) runs on the same runtime and starts HTTP MCP iff
`mcp_http_enabled=True` (`AppRuntime.Options.mcpIfEnabledInConfig`). `start()` refuses to run when the
database is already open, so the runtime always owns the only connection.

- **Decision: one connection, reader-priority gate (ticket 1975).** sqlite-jdbc
  is thread-safe per call (SQLite serialized mode), but a transaction
  (`setAutoCommit`) belongs to the connection, so whoever opens one captures every
  other thread's statements. Hence every DB access holds the `DbGate`
  (`Database.gate()`), a read/write gate:
  - **Readers share.** Read units run concurrently on the one connection; their
    statements interleave at statement level, each in autocommit. A reader never
    opens a transaction (`Database.inTransaction` under the read side runs the
    action without BEGIN/COMMIT). It still reads a consistent state, because no write
    can run while any reader holds the gate.
  - **A write chunk is exclusive and is one transaction** (`Database.writeChunk`, or
    `BackgroundTaskRunner.withGate` + `inTransaction`). It starts only when no reader
    is running **or waiting** and no other chunk is active. Writers are admitted in
    arrival order.
  - **Readers win.** When a chunk ends, every reader that queued during it runs
    before the next chunk (the gate counts waiting readers, and a writer's admission
    requires that count to be 0). An MCP call therefore waits for at most **one**
    write chunk, never for a whole refresh (`GateStats.maxReaderWaitChunks` <= 1).
  - **Writer starvation is accepted, not hidden.** Under continuous read load a
    writer may wait indefinitely; it never preempts a reader. After
    `db_gate_writer_wait_warn_ms` (default 5000) it logs a warning, and
    `Database.gate().snapshot()` shows waiting writers and the oldest wait (for the
    Tasks view). When it gets in, it still runs one chunk only. A chunk that holds the
    gate longer than `db_gate_write_hold_warn_ms` (default 2000) is logged too.
  - Reentrant: read in read, write in write, read in write. Releasing the write side
    with nested reads downgrades to a reader. Read-to-write upgrade throws
    `IllegalStateException` instead of deadlocking.
  - **Rejected alternative: a second read-only WAL connection for readers.** It would
    let reads run *during* a write chunk instead of after it. But every DAL class takes
    `Database.getConnection()`, so all of them would need routing by thread role;
    readers would still share that second connection (same statement-level
    interleaving); `:memory:`/temp test DBs cannot share a second connection; readers
    then hold WAL snapshots that block `wal_checkpoint(TRUNCATE)` and can see
    `SQLITE_BUSY` without a `busy_timeout`. With chunks in the millisecond range the
    one-chunk wait is far below any MCP timeout (measured p99 ~5 ms during a 1500-file
    refresh), so one connection stays. Revisit only if a chunk cannot be made short.
  - **Exception: `db_query` (ticket 2480) opens a second, read-only connection per call.**
    It is a read-lane command, so it holds the read side of the gate for the whole query: no
    write chunk runs meanwhile and the second connection sees every committed row. Its
    hardening (`ReadOnlySql`): file opened read-only, `SQLITE_LIMIT_ATTACHED` 0, `query_only` on,
    `busy_timeout` 2 s, value-length limit. It is closed after the call, so it keeps no WAL
    snapshot and cannot block `wal_checkpoint(TRUNCATE)` beyond the query. A runaway query is
    interrupted after 5 s (`ReadOnlySql.TIMEOUT_MS`), which bounds how long it can delay a
    waiting write chunk. In WAL mode a reader never blocks the writer at the SQLite level
    either (`ReadOnlySqlTest.run_whileWriterCommitsContinuously_neverBusy` runs it without the
    gate against a committing writer: no SQLITE_BUSY).
  - No connection pool. WAL mode stays for crash safety and external readers.
- **Dispatch by lane** (`CommandRegistry`). There is no CLI-wide dispatch lock and the HTTP MCP server does not serialise requests (bounded by
  `mcp_http_max_pending_requests`, enforced by the request scheduler, #1982). Per-dispatch state (output console, captured
  args/strict mode/question callback of `dispatchCaptured`) is **per thread**, so
  background threads print to the base console and never into an MCP response.
  - **Read lane:** the command's own lock (a command object holds its parsed args, so
    the same command never runs twice at once; different commands run in parallel),
    then the read side for the whole command.
  - **Exclusive lane:** a fair registry-wide exclusive lock (one exclusive command at
    a time, reentrant for nested dispatch such as `index_verify --fix` -> `index_push`),
    background tasks paused (bounded wait), the command's lock. Then:
    - a **chunked** command (`Command.isChunked()`) runs with **no** gate held and
      takes short units itself: `Database.read(...)` for lookups,
      `Database.writeChunk(...)` for writes, with disk walks, file reads, git and all
      Meilisearch calls/waits outside the gate;
    - any other exclusive command runs as **one** write chunk. These are small,
      bounded edits: `source_set` (atomic; a rename rewrites the source's node
      paths and rebuilds its `nodes_fts` rows, the largest single chunk),
      `source_set_summary`, `auto_refresh_add|set|remove|
      trigger`.
  - There is no "foreground holds everything" path: a refresh typed at the prompt
    runs the same chunked body as auto-refresh.
- **Chunked commands and their chunk sizes.**

  | Command | Write chunk | Read units | Outside the gate |
  |---------|-------------|------------|------------------|
  | `refresh`, `source_add`, `refresh_all`, auto-refresh | one changed file's reconcile transaction; one pruned file; project row upsert | source lookup, indexed-file list, per-file chunk rows for the push, count check | walk, file reads + chunking input, `git`, Meili push and waits |
  | `source_remove` | `db_gate_write_chunk_rows` files (default 500); final chunk: dirs, project | lookup, file list | Meili delete + wait |
  | `index_file`, `index_remove` | the one file | lookups, chunk rows | file read, Meili |
  | `index_push`, `index_verify`, `index_init` | none | counts, chunk rows, schema version | Meili drain/push/settings |
  | `eval`, `write_config` | none | none | Meili, file write |

  A refresh unit is bounded by one file (`max_file_kb`, default 512 KB, so at most a
  few hundred chunk rows). Interrupted at any chunk boundary, the DB is consistent:
  each file is either fully old or fully new, and the next refresh completes the
  rest. Chunk boundaries (the `checkpoint` after each unit) are the cancellation
  points (see *Cancellation* below).
- **Background** (`BackgroundTaskRunner`) takes units with
  `withGate` (write chunk) / `withReadGate` (read unit), then calls `checkpoint`
  (pause/interrupt) with the gate released. An exclusive command pauses it; a read
  does not need to (it waits for at most the current unit).
- **Lock order:** exclusive lock -> runner pause (brief) -> command lock -> gate.
  Read lane: command lock -> gate. Background: gate only. Nobody takes a lock while
  holding the gate, and a write chunk never dispatches a command, so no cycle exists.
  Transactions open and close inside one write hold.
- **Gate check (tests).** `Database.setGateCheck(true)` hands out a checking
  connection wrapper that records and rejects any connection call outside the gate
  and any write statement prepared under the read side only.
  `ChunkedExclusiveCommandsTest` runs every exclusive command under it.
- **Lanes.** Each command declares its scheduler lane once,
  as `lane(read|exclusive)` in `commands/groups/*.def` (mandatory, the
  generator fails without it; `CommandRegistry.laneOf`). Rule: anything that
  writes the DB or Meilisearch, or holds the DB for long, is exclusive. MCP is
  read-only: every MCP tool is read lane, without exception (#1984 took
  `index_file`, the last writing tool, off MCP; `CommandLaneTest` enforces it). MCP load-shedding (`mcp_http_max_pending_requests`, 503) is
  the scheduler's (#1982, see *Submit path*).
