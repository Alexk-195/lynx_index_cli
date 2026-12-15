// @file_purpose Tests for McpProtocolHandler protocol, tools/list shape and parameter extraction
// @keywords jsonrpc-2.0 initialize ping tools/list extractPositional extractFlags parameter-validation inputSchema include_files exclude_files
import lynxindex.*;
import org.junit.jupiter.api.*;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

public class McpProtocolHandlerTest extends McpServerTestBase {

    // =========================================================================
    // Protocol tests
    // =========================================================================

    @Test
    void processMessage_initialize_returnsProtocolVersion() throws Exception {
        String initMsg = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\","
            + "\"params\":{\"protocolVersion\":\"2024-11-05\",\"capabilities\":{}}}";
        JsonNode resp = sendMessage(initMsg);
        assertEquals("2.0", resp.path("jsonrpc").asText());
        assertEquals("2024-11-05", resp.path("result").path("protocolVersion").asText());
        assertEquals("lynx_index", resp.path("result").path("serverInfo").path("name").asText());
    }

    @Test
    void processMessage_notification_returnsNull() throws Exception {
        String notification = "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}";
        String response = server.processMessage(notification);
        assertNull(response, "Notifications should produce no response");
    }

    @Test
    void processMessage_ping_returnsEmptyResult() throws Exception {
        String ping = "{\"jsonrpc\":\"2.0\",\"id\":5,\"method\":\"ping\"}";
        JsonNode resp = sendMessage(ping);
        assertEquals(5, resp.path("id").asInt());
        assertFalse(resp.has("error"));
    }

    @Test
    void processMessage_unknownMethod_returnsError() throws Exception {
        String msg = "{\"jsonrpc\":\"2.0\",\"id\":9,\"method\":\"no/such/method\"}";
        JsonNode resp = sendMessage(msg);
        assertEquals(-32601, resp.path("error").path("code").asInt());
    }

    // =========================================================================
    // Tool list
    // =========================================================================

    // -- Guard: exposed tool set == mcp_tool(true) marked set --

    private static final Set<String> EXPECTED_MCP_TOOLS = Set.of(
        "version", "help", "search", "search_by_filename", "read_file_lines",
        "list_folder", "source_list",
        "search_recent",
        "search_count", "search_regex",
        "status", "search_by_element", "read_outline", "read_element",
        "report_add", "report_list", "report_run", "report_remove");

    private static final Set<String> SENSITIVE_COMMANDS = Set.of(
        "index_remove", "source_set",
        "index_push", "refresh", "source_add", "set_mode", "eval",
        "source_remove", "index_init", "index_file");

    private Set<String> toolNames(JsonNode toolsArray) {
        Set<String> names = new LinkedHashSet<>();
        for (JsonNode t : toolsArray) names.add(t.path("name").asText());
        return names;
    }

    private JsonNode getToolsArray() throws Exception {
        String msg = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}";
        return sendMessage(msg).path("result").path("tools");
    }

    @Test
    void toolsList_exposedToolsMatchMarkedSet() throws Exception {
        assertEquals(EXPECTED_MCP_TOOLS, toolNames(getToolsArray()),
            "Exposed MCP tools must match the mcp_tool(true)-marked set in the group files");
    }

    @Test
    void toolsList_sensitiveCommandsAbsent() throws Exception {
        Set<String> names = toolNames(getToolsArray());
        for (String sensitive : SENSITIVE_COMMANDS) {
            assertFalse(names.contains(sensitive),
                "Sensitive command must not appear in tools/list: " + sensitive);
        }
    }

    // -- Guard: param names in tools/list match group-file declarations --

    private static final Map<String, Set<String>> EXPECTED_PARAMS = new java.util.HashMap<>() {{
        put("version",          Set.of());
        put("help",             Set.of("skill", "reports", "topic"));
        put("search",           Set.of("query", "source", "type", "ext", "date_after", "date_before", "sort", "limit", "max_chunks", "collapse", "include_files", "exclude_files", "case_sensitive_files", "facets"));
        put("search_by_filename", Set.of("name", "source", "limit", "count", "detailed"));
        put("read_file_lines", Set.of("path", "uid", "start_line", "end_line", "max_lines", "context_lines", "print_line_numbers"));
        put("list_folder",Set.of("path", "source", "uid", "depth"));
        put("source_list",     Set.of("detailed"));
        put("search_recent",   Set.of("source", "limit"));
        put("read_outline",    Set.of("path", "uid", "depth", "kind", "doc", "limit"));
        put("read_element",     Set.of("name", "path", "uid", "kind", "source", "max_lines", "print_line_numbers"));
        put("search_by_element", Set.of("name", "kind", "source", "members", "limit"));
        put("search_count",    Set.of("query", "source", "type", "ext"));
        put("search_regex",    Set.of("pattern", "source", "fixed", "ignore_case", "limit", "ext", "non_utf8", "count", "index", "profile"));
        put("status",           Set.of("source", "details", "tables", "exact", "json"));
        put("report_add",       Set.of("name", "description", "sql", "params"));
        put("report_list",      Set.of("sql"));
        put("report_run",       Set.of("report", "params", "limit"));
        put("report_remove",    Set.of("report"));
    }};

    @Test
    void toolsList_paramNamesMatchDef() throws Exception {
        JsonNode tools = getToolsArray();
        for (JsonNode tool : tools) {
            String name = tool.path("name").asText();
            Set<String> expected = EXPECTED_PARAMS.get(name);
            assertNotNull(expected, "No expected params defined for tool: " + name);
            Set<String> actual = new LinkedHashSet<>();
            tool.path("inputSchema").path("properties").fieldNames().forEachRemaining(actual::add);
            assertEquals(expected, actual,
                "Param names mismatch for tool '" + name + "': expected " + expected + " got " + actual);
        }
    }

    @Test
    void toolsList_noHyphenatedDateParams() throws Exception {
        JsonNode tools = getToolsArray();
        for (JsonNode tool : tools) {
            JsonNode props = tool.path("inputSchema").path("properties");
            String toolName = tool.path("name").asText();
            props.fieldNames().forEachRemaining(p -> {
                assertFalse(p.contains("-"),
                    "Tool '" + toolName + "' has hyphenated param '" + p + "' — must use underscores");
            });
        }
    }

    @Test
    void toolsList_containsAllTools() throws Exception {
        String msg = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}";
        JsonNode resp = sendMessage(msg);
        JsonNode tools = resp.path("result").path("tools");
        assertTrue(tools.isArray());
        assertEquals(EXPECTED_MCP_TOOLS.size(), tools.size(),
            "Expected exactly " + EXPECTED_MCP_TOOLS.size() + " tools");
    }

    @Test
    void toolsList_toolNames_areCorrect() throws Exception {
        String msg = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}";
        JsonNode resp = sendMessage(msg);
        JsonNode tools = resp.path("result").path("tools");
        Set<String> names = new HashSet<>();
        for (JsonNode t : tools) names.add(t.path("name").asText());
        assertTrue(names.contains("version"));
        assertTrue(names.contains("help"));
        assertTrue(names.contains("search"));
        assertTrue(names.contains("search_by_filename"));
        assertFalse(names.contains("find_files"), "the old name is not listed (ticket 3056)");
        assertTrue(names.contains("read_file_lines"));
        assertFalse(names.contains("read_lines"), "removed in 9.11.0");
        assertFalse(names.contains("read_chunk"), "removed in 9.11.0");
        assertFalse(names.contains("read_file"), "removed in 9.11.0");
        assertTrue(names.contains("list_folder"));
        assertTrue(names.contains("source_list"));
        assertFalse(names.contains("search_code"),     "search_code must be gone");
        assertFalse(names.contains("search_docs"),     "search_docs must be gone");
        assertFalse(names.contains("search_examples"), "search_examples must be gone");
    }

    @Test
    void toolsList_search_hasRequiredQueryAndDateFlags() throws Exception {
        String msg = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}";
        JsonNode resp = sendMessage(msg);
        JsonNode tools = resp.path("result").path("tools");
        JsonNode searchTool = null;
        for (JsonNode t : tools) {
            if ("search".equals(t.path("name").asText())) { searchTool = t; break; }
        }
        assertNotNull(searchTool, "search tool not found");
        JsonNode required = searchTool.path("inputSchema").path("required");
        assertTrue(required.isArray() && required.size() > 0);
        assertEquals("query", required.get(0).asText());
        JsonNode props = searchTool.path("inputSchema").path("properties");
        assertTrue(props.has("query"),       "search must advertise query");
        assertTrue(props.has("source"),      "search must advertise source");
        assertTrue(props.has("type"),        "search must advertise type");
        assertTrue(props.has("date_after"),  "search must advertise date_after");
        assertTrue(props.has("date_before"), "search must advertise date_before");
        assertTrue(props.has("limit"),       "search must advertise limit");
        assertTrue(props.has("include_files") && props.has("exclude_files") && props.has("case_sensitive_files"),
            "search must advertise the file glob params (ticket 2282)");
        assertTrue(props.path("include_files").has("oneOf") && props.path("exclude_files").has("oneOf"),
            "include_files/exclude_files accept string or array");
        assertEquals("boolean", props.path("case_sensitive_files").path("type").asText());
        assertFalse(props.has("date-after"),  "search must NOT advertise hyphenated date-after");
        assertFalse(props.has("date-before"), "search must NOT advertise hyphenated date-before");
        assertFalse(props.has("min_version"), "search must NOT advertise min_version");
        assertFalse(props.has("max_version"), "search must NOT advertise max_version");
    }

    @Test
    void toolsList_readFileLines_hasNoRequiredParameter() throws Exception {
        String msg = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}";
        JsonNode resp = sendMessage(msg);
        JsonNode tools = resp.path("result").path("tools");
        JsonNode getChunk = null;
        for (JsonNode t : tools) {
            if ("read_file_lines".equals(t.path("name").asText())) { getChunk = t; break; }
        }
        assertNotNull(getChunk);
        Set<String> required = new HashSet<>();
        for (JsonNode r : getChunk.path("inputSchema").path("required")) required.add(r.asText());
        assertTrue(required.isEmpty(), "path or uid is checked by the command, ranges are optional: " + required);
    }

    // =========================================================================
    // Parameter extraction (pure unit tests — no I/O)
    // =========================================================================

    @Test
    void extractPositional_search() throws Exception {
        JsonNode params = MAPPER.readTree("{\"query\":\"tcp connect\",\"source\":\"linux\"}");
        assertEquals("tcp connect", McpProtocolHandler.extractPositional("search", params));
    }

    @Test
    void extractPositional_findFile() throws Exception {
        JsonNode params = MAPPER.readTree("{\"name\":\"socket.c\"}");
        assertEquals("socket.c", McpProtocolHandler.extractPositional("find_files", params));
    }

    @Test
    void extractPositional_readFileLines_path() throws Exception {
        JsonNode params = MAPPER.readTree("{\"path\":\"linux/net/socket.c\",\"start_line\":10,\"end_line\":20}");
        assertEquals("linux/net/socket.c", McpProtocolHandler.extractPositional("read_file_lines", params));
    }

    @Test
    void extractPositional_readFileLines_uid() throws Exception {
        JsonNode params = MAPPER.readTree("{\"uid\":\"C-1A2B3\"}");
        assertNull(McpProtocolHandler.extractPositional("read_file_lines", params), "uid is a flag, path is the positional");
        assertEquals("C-1A2B3", McpProtocolHandler.extractFlags("read_file_lines", params).get("uid"));
    }

    @Test
    void extractPositional_exploreStructure_withPath() throws Exception {
        JsonNode params = MAPPER.readTree("{\"path\":\"myproject/src\"}");
        assertEquals("myproject/src", McpProtocolHandler.extractPositional("list_folder", params));
    }

    @Test
    void extractPositional_exploreStructure_sourceOnly_returnsNull() throws Exception {
        JsonNode params = MAPPER.readTree("{\"source\":\"myproject\"}");
        assertNull(McpProtocolHandler.extractPositional("list_folder", params));
    }

    @Test
    void extractFlags_search_fileGlobParams_arrayAndString() throws Exception {
        JsonNode params = MAPPER.readTree(
            "{\"query\":\"q\",\"include_files\":[\"*.c\",\"*.h\"],\"exclude_files\":\"Documentation/*\","
            + "\"case_sensitive_files\":true}");
        Map<String, String> flags = McpProtocolHandler.extractFlags("search", params);
        assertEquals("*.c,*.h",         flags.get("include_files"));
        assertEquals("Documentation/*", flags.get("exclude_files"));
        assertEquals("true",            flags.get("case_sensitive_files"));
    }

    @Test
    void extractFlags_search_allOptionalParams() throws Exception {
        JsonNode params = MAPPER.readTree(
            "{\"query\":\"q\",\"source\":\"linux\",\"type\":\"code\",\"ext\":\".c\","
            + "\"date_after\":\"2024-01-01\",\"date_before\":\"2025-01-01\","
            + "\"sort\":\"mtime:desc\",\"limit\":5}");
        Map<String, String> flags = McpProtocolHandler.extractFlags("search", params);
        assertEquals("linux",       flags.get("source"));
        assertEquals("code",        flags.get("type"));
        assertEquals(".c",          flags.get("ext"));
        assertEquals("2024-01-01",  flags.get("date_after"));
        assertEquals("2025-01-01",  flags.get("date_before"));
        assertEquals("mtime:desc",  flags.get("sort"));
        assertEquals("5",           flags.get("limit"));
    }

    @Test
    void extractFlags_search_missingOptionals_emptyMap() throws Exception {
        JsonNode params = MAPPER.readTree("{\"query\":\"q\"}");
        Map<String, String> flags = McpProtocolHandler.extractFlags("search", params);
        assertTrue(flags.isEmpty());
    }

    @Test
    void extractFlags_readFileLines_includesStartAndEnd() throws Exception {
        JsonNode params = MAPPER.readTree("{\"path\":\"p\",\"start_line\":100,\"end_line\":150}");
        Map<String, String> flags = McpProtocolHandler.extractFlags("read_file_lines", params);
        assertEquals("100", flags.get("start_line"));
        assertEquals("150", flags.get("end_line"));
    }

    @Test
    void extractFlags_readFileLines_withContextLines() throws Exception {
        JsonNode params = MAPPER.readTree("{\"uid\":\"C-14\",\"context_lines\":20}");
        Map<String, String> flags = McpProtocolHandler.extractFlags("read_file_lines", params);
        assertEquals("20", flags.get("context_lines"));
    }

    @Test
    void extractPositional_missingRequired_throws() {
        JsonNode params = MAPPER.createObjectNode();
        assertThrows(IllegalArgumentException.class,
            () -> McpProtocolHandler.extractPositional("search", params));
    }

    @Test
    void missingRequired_errorNamesToolSignatureAndSibling() {
        JsonNode params = MAPPER.createObjectNode();
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
            () -> McpProtocolHandler.extractFlags("report_add", MAPPER.createObjectNode().put("name", "r")));
        assertEquals("report_add needs: name, description, sql. Usage: report_add(name, description, sql, params?).", e.getMessage());
        IllegalArgumentException e2 = assertThrows(IllegalArgumentException.class,
            () -> McpProtocolHandler.extractPositional("read_element", params));
        assertTrue(e2.getMessage().startsWith("read_element needs: name. Usage: read_element(name, path?, uid?, kind?, source?, max_lines?, print_line_numbers?)."));
        assertTrue(e2.getMessage().contains("read_file_lines"));
    }

    @Test
    void missingRequiredFlag_errorUsesTemplate() throws Exception {
        JsonNode params = MAPPER.readTree("{\"name\":\"r\",\"description\":\"d\"}");
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
            () -> McpProtocolHandler.extractFlags("report_add", params));
        assertTrue(e.getMessage().startsWith("report_add needs: name, description, sql."));
        assertFalse(e.getMessage().contains("Required parameter missing"));
    }

    @Test
    void toolDescriptions_startWithSignatureAndAreShort() throws Exception {
        JsonNode tools = sendMessage("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}").path("result").path("tools");
        for (JsonNode t : tools) {
            String name = t.get("name").asText();
            String desc = t.get("description").asText();
            assertTrue(desc.startsWith(name + "("), name + " description must start with signature: " + desc);
            // search names the IN column (enclosing element, ticket 2560): 40 characters more.
            int max = name.equals("search") ? 320 : name.equals("search_regex") ? 320 : 260; // grep names the index freshness (ticket 3024)
            assertTrue(desc.length() <= max, name + " description too long (" + desc.length() + ")");
            String sig = desc.substring(name.length() + 1, desc.indexOf(')'));
            java.util.List<String> fromDesc = new java.util.ArrayList<>();
            if (!sig.isBlank()) for (String p : sig.split(",\\s*")) fromDesc.add(p.replace("?", ""));
            java.util.List<String> fromSchema = new java.util.ArrayList<>();
            t.get("inputSchema").get("properties").fieldNames().forEachRemaining(fromSchema::add);
            assertEquals(fromSchema, fromDesc, name + " signature must match schema");
        }
    }

    @Test
    void sharedParameterNames_oneMeaning_andOldNamesAbsent() throws Exception {
        JsonNode tools = sendMessage("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}").path("result").path("tools");
        Set<String> oldTools = Set.of("get_chunk", "expand_context", "get_file", "find_file", "explore_structure");
        Set<String> oldParams = Set.of("id", "start", "end", "lines");
        Map<String, String> typeOf = new HashMap<>();
        for (JsonNode t : tools) {
            String name = t.get("name").asText();
            assertFalse(oldTools.contains(name), "old tool name in tools/list: " + name);
            var props = t.get("inputSchema").get("properties");
            var it = props.fields();
            while (it.hasNext()) {
                var e = it.next();
                assertFalse(oldParams.contains(e.getKey()), name + " exposes old parameter " + e.getKey());
                if (Set.of("path", "start_line", "end_line", "uid", "context_lines", "source", "limit").contains(e.getKey())
                        && e.getValue().has("type") && !"source".equals(e.getKey())) {
                    String prev = typeOf.put(e.getKey(), e.getValue().get("type").asText());
                    if (prev != null) assertEquals(prev, e.getValue().get("type").asText(),
                        "shared param " + e.getKey() + " has differing type in " + name);
                }
            }
        }
        // chunk_id is gone (uid since 2880); context_lines belongs only to read_file_lines
        for (JsonNode t : tools) {
            String name = t.get("name").asText();
            if (!name.equals("read_file_lines")) {
                assertFalse(t.get("inputSchema").get("properties").has("chunk_id"), name + " must not take chunk_id (renamed uid, 2880)");
                assertFalse(t.get("inputSchema").get("properties").has("context_lines"), name + " must not take context_lines");
            }
        }
    }

    @Test
    void toolsCall_help_skillTrue_returnsSkillFile() throws Exception {
        String expected = java.nio.file.Files.readString(java.nio.file.Path.of("skills/lynx-search/SKILL.md"),
            java.nio.charset.StandardCharsets.UTF_8);
        String text = toolCallText("help", "{\"skill\":true}");
        assertEquals(expected.trim(), text);
        assertTrue(text.startsWith("---\nname: lynx-search"), "YAML front matter must be included");
    }

    @Test
    void toolsCall_help_default_isQuickReference() throws Exception {
        String text = toolCallText("help", "{}");
        assertTrue(text.startsWith("LYNX_INDEX QUICK REFERENCE"));
        assertFalse(text.contains("name: lynx-search"));
    }


    // -- docs/mcp_tools_overview.tex (generated, ticket 3040) lists exactly the tools/list surface --

    /** Undoes the escapes of the overview's name cells: \\_\\allowbreak{} and \\texttt{...}. */
    private static String texName(String cell) {
        return cell.replace("\\allowbreak{}", "").replace("\\_", "_");
    }

    @Test
    void mcpToolsOverviewTex_listsExactlyTheToolsAndParametersOfToolsList() throws Exception {
        String tex = java.nio.file.Files.readString(java.nio.file.Path.of("docs/mcp_tools_overview.tex"));
        java.util.regex.Matcher sub = java.util.regex.Pattern.compile("\\\\subsection\\{\\\\texttt\\{([^}]*)\\}\\}").matcher(tex);
        List<Integer> starts = new ArrayList<>();
        List<String> texTools = new ArrayList<>();
        while (sub.find()) { texTools.add(texName(sub.group(1))); starts.add(sub.start()); }
        starts.add(tex.indexOf("\\end{document}"));

        List<String> listTools = new ArrayList<>();
        JsonNode tools = getToolsArray();
        for (JsonNode t : tools) listTools.add(t.path("name").asText());
        assertEquals(listTools, texTools, "tools of the .tex (in order) vs tools/list; regenerate with ./run.sh generate");

        for (int i = 0; i < texTools.size(); i++) {
            String block = tex.substring(starts.get(i), starts.get(i + 1));
            List<String> rows = new ArrayList<>();
            Map<String, String> required = new LinkedHashMap<>();
            int head = block.indexOf("\\endhead");
            if (head >= 0) {
                for (String line : block.substring(head + "\\endhead".length(), block.indexOf("\\bottomrule")).trim().split("\n")) {
                    String[] cells = line.split(" & ");
                    java.util.regex.Matcher nm = java.util.regex.Pattern.compile("^\\\\texttt\\{(.*?)\\}(?: \\{\\\\scriptsize\\(positional\\)\\})?$").matcher(cells[0]);
                    assertTrue(nm.matches(), "parameter name cell: " + cells[0]);
                    String name = texName(nm.group(1));
                    rows.add(name);
                    required.put(name, cells[2]);
                }
            }
            JsonNode schema = tools.get(i).path("inputSchema");
            List<String> expected = new ArrayList<>();
            schema.path("properties").fieldNames().forEachRemaining(expected::add);
            assertEquals(expected, rows, "parameters of " + texTools.get(i) + " in the .tex vs tools/list");
            Set<String> req = new HashSet<>();
            schema.path("required").forEach(r -> req.add(r.asText()));
            for (String name : expected) {
                assertEquals(req.contains(name) ? "yes" : "no", required.get(name), "required flag of " + texTools.get(i) + "." + name);
            }
        }
    }

    // -- docs/mcp_tools_overview.md (generated) lists exactly the tools/list surface, like the .tex --

    @Test
    void mcpToolsOverviewMd_listsExactlyTheToolsAndParametersOfToolsList() throws Exception {
        String md = java.nio.file.Files.readString(java.nio.file.Path.of("docs/mcp_tools_overview.md"));
        java.util.regex.Matcher head = java.util.regex.Pattern.compile("(?m)^### `([^`]+)`$").matcher(md);
        List<Integer> starts = new ArrayList<>();
        List<String> mdTools = new ArrayList<>();
        while (head.find()) { mdTools.add(head.group(1)); starts.add(head.start()); }
        starts.add(md.length());

        List<String> listTools = new ArrayList<>();
        JsonNode tools = getToolsArray();
        for (JsonNode t : tools) listTools.add(t.path("name").asText());
        assertEquals(listTools, mdTools, "tools of the .md (in order) vs tools/list; regenerate with ./run.sh generate");

        java.util.regex.Pattern row = java.util.regex.Pattern.compile("(?m)^\\| `([^`]+)`(?: \\(positional\\))? \\| [^|]*(?:\\\\\\|[^|]*)* \\| (yes|no) \\|");
        for (int i = 0; i < mdTools.size(); i++) {
            String block = md.substring(starts.get(i), starts.get(i + 1));
            int end = block.indexOf("\n## ");
            if (end >= 0) block = block.substring(0, end);
            List<String> rows = new ArrayList<>();
            Map<String, String> required = new LinkedHashMap<>();
            java.util.regex.Matcher m = row.matcher(block);
            while (m.find()) { rows.add(m.group(1)); required.put(m.group(1), m.group(2)); }
            JsonNode schema = tools.get(i).path("inputSchema");
            List<String> expected = new ArrayList<>();
            schema.path("properties").fieldNames().forEachRemaining(expected::add);
            assertEquals(expected, rows, "parameters of " + mdTools.get(i) + " in the .md vs tools/list");
            Set<String> req = new HashSet<>();
            schema.path("required").forEach(r -> req.add(r.asText()));
            for (String name : expected) {
                assertEquals(req.contains(name) ? "yes" : "no", required.get(name), "required flag of " + mdTools.get(i) + "." + name);
            }
        }
    }
}
