# Request scheduler, cancellation, events and shutdown (DESIGN.md §9b, part 2)

Detail for DESIGN.md §9b. Companion: `docs/runtime_gate.md` (one connection, DbGate,
lanes, chunked commands, lock order).

- **Request scheduler core** (`RequestScheduler`, #1972; wired into dispatch by
  #1974, see *Submit path*; since #2100 the nested types, listener/event thread and the
  `find`/`running`/`history` queries live in its parent `SchedulerBase`, still reachable as
  `RequestScheduler.Request` etc.; single-type imports use `lynxindex.SchedulerBase.X`).
  Pure Java, no DB or TUI dependency. A `Request` (id, origin
  MCP|PROMPT|AUTO, command line, lane, state QUEUED -> RUNNING -> DONE|FAILED|CANCELLED,
  timestamps, captured-output reference) runs in its **command's** lane; the origin
  only sets priority. Read lane: bounded worker pool (default 4). Exclusive lane:
  one worker. In both, the queue order is origin rank `MCP < PROMPT < AUTO`, then
  submit order, and a running request is never preempted. Each lane caps its
  QUEUED requests (default 64 read / 32 exclusive); overflow throws
  `RequestRejectedException` ("server busy, retry later", the MCP 503 text).
  `queuePosition`, `remove` (QUEUED only), `cancel` (flag only for RUNNING, never
  a thread interrupt, since interrupts close JDBC/NIO channels) and a bounded
  history (default 200). Listeners get state changes in order on a separate event
  thread, so they never block a worker. `shutdown(DRAIN|CANCEL)` +
  `awaitTermination`; `close()` = cancel + join.
- **Cancellation (#1973): cooperative, opt-in per command.** Each `Request` owns a
  `CancelToken`; the scheduler binds it to the worker thread while the work runs, so a
  command reaches it as `CancelToken.current()`. `cancel(id)` on a QUEUED request removes it
  (CANCELLED, never started); on a RUNNING one it only sets the token. **The worker thread is
  never interrupted**: an interrupt closes the JDBC/NIO channels of the one shared
  connection, so no point is "safe" for it. (The grep scan's own worker pool is the
  exception: its threads read one file each and are interrupted by `shutdownNow` when the
  scan stops.) A cancellable command polls the token at its chunk boundaries and throws
  `CancelledException`; the registry prints one `Cancelled: <command> - <where it stopped>`
  line and the request ends CANCELLED. The scheduler writes that line itself for a removed
  queued request or a bare cancellation. A command is cancellable only if it overrides
  `Command.isCancellable()`; every other command runs under `CancelToken.shield()` (the
  current token is `NONE`), so a cancel is ignored and it ends DONE. Code that must finish
  inside a cancellable command also runs shielded.

  | Cancellable command | Where it stops | State after the stop |
  |---------------------|----------------|----------------------|
  | `refresh`, `source_add` | before the walk, during the walk, between two files of reconcile or prune; then the delta of the committed files is still pushed to Meilisearch; or while waiting for Meilisearch to confirm that push | every file fully old or fully new; Meilisearch has the committed delta queued (the closing drift check is skipped); `verify` is clean; the next refresh finishes the rest |
  | `refresh_all` | between sources, or inside one as `refresh` | completed sources are listed |
  | `index_verify` | after the SQLite counts, each poll of the queue drain, before the comparison; with `--fix` between two reindexed sources | read-only; each reindexed source is complete |
  | `search_regex` | before each file's result (polled every 50 ms while a worker is busy) | read-only; partial results are discarded |
  | `eval` | between runs and between queries | read-only; no report |

  **Not cancellable** (a cancel is ignored, the command runs to its end): `index_push` (it
  deletes a source's Meilisearch documents before pushing them again), `source_remove`
  (a half-removed source is worse than finishing), `index_file`, `index_remove`, `index_init`,
  `source_set`, `source_set_summary`, `auto_refresh_*`,
  `write_config`, and every other read command (`db_query` included) (all short). Inside `refresh`
  the push of the delta and the drift resync are shielded: the push must reach Meilisearch
  for every file SQLite committed (a same-size update would be invisible to the count
  check), and the resync deletes before it pushes. Auto-refresh is a scheduler request
  (#1974) and stops like `refresh`; its run is then recorded as `last_status = cancelled`
  (revision not advanced).
- **Submit path (#1974).** `LynxIndexCLI.submit(origin, commandLine[, SubmitOptions])` is
  the one API that runs any command from any front end. It classifies the line by its
  command's lane (`laneOfLine`: `CommandRegistry.laneOf`; `help` and unknown commands are
  read lane), queues it in the process's `RequestScheduler` (created lazily, so a one-shot
  non-interactive run starts no scheduler threads; `AppRuntime` creates it at start) and
  returns the `Request` at once: queue position, cancel, state, timestamps, and a
  `CapturedOutput` filled through `dispatchCaptured` on the worker thread, streamed line by
  line to `SubmitOptions.lineListener` (width, colours, question callback, status listener
  are options too). The registry's per-command locking and the DB gate apply unchanged
  beneath it; scheduler and registry agree because a request runs in its command's lane, and
  the per-thread console/capture state keeps every request's output its own. The exit code
  a command sets (`setExitCode`) lands on its request (`Request.exitCode()`), not on the
  process: an unknown command ends DONE with code 1, a throwing one ends FAILED with
  `Error: <message>` and code 1.
  - **MCP** (HTTP, through `McpProtocolHandler`) calls `runStructured(MCP, ...)`: `dispatchStructured` queued as
    an MCP request and awaited by the HTTP handler thread (no server-side timeout; the client's
    applies; on shutdown a handler still waiting after the 10 s drain is interrupted and its
    request cancelled). **One load-shedding mechanism (#1982):** the HTTP server caps MCP-origin
    requests, queued + running, at `mcp_http_max_pending_requests` (`RequestScheduler.setOriginLimit`,
    0 = unlimited). That cap and a full lane queue both throw `RequestRejectedException`, which
    `McpProtocolHandler` lets through and the HTTP server answers with HTTP 503 and JSON-RPC error
    `-32000 "server busy, retry later"`. Messages that run no command (`initialize`, `tools/list`,
    `ping`, notifications) are never shed. **MCP console:** each tool call prints into its own
    console (`McpProtocolHandler.newMcpConsole`: PLAIN, no colours, `output_max_width_plain`), and
    `dispatchStructured` neither copies the shared console's mode into it nor writes a change back;
    it also runs with captured-dispatch semantics (strict non-interactive, program args hidden).
  - **Auto-refresh** (`AutoRefreshScheduler.tick`) submits each due row with
    `submitTask(AUTO, "auto-refresh-row-<id>", EXCLUSIVE, ...)`: it queues behind PROMPT and
    MCP writes, runs one at a time with every other exclusive job, holds the registry's
    exclusive lock (`CommandRegistry.runExclusive`, so it never overlaps an exclusive command
    dispatched outside the scheduler), takes its own read units / write chunks, prints into
    the request's captured output and is cancellable at chunk boundaries. A row whose request
    is removed from the queue before it ran is released and its `queued` marker cleared; it is
    due again on the next tick.
  - **Unchanged:** a non-interactive CLI run (`runNonInteractive`), the plain shell, the
    legacy line prompt and nested dispatch (`index_verify --fix` -> `index_push`) call `dispatch`
    directly on their own thread, with the same lane locking.
- **Event bus (#1983).** `EventBus` (owned by `LynxIndexCLI`, `AppRuntime.getEventBus()`) is
  in-process publish/subscribe for the TUI's MCP log and Tasks views. Pure Java, no DB/TUI
  dependency. Typed events, each with a bus-wide `seq` and a time: `McpCall` (client if known =
  User-Agent + remote address, tool, args summary, duration ms including the queue wait, ok/error;
  published by `McpProtocolHandler` for every `tools/call`, a load-shed call as an error with the
  busy text), `RequestStateChange` (a `RequestScheduler` listener, so every QUEUED/RUNNING/DONE/
  FAILED/CANCELLED of every origin), `LogLine` (WARNING and above, via `EventBus.LogHandler`
  installed on the `lynxindex` logger while an `AppRuntime` runs).
  - **Bounded, never blocks a publisher:** a ring buffer of the last 2000 events; `publish` takes
    one short lock (append, offer to each subscription) and never waits for a subscriber. Each
    subscription has its own bounded queue (1000) that drops its *oldest* event when full and
    counts it (`dropped()`), so a slow subscriber only loses events.
  - **Subscribe** = a snapshot of the ring taken atomically with the registration plus the live
    events after it (no gap, no duplicate); pull (`poll`/`drain`) or a listener on the
    subscription's own daemon thread.
  - **No secrets:** every text field is redacted against registered secrets
    (`registerSecretsFrom(config)`: `mcp_http_auth_token`, the value of the Meilisearch master key
    env var) and `Bearer <x>`; the args summary hides credential-named
    arguments and truncates values (60 chars) and the whole (200 chars). The Authorization header
    is never read into an event.
  - **Consumers (#1966).** `McpCall` also carries the result text's length and its redacted start
    (`MAX_RESPONSE` = 1000 chars, cut with a margin before redaction so no secret is split), for the
    TUI MCP log's detail pane. The MCP log view (`tui.McpLogView`) subscribes once (snapshot + live
    on the subscription's thread, moved into a bounded list of 1000 calls on the event-loop thread).
    The Sources view (`tui.SourcesView`) does not use the bus: it reads the DB on its own loader thread
    in short `Database.read` units (rows, then counts one source at a time, then the optional
    Meilisearch facet counts), never on the render thread, and caches the result.
    The Tasks view (`tui.TasksView`, #1967) reads the `RequestScheduler` directly each frame (running,
    queued per lane with `queuePosition`, history), not the bus: a request's live progress is its
    `CapturedOutput.status()` (the last spinner/progress status, recorded by `CapturedConsole`) or
    newest output line, an auto-refresh run's the `auto_refresh.progress` of its row (schedule rows read
    on the view's loader thread via `SourcesModel.DbLoader`). Cancel = `RequestScheduler.cancel` (a
    queued request is removed at once, a running one after a confirm dialog). `AutoRefreshScheduler`
    has no global pause; the view pauses/resumes one row with `auto_refresh_set --enabled`. The status
    bar of every view shows `N running, M queued: <command>` (`ShellStatus.activity`).
- **Shutdown order** (`AppRuntime.close()`, also the SIGTERM hook): stop HTTP MCP
  (stop accepting, let in-flight requests finish), close registered services,
  stop the auto-refresh timer, close the request scheduler (queued requests cancelled,
  running ones asked to stop at their next chunk boundary, joined), cancel and join the
  background task, WAL
  checkpoint (`TRUNCATE`), close the database. While a runtime owns shutdown,
  `Database`'s own exit hook stands down so that it cannot close the connection
  under a running request.
