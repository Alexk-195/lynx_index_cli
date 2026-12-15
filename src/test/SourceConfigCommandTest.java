// @file_purpose Tests for the --h_language option of add_source and change_source, list_sources --detailed display, and remove_source with config rows (ticket 2381).
// @keywords SourceConfigCommandTest h_language add_source change_source list_sources detailed remove_source source_config skip_index
import lynxindex.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.*;

import static org.junit.jupiter.api.Assertions.*;

public class SourceConfigCommandTest {

    @TempDir
    Path tempDir;

    private Path srcDir;
    private ByteArrayOutputStream baos;
    private LynxIndexCLI cli;

    @BeforeEach
    void setUp() throws Exception {
        srcDir = tempDir.resolve("src");
        Files.createDirectory(srcDir);
        Files.writeString(srcDir.resolve("a.c"), "int a;\n");
        Database.initialize(new LynxIndexConfiguration(), tempDir.resolve("test.db").toString());
        baos = new ByteArrayOutputStream();
        cli = new LynxIndexCLI();
        cli.initialize();
        cli.setConsole(new ConsoleOutput(new PrintStream(baos), false));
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

    private String hLanguage(String source) throws Exception {
        Connection c = Database.getConnection();
        return new SourceConfig(c).getHLanguage(new Projects(c).findByName(source).id());
    }

    private int configRows() throws Exception {
        try (Statement s = Database.getConnection().createStatement();
             ResultSet rs = s.executeQuery("SELECT count(*) FROM source_config")) {
            return rs.getInt(1);
        }
    }

    @Test
    void addSource_skipIndex_storesHLanguage() throws Exception {
        run("add_source", srcDir.toString(), "--source", "k", "--skip_index", "true", "--h_language", "cpp");
        assertEquals("cpp", hLanguage("k"));
    }

    @Test
    void addSource_invalidHLanguage_rejectedBeforeAnythingIsCreated() throws Exception {
        String out = run("add_source", srcDir.toString(), "--source", "k", "--skip_index", "true", "--h_language", "rust");
        assertTrue(out.contains("h_language"), out);
        assertNull(new Projects(Database.getConnection()).findByName("k"));
    }

    @Test
    void changeSource_setsChangesAndClearsHLanguage() throws Exception {
        run("add_source", srcDir.toString(), "--source", "k", "--skip_index", "true");
        assertNull(hLanguage("k"));
        String out = run("change_source", "k", "--h_language", "cpp");
        assertTrue(out.contains("h_language"), out);
        assertEquals("cpp", hLanguage("k"));
        run("change_source", "k", "--h_language", "c");
        assertEquals("c", hLanguage("k"));
        run("change_source", "k", "--h_language", "");
        assertNull(hLanguage("k"));
        assertEquals(0, configRows());
    }

    @Test
    void changeSource_invalidHLanguage_rejected_keepsOldValue() throws Exception {
        run("add_source", srcDir.toString(), "--source", "k", "--skip_index", "true", "--h_language", "cpp");
        String out = run("change_source", "k", "--h_language", "objc");
        assertTrue(out.contains("h_language"), out);
        assertEquals("cpp", hLanguage("k"));
    }

    @Test
    void changeSource_hLanguageCombinedWithRename_followsTheSource() throws Exception {
        run("add_source", srcDir.toString(), "--source", "k", "--skip_index", "true", "--h_language", "cpp");
        run("change_source", "k", "--name", "k2");
        assertEquals("cpp", hLanguage("k2"));
    }

    @Test
    void listSourcesDetailed_showsHLanguage_defaultView_doesNot() throws Exception {
        run("add_source", srcDir.toString(), "--source", "k", "--skip_index", "true", "--h_language", "cpp");
        run("add_source", srcDir.resolve(".").toString(), "--source", "plain", "--skip_index", "true");
        String detailed = run("list_sources", "--detailed");
        assertTrue(detailed.toUpperCase().contains("H_LANGUAGE"), detailed);
        assertTrue(detailed.lines().anyMatch(l -> l.contains("k ") && l.contains("cpp")), detailed);
        assertFalse(run("list_sources").toUpperCase().contains("H_LANGUAGE"));
    }

    @Test
    void removeSource_withConfigRows_removesSourceAndLeavesNoRows() throws Exception {
        run("add_source", srcDir.toString(), "--source", "k", "--skip_index", "true", "--h_language", "cpp");
        SourceConfig cfg = new SourceConfig(Database.getConnection());
        cfg.set(new Projects(Database.getConnection()).findByName("k").id(), "other_key", "v");
        assertEquals(2, configRows());
        String out = run("remove_source", "k");
        assertTrue(out.contains("Removed source 'k'"), out);
        assertNull(new Projects(Database.getConnection()).findByName("k"));
        assertEquals(0, configRows());
    }
}
