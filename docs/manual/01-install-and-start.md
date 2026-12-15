# 1. Install and start

**What you learn here:** what lynx_index needs (Java, Meilisearch), how to build or unpack it, how to write the configuration file,
how to start the server and check that it answers, and what `./run.sh` offers. Back to the [manual index](README.md).

## Prerequisites

- Java 24 or newer (JDK to build with `run.sh`, JRE to run the distribution package).
- Meilisearch running (default: `http://localhost:7700`). Set `MEILI_MASTER_KEY` env var if auth is enabled.
- At least one source indexed via the CLI (`source_add`, or `index_file` + `index_push`).

### The Meilisearch master key and the sample key

Meilisearch protects its API with a master key (`--master-key` or the `MEILI_MASTER_KEY` variable of the Meilisearch process); lynx_index
sends the same value from `meili_master_key` in its configuration file or from its own `MEILI_MASTER_KEY` variable. The documentation,
the tests and the benchmark scripts use the value `aSampleMasterKey123456` as a **well-known sample key** for a throw-away Meilisearch that listens on
the loopback interface only (`127.0.0.1`). It is public, so it protects nothing: **never use it for a Meilisearch that another machine can reach**
(a server, a container with a published port, a shared host). For a real instance generate a random key of at least 16 bytes
(for example `openssl rand -base64 24`), start Meilisearch with it (`meilisearch --master-key "$KEY"`, or set `MEILI_MASTER_KEY` in its environment) and put the
same value into `meili_master_key` of the lynx_index configuration (file mode `rw-------`) or export it as `MEILI_MASTER_KEY`.
Without any key Meilisearch only starts in development mode; keep that on loopback too.

## Building the distribution package

```bash
# From the repo root — produces dist/ with lynx-index.jar + launcher scripts:
./run.sh package
```

The jar holds production classes only (no test classes) and its own `META-INF/MANIFEST.MF` with the version, git
revision and build date (see [developer manual, chapter 03](../developer/03-build-test-release.md), "Jar packaging"). This also writes `lynx-index-dist.tar.gz` (the `dist/` tree plus `INSTALL.md`) as `dist/lynx-index-dist.tar.gz` (inside `dist/`, not at the repo root).
`./run.sh package` ends with a package check (also run by CI) that fails when `LICENSE`, `THIRD_PARTY_NOTICES.md`, `third-party/*` or the
Tree-sitter licence files are missing from the tarball or the jar; `./run.sh check-package` runs the check alone on an existing package.

### Automated packaging (GitHub Actions)

`.github/workflows/package.yml` builds, tests, and packages on every push and pull
request, and publishes a downloadable Release on a version tag.

- **Every push / PR / manual run** — the tarball is attached to the run as a build
  artifact (`lynx-index-dist`, kept 30 days). Grab it from the run's summary page under
  *Artifacts*, or with `gh run download`.
- **Tag push `v*`** — additionally publishes a GitHub Release with the tarball attached,
  giving a stable URL:
  ```
  https://github.com/<owner>/<repo>/releases/download/<tag>/lynx-index-dist.tar.gz
  ```

To cut a release:

```bash
git tag v0.2.1
git push origin v0.2.1
```

Keep the tag in step with `LynxIndexCLI.VERSION` — the workflow smoke-tests the packaged
jar and prints the version it reports, so a mismatch is visible in the run log.

## Unpacking the package

`dist/lynx-index-dist.tar.gz` (or the tarball from a release) holds `lynx-index.jar`, the launcher `lynx-index.sh` and `INSTALL.md`
(the installation guide of the package: Java check, Meilisearch start, first source). Extract it, make sure `java -version` reports 24 or newer
and Meilisearch runs; `version` (`java -jar lynx-index.jar version`) shows which build you have.

## The configuration file

A project is one JSON file (pass it with `--config <file>`) naming the SQLite database, the Meilisearch index and the optional HTTP transport:

```json
{
  "database_name": "myproject",
  "meili_index_name": "myproject_search",
  "meili_master_key": "your-master-key-if-needed",
  "mcp_http_enabled": "False"
}
```

- `database_name`: SQLite database (the source of truth) of this project; `meili_index_name`: its Meilisearch index.
- `meili_master_key`: only needed when Meilisearch runs with authentication (the `MEILI_MASTER_KEY` environment variable works too).
- `mcp_http_enabled`, `mcp_http_bind_address` (default `127.0.0.1`), `mcp_http_port` (default `8765`): the HTTP MCP transport, see below.

`write_config --output <file>` dumps the current configuration (defaults included) to a file as a starting point;
`index_init --config_out <file>` writes a starter file and prepares the database and the Meilisearch index.

## Starting the HTTP server

The HTTP server accepts `POST /mcp` with a JSON-RPC 2.0 body and returns the JSON-RPC response synchronously.

1. Enable the transport in your project config:

```json
{
  "mcp_http_enabled": "True",
  "mcp_http_bind_address": "127.0.0.1",
  "mcp_http_port": "8765"
}
```

2. Launch:

```bash
./run.sh run --headless --config /path/to/my-project.json
```

Or from the distribution package (its only launcher):

```bash
./lynx-index.sh --headless --config /path/to/my-project.json
```

`./run.sh run --headless` starts the runtime + HTTP MCP, no TUI. It does not need
`mcp_http_enabled=True`: the flag turns it on. (`./run.sh run-mcp-http` was removed in 2981.) The package launcher `lynx-index-mcp-http.sh` was removed in 8.2.1 (ticket 2910); use `--headless`.

Add `--auto-refresh` to either launch command to run the background auto-refresh scheduler
in that process (polls the `auto_refresh` schedule table every 60 s and re-runs `refresh`
for due rows — see `auto_refresh_add`/`auto_refresh_list`/`auto_refresh_remove`/`auto_refresh_trigger` and the
`status` command). `scripts/idx.sh --headless --auto-refresh` is the local launcher with auto-refresh on.
Background runs are quiet (warnings/errors only). Their live progress — phase and percentage,
e.g. `reconciling 42% (1234/2900 files)` — is stored in the schedule table and shown by
`auto_refresh_list` (PROGRESS column) and `index_verify` (REFRESH column), from any process.

A schedule row runs either every N seconds (`auto_refresh_add --source x --interval 3600`) or on a
cron schedule in local time (`auto_refresh_add --source x --cron "0 1/6 * * *"` = 01:00, 07:00, 13:00,
19:00; exactly one of the two; `auto_refresh_set` switches a row between them). `auto_refresh_list`
shows SCHEDULE, NEXT and DUE_IN; see `docs/auto_refresh.md`.

A schedule row can keep a git clone current: `auto_refresh_add ... --update_type git` (or
`auto_refresh_set <id> --update_type git`) makes each run do `git pull --ff-only` in the
**source root** first (never prompting for credentials, with a timeout) and refresh only if
HEAD differs from the revision this **row** last refreshed successfully (`auto_refresh.last_revision`,
shown as REV in `auto_refresh_list`; last status `ok (unchanged)` otherwise; a NULL revision counts as
changed, and a failed or cancelled refresh never advances it, so every row of a source refreshes once per
upstream change). Changing a row's `--folder` or `--update_type` resets it. If the pull fails, the refresh still runs and the status
reads `ok (git pull failed: <msg>)`. `auto_refresh_set --id <id>` changes `--interval`,
`--folder`, `--enabled true|false` and `--update_type` of an existing row (it replaces the
former `auto_refresh_enable`/`auto_refresh_disable`); all auto_refresh commands are CLI-only.

### Optional config fields


| Field | Default | Description |
|-------|---------|-------------|
| `mcp_http_auth_token` | `None` | Bearer token required in `Authorization` header (`None` = no auth) |
| `mcp_http_max_pending_requests` | `16` | Max MCP tool calls queued or running in the request scheduler before returning 503 (`0` = unlimited); a full scheduler lane queue answers the same 503 |
| `mcp_http_max_body_bytes` | `1048576` | Max size in bytes of one request body; a larger body is answered with HTTP 413 (`0` = unlimited) |
| `grep_index_warmup` | `True` | Read the grep index files once in the background at start (and after a refresh wrote segments) so the first grep is not cold; `False` = off (`docs/grep_index.md`) |
| `mcp_http_skills_ttl_ms` | `3600000` | Cache hint (`ttlMs`) sent with `skills/list`, `skills/get`, `resources/*` and `server/discover` (MCP Skills extension, `docs/mcp_skills.md`) |

## First smoke test

1. Start Meilisearch and the server as above (`--headless`, HTTP on `127.0.0.1:8765`).
2. Index something small: `./run.sh run --config /path/to/my-project.json source_add ./docs --source docs` (details in [chapter 2](02-indexing-sources.md)).
3. Check the index: `./run.sh run --config /path/to/my-project.json status` and `index_verify` (SQLite and Meilisearch counts agree).
4. Query it once from the shell: `./run.sh run --config /path/to/my-project.json search "my query"`.
5. Check the HTTP endpoint answers JSON-RPC:
   `curl -s -X POST http://127.0.0.1:8765/mcp -H 'Content-Type: application/json' -d '{"jsonrpc":"2.0","id":1,"method":"tools/list"}'`
   (add `-H 'Authorization: Bearer <token>'` when `mcp_http_auth_token` is set).

## Script run.sh

`run.sh` is the single entry point for build/test/run/generate/clean operations.

```
./run.sh help
```

The commands you need as a user: `build` (compile), `run` (the app: TUI on a terminal with no command, otherwise one command; flags `--config <file>`,
`--auto-refresh`, `--headless`, `--no-tui`), `package` (dist/ and the tarball), `check-package`, `clean`. Developers also use `test`, `test-one`,
`generate` and `prepare-repo`; they are described in the [developer manual, chapter 03](../developer/03-build-test-release.md).

## Next

- Index your first sources: [02 Indexing sources](02-indexing-sources.md).
- Connect an agent: [04 MCP server](04-mcp-server.md), which also holds "Registering the HTTP server with Claude Code".
- Keep it running: [05 Operations](05-operations.md).
