// @file_purpose Tests for MCP search (McpProtocolHandler) against a throw-away Meilisearch index (gated on reachability)
// @keywords mcp search Meilisearch assumeTrue reachable authenticate temp index docMap filter empty result
import lynxindex.*;
import org.junit.jupiter.api.*;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

@org.junit.jupiter.api.Tag("meili")
@org.junit.jupiter.api.Tag("slow")
public class McpServerMeiliTest extends McpServerTestBase {

    // =========================================================================
    // Meili-dependent tests (gated on reachability)
    // =========================================================================

    private static final String TEST_INDEX = "lynx_mcp_test_" + System.currentTimeMillis();
    private MeiliClient meili;

    private MeiliClient buildMeili() {
        String key = System.getenv("MEILI_MASTER_KEY");
        if (key == null || key.isBlank()) key = "aSampleMasterKey123456";
        return new MeiliClient(TestMeili.url(), key);
    }

    /** Returns true if the CLI config will produce a working MeiliClient (env var key set or no auth needed). */
    private boolean cliCanAuthenticate() {
        String keyEnvName = cli.getConfig().meili_master_key_env_name;
        String key = null;
        if (keyEnvName != null && !keyEnvName.isBlank() && !"None".equalsIgnoreCase(keyEnvName)) {
            key = System.getenv(keyEnvName);
        }
        MeiliClient cliMeili = new MeiliClient(cli.getConfig().meili_host, key);
        return cliMeili.canAuthenticate();
    }

    @Test
    void toolCall_search_hit() throws Exception {
        meili = buildMeili();
        TestMeili.assumeAvailable(meili.isReachable(), "Meilisearch not available — skipping");
        TestMeili.assumeAvailable(meili.canAuthenticate(), "Meilisearch auth failed — skipping");
        TestMeili.assumeAvailable(cliCanAuthenticate(), "CLI Meilisearch auth not available (MEILI_MASTER_KEY unset?) — skipping");

        String testIndex = TEST_INDEX + "_hit";
        try {
            meili.ensureIndexWithSettings(testIndex);
            long task = meili.addOrUpdateDocuments(testIndex, List.of(docMap(
                1L, "proj", "proj/net/socket.c", "code", ".c",
                "int tcp_connect(struct sock *sk) { return 0; }")));
            meili.waitForTask(task, 15_000);

            cli.getConfig().meili_index_name = testIndex;
            JsonNode result = toolCallResult("search", "{\"query\":\"tcp_connect\"}");
            assertFalse(result.path("isError").asBoolean(),
                "Expected success, got: " + result);
            String text = result.path("content").get(0).path("text").asText();
            assertTrue(text.contains("socket.c"),
                "Expected socket.c in result, got: " + text);
        } finally {
            try { meili.deleteIndex(testIndex); } catch (Exception ignored) {}
        }
    }

    @Test
    void toolCall_search_filteredQuery() throws Exception {
        meili = buildMeili();
        TestMeili.assumeAvailable(meili.isReachable(), "Meilisearch not available — skipping");
        TestMeili.assumeAvailable(meili.canAuthenticate(), "Meilisearch auth failed — skipping");
        TestMeili.assumeAvailable(cliCanAuthenticate(), "CLI Meilisearch auth not available (MEILI_MASTER_KEY unset?) — skipping");

        String testIndex = TEST_INDEX + "_filter";
        try {
            meili.ensureIndexWithSettings(testIndex);
            long task = meili.addOrUpdateDocuments(testIndex, List.of(
                docMap(2L, "proj_a", "proj_a/net/socket.c", "code", ".c",
                    "int tcp_connect() { return 0; }"),
                docMap(3L, "proj_b", "proj_b/hash.py", "code", ".py",
                    "def tcp_connect(): pass")));
            meili.waitForTask(task, 15_000);

            cli.getConfig().meili_index_name = testIndex;
            // ticket 1910: source names are validated against the projects table
            Projects projects = new Projects(Database.getConnection());
            projects.ensureProject("proj_a", "/tmp/proj_a");
            projects.ensureProject("proj_b", "/tmp/proj_b");
            JsonNode result = toolCallResult("search",
                "{\"query\":\"tcp_connect\",\"source\":\"proj_a\"}");
            assertFalse(result.path("isError").asBoolean());
            String text = result.path("content").get(0).path("text").asText();
            assertTrue(text.contains("socket.c"), "Expected socket.c from proj_a, got: " + text);
            assertFalse(text.contains("hash.py"), "Should not include proj_b result, got: " + text);
        } finally {
            try { meili.deleteIndex(testIndex); } catch (Exception ignored) {}
        }
    }

    @Test
    void toolCall_search_emptyResult_isNotError() throws Exception {
        meili = buildMeili();
        TestMeili.assumeAvailable(meili.isReachable(), "Meilisearch not available — skipping");
        TestMeili.assumeAvailable(meili.canAuthenticate(), "Meilisearch auth failed — skipping");
        TestMeili.assumeAvailable(cliCanAuthenticate(), "CLI Meilisearch auth not available (MEILI_MASTER_KEY unset?) — skipping");

        String testIndex = TEST_INDEX + "_empty";
        try {
            meili.ensureIndexWithSettings(testIndex);
            // Push one doc that won't match the query
            long task = meili.addOrUpdateDocuments(testIndex, List.of(
                docMap(4L, "proj", "proj/foo.c", "code", ".c", "int main() {}")));
            meili.waitForTask(task, 15_000);

            cli.getConfig().meili_index_name = testIndex;
            JsonNode result = toolCallResult("search",
                "{\"query\":\"xyzzy_no_such_content_ever_12345\"}");
            assertFalse(result.path("isError").asBoolean(),
                "Empty result should not be isError=true");
            String text = result.path("content").get(0).path("text").asText();
            assertFalse(text.startsWith("Error:"), "Empty result should not start with Error:");
        } finally {
            try { meili.deleteIndex(testIndex); } catch (Exception ignored) {}
        }
    }

    @Test
    void toolCall_count_breakdown() throws Exception {
        meili = buildMeili();
        TestMeili.assumeAvailable(meili.isReachable(), "Meilisearch not available — skipping");
        TestMeili.assumeAvailable(meili.canAuthenticate(), "Meilisearch auth failed — skipping");
        TestMeili.assumeAvailable(cliCanAuthenticate(), "CLI Meilisearch auth not available (MEILI_MASTER_KEY unset?) — skipping");

        String testIndex = TEST_INDEX + "_count";
        try {
            meili.ensureIndexWithSettings(testIndex);
            long task = meili.addOrUpdateDocuments(testIndex, List.of(
                docMap(1L, "projA", "projA/net/socket.c", "code", ".c", "int tcp_connect(void) { return 0; }"),
                docMap(2L, "projB", "projB/doc/net.md", "docs", ".md", "how tcp_connect works")));
            meili.waitForTask(task, 15_000);

            cli.getConfig().meili_index_name = testIndex;
            JsonNode result = toolCallResult("count", "{\"query\":\"tcp_connect\"}");
            assertFalse(result.path("isError").asBoolean(), "Expected success, got: " + result);
            String text = result.path("content").get(0).path("text").asText();
            assertTrue(text.contains("projA") && text.contains("projB"), "per-source breakdown expected, got: " + text);
            assertTrue(text.contains(".c") && text.contains(".md"), "per-extension breakdown expected, got: " + text);
        } finally {
            try { meili.deleteIndex(testIndex); } catch (Exception ignored) {}
        }
    }

    // =========================================================================
    // Helpers
    // =========================================================================

    private static Map<String, Object> docMap(long id, String source, String path,
                                               String type, String ext, String content) {
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("id", id);
        d.put("type", type);
        d.put("source", source);
        d.put("path", path);
        d.put("filename", java.nio.file.Path.of(path).getFileName().toString());
        d.put("ext", ext);
        d.put("top_dir", source);
        d.put("path_depth", path.split("/").length);
        d.put("start_line", 1);
        d.put("end_line", 3);
        d.put("partial", false);
        d.put("start_byte", 0L);
        d.put("size_bytes", (long) content.length());
        d.put("content", content);
        d.put("mtime", null);
        d.put("line_count", null);
        d.put("version", null);
        return d;
    }
}
