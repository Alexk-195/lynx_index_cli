// @file_purpose Tests for the MCP Skills extension: skills/list, skills/get, resources/read, digests, traversal, dual-era handshake regression
// @keywords McpSkills skills/list skills/get resources/read resources/list server/discover io.modelcontextprotocol/skills digest sha256 traversal -32602 -32022 initialize regression frontmatter version-check
import lynxindex.*;
import org.junit.jupiter.api.*;

import com.fasterxml.jackson.databind.JsonNode;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

public class McpSkillsTest extends McpServerTestBase {

    private static final String SKILL_URI = "skill://lynx-search/SKILL.md";
    private static final String REPORTS_URI = "skill://lynx-search/references/reports.md";
    private static final String META = "\"_meta\":{\"io.modelcontextprotocol/protocolVersion\":\"2026-07-28\","
        + "\"io.modelcontextprotocol/clientInfo\":{\"name\":\"ExampleClient\",\"version\":\"1.0.0\"},"
        + "\"io.modelcontextprotocol/clientCapabilities\":{}}";

    // =========================================================================
    // Helpers
    // =========================================================================

    private static String legacy(String method, String params) {
        return "{\"jsonrpc\":\"2.0\",\"id\":7,\"method\":\"" + method + "\",\"params\":" + params + "}";
    }

    /** A modern request: params with the 2026-07-28 _meta plus {@code extra} fields (may be empty). */
    private static String modern(String method, String extra) {
        String p = extra.isEmpty() ? "{" + META + "}" : "{" + META + "," + extra + "}";
        return "{\"jsonrpc\":\"2.0\",\"id\":7,\"method\":\"" + method + "\",\"params\":" + p + "}";
    }

    private JsonNode result(String json) throws Exception {
        JsonNode r = sendMessage(json);
        assertFalse(r.has("error"), "unexpected error: " + r.path("error"));
        return r.path("result");
    }

    private int errorCode(String json) throws Exception {
        JsonNode r = sendMessage(json);
        assertFalse(r.has("result"), "expected an error, got " + r);
        return r.path("error").path("code").asInt();
    }

    private static String quote(String s) throws Exception {
        return MAPPER.writeValueAsString(s);
    }

    // =========================================================================
    // Old clients: handshake and tools unchanged
    // =========================================================================

    @Test
    void legacyInitialize_withoutExtension_isExactlyTheOldResult() throws Exception {
        String expected = "{\"jsonrpc\":\"2.0\",\"id\":7,\"result\":{\"protocolVersion\":\"2024-11-05\","
            + "\"capabilities\":{\"tools\":{}},\"serverInfo\":{\"name\":\"lynx_index\",\"version\":\""
            + LynxIndexCLI.VERSION + "\"}}}";
        for (String params : List.of(
                "{\"protocolVersion\":\"2024-11-05\",\"capabilities\":{}}",
                "{\"protocolVersion\":\"2025-06-18\",\"capabilities\":{\"roots\":{}},\"clientInfo\":{\"name\":\"c\",\"version\":\"1\"}}",
                "{\"protocolVersion\":\"2025-11-25\",\"capabilities\":{\"extensions\":{\"io.modelcontextprotocol/ui\":{}}}}",
                "{}")) {
            assertEquals(expected, server.processMessage(legacy("initialize", params)), params);
        }
    }

    @Test
    void legacyToolsList_unchanged_noCacheFields() throws Exception {
        JsonNode r = result(legacy("tools/list", "{}"));
        assertEquals(List.of("tools"), iterFieldNames(r));
        assertTrue(r.path("tools").size() > 10);
    }

    @Test
    void legacyServerDiscover_withoutMeta_isStillMethodNotFound() throws Exception {
        assertEquals(-32601, errorCode(legacy("server/discover", "{}")));
    }

    @Test
    void legacyInitialize_withSkillsExtension_declaresResourcesAndExtension() throws Exception {
        JsonNode r = result(legacy("initialize", "{\"protocolVersion\":\"2025-11-25\","
            + "\"capabilities\":{\"extensions\":{\"io.modelcontextprotocol/skills\":{}}}}"));
        assertEquals("2025-11-25", r.path("protocolVersion").asText());
        JsonNode caps = r.path("capabilities");
        assertTrue(caps.has("tools"));
        assertTrue(caps.has("resources"));
        assertTrue(caps.path("extensions").path(McpSkills.EXTENSION_ID).isObject());
        assertFalse(caps.path("extensions").path(McpSkills.EXTENSION_ID).path("directoryRead").asBoolean(false));
        assertEquals("lynx_index", r.path("serverInfo").path("name").asText());

        JsonNode old = result(legacy("initialize", "{\"protocolVersion\":\"2024-11-05\","
            + "\"capabilities\":{\"extensions\":{\"io.modelcontextprotocol/skills\":{}}}}"));
        assertEquals("2024-11-05", old.path("protocolVersion").asText());
        JsonNode unknown = result(legacy("initialize", "{\"protocolVersion\":\"2099-01-01\","
            + "\"capabilities\":{\"extensions\":{\"io.modelcontextprotocol/skills\":{}}}}"));
        assertEquals("2024-11-05", unknown.path("protocolVersion").asText());
    }

    // =========================================================================
    // Modern requests: discover, version check, tools
    // =========================================================================

    @Test
    void modernDiscover_declaresExtensionResourcesAndServerInfo() throws Exception {
        JsonNode r = result(modern("server/discover", ""));
        assertEquals("complete", r.path("resultType").asText());
        assertEquals("2026-07-28", r.path("supportedVersions").get(0).asText());
        JsonNode caps = r.path("capabilities");
        assertTrue(caps.has("tools"));
        assertTrue(caps.has("resources"));
        assertTrue(caps.path("extensions").path(McpSkills.EXTENSION_ID).isObject());
        JsonNode info = r.path("_meta").path("io.modelcontextprotocol/serverInfo");
        assertEquals("lynx_index", info.path("name").asText());
        assertEquals(LynxIndexCLI.VERSION, info.path("version").asText());
        assertTrue(r.path("ttlMs").asLong() > 0);
        assertEquals("public", r.path("cacheScope").asText());
    }

    @Test
    void modernUnsupportedVersion_isMinus32022WithSupportedList() throws Exception {
        String msg = modern("server/discover", "").replace("2026-07-28", "1900-01-01");
        JsonNode r = sendMessage(msg);
        assertEquals(-32022, r.path("error").path("code").asInt());
        assertEquals("2026-07-28", r.path("error").path("data").path("supported").get(0).asText());
        assertEquals("1900-01-01", r.path("error").path("data").path("requested").asText());
    }

    @Test
    void modernToolsListAndCall_sameToolsAsLegacy() throws Exception {
        JsonNode legacyTools = result(legacy("tools/list", "{}")).path("tools");
        JsonNode m = result(modern("tools/list", ""));
        assertEquals(legacyTools, m.path("tools"));
        assertEquals("complete", m.path("resultType").asText());
        JsonNode call = result(modern("tools/call", "\"name\":\"version\",\"arguments\":{}"));
        assertEquals(LynxIndexCLI.VERSION, call.path("content").get(0).path("text").asText());
        assertEquals("complete", call.path("resultType").asText());
    }

    @Test
    void modernUnknownMethod_isMethodNotFound() throws Exception {
        assertEquals(-32601, errorCode(modern("no/such/method", "")));
        assertEquals(-32601, errorCode(modern("resources/directory/read", "\"uri\":\"skill://lynx-search\"")));
    }

    // =========================================================================
    // skills/list, skills/get, resources/read
    // =========================================================================

    @Test
    void skillsList_returnsLynxSearchWithFrontmatterAndCompleteManifest() throws Exception {
        for (String msg : List.of(modern("skills/list", ""), legacy("skills/list", "{}"))) {
            JsonNode r = result(msg);
            assertEquals("complete", r.path("resultType").asText());
            assertEquals(3_600_000L, r.path("ttlMs").asLong());
            assertEquals("public", r.path("cacheScope").asText());
            assertFalse(r.has("nextCursor"));
            assertEquals(1, r.path("skills").size());
            JsonNode s = r.path("skills").get(0);
            assertEquals(SKILL_URI, s.path("uri").asText());
            assertEquals("lynx-search", s.path("frontmatter").path("name").asText());
            assertFalse(s.path("frontmatter").path("description").asText().isBlank());
            assertEquals(LynxIndexCLI.VERSION, s.path("frontmatter").path("version").asText());
            JsonNode res = s.path("resources");
            assertEquals(2, res.size());
            assertEquals(SKILL_URI, res.get(0).path("uri").asText());
            assertEquals(REPORTS_URI, res.get(1).path("uri").asText());
            for (JsonNode e : res) assertTrue(e.path("digest").asText().matches("sha256:[0-9a-f]{64}"), e.toString());
        }
    }

    @Test
    void frontmatter_isVerbatimCopyOfTheServedSkillMd() throws Exception {
        JsonNode fm = result(modern("skills/list", "")).path("skills").get(0).path("frontmatter");
        String text = result(modern("resources/read", "\"uri\":\"" + SKILL_URI + "\"")).path("contents").get(0).path("text").asText();
        Map<String, Object> parsed = McpSkills.parseFrontmatter(text);
        assertEquals(MAPPER.valueToTree(parsed), fm);
        assertEquals(List.of("name", "description", "version"), iterFieldNames(fm));
    }

    @Test
    void ttl_comesFromConfigKey() throws Exception {
        cli.getConfig().mcp_http_skills_ttl_ms = "1234";
        assertEquals(1234, result(modern("skills/list", "")).path("ttlMs").asLong());
        cli.getConfig().mcp_http_skills_ttl_ms = "garbage";
        assertEquals(3_600_000L, result(modern("skills/list", "")).path("ttlMs").asLong());
    }

    @Test
    void digestAndSize_matchTheBytesReturnedByResourcesRead() throws Exception {
        JsonNode res = result(modern("skills/list", "")).path("skills").get(0).path("resources");
        for (JsonNode e : res) {
            JsonNode c = result(modern("resources/read", "\"uri\":" + quote(e.path("uri").asText())))
                .path("contents").get(0);
            assertEquals(e.path("uri").asText(), c.path("uri").asText());
            assertEquals("text/markdown", c.path("mimeType").asText());
            byte[] bytes = c.path("text").asText().getBytes(StandardCharsets.UTF_8);
            assertEquals(e.path("size").asInt(), bytes.length);
            assertEquals(e.path("digest").asText(), McpSkills.digest(bytes));
        }
    }

    @Test
    void helpAndMcp_serveTheSameBundledBytes() throws Exception {
        String skill = result(legacy("resources/read", "{\"uri\":\"" + SKILL_URI + "\"}")).path("contents").get(0).path("text").asText();
        String reports = result(legacy("resources/read", "{\"uri\":\"" + REPORTS_URI + "\"}")).path("contents").get(0).path("text").asText();
        assertArrayEquals(BundledResources.skill(), skill.getBytes(StandardCharsets.UTF_8));
        assertArrayEquals(BundledResources.reportsGuide(), reports.getBytes(StandardCharsets.UTF_8));
        assertArrayEquals(Files.readAllBytes(Path.of("skills/lynx-search/SKILL.md")), skill.getBytes(StandardCharsets.UTF_8));
        assertArrayEquals(Files.readAllBytes(Path.of("docs/reports.md")), reports.getBytes(StandardCharsets.UTF_8));
        assertEquals(skill.trim(), toolCallText("help", "{\"skill\":true}"));
        assertEquals(reports.trim(), toolCallText("help", "{\"reports\":true}"));
    }

    @Test
    void skillsGet_returnsTheSameEntryAsTheListing() throws Exception {
        JsonNode listed = result(modern("skills/list", "")).path("skills").get(0);
        JsonNode r = result(modern("skills/get", "\"uri\":\"" + SKILL_URI + "\""));
        assertEquals("complete", r.path("resultType").asText());
        assertEquals("public", r.path("cacheScope").asText());
        assertTrue(r.has("ttlMs"));
        assertFalse(r.has("nextCursor"));
        assertEquals(listed, r.path("skill"));
        assertEquals(listed, result(legacy("skills/get", "{\"uri\":\"" + SKILL_URI + "\"}")).path("skill"));
    }

    @Test
    void skillsGet_answersByUriWithoutConsultingTheListing() throws Exception {
        // Every served skill is listed today; skills/get is a URI lookup in the served set, so a supporting file or
        // an unknown skill is -32602 even though the listing is never paged.
        assertEquals(-32602, errorCode(modern("skills/get", "\"uri\":\"" + REPORTS_URI + "\"")));
        assertEquals(-32602, errorCode(modern("skills/get", "\"uri\":\"skill://other-skill/SKILL.md\"")));
        assertEquals(-32602, errorCode(modern("skills/get", "")));
    }

    @Test
    void unknownUrisAndTraversal_areInvalidParams() throws Exception {
        List<String> bad = List.of(
            "skill://lynx-search/../lynx-search/SKILL.md",
            "skill://lynx-search/references/../SKILL.md",
            "skill://lynx-search/./SKILL.md",
            "skill://lynx-search/%2e%2e/lynx-search/SKILL.md",
            "skill://lynx-search/references/%2E%2E/SKILL.md",
            "skill://lynx-search/references%2Freports.md",
            "skill://lynx-search/..%2f..%2fetc%2fpasswd",
            "skill://lynx-search/SKILL.md/",
            "skill:///lynx-search/SKILL.md",
            "SKILL://lynx-search/SKILL.md",
            "skill://LYNX-SEARCH/SKILL.md",
            "skill://lynx-search/docs/reports.md",
            "skill://lynx-search",
            "skill://lynx-search/",
            "skill://lynx-search/references",
            "file:///etc/passwd",
            "file://skills/lynx-search/SKILL.md",
            "https://example.com/SKILL.md",
            "/skills/lynx-search/SKILL.md",
            "skills/lynx-search/SKILL.md",
            "docs/reports.md",
            "",
            " skill://lynx-search/SKILL.md");
        for (String uri : bad) {
            assertEquals(-32602, errorCode(modern("resources/read", "\"uri\":" + quote(uri))), uri);
            assertEquals(-32602, errorCode(legacy("resources/read", "{\"uri\":" + quote(uri) + "}")), uri);
            assertEquals(-32602, errorCode(modern("skills/get", "\"uri\":" + quote(uri))), uri);
        }
        assertEquals(-32602, errorCode(modern("resources/read", "")));
    }

    @Test
    void cursor_isInvalidBecauseNoneIsEverIssued() throws Exception {
        assertEquals(-32602, errorCode(modern("skills/list", "\"cursor\":\"abc\"")));
        assertEquals(-32602, errorCode(modern("resources/list", "\"cursor\":\"abc\"")));
    }

    @Test
    void resourcesList_listsExactlyTheManifestFiles() throws Exception {
        JsonNode r = result(modern("resources/list", ""));
        JsonNode res = r.path("resources");
        assertEquals(2, res.size());
        assertEquals(SKILL_URI, res.get(0).path("uri").asText());
        assertEquals("lynx-search", res.get(0).path("name").asText());
        assertEquals("text/markdown", res.get(0).path("mimeType").asText());
        assertEquals(REPORTS_URI, res.get(1).path("uri").asText());
        assertEquals("reports.md", res.get(1).path("name").asText());
        assertEquals(0, result(modern("resources/templates/list", "")).path("resourceTemplates").size());
    }

    // =========================================================================
    // Skill content rules
    // =========================================================================

    @Test
    void skillName_equalsFolderName() throws Exception {
        McpSkills.Skill s = McpSkills.get().skills().get(0);
        assertEquals("lynx-search", s.frontmatter().get("name"));
        assertEquals(Path.of(BundledResources.SKILL_FILE_PATH).getParent().getFileName().toString(), s.frontmatter().get("name"));
        assertEquals("skill://" + s.frontmatter().get("name") + "/SKILL.md", s.uri());
    }

    @Test
    void buildSkill_rejectsNameNotEqualToFolder() {
        Map<String, byte[]> files = new LinkedHashMap<>();
        files.put("SKILL.md", "---\nname: alpha-skill\ndescription: d\n---\n# A\n".getBytes(StandardCharsets.UTF_8));
        assertThrows(IllegalStateException.class, () -> McpSkills.buildSkill("beta-skill", files));
        assertEquals("alpha-skill", McpSkills.buildSkill("tools/alpha-skill", files).frontmatter().get("name"));
    }

    @Test
    void buildSkill_rejectsBadNamesMissingFieldsAndNonUtf8() {
        Map<String, byte[]> f = new LinkedHashMap<>();
        f.put("SKILL.md", "---\nname: Alpha_Skill\ndescription: d\n---\n".getBytes(StandardCharsets.UTF_8));
        assertThrows(IllegalStateException.class, () -> McpSkills.buildSkill("Alpha_Skill", f));
        f.put("SKILL.md", "---\nname: alpha\n---\n".getBytes(StandardCharsets.UTF_8));
        assertThrows(IllegalStateException.class, () -> McpSkills.buildSkill("alpha", f));
        f.put("SKILL.md", "# no front matter\n".getBytes(StandardCharsets.UTF_8));
        assertThrows(IllegalStateException.class, () -> McpSkills.buildSkill("alpha", f));
        f.put("SKILL.md", "---\nname: alpha\ndescription: d\n---\n".getBytes(StandardCharsets.UTF_8));
        f.put("ref/bin.md", new byte[]{(byte) 0xff, (byte) 0xfe});
        assertThrows(IllegalStateException.class, () -> McpSkills.buildSkill("alpha", f));
        f.remove("ref/bin.md");
        f.put("../escape.md", "x".getBytes(StandardCharsets.UTF_8));
        assertThrows(IllegalStateException.class, () -> McpSkills.buildSkill("alpha", f));
    }

    @Test
    void parseFrontmatter_typesQuotesAndRejectsNesting() {
        Map<String, Object> fm = McpSkills.parseFrontmatter(
            "---\nname: alpha\ndescription: 'it''s fine'\nversion: 1.2.3\nlicense: \"MIT\"\ncount: 3\nflag: true\n---\nbody\n");
        assertEquals("alpha", fm.get("name"));
        assertEquals("it's fine", fm.get("description"));
        assertEquals("1.2.3", fm.get("version"));
        assertEquals("MIT", fm.get("license"));
        assertEquals(3L, fm.get("count"));
        assertEquals(Boolean.TRUE, fm.get("flag"));
        assertThrows(IllegalStateException.class,
            () -> McpSkills.parseFrontmatter("---\nname: a\nmetadata:\n  k: v\n---\n"));
        assertThrows(IllegalStateException.class,
            () -> McpSkills.parseFrontmatter("---\nname: a\nallowed-tools: [x, y]\n---\n"));
    }

    @Test
    void skillText_hasVersionCheckRuleNearTheTop_andVersionEqualsServer() throws Exception {
        String text = new String(BundledResources.skill(), StandardCharsets.UTF_8);
        assertEquals(LynxIndexCLI.VERSION, McpSkills.parseFrontmatter(text).get("version"));
        List<String> lines = text.lines().toList();
        int title = lines.indexOf("# Searching with lynx_index");
        assertTrue(title > 0);
        String rule = String.join("\n", lines.subList(title + 1, title + 6));
        assertTrue(rule.contains("**Version check:**"), rule);
        assertTrue(rule.contains("`version`"), rule);
        assertTrue(rule.contains("skills/get"), rule);
        assertTrue(rule.contains("help(skill=true)"), rule);
        assertTrue(rule.contains("loaded the skill from the server over MCP"), rule);
        assertTrue(text.contains("`references/reports.md`"), "SKILL.md must point to the supporting file");
        assertFalse(text.contains("allowed-tools"));
        String ref = toolCallText("help", "{}");
        assertTrue(ref.contains("SKILL VERSION CHECK"), ref);
        assertTrue(ref.contains("skills/get"), ref);
    }

    private static List<String> iterFieldNames(JsonNode n) {
        List<String> out = new java.util.ArrayList<>();
        n.fieldNames().forEachRemaining(out::add);
        return out;
    }
}
