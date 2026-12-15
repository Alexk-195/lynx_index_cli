// @file_purpose Tests for the typed configuration (ticket 3330): every key type, bad and missing values, unknown and legacy keys, validate(), status section "config".
// @keywords ConfigSpec typed accessor get_ validate Issue int long bool enum path string min max fallback default unknown key legacy question_search old config file status config json
import lynxindex.*;
import lynxindex.status.StatusConfigSection;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

public class ConfigTypedTest {

    private static LynxIndexConfiguration load(String json) throws Exception {
        PrintStream old = System.err;
        System.setErr(new PrintStream(new ByteArrayOutputStream()));
        try {
            return LynxIndexConfiguration.fromJson(json);
        } finally {
            System.setErr(old);
        }
    }

    @Test
    void defaults_areAllValid_andTyped() {
        LynxIndexConfiguration c = new LynxIndexConfiguration();
        assertEquals(List.of(), c.validate());
        assertEquals(5, c.get_database_query_timeout_seconds());
        assertEquals(500L, c.get_db_gate_write_chunk_rows());
        assertFalse(c.get_mcp_http_enabled());
        assertTrue(c.get_tui_mouse());
        assertEquals(8765, c.get_mcp_http_port());
        assertEquals("process", c.get_element_parse_mode());
        assertEquals("INFO", c.get_log_level());
        assertEquals("lynx_index.db", c.get_database_name());
    }

    @Test
    void everySpec_hasAValidDefault_andEveryKindIsUsed() {
        java.util.Set<ConfigSpec.Kind> kinds = new java.util.HashSet<>();
        for (ConfigSpec s : LynxIndexConfiguration.specs()) {
            assertNull(s.validate(s.defaultValue), s.key);
            kinds.add(s.kind);
        }
        assertEquals(java.util.EnumSet.allOf(ConfigSpec.Kind.class), kinds);
    }

    @Test
    void badInt_fallsBackToDefault_andIsReportedWithItsKey() {
        LynxIndexConfiguration c = new LynxIndexConfiguration();
        c.meili_batch_size = "many";
        assertEquals(1000, c.get_meili_batch_size());
        List<ConfigSpec.Issue> issues = c.validate();
        assertEquals(1, issues.size());
        assertEquals("meili_batch_size", issues.get(0).key());
        assertEquals("many", issues.get(0).value());
        assertEquals("1000", issues.get(0).fallback());
    }

    @Test
    void intRange_belowMinAndAboveMax_fallBack() {
        LynxIndexConfiguration c = new LynxIndexConfiguration();
        c.mcp_http_port = "70000";
        assertEquals(8765, c.get_mcp_http_port());
        c.mcp_http_port = "-1";
        assertEquals(8765, c.get_mcp_http_port());
        c.mcp_http_port = "0";
        assertEquals(0, c.get_mcp_http_port());
        c.mcp_http_port = " 9000 ";
        assertEquals(9000, c.get_mcp_http_port());
        assertEquals(List.of(), c.validate());
        c.database_query_timeout_seconds = "0";
        assertEquals(5, c.get_database_query_timeout_seconds());
        assertEquals("database_query_timeout_seconds", c.validate().get(0).key());
    }

    @Test
    void longType_acceptsValuesBeyondInt_andRejectsGarbage() {
        LynxIndexConfiguration c = new LynxIndexConfiguration();
        c.mcp_http_max_body_bytes = "5000000000";
        assertEquals(5_000_000_000L, c.get_mcp_http_max_body_bytes());
        c.mcp_http_max_body_bytes = "1e3";
        assertEquals(1048576L, c.get_mcp_http_max_body_bytes());
        c.db_gate_write_chunk_rows = "1000000";
        assertEquals(500L, c.get_db_gate_write_chunk_rows());
        c.meili_batch_size = "99999999999";
        assertEquals(1000, c.get_meili_batch_size());
    }

    @Test
    void boolType_isCaseInsensitive_andBadFallsBack() {
        LynxIndexConfiguration c = new LynxIndexConfiguration();
        c.mcp_http_enabled = "TRUE";
        assertTrue(c.get_mcp_http_enabled());
        c.mcp_http_enabled = " false ";
        assertFalse(c.get_mcp_http_enabled());
        c.mcp_http_enabled = "yes";
        assertFalse(c.get_mcp_http_enabled());
        c.tui_mouse = "maybe";
        assertTrue(c.get_tui_mouse(), "the default of tui_mouse is True");
        assertEquals(List.of("mcp_http_enabled", "tui_mouse"), c.validate().stream().map(ConfigSpec.Issue::key).toList());
    }

    @Test
    void enumType_isCaseInsensitive_andReturnsTheCanonicalSpelling() {
        LynxIndexConfiguration c = new LynxIndexConfiguration();
        c.element_parse_mode = "InProcess";
        assertEquals("inprocess", c.get_element_parse_mode());
        c.log_level = "warning";
        assertEquals("WARNING", c.get_log_level());
        c.log_level = "LOUD";
        assertEquals("INFO", c.get_log_level());
        assertEquals("log_level", c.validate().get(0).key());
    }

    @Test
    void stringAndPathTypes_acceptNoneAndEmpty_pathRejectsNul() {
        LynxIndexConfiguration c = new LynxIndexConfiguration();
        c.mcp_http_auth_token = "None";
        c.git_checkout_dir = "";
        c.history_file = "None";
        assertEquals("None", c.get_mcp_http_auth_token());
        assertEquals("", c.get_git_checkout_dir());
        assertEquals(List.of(), c.validate());
        c.history_file = "a\0b";
        assertEquals("lynx_index_history", c.get_history_file());
        assertEquals("history_file", c.validate().get(0).key());
    }

    @Test
    void missingKeys_keepTheDefaults_andAreValid() throws Exception {
        LynxIndexConfiguration c = load("{ \"meili_host\": \"http://h:1\" }");
        assertEquals("http://h:1", c.get_meili_host());
        assertEquals(1000, c.get_meili_batch_size());
        assertEquals(List.of(), c.validate());
    }

    @Test
    void emptyFile_loadsAllDefaults() throws Exception {
        assertEquals(List.of(), load("{}").validate());
    }

    @Test
    void bareNumbersAndBooleansInTheFile_areAccepted() throws Exception {
        LynxIndexConfiguration c = load("{ \"mcp_http_port\": 9100, \"mcp_http_enabled\": true, \"meili_batch_size\": \"20\" }");
        assertEquals(9100, c.get_mcp_http_port());
        assertTrue(c.get_mcp_http_enabled());
        assertEquals(20, c.get_meili_batch_size());
    }

    @Test
    void badValuesInTheFile_loadWithoutThrowing_andAreListed() throws Exception {
        LynxIndexConfiguration c = load("{ \"mcp_http_port\": \"abc\", \"history_size\": \"-4\", \"tui_mouse\": \"x\" }");
        assertEquals(8765, c.get_mcp_http_port());
        assertEquals(1000, c.get_history_size());
        assertEquals(List.of("history_size", "mcp_http_port", "tui_mouse"),
            c.validate().stream().map(ConfigSpec.Issue::key).sorted().toList());
    }

    @Test
    void unknownKey_isWarnedOnce_andListedByValidate_butLegacyKeysAreNot() throws Exception {
        String json = "{ \"meili_host\": \"http://h:1\", \"colour_theme\": \"dark\", \"question_search_model\": \"m\" }";
        PrintStream old = System.err;
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        System.setErr(new PrintStream(err));
        LynxIndexConfiguration c;
        try {
            c = LynxIndexConfiguration.fromJson(json);
        } finally {
            System.setErr(old);
        }
        String text = err.toString();
        assertTrue(text.contains("unknown configuration key(s) ignored: colour_theme"), text);
        assertFalse(text.contains("unknown configuration key(s) ignored: colour_theme, question"), text);
        assertEquals(1, text.split("question_search_\\* belong to a removed feature", -1).length - 1, text);
        assertEquals(List.of("colour_theme"), c.unknownKeys());
        List<ConfigSpec.Issue> issues = c.validate();
        assertEquals(1, issues.size());
        assertEquals("colour_theme", issues.get(0).key());
        assertNull(issues.get(0).fallback());
    }

    @Test
    void oldConfigFile_withLegacyKeys_stillLoadsWithoutUnknownKeyWarning() throws Exception {
        String json = "{\n  \"meili_host\": \"http://127.0.0.1:7799\",\n  \"question_search_api_url\": \"https://x.invalid\",\n"
            + "  \"question_search_cache_size\": \"5\"\n}";
        PrintStream old = System.err;
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        System.setErr(new PrintStream(err));
        try {
            LynxIndexConfiguration c = LynxIndexConfiguration.fromJson(json);
            assertEquals("http://127.0.0.1:7799", c.get_meili_host());
            assertEquals(List.of(), c.validate());
        } finally {
            System.setErr(old);
        }
        assertFalse(err.toString().contains("unknown configuration key"), err.toString());
    }

    @Test
    void toJson_roundTrip_keepsTheFormat_everyValueAString() throws Exception {
        LynxIndexConfiguration c = new LynxIndexConfiguration();
        c.mcp_http_port = "9001";
        String json = c.toJson();
        assertTrue(json.contains("\"mcp_http_port\": \"9001\""), json);
        assertTrue(json.contains("\"database_debug_commands\": \"False\""), json);
        LynxIndexConfiguration back = LynxIndexConfiguration.fromJson(json);
        assertEquals(9001, back.get_mcp_http_port());
        assertEquals(List.of(), back.validate());
        assertEquals(json, back.toJson());
    }

    @Test
    void statusSection_reportsBadValues() {
        LynxIndexConfiguration c = new LynxIndexConfiguration();
        StatusConfigSection.Result ok = StatusConfigSection.collect(c);
        assertTrue(ok.ok());
        assertEquals(LynxIndexConfiguration.specs().size(), ok.keys());
        c.log_max_files = "0";
        StatusConfigSection.Result bad = StatusConfigSection.collect(c);
        assertFalse(bad.ok());
        assertEquals("log_max_files", bad.issues().get(0).key());
    }

    @Nested
    class StatusCommandOutput {
        @TempDir Path tempDir;
        ByteArrayOutputStream baos;
        LynxIndexCLI cli;

        @BeforeEach
        void setUp() throws Exception {
            Database.initialize(new LynxIndexConfiguration(), tempDir.resolve("test.db").toString());
            baos = new ByteArrayOutputStream();
            cli = new LynxIndexCLI();
            cli.initialize();
            cli.setConsole(new ConsoleOutput(new PrintStream(baos), false));
        }

        @AfterEach
        void tearDown() {
            if (cli != null) cli.close();
            if (Database.isInitialized()) Database.close();
        }

        private String run(String... args) {
            baos.reset();
            cli.setExitCode(0);
            cli.initializeArgs(args);
            cli.runNonInteractive();
            return baos.toString();
        }

        @Test
        void textStatus_showsTheConfigLine_andBadValues() {
            cli.getConfig().mcp_http_port = "abc";
            String out = run("status");
            assertTrue(out.contains("Config   : 1 problem(s)"), out);
            assertTrue(out.contains("mcp_http_port = 'abc'"), out);
        }

        @Test
        void jsonStatus_hasAConfigObject_andStaysOneJsonLine() throws Exception {
            cli.getConfig().history_size = "x";
            String out = run("status", "--json", "true");
            com.fasterxml.jackson.databind.JsonNode n = new com.fasterxml.jackson.databind.ObjectMapper().readTree(out.trim());
            assertFalse(n.get("config").get("ok").asBoolean());
            assertEquals("history_size", n.get("config").get("issues").get(0).get("key").asText());
            assertTrue(n.has("checks") && n.has("meilisearch"), out);
        }

        @Test
        void validConfig_textAndJsonSayOk() throws Exception {
            String out = run("status");
            assertTrue(out.contains("Config   : ") && out.contains("all valid"), out);
            String json = run("status", "--json", "true");
            assertTrue(new com.fasterxml.jackson.databind.ObjectMapper().readTree(json.trim()).get("config").get("ok").asBoolean(), json);
        }
    }
}
