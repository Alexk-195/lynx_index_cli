// @file_purpose Transport-independent MCP JSON-RPC 2.0 message handler used by the HTTP MCP server
// @keywords EventBus McpCall event duration client processMessage newMcpConsole RequestRejectedException protocolVersion serverInfo tools/list tools/call initialize ping notifications/initialized toolResult isError runStructured Origin.MCP dual-era server/discover 2026-07-28 _meta HeaderMismatch -32020 UnsupportedProtocolVersion -32022 MCP-Protocol-Version Mcp-Method Mcp-Name capabilities.extensions skills/list skills/get resources/read
package lynxindex;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * MCP JSON-RPC 2.0 message handler, independent of the transport. {@link LynxIndexHttpMcpServer}
 * feeds it one request body per HTTP POST; the former STDIO transport was removed in ticket 1981.
 *
 * <p>Read-side tools exposed: {@code search}, {@code find_files},
 * {@code read_file_lines}, {@code list_folder},
 * {@code list_sources}, {@code status}.
 * MCP is read-only (ticket 1984): write-side commands (index_file, reindex, refresh,
 * index_remove, ...) are kept off the MCP surface intentionally. One exception (ticket 2820): {@code report_add} and
 * {@code report_delete} write only the {@code reports} table; the report SQL is validated by {@link ReportSql}.
 *
 * <p>Tool execution delegates to the existing CLI command objects through
 * {@link LynxIndexCLI#dispatchStructured}, which bypasses the CLI string
 * tokenizer and is injection-safe for structured JSON parameters. Each call is queued in the
 * {@link RequestScheduler} as origin MCP ({@link LynxIndexCLI#runStructured}, ticket 1974) and
 * awaited. A rejected submit (MCP limit or full lane queue) is not turned into a tool result:
 * {@link RequestScheduler.RequestRejectedException} propagates out of {@link #processMessage} so
 * the transport answers it as overload (HTTP 503, ticket 1982).
 *
 * <p>Every {@code tools/call} publishes one {@link EventBus.McpCall} event on the CLI's
 * {@link LynxIndexCLI#getEventBus() event bus} (ticket 1983): client (if known), tool, a redacted
 * args summary, the duration (queue wait included) and ok/error. A load-shed call is published as
 * an error ({@value RequestScheduler#BUSY_MESSAGE}) before the rejection propagates.
 *
 * <p>MCP output has its own console settings ({@link #newMcpConsole}): plain text, no colours,
 * width {@code output_max_width_plain}. The shared CLI console is never switched for MCP.
 */
public class McpProtocolHandler {

    static final ObjectMapper MAPPER = new ObjectMapper();

    /** Name in {@code serverInfo}; hosts key skills on server identity, so it stays stable. */
    static final String SERVER_NAME = "lynx_index";
    /** The version every legacy {@code initialize} gets unless it opts into the Skills extension. */
    static final String LEGACY_PROTOCOL_VERSION = "2024-11-05";
    /** Legacy revisions echoed to a client that negotiates the Skills extension in {@code initialize}. */
    static final java.util.Set<String> LEGACY_EXTENSION_VERSIONS = java.util.Set.of("2025-03-26", "2025-06-18", "2025-11-25");
    /** Modern (per-request {@code _meta}) revisions served statelessly. */
    static final List<String> MODERN_VERSIONS = List.of("2026-07-28");
    /** {@code _meta} key that marks a modern request. */
    static final String META_PROTOCOL_VERSION = "io.modelcontextprotocol/protocolVersion";
    /** Default of {@code mcp_http_skills_ttl_ms}. */
    static final long DEFAULT_TTL_MS = 3_600_000L;

    private final LynxIndexCLI cli;

    public McpProtocolHandler(LynxIndexCLI cli) {
        this.cli = cli;
    }

    // =========================================================================
    // Message dispatch
    // =========================================================================

    /**
     * Processes one JSON-RPC 2.0 message string.
     * Returns the serialised response, or {@code null} for notifications.
     *
     * @throws RequestScheduler.RequestRejectedException when a tool call is load-shed (server busy)
     */
    public String processMessage(String json) throws Exception {
        return processMessage(json, null);
    }

    /**
     * {@link #processMessage(String)} with a description of the calling client for the MCP call
     * events (e.g. the HTTP User-Agent), or {@code null} when unknown. Never pass credentials.
     */
    public String processMessage(String json, String client) throws Exception {
        return process(json, client, null).body();
    }

    /**
     * One reply of {@link #process}: the HTTP status the transport should send and the JSON-RPC body
     * ({@code null} for a notification, sent as 202 without a body).
     */
    public record Reply(int httpStatus, String body) {
    }

    /**
     * Processes one JSON-RPC message for a transport that has request headers (ticket 2870).
     *
     * <p>Dual-era (see {@code docs/mcp_skills.md}): a request whose {@code params._meta} carries
     * {@value #META_PROTOCOL_VERSION} is a modern (2026-07-28) request and is served statelessly by
     * {@link #processModern}; everything else takes the legacy path, which answers exactly as before ticket 2870 for
     * every method an old client sends.
     *
     * @param headers request header lookup (case-insensitive), or {@code null} when the transport has none (then no
     *                header validation takes place)
     * @throws RequestScheduler.RequestRejectedException when a tool call is load-shed (server busy)
     */
    public Reply process(String json, String client, Function<String, String> headers) throws Exception {
        JsonNode msg = MAPPER.readTree(json);
        String method = msg.path("method").asText("");
        boolean hasId = msg.has("id") && !msg.get("id").isNull();
        JsonNode id = hasId ? msg.get("id") : null;
        JsonNode version = msg.path("params").path("_meta").get(META_PROTOCOL_VERSION);
        if (version != null && !version.isNull()) {
            return processModern(msg, method, id, version.asText(""), client, headers);
        }
        return new Reply(200, processLegacy(msg, method, id, client));
    }

    /** The legacy (initialize-based) path: unchanged for old clients, plus the skill/resource methods. */
    private String processLegacy(JsonNode msg, String method, JsonNode id, String client) throws Exception {
        boolean hasId = id != null;
        return switch (method) {
            case "initialize" -> buildSuccessResponse(id, buildInitializeResult(msg.path("params")));
            case "notifications/initialized", "initialized" -> null;
            case "tools/list" -> buildSuccessResponse(id, buildToolsListResult());
            case "tools/call" -> {
                JsonNode params = msg.path("params");
                String toolName = params.path("name").asText("");
                JsonNode arguments = params.path("arguments");
                yield buildSuccessResponse(id, executeToolCall(toolName, arguments, client));
            }
            case "ping" -> hasId ? buildSuccessResponse(id, MAPPER.createObjectNode()) : null;
            case "skills/list", "skills/get", "resources/list", "resources/templates/list", "resources/read" ->
                hasId ? skillMethod(method, msg.path("params"), id).body() : null;
            default -> hasId
                ? buildErrorResponse(id, -32601, "Method not found: " + method)
                : null;
        };
    }

    // =========================================================================
    // Modern (2026-07-28, per-request _meta) path
    // =========================================================================

    /**
     * Serves a modern request statelessly: header validation ({@code -32020}, HTTP 400), version check
     * ({@code -32022}, HTTP 400), then the method; an unknown method is {@code -32601} with HTTP 404.
     */
    private Reply processModern(JsonNode msg, String method, JsonNode id, String version, String client,
                                Function<String, String> headers) throws Exception {
        if (headers != null) {
            String mismatch = headerMismatch(msg, method, version, headers);
            if (mismatch != null) return new Reply(400, buildErrorResponse(id, -32020, mismatch));
        }
        if (!MODERN_VERSIONS.contains(version)) {
            ObjectNode data = MAPPER.createObjectNode();
            ArrayNode supported = data.putArray("supported");
            MODERN_VERSIONS.forEach(supported::add);
            data.put("requested", version);
            return new Reply(400, buildErrorResponse(id, -32022, "Unsupported protocol version", data));
        }
        if (id == null) return new Reply(202, null); // notifications are accepted and ignored
        JsonNode params = msg.path("params");
        return switch (method) {
            case "server/discover" -> new Reply(200, buildSuccessResponse(id, buildDiscoverResult()));
            case "tools/list" -> {
                ObjectNode r = buildToolsListResult();
                r.put("resultType", "complete");
                r.put("ttlMs", ttlMs());
                r.put("cacheScope", "public");
                yield new Reply(200, buildSuccessResponse(id, r));
            }
            case "tools/call" -> {
                ObjectNode r = executeToolCall(params.path("name").asText(""), params.path("arguments"), client);
                r.put("resultType", "complete");
                yield new Reply(200, buildSuccessResponse(id, r));
            }
            case "ping" -> {
                ObjectNode r = MAPPER.createObjectNode();
                r.put("resultType", "complete");
                yield new Reply(200, buildSuccessResponse(id, r));
            }
            case "skills/list", "skills/get", "resources/list", "resources/templates/list", "resources/read" ->
                skillMethod(method, params, id);
            default -> new Reply(404, buildErrorResponse(id, -32601, "Method not found: " + method));
        };
    }

    /**
     * Streamable HTTP request-header validation of the 2026-07-28 revision: {@code MCP-Protocol-Version} and
     * {@code Mcp-Method} must be present and equal the body; {@code Mcp-Name} likewise for {@code tools/call},
     * {@code resources/read} and {@code prompts/get} (Base64 sentinel form decoded first).
     *
     * @return the error message, or {@code null} when the headers are valid
     */
    static String headerMismatch(JsonNode msg, String method, String version, Function<String, String> headers) {
        String pv = headers.apply("MCP-Protocol-Version");
        if (pv == null) return "Header mismatch: missing MCP-Protocol-Version header";
        if (!pv.equals(version))
            return "Header mismatch: MCP-Protocol-Version header value '" + pv + "' does not match body value '" + version + "'";
        String mm = headers.apply("Mcp-Method");
        if (mm == null) return "Header mismatch: missing Mcp-Method header";
        if (!mm.equals(method))
            return "Header mismatch: Mcp-Method header value '" + mm + "' does not match body value '" + method + "'";
        String bodyName = switch (method) {
            case "tools/call", "prompts/get" -> msg.path("params").path("name").asText(null);
            case "resources/read" -> msg.path("params").path("uri").asText(null);
            default -> null;
        };
        if (bodyName != null) {
            String raw = headers.apply("Mcp-Name");
            if (raw == null) return "Header mismatch: missing Mcp-Name header";
            if (!bodyName.equals(decodeHeaderValue(raw)))
                return "Header mismatch: Mcp-Name header value does not match body value '" + bodyName + "'";
        }
        return null;
    }

    /** Decodes the {@code =?base64?...?=} sentinel form; a plain value is returned as is, a bad one as {@code null}. */
    static String decodeHeaderValue(String raw) {
        if (raw.startsWith("=?base64?") && raw.endsWith("?=") && raw.length() >= 11) {
            try {
                return new String(Base64.getDecoder().decode(raw.substring(9, raw.length() - 2)), StandardCharsets.UTF_8);
            } catch (IllegalArgumentException e) {
                return null;
            }
        }
        return raw;
    }

    /** {@code server/discover}: versions, capabilities (tools, resources, the Skills extension) and server identity. */
    private ObjectNode buildDiscoverResult() {
        ObjectNode r = MAPPER.createObjectNode();
        r.put("resultType", "complete");
        ArrayNode versions = r.putArray("supportedVersions");
        MODERN_VERSIONS.forEach(versions::add);
        r.set("capabilities", skillCapabilities());
        ObjectNode info = r.putObject("_meta").putObject("io.modelcontextprotocol/serverInfo");
        info.put("name", SERVER_NAME);
        info.put("version", LynxIndexCLI.VERSION);
        r.put("ttlMs", ttlMs());
        r.put("cacheScope", "public");
        return r;
    }

    /** {@code tools}, {@code resources} and the Skills extension (no {@code directoryRead}). */
    private static ObjectNode skillCapabilities() {
        ObjectNode capabilities = MAPPER.createObjectNode();
        capabilities.set("tools", MAPPER.createObjectNode());
        capabilities.set("resources", MAPPER.createObjectNode());
        capabilities.putObject("extensions").set(McpSkills.EXTENSION_ID, MAPPER.createObjectNode());
        return capabilities;
    }

    // =========================================================================
    // Skills extension and resources (both eras)
    // =========================================================================

    /** Runs one skill/resource method; unknown URIs and cursors are -32602, a missing bundled file -32603. */
    private Reply skillMethod(String method, JsonNode params, JsonNode id) throws Exception {
        McpSkills skills;
        try {
            skills = McpSkills.get();
        } catch (java.io.IOException | IllegalStateException e) {
            return new Reply(200, buildErrorResponse(id, -32603, "Internal error: skills not available: " + e.getMessage()));
        }
        long ttl = ttlMs();
        String cursor = params.hasNonNull("cursor") ? params.get("cursor").asText() : null;
        String uri = params.hasNonNull("uri") ? params.get("uri").asText() : null;
        try {
            ObjectNode r = switch (method) {
                case "skills/list" -> skills.listSkills(MAPPER, cursor, ttl);
                case "skills/get" -> skills.getSkill(MAPPER, uri, ttl);
                case "resources/list" -> skills.listResources(MAPPER, cursor, ttl);
                case "resources/templates/list" -> skills.listResourceTemplates(MAPPER, cursor, ttl);
                case "resources/read" -> skills.readResource(MAPPER, uri, ttl);
                default -> throw new IllegalArgumentException(method);
            };
            return new Reply(200, buildSuccessResponse(id, r));
        } catch (McpSkills.InvalidParamsException e) {
            return new Reply(200, buildErrorResponse(id, -32602, e.getMessage()));
        }
    }

    /** Cache hint of the skill/resource results ({@code mcp_http_skills_ttl_ms}, default 1 h). */
    private long ttlMs() {
        LynxIndexConfiguration config = cli.getConfig();
        return config != null ? config.get_mcp_http_skills_ttl_ms() : DEFAULT_TTL_MS;
    }

    // =========================================================================
    // Initialize (legacy)
    // =========================================================================

    /**
     * The legacy {@code initialize} result. Without the Skills extension in the client's
     * {@code params.capabilities.extensions} it is exactly the pre-2870 result ({@code 2024-11-05}, {@code tools}).
     * A client that lists the extension gets {@code resources} and the extension declared, and its requested version
     * back when it is a known Streamable-HTTP revision ({@link #LEGACY_EXTENSION_VERSIONS}).
     */
    private ObjectNode buildInitializeResult(JsonNode params) {
        JsonNode ext = params.path("capabilities").path("extensions");
        boolean skills = ext.isObject() && ext.has(McpSkills.EXTENSION_ID);
        ObjectNode result = MAPPER.createObjectNode();
        String requested = params.path("protocolVersion").asText("");
        result.put("protocolVersion",
            skills && LEGACY_EXTENSION_VERSIONS.contains(requested) ? requested : LEGACY_PROTOCOL_VERSION);
        if (skills) {
            result.set("capabilities", skillCapabilities());
        } else {
            ObjectNode capabilities = MAPPER.createObjectNode();
            capabilities.set("tools", MAPPER.createObjectNode());
            result.set("capabilities", capabilities);
        }
        ObjectNode serverInfo = MAPPER.createObjectNode();
        serverInfo.put("name", SERVER_NAME);
        serverInfo.put("version", LynxIndexCLI.VERSION);
        result.set("serverInfo", serverInfo);
        return result;
    }

    // =========================================================================
    // Tool list
    // =========================================================================

    ObjectNode buildToolsListResult() {
        ObjectNode result = MAPPER.createObjectNode();
        result.set("tools", McpToolRegistrar.buildTools(MAPPER));
        return result;
    }

    // =========================================================================
    // Tool execution
    // =========================================================================

    ObjectNode executeToolCall(String toolName, JsonNode params) {
        return executeToolCall(toolName, params, null);
    }

    /** Runs one tool call and publishes its {@link EventBus.McpCall} event (ticket 1983). */
    ObjectNode executeToolCall(String toolName, JsonNode params, String client) {
        java.time.Instant start = java.time.Instant.now();
        long t0 = System.nanoTime();
        ObjectNode result;
        try {
            result = runToolCall(toolName, params);
        } catch (RequestScheduler.RequestRejectedException busy) {
            publishCall(start, t0, client, toolName, params, false, RequestScheduler.BUSY_MESSAGE);
            throw busy;
        } catch (RuntimeException | Error e) {
            publishCall(start, t0, client, toolName, params, false, "Error: " + e.getMessage());
            throw e;
        }
        boolean isError = result.path("isError").asBoolean(false);
        String text = result.path("content").path(0).path("text").asText("");
        String error = null;
        if (isError) {
            int nl = text.indexOf('\n');
            error = nl >= 0 ? text.substring(0, nl) : text;
        }
        publishCall(start, t0, client, toolName, params, !isError, error, text);
        return result;
    }

    private void publishCall(java.time.Instant start, long t0, String client, String tool, JsonNode params,
                             boolean ok, String error) {
        publishCall(start, t0, client, tool, params, ok, error, null);
    }

    /** Publishes the call; {@code response} is the result text (the bus keeps its redacted start). */
    private void publishCall(java.time.Instant start, long t0, String client, String tool, JsonNode params,
                             boolean ok, String error, String response) {
        long ms = java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0);
        try {
            cli.getEventBus().publishMcpCall(start, client, tool, EventBus.summarizeArgs(params), ms, ok, error, response);
        } catch (RuntimeException e) {
            // an event must never break a tool call
        }
    }

    private ObjectNode runToolCall(String toolName, JsonNode params) {
        String positional;
        Map<String, String> flags;
        try {
            positional = extractPositional(toolName, params);
            flags = extractFlags(toolName, params);
        } catch (IllegalArgumentException e) {
            return toolResult(withRenameHint(toolName, "Error: " + e.getMessage()), true);
        }

        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        PrintStream ps = new PrintStream(baos, true, StandardCharsets.UTF_8);
        ConsoleOutput captured = newMcpConsole(ps);

        try {
            // Through the request scheduler as origin MCP (ticket 1974): the tool runs in its
            // command's lane and is observable like every other request.
            boolean found = cli.runStructured(RequestScheduler.Origin.MCP, captured, toolName, positional, flags);
            if (!found) {
                return toolResult("Error: " + RemovedTools.unknownMessage("tool", toolName), true);
            }
        } catch (RequestScheduler.RequestRejectedException e) {
            throw e; // overload: the transport answers it (HTTP 503), not a tool result
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return toolResult("Error: Tool execution interrupted", true);
        } catch (Exception e) {
            return toolResult("Error: Tool execution failed: " + e.getMessage(), true);
        }

        String output = baos.toString(StandardCharsets.UTF_8).trim();
        boolean isError = output.startsWith("Error:");
        String text = output.isEmpty() ? "(empty result)" : output;
        String note = unknownArgumentNote(toolName, params);
        if (note != null) text = note + "\n" + text; // after the error check: the note must not hide "Error:"
        return toolResult(withRenameHint(toolName, text), isError);
    }

    /** Old (internal) tool name used: accepted, answered with a one-line hint after the result (ticket 3056). */
    private String withRenameHint(String toolName, String text) {
        String hint = cli.getCommandRegistry().renameHint(toolName);
        return hint == null ? text : text + "\n" + hint;
    }

    /**
     * The console of one MCP tool call (ticket 1982): plain output mode, no colours, plain width
     * from {@code output_max_width_plain}. Independent of the shared CLI console, so MCP output
     * never depends on (or changes) the prompt's settings.
     */
    ConsoleOutput newMcpConsole(PrintStream ps) {
        ConsoleOutput out = new ConsoleOutput(ps, false);
        out.setOutputMode(ConsoleOutput.OutputMode.PLAIN);
        LynxIndexConfiguration config = cli.getConfig();
        if (config != null) {
            out.setPlainMaxWidth(config.get_output_max_width_plain());
        }
        return out;
    }

    // =========================================================================
    // Parameter extraction (package-level for testing)
    // =========================================================================

    public static String extractPositional(String tool, JsonNode params) {
        return McpToolRegistrar.extractPositional(tool, params);
    }

    public static Map<String, String> extractFlags(String tool, JsonNode params) {
        return McpToolRegistrar.extractFlags(tool, params);
    }

    /** Valid argument names per command, keyed by the INTERNAL command name (ticket 3052), read once from the generated input schemas. */
    private static volatile Map<String, List<String>> validArguments;

    private static Map<String, List<String>> validArguments() {
        Map<String, List<String>> m = validArguments;
        if (m == null) {
            m = new java.util.HashMap<>();
            for (JsonNode t : McpToolRegistrar.buildTools(MAPPER)) {
                List<String> names = new ArrayList<>();
                t.path("inputSchema").path("properties").fieldNames().forEachRemaining(names::add);
                // tools/list shows the public name; a call may use the internal name or an alias, so key by commandOf.
                m.put(McpToolRegistrar.commandOf(t.path("name").asText()), names);
            }
            validArguments = m;
        }
        return m;
    }

    /**
     * One-line note for arguments the tool does not declare (ticket 2982, a misspelled name such as
     * {@code max_results} otherwise has no effect and no hint), or {@code null} when all are known.
     */
    static String unknownArgumentNote(String tool, JsonNode params) {
        String key = McpToolRegistrar.commandOf(tool);   // a call by internal name or alias finds the same entry (ticket 3052)
        List<String> valid = key == null ? null : validArguments().get(key);
        if (valid == null || params == null || !params.isObject()) return null;
        List<String> unknown = new ArrayList<>();
        params.fieldNames().forEachRemaining(n -> { if (!valid.contains(n)) unknown.add("'" + n + "'"); });
        if (unknown.isEmpty()) return null;
        return "Note: ignored unknown argument" + (unknown.size() > 1 ? "s " : " ") + String.join(", ", unknown)
            + " (valid: " + (valid.isEmpty() ? "none" : String.join(", ", valid)) + ")";
    }

    // =========================================================================
    // JSON-RPC helpers
    // =========================================================================

    private ObjectNode toolResult(String text, boolean isError) {
        ObjectNode result = MAPPER.createObjectNode();
        ArrayNode content = MAPPER.createArrayNode();
        ObjectNode textNode = MAPPER.createObjectNode();
        textNode.put("type", "text");
        textNode.put("text", text);
        content.add(textNode);
        result.set("content", content);
        result.put("isError", isError);
        return result;
    }

    private String buildSuccessResponse(JsonNode id, JsonNode resultNode) throws Exception {
        ObjectNode resp = MAPPER.createObjectNode();
        resp.put("jsonrpc", "2.0");
        if (id != null) resp.set("id", id);
        resp.set("result", resultNode);
        return MAPPER.writeValueAsString(resp);
    }

    private String buildErrorResponse(JsonNode id, int code, String message) throws Exception {
        return buildErrorResponse(id, code, message, null);
    }

    private String buildErrorResponse(JsonNode id, int code, String message, JsonNode data) throws Exception {
        ObjectNode resp = MAPPER.createObjectNode();
        resp.put("jsonrpc", "2.0");
        if (id != null) resp.set("id", id);
        ObjectNode error = MAPPER.createObjectNode();
        error.put("code", code);
        error.put("message", message);
        if (data != null) error.set("data", data);
        resp.set("error", error);
        return MAPPER.writeValueAsString(resp);
    }
}
