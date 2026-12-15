// @file_purpose Shared fixture for the MCP server test classes: temp database, CLI, server instance, JSON-RPC helpers
// @keywords mcp server test fixture base sendMessage toolCallResult toolCallText indexFile McpProtocolHandler processMessage
import lynxindex.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/** Common setup and JSON-RPC helpers of the McpServer*Test classes; contains no tests itself. */
public abstract class McpServerTestBase {

    protected static final ObjectMapper MAPPER = new ObjectMapper();

    @TempDir
    protected Path tempDir;

    protected LynxIndexCLI cli;
    protected McpProtocolHandler server;

    @BeforeEach
    void setUp() throws Exception {
        Database.initialize(new LynxIndexConfiguration(), tempDir.resolve("test.db").toString());
        cli = new LynxIndexCLI();
        cli.initialize();
        cli.getConsole().setOutputMode(ConsoleOutput.OutputMode.PLAIN);
        cli.getConsole().setColorsEnabled(false);
        cli.setStrictNonInteractive(true);
        server = new McpProtocolHandler(cli);
    }

    @AfterEach
    void tearDown() {
        if (cli != null) cli.close();
        if (Database.isInitialized()) Database.close();
    }

    // =========================================================================
    // Helpers
    // =========================================================================

    protected JsonNode sendMessage(String json) throws Exception {
        String response = server.processMessage(json);
        assertNotNull(response, "Expected a response but got null for: " + json);
        return MAPPER.readTree(response);
    }

    protected JsonNode toolCallResult(String toolName, String argsJson) throws Exception {
        String msg = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\","
            + "\"params\":{\"name\":\"" + toolName + "\",\"arguments\":" + argsJson + "}}";
        JsonNode resp = sendMessage(msg);
        assertEquals("2.0", resp.path("jsonrpc").asText());
        assertEquals(1, resp.path("id").asInt());
        assertFalse(resp.has("error"), "Unexpected error: " + resp.path("error"));
        return resp.path("result");
    }

    protected String toolCallText(String toolName, String argsJson) throws Exception {
        JsonNode result = toolCallResult(toolName, argsJson);
        return result.path("content").get(0).path("text").asText();
    }

    protected void indexFile(String filename, String source) throws Exception {
        Path f = tempDir.resolve(filename);
        Files.writeString(f, "line1\nline2\nline3\n");
        cli.initializeArgs(new String[]{"index_file", f.toString(), "--source", source});
        cli.runNonInteractive();
    }

}
