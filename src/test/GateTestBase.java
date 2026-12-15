// @file_purpose Abstract fixture for the ticket 1975 gate tests: temp corpus, DB, CLI, MCP handler and shared helpers
// @keywords test base fixture temp corpus McpProtocolHandler dispatchCaptured gate helpers crc registerVersion scalar
import lynxindex.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.zip.CRC32;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Ticket 1975 end to end on a temp corpus, Meilisearch pointed at a closed port (the SQLite side
 * is what the gate protects; Meili calls are outside it by construction).
 */
abstract class GateTestBase {

    @TempDir
    Path tempDir;

    Path corpus;
    LynxIndexCLI cli;
    McpProtocolHandler mcp;
    ByteArrayOutputStream baos;
    Map<Long, String> crcToContent = new HashMap<>();

    @BeforeEach
    void setUp() throws Exception {
        corpus = tempDir.resolve("corpus");
        Files.createDirectories(corpus);
        Database.initialize(new LynxIndexConfiguration(), tempDir.resolve("test.db").toString());
        cli = new LynxIndexCLI();
        cli.initializeArgs(new String[0]);
        cli.initialize();
        cli.getConfig().meili_host = "http://127.0.0.1:1"; // unreachable: no Meili work
        baos = new ByteArrayOutputStream();
        cli.setConsole(new ConsoleOutput(new PrintStream(baos, true, StandardCharsets.UTF_8), false));
        cli.setStrictNonInteractive(true);
        mcp = new McpProtocolHandler(cli);
        Database.gate().resetStats();
    }

    @AfterEach
    void tearDown() {
        Database.setGateCheck(false);
        cli.close();
        if (Database.isInitialized()) Database.close();
    }

    // ---------------------------------------------------------------------
    // helpers
    // ---------------------------------------------------------------------

    static String content(int file, int lines, String salt) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < lines; i++) {
            sb.append("int file_").append(file).append("_line_").append(i).append(" = ").append(salt)
              .append("; // padding padding padding padding\n");
        }
        return sb.toString();
    }

    void makeCorpus(int files, int lines) throws Exception {
        for (int i = 0; i < files; i++) {
            Path dir = corpus.resolve("d" + (i % 10));
            Files.createDirectories(dir);
            Files.writeString(dir.resolve("file_" + i + ".c"), content(i, lines, "v1"));
        }
    }

    String mcpCall(String tool, String argsJson) throws Exception {
        String req = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{\"name\":\""
            + tool + "\",\"arguments\":" + argsJson + "}}";
        return mcp.processMessage(req);
    }
    static void waitUntil(String what, BooleanSupplier cond) throws InterruptedException {
        TestWait.waitUntil(what, cond);
    }

    static long scalar(String sql) throws SQLException {
        return Database.read(() -> {
            try (Statement st = Database.getConnection().createStatement();
                 ResultSet rs = st.executeQuery(sql)) {
                rs.next();
                return rs.getLong(1);
            }
        });
    }

    Thread promptRefresh(String source, AtomicBoolean ok) {
        Thread t = new Thread(() -> {
            CapturedOutput sink = new CapturedOutput();
            ok.set(cli.dispatchCaptured("refresh --dir " + corpus + " --source " + source, sink, 200));
        }, "prompt-refresh");
        t.setDaemon(true);
        return t;
    }

    String run(String line) {
        CapturedOutput sink = new CapturedOutput();
        assertTrue(cli.dispatchCaptured(line, sink, 300), "known command: " + line);
        return sink.text();
    }

    /** Remember which content a CRC32 content hash names (for consistency checks). */
    void registerVersion(String content) {
        CRC32 crc = new CRC32();
        crc.update(content.getBytes(StandardCharsets.UTF_8));
        crcToContent.put(crc.getValue(), content);
    }
}
