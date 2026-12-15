# Adding an MCP server to a CLI/REPL application

How to expose an existing command-line REPL's commands to AI agents over the
[Model Context Protocol](https://modelcontextprotocol.io/) (MCP) **without rewriting the
commands**: one command implementation serves a human at a terminal and an agent over JSON-RPC.
The guide is generic; **lynx_index** (this repository, `src/lynxindex/`) is the worked example.
The tool surface itself is in `docs/mcp_tools.md`. No code is pasted here: the named classes
and their javadoc are the reference, so this page does not rot when they change.

## 1. Core idea

A REPL and an MCP server are two front-ends over one shared command layer
(`CommandRegistry`, `Command`, `ConsoleOutput`, business logic).

```
terminal -> REPL front-end (read line, tokenize) --\
                                                    +--> shared command layer
agent    -> MCP front-end (JSON-RPC over HTTP) -----/     (registry, Command.execute*, ConsoleOutput)
```

Three things must be right:

1. Output goes to a **swappable sink**, never straight to `System.out`.
2. Commands accept **pre-parsed, structured arguments**, not only a raw argument string.
3. Tool metadata (name, description, JSON schema) has **one source of truth** shared with the CLI.

## 2. Prerequisites in the command layer

If your commands lack these properties, refactor first; it pays off without MCP too.

- **Two entry points per command** (`Command.execute(cli, String)` and
  `Command.executeStructured(cli, positional, Map flags)` in `src/lynxindex/commands/Command.java`).
  Both validate their arguments and then run the same `executeImpl`. The CLI string is
  tokenized; agent JSON is not. Feeding agent values back through the tokenizer would let a
  positional value like `--foo` be parsed as a flag (parameter injection), so the structured
  path skips the tokenizer entirely.
- **Injectable output sink.** Commands print through `cli.getConsole()` (a `ConsoleOutput`
  wrapping a `PrintStream`, with a `PLAIN` mode: no ANSI, no box drawing, pipe-delimited
  tables). They never touch `System.out`, so the same command renders to the terminal in one
  call and to a byte buffer in the next.
- **Registry that dispatches by name** (`CommandRegistry.execute` / `executeStructured`).
  Both return `false` for an unknown hotword so each front-end words its own error. In
  lynx_index the registry also takes the command's lane lock (read or exclusive, see
  `docs/runtime_gate.md`), so front-ends do not lock themselves.
- **Never block on a human.** A command called from MCP must not wait for input; missing
  input becomes an error result or the question's default.

## 3. The console seam (current mechanism)

An MCP call must print into its own buffer without disturbing the interactive prompt.
In lynx_index this is done per call and per thread, not by swapping a shared field:

- `LynxIndexCLI.dispatchStructured(out, hotword, positional, flags)` stores `out` in the
  thread-local `dispatchConsole` for the duration of the dispatch and restores the previous
  value in `finally`. `LynxIndexCLI.getConsole()` returns that console on the dispatching
  thread and the shared base console on every other thread (background tasks never print into
  an MCP response).
- A thread-local `captureContext` marks the call as captured: queued program arguments are
  hidden and questions get their default, whatever `setStrictNonInteractive` says.
- `out` keeps its own settings: unlike the CLI `dispatch`, nothing is copied from the shared
  console and no mode change is written back. `McpProtocolHandler.newMcpConsole` builds the
  per-call console: plain mode, no colours, width `output_max_width_plain`.
- Requests do not run on the HTTP thread. `LynxIndexCLI.runStructured` (blocking) wraps
  `submitStructured`, which queues the dispatch in the `RequestScheduler` as origin `MCP`, in
  the lane of the tool's command (see `docs/runtime_scheduler.md`).

Generic advice if your CLI keeps one console field: do not swap it while requests run
concurrently. Use a per-request console passed down, a thread-local (as here), or serialize.

## 4. One source of truth for tool metadata

`tools/list` needs a name, description and JSON schema per tool, and you already declared
all of it for the CLI arguments. Do not maintain a second copy.

lynx_index declares each command once in `commands/groups/*.def` (parameters, `description`,
`lane`, `group`, `alias`, `mcp_tool(true)`; long help texts live in `commands/docs/`). The
generator (`./run.sh generate`) emits the command classes and `McpToolRegistrar.java`: the
schemas for `tools/list` plus the extractors that turn incoming JSON into the
`(positional, flags)` pair for `executeStructured` (first argument becomes the positional,
array parameters become CSV). Hand-written schema and extraction helpers are in `McpToolSupport`.
Never edit the generated file. A generator is optional: for a few commands, one hand-written
registrar in one place is enough. What matters is deriving schema and extraction from the same
declarations as the CLI.

**Selective exposure.** Not every command belongs on the agent surface. lynx_index exposes only
commands marked `mcp_tool(true)`, and **MCP is read-only**: every exposed tool is a
`lane(read)` command (enforced by `CommandLaneTest`). `tools/list` shows canonical names;
`tools/call` also accepts an alias (since ticket 2040). Whatever mechanism you use (marker or
allowlist), test that the exposed set equals the intended set.

## 5. The server: JSON-RPC handler, transport, registration

`McpProtocolHandler.processMessage(String json)` is a transport-independent JSON-RPC 2.0
handler. It returns the response string, or `null` for notifications.

| Method | Behaviour |
|--------|-----------|
| `initialize` | protocol version, `tools` capability, `serverInfo` (name, version) |
| `notifications/initialized` (also `initialized`) | no reply |
| `tools/list` | the registrar's tool schemas |
| `tools/call` | run the tool, return its captured text |
| `ping` | empty result |
| anything else | JSON-RPC error `-32601` |

`tools/call` in short: extract `(positional, flags)` (a missing or invalid parameter gives an
`isError` result, not an exception), create the per-call console on a `ByteArrayOutputStream`,
run `cli.runStructured(Origin.MCP, ...)`, and return the trimmed buffer as one `text` content
item. Empty output becomes `(empty result)`; an unknown tool or a failed command becomes an
`Error:` text; output starting with `Error:` sets `isError: true`. Each call also publishes an
`EventBus.McpCall` event (client, tool, redacted args, duration, ok/error).

**Overload is not a tool result.** If the scheduler rejects the submit (the MCP origin limit
`mcp_http_max_pending_requests` or a full lane queue), `RequestRejectedException` propagates
out of `processMessage` and the transport answers HTTP 503 with JSON-RPC error `-32000
"server busy, retry later"`. `initialize`, `tools/list`, `ping` and notifications are never shed.

**Transport.** MCP is transport-agnostic; lynx_index serves it over HTTP only
(`LynxIndexHttpMcpServer`, `POST /mcp`). The former STDIO server was removed in 2.6.0
(ticket 1981): one long-running process owns the database and every agent connects to it. A
client that can only spawn a subprocess can use a generic STDIO-to-HTTP bridge such as
`npx mcp-remote http://127.0.0.1:8765/mcp`. The HTTP server adds what a network needs:
bind address and port (`mcp_http_bind_address`, `mcp_http_port`), enable switch
(`mcp_http_enabled=True`, or the `--headless` flag), optional bearer token (`mcp_http_auth_token`, "None"
disables it) and the pending-request cap. Start it with
`./run.sh run --headless` or the TUI/default runtime with `mcp_http_enabled=True`
(`docs/runtime_gate.md`).

**Registering with a client** (Claude Code `.claude/settings.json`):

```json
{ "mcpServers": { "lynx_index": { "type": "http", "url": "http://127.0.0.1:8765/mcp" } } }
```

Smoke test without a client:

```bash
curl -s -X POST http://127.0.0.1:8765/mcp -H 'Content-Type: application/json' \
  -d '{"jsonrpc":"2.0","id":1,"method":"tools/list"}'
```

## 6. Testing

Everything funnels through `processMessage`, so most of the server is testable in-process
with plain JSON strings, no sockets (`src/test/McpProtocolHandlerTest.java`, plus
`McpServerToolCallTest`; HTTP, auth and 503 in `LynxIndexHttpMcpServerTest` and
`HttpMcpSchedulerTest`). Cover:

- `tools/list` is complete: the exposed set equals the intended set, and schema property names
  match the command definitions. CLI-only or write commands are absent.
- `tools/call` round trip with structured args, asserting the captured text.
- Error mapping: a missing required parameter or unknown tool gives `isError: true`, not an
  exception.

## 7. Checklist and pitfalls

| Requirement | Symptom if missing |
|-------------|--------------------|
| Commands print through the injectable console, never `System.out` | tool returns `(empty result)` while the text appears on the server terminal |
| Structured entry point that skips the CLI tokenizer | a value like `--foo` in a positional is parsed as a flag |
| Plain output mode, no colours, for machine consumption | agents receive ANSI escapes and decorated tables |
| Per-call (thread-local or per-request) console, restored in `finally` | interleaved or garbled output under concurrency, or the prompt's settings changed by MCP |
| Registry dispatches by name and reports unknown names | no clean "unknown tool" error |
| Tool schema and extractors come from the same declarations as the CLI args | `tools/list` drifts from the real parameters |
| Explicit marker or allowlist for exposed commands, plus a test of the exposed set | destructive tools reachable by agents |
| Handler covers `initialize`, `tools/list`, `tools/call`, `ping`, `notifications/initialized` | clients fail the handshake |
| `tools/call` captures output and maps `Error:` and exceptions to `isError` | failures look like successes |
| Commands never block on input (strict non-interactive) | agent call hangs |
| HTTP transport has auth, a bound address and a pending-request cap | open or unbounded server, overload without a clean 503 |

## Reference map (lynx_index)

| Concern | Where |
|---------|-------|
| Command, dual entry points | `src/lynxindex/commands/Command.java` |
| Registry, dispatch, lane locking | `src/lynxindex/CommandRegistry.java` |
| `dispatchStructured`, `submitStructured`, `runStructured`, `dispatchConsole` | `src/lynxindex/LynxIndexCLI.java` (public delegates), `DispatchScope.java` (per-thread state, dispatch), `CliRequests.java` (submit path, `submitStructured`); config, runner, registry, `initialize`/`close` in `CliBase.java` |
| Output sink and plain mode | `src/lynxindex/ConsoleOutput.java` |
| JSON-RPC handler, `newMcpConsole` | `src/lynxindex/McpProtocolHandler.java` |
| HTTP transport, auth, load shedding | `src/lynxindex/LynxIndexHttpMcpServer.java` |
| Generated schemas and extractors; helpers | `McpToolRegistrar.java` (generated), `McpToolSupport.java` |
| Declarations (single source) | `commands/groups/*.def`, `commands/docs/` |
| Scheduler lanes, origins, 503 | `src/lynxindex/RequestScheduler.java` (lanes, workers, submit/cancel/shutdown); `SchedulerBase.java` (parent: `Request`/`Origin`/`State` types, listeners, event thread, `find`/`running`/`history`), `docs/runtime_scheduler.md` |
