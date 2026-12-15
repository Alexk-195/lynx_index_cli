// @file_purpose Tests for charset-robust file reading: non-UTF-8 text files indexed, binaries still skipped, CRC stable
// @keywords charset UTF-8 Latin-1 encoding TextFileReader binary null-byte decode
import lynxindex.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

@org.junit.jupiter.api.Tag("slow")
public class CharsetRobustIndexingTest {

    @TempDir
    Path tempDir;

    private ByteArrayOutputStream baos;
    private LynxIndexCLI cli;
    private Connection conn;
    private Chunks chunks;
    private Nodes nodes;
    private Projects projects;

    @BeforeEach
    void setUp() throws Exception {
        Database.initialize(new LynxIndexConfiguration(), tempDir.resolve("test.db").toString());
        conn = Database.getConnection();
        chunks = new Chunks(conn);
        nodes = new Nodes(conn);
        projects = new Projects(conn);

        baos = new ByteArrayOutputStream();
        PrintStream ps = new PrintStream(baos);
        ConsoleOutput console = new ConsoleOutput(ps, false);
        cli = new LynxIndexCLI();
        cli.initialize();
        cli.setConsole(console);
    }

    @AfterEach
    void tearDown() {
        if (Database.isInitialized()) Database.close();
    }

    private String run(String... args) {
        baos.reset();
        cli.initializeArgs(args);
        cli.runNonInteractive();
        return baos.toString();
    }

    /** Writes raw bytes to a temp file. */
    private Path writeBytes(String name, byte[] content) throws Exception {
        Path f = tempDir.resolve(name);
        Files.write(f, content);
        return f;
    }

    /** Builds a byte array: ASCII prefix + one Latin-1 byte (0xE9) + ASCII suffix. */
    private static byte[] nonUtf8Content(int totalSize) {
        byte[] ascii = "// Source file with non-UTF-8 byte — Latin-1 encoded\n// char: ".getBytes(StandardCharsets.US_ASCII);
        byte[] suffix = ("\nint main() { return 0; }\n" + "// padding\n".repeat(totalSize / 12)).getBytes(StandardCharsets.US_ASCII);
        byte[] result = new byte[ascii.length + 1 + suffix.length];
        System.arraycopy(ascii, 0, result, 0, ascii.length);
        result[ascii.length] = (byte) 0xE9;  // Latin-1 'é', not valid standalone UTF-8
        System.arraycopy(suffix, 0, result, ascii.length + 1, suffix.length);
        return result;
    }

    // -------------------------------------------------------------------------
    // Non-UTF-8 text file is indexed, not skipped
    // -------------------------------------------------------------------------

    @Test
    void indexFile_nonUtf8Byte_isIndexed() throws Exception {
        byte[] content = nonUtf8Content(3000);
        Path f = writeBytes("half.cpp", content);
        String out = run("index_file", f.toString(), "--source", "opencv");

        // Should not print an error about inability to read
        assertFalse(out.contains("Cannot read"), "Expected no read error. Got: " + out);
        // Chunks should have been created
        long count = chunks.count();
        assertTrue(count > 0, "Expected chunks to be created for non-UTF-8 source file");
    }

    @Test
    void indexFile_nonUtf8Byte_outputContainsChunkCount() throws Exception {
        byte[] content = nonUtf8Content(3000);
        Path f = writeBytes("nonUtf8.c", content);
        String out = run("index_file", f.toString(), "--source", "proj");

        assertTrue(out.contains("nonUtf8.c") || out.contains("chunks"),
            "Expected summary with file name and chunk count. Got: " + out);
    }

    @Test
    void refresh_nonUtf8File_isIndexed() throws Exception {
        byte[] content = nonUtf8Content(3000);
        Path sourceDir = tempDir.resolve("src");
        Files.createDirectories(sourceDir);
        Files.write(sourceDir.resolve("half.cpp"), content);

        String out = run("refresh", "--dir", sourceDir.toString(), "--source", "opencv");

        assertFalse(out.contains("Cannot read"), "Expected no read error. Got: " + out);
        assertTrue(out.contains("added=1"), "Expected 1 added file. Got: " + out);
        assertTrue(chunks.count() > 0, "Expected chunks for non-UTF-8 source file");
    }

    // -------------------------------------------------------------------------
    // Binary file (null byte) is still skipped
    // -------------------------------------------------------------------------

    @Test
    void refresh_binaryFile_isSkipped() throws Exception {
        // A file with a null byte in the first 8 KB is binary
        byte[] binaryContent = new byte[1024];
        binaryContent[42] = 0x00;  // null byte → CorpusFilter classifies as binary
        binaryContent[0]  = 0x7F;  // some non-null preamble
        for (int i = 1; i < 42; i++) binaryContent[i] = (byte) 'A';

        Path sourceDir = tempDir.resolve("binsrc");
        Files.createDirectories(sourceDir);
        Files.write(sourceDir.resolve("libfoo.so"), binaryContent);

        String out = run("refresh", "--dir", sourceDir.toString(), "--source", "bintest");

        assertTrue(out.contains("binary=1") || out.contains("skipped=1"),
            "Expected binary file to be counted as skipped. Got: " + out);
        assertEquals(0, chunks.count(), "Binary file must not produce chunks");
    }

    // -------------------------------------------------------------------------
    // TextFileReader unit tests
    // -------------------------------------------------------------------------

    @Test
    void textFileReader_validUtf8_decodesCorrectly() throws Exception {
        String text = "Hello, 世界!\n";  // Hello, 世界! (multi-byte UTF-8)
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        assertEquals(text, TextFileReader.decode(bytes));
    }

    @Test
    void textFileReader_latin1Byte_decodesWithoutException() {
        byte[] bytes = {0x48, 0x65, 0x6C, 0x6C, 0x6F, (byte) 0xE9};  // "Helloe" with 0xE9
        String decoded = TextFileReader.decode(bytes);
        assertNotNull(decoded);
        assertFalse(decoded.isEmpty());
        // Decoded as ISO-8859-1: 0xE9 → 'é' (U+00E9)
        assertTrue(decoded.endsWith("é"), "Expected Latin-1 fallback for byte 0xE9");
    }

    @Test
    void textFileReader_pureAscii_sameAsUtf8() {
        byte[] bytes = "int main() { return 0; }\n".getBytes(StandardCharsets.US_ASCII);
        assertEquals(new String(bytes, StandardCharsets.UTF_8), TextFileReader.decode(bytes));
    }
}
