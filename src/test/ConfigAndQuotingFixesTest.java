// @file_purpose Tests for ticket 2983: ConfigValues boolean/None parsing, backslash-safe Meilisearch filters, EvalReport JSON escaping
// @keywords ConfigValues isTrue isFalse isNone isUnset SearchFilters.quote backslash path filter EvalReport printJson control character tab MeiliClient.fromConfig
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lynxindex.*;
import org.junit.jupiter.api.*;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

@org.junit.jupiter.api.Tag("meili")
@org.junit.jupiter.api.Tag("slow")
public class ConfigAndQuotingFixesTest {

    @Test
    void isTrue_isCaseInsensitive_andDefaultsToFalse() {
        assertTrue(ConfigValues.isTrue("True"));
        assertTrue(ConfigValues.isTrue("true"));
        assertTrue(ConfigValues.isTrue(" TRUE "));
        assertFalse(ConfigValues.isTrue("False"));
        assertFalse(ConfigValues.isTrue("yes"));
        assertFalse(ConfigValues.isTrue(""));
        assertFalse(ConfigValues.isTrue(null));
    }

    @Test
    void isFalse_isCaseInsensitive() {
        assertTrue(ConfigValues.isFalse("False"));
        assertTrue(ConfigValues.isFalse("false"));
        assertFalse(ConfigValues.isFalse("True"));
        assertFalse(ConfigValues.isFalse(null));
        assertFalse(ConfigValues.isFalse("nope"));
    }

    @Test
    void noneAndUnset() {
        assertTrue(ConfigValues.isNone("None"));
        assertTrue(ConfigValues.isNone("none "));
        assertFalse(ConfigValues.isNone(null));
        assertFalse(ConfigValues.isNone("MEILI_KEY"));
        assertTrue(ConfigValues.isUnset(null));
        assertTrue(ConfigValues.isUnset("  "));
        assertTrue(ConfigValues.isUnset("NONE"));
        assertFalse(ConfigValues.isUnset("MEILI_KEY"));
    }

    @Test
    void quote_escapesBackslashAndQuote() {
        assertEquals("\"a\\\\b\\\"c\"", SearchFilters.quote("a\\b\"c"));
    }

    @Test
    void sourceFilterWithBackslash_matchesExactlyThatSource() throws Exception {
        LynxIndexConfiguration config = new LynxIndexConfiguration();
        config.meili_host = TestMeili.url();
        MeiliClient meili = MeiliClient.fromConfig(config);
        TestMeili.assumeAvailable(meili.isReachable() && meili.canAuthenticate(), "Meilisearch not available - skipping");
        String idx = "lynx_test_quote_" + ProcessHandle.current().pid() + "_" + System.nanoTime();
        String source = "win\\src\"x";
        String path = "dir\\file.c";
        meili.ensureIndexWithSettings(idx);
        try {
            meili.waitForTask(meili.addOrUpdateDocuments(idx, List.of(
                Map.<String, Object>of("id", 1L, "source", source, "path", path, "content", "hello",
                    "start_line", 1, "end_line", 1, "type", "text", "ext", ".c"),
                Map.<String, Object>of("id", 2L, "source", "other", "path", "x", "content", "hello",
                    "start_line", 1, "end_line", 1, "type", "text", "ext", ".c"))), 30_000);
            assertEquals(1, meili.countDocumentsForSource(idx, source));
            meili.waitForTask(meili.deleteDocumentsByFilter(idx, "path = " + SearchFilters.quote(path)), 30_000);
            assertEquals(1, meili.countDocuments(idx));
            meili.waitForTask(meili.deleteDocumentsByFilter(idx, "source = " + SearchFilters.quote(source)), 30_000);
            assertEquals(1, meili.countDocuments(idx)); // the first doc was already gone, the other one stays
        } finally {
            try { meili.deleteIndex(idx); } catch (Exception ignored) {}
        }
    }

    @Test
    void evalJson_withControlCharactersInQuery_isValidJson() throws Exception {
        String query = "tab\there \"quoted\" back\\slash\nnewline \u0001 ctrl";
        String json = "{\"q\": " + lynxindex.commands.EvalReport.jsonStr(query) + ", \"n\": "
            + lynxindex.commands.EvalReport.jsonStr(null) + "}";
        JsonNode root = new ObjectMapper().readTree(json);
        assertEquals(query, root.path("q").asText());
        assertTrue(root.path("n").isNull());
    }
}
