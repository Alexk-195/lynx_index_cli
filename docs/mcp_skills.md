# MCP Skills extension: the lynx-search skill over MCP

Since 7.1.0 (ticket 2870) the HTTP MCP server publishes the `lynx-search` agent skill through the MCP Skills extension
(`io.modelcontextprotocol/skills`, SEP-2640; spec: https://modelcontextprotocol.io/extensions/skills, full text in
https://github.com/modelcontextprotocol/ext-skills `specification/beta/skills.mdx`). A host that implements the
extension discovers and loads the skill without a manual copy step. Hosts without it are not affected; for them the
old way stays: `help(skill=true)` / `help --skill true` and a manual copy (`dist_files/INSTALL.md`).

## What is served

| URI | Content | Source (one source for help and MCP) |
|-----|---------|--------------------------------------|
| `skill://lynx-search/SKILL.md` | the agent skill, front-matter `version` stamped by `run.sh package` | classpath `/skills/lynx-search/SKILL.md`, repo `skills/lynx-search/SKILL.md` |
| `skill://lynx-search/references/reports.md` | the report-writing guide | classpath `/docs/reports.md`, repo `docs/reports.md` |

- `BundledResources` loads both files (classpath first, repo file as fallback); `help --skill true`, `help --reports true`
  and `McpSkills` all read through it, so both ways serve the same bytes.
- `McpSkills` builds the skill entry once per process: front matter parsed to a map (flat `key: value`, unchanged), and
  a manifest with `uri`, `digest` (`sha256:<hex>` of the served bytes) and `size` (bytes) for every file, SKILL.md first.
  Packaging stamps the version, so the digest is computed from the packaged resource, not from the repo file.
- Build-time rules (an `IllegalStateException`, tested): `name` and `description` present, `name` equals the folder name
  and follows the Agent Skills naming rule, files are UTF-8, at most 512 files / 16 MiB per skill.
- No `resources/directory/read` (`directoryRead` not declared). No dynamic skills. Nothing from user paths.

## Methods

| Method | Result |
|--------|--------|
| `skills/list` | `{resultType: "complete", skills: [entry], ttlMs, cacheScope: "public"}`; one page, any `cursor` is -32602 |
| `skills/get(uri)` | `{resultType, skill: entry, ttlMs, cacheScope}` for the URI of a served SKILL.md; anything else -32602 |
| `resources/read(uri)` | `{resultType, contents: [{uri, mimeType: "text/markdown", text}], ttlMs, cacheScope}`; only manifest URIs, exact match, else -32602 |
| `resources/list` | the manifest files as resources (`uri`, `name`, `description` for SKILL.md, `mimeType`, `size`) |
| `resources/templates/list` | empty |

A skill entry is `{uri, frontmatter, resources: [{uri, digest, size}]}`. URI lookups are exact string matches, so
`..`, `.`, percent-encoded forms, other schemes, a trailing slash or the skill root never reach a file (-32602).

`ttlMs` comes from the config key `mcp_http_skills_ttl_ms` (default `3600000`, 1 h; the files change only with a build). It is
also sent with `server/discover` and the modern `tools/list`.

## Protocol versions (dual-era server)

The extension is specified against base revision `2026-07-28`, which has no `initialize` handshake (every request
carries `params._meta["io.modelcontextprotocol/protocolVersion"]`). Current clients still use `initialize`. The
server serves both:

| Client sends | Server answers |
|--------------|----------------|
| `initialize` without the extension (every current client) | exactly as before: `protocolVersion 2024-11-05`, `capabilities {tools}` |
| `initialize` with `capabilities.extensions["io.modelcontextprotocol/skills"]` | adds `resources: {}` and the extension; echoes `2025-03-26`, `2025-06-18` or `2025-11-25` if requested, else `2024-11-05` |
| a request with modern `_meta`, version `2026-07-28` | served statelessly: `server/discover`, `tools/list`, `tools/call`, `ping` and the methods above (results carry `resultType: "complete"`) |
| a modern request with another version | `-32022` Unsupported protocol version, `data: {supported: ["2026-07-28"], requested}`, HTTP 400 |

- `server/discover` returns `supportedVersions`, `capabilities {tools, resources, extensions: {skills}}`,
  `_meta["io.modelcontextprotocol/serverInfo"]` (`lynx_index`, version), `ttlMs`, `cacheScope`.
- HTTP header validation for modern requests: `MCP-Protocol-Version` and `Mcp-Method` must be present and equal the
  body, `Mcp-Name` for `tools/call` / `resources/read` / `prompts/get` (the `=?base64?...?=` form is decoded);
  otherwise `-32020` HeaderMismatch with HTTP 400. Unknown modern methods are `-32601` with HTTP 404. Legacy requests
  ignore these headers and are always HTTP 200 as before.
- The skill and resource methods are also answered on the legacy path (the HTTP transport has no session to gate on;
  an old client never calls them). `resources` is only declared to clients that opted in or speak `2026-07-28`, so an
  old client does not start calling `resources/list`.
- `serverInfo.name` stays `lynx_index`: hosts key a skill on server identity plus URI.

## Version check inside the skill

The digest changes with every version (stamped front matter). The skill says near its top: compare the front-matter
`version` with the MCP tool `version` once per session and reload on a difference (`skills/get`, else
`help(skill=true)`); a host that loaded the skill over MCP may skip this. The `help` quick reference repeats the rule.

## Host support (2026-11-25)

Claude Code and Claude (claude.ai) are listed as beta, VS Code (GitHub Copilot) as beta (on by default since 1.147) in
the ext-skills implementations list; the official client matrix lists ChatGPT, fast-agent and MCP Inspector as partial.
Details: ticket 2870 (skills extension, 7.1.0).

## Checking a server

`scripts/mcp_skills_check.py [URL] [--token T]` (default `http://127.0.0.1:8765/mcp`) speaks `2026-07-28` like a host:
discover, list, read and verify every file (size, digest, front matter, relative references), `skills/get`, a traversal
URI, and the unchanged legacy `initialize`. Exit code 0 when all checks pass.

Tests: `src/test/McpSkillsTest.java` (JSON-RPC level), `src/test/LynxIndexHttpMcpServerTest.java` (headers, HTTP
status codes, end-to-end host flow), `src/test/HelpSkillCommandTest.java` (help output unchanged).
