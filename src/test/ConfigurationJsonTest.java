// @file_purpose Tests that the generated configuration serializes to valid JSON and round-trips
// @keywords LynxIndexConfiguration JSON toJson loadFromFile trailing comma serialize
import lynxindex.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

public class ConfigurationJsonTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @TempDir
    Path tempDir;

    /**
     * toJson previously emitted "field": "value",\n for every field including the last, so the
     * object ended with a trailing comma. This class's own hand-rolled extractJsonValue
     * tolerates that, which is why it went unnoticed — but jq, Python, editors and any real
     * JSON parser reject it, and write_config exists precisely to produce a usable file.
     */
    @Test
    void toJson_isStrictlyValidJson() throws Exception {
        String json = new LynxIndexConfiguration().toJson();
        JsonNode parsed = MAPPER.readTree(json);   // throws on a trailing comma
        assertTrue(parsed.isObject(), "Config must serialize to a JSON object");
        assertFalse(json.contains(",\n}"), "Config JSON must not end with a trailing comma");
    }

    /** Every declared config field must survive a write -> read round trip. */
    @Test
    void toJson_roundTripsThroughLoad() throws Exception {
        LynxIndexConfiguration original = new LynxIndexConfiguration();
        original.meili_index_name = "round_trip_index";
        original.mcp_http_port = "9999";

        Path f = tempDir.resolve("cfg.json");
        Files.writeString(f, original.toJson());
        LynxIndexConfiguration loaded = LynxIndexConfiguration.loadFromFile(f.toString());

        assertEquals("round_trip_index", loaded.meili_index_name);
        assertEquals("9999", loaded.mcp_http_port);
    }

    /**
     * Config that nothing reads is worse than no config: write_config advertises it and users
     * set it expecting an effect. The embeddings/summarize/spell_embed/search/indexing blocks
     * and mcp_http_allowed_commands were removed for that reason — the last one especially,
     * since it implied an HTTP command allowlist that was never enforced. Which tools agents
     * can reach is controlled solely by mcp_tool(true) in the group files (commands/groups/*.def).
     */
    @Test
    void removedDeadConfigKeys_areNotReintroduced() throws Exception {
        String json = new LynxIndexConfiguration().toJson();
        for (String dead : new String[]{
                "embeddings_", "summarize_", "spell_embed_",
                "search_ann_distance_limit", "search_fts_result_limit",
                "search_bm25_candidate_limit", "indexing_",
                "mcp_http_allowed_commands"}) {
            assertFalse(json.contains(dead),
                "Dead config key reintroduced: " + dead + " — it must be consumed by code or removed");
        }
    }

    /** An older config file carrying since-removed keys must still load, ignoring them. */
    @Test
    void configWithRemovedKeys_stillLoads() throws Exception {
        Path f = tempDir.resolve("legacy.json");
        Files.writeString(f, """
            {
                "database_name": "legacy.db",
                "meili_index_name": "legacy_index",
                "embeddings_baseurl": "http://localhost:11434",
                "summarize_model": "llama3",
                "spell_embed_matrices_path": "data/spell_embed/matrices.bin",
                "mcp_http_allowed_commands": "search,help"
            }
            """);

        LynxIndexConfiguration loaded = LynxIndexConfiguration.loadFromFile(f.toString());
        assertEquals("legacy.db", loaded.database_name, "Live keys must still be honored");
        assertEquals("legacy_index", loaded.meili_index_name);
    }
}
