// @file_purpose Tests for the change_source command: rename (nodes, nodes_fts), re-path, max_file_kb, validation
// @keywords change_source rename path max_file_kb nodes_fts auto_refresh last_revision validation reindex meilisearch
import lynxindex.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;

import static org.junit.jupiter.api.Assertions.*;

/** SQLite-side behavior of change_source; it never refreshes or reindexes, only reports what is required. */
@org.junit.jupiter.api.Tag("slow")
public class ChangeSourceCommandTest {

    @TempDir
    Path tempDir;

    private Path srcDir;
    private ByteArrayOutputStream baos;
    private LynxIndexCLI cli;
    private Connection conn;
    private Projects projects;
    private Nodes nodes;

    @BeforeEach
    void setUp() throws Exception {
        srcDir = tempDir.resolve("src");
        Files.createDirectory(srcDir);
        Database.initialize(new LynxIndexConfiguration(), tempDir.resolve("test.db").toString());
        conn = Database.getConnection();
        projects = new Projects(conn);
        nodes = new Nodes(conn);
        baos = new ByteArrayOutputStream();
        cli = new LynxIndexCLI();
        cli.initialize();
        cli.setConsole(new ConsoleOutput(new PrintStream(baos), false));
        Files.writeString(srcDir.resolve("main.c"), pad("int kmalloc_node(int x) { return x; }"));
        run("refresh", "--dir", srcDir.toString(), "--source", "proj");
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

    private static String pad(String prefix) {
        StringBuilder sb = new StringBuilder(prefix).append("\n");
        while (sb.length() < 2048) sb.append("// filler line to push the file over the chunk threshold\n");
        return sb.toString();
    }

    private void assertUnchanged() throws Exception {
        assertNotNull(projects.findByName("proj"), "Source must keep its name");
        assertNotNull(nodes.findByPath("proj/main.c"), "Node paths must be untouched");
    }

    @Test
    void rename_rewritesProjectNodesAndFts() throws Exception {
        String out = run("change_source", "proj", "--name", "renamed");
        assertTrue(out.contains("name: proj -> renamed"), "Must print summary. Got: " + out);
        assertNull(projects.findByName("proj"));
        assertNotNull(projects.findByName("renamed"));
        assertNull(nodes.findByPath("proj/main.c"));
        assertNotNull(nodes.findByPath("renamed/main.c"));
        assertTrue(run("find_files", "main.c").contains("renamed/main.c"), "nodes_fts must follow the rename");
    }

    @Test
    void rename_neverRefreshesOrReindexes_andTellsWhatIsRequired() throws Exception {
        Chunks chunks = new Chunks(conn);
        long chunksBefore = chunks.count();
        String out = run("change_source", "proj", "--name", "renamed");
        assertNotNull(projects.findByName("renamed"));
        assertEquals(chunksBefore, chunks.count(), "No re-chunking: nothing is refreshed");
        assertTrue(out.contains("Nothing was refreshed or reindexed"), "Must say nothing ran. Got: " + out);
        assertTrue(out.contains("index_push --source renamed"), "Must name the reindex needed. Got: " + out);
        assertTrue(out.contains("index_push --source proj"), "Must name the old-docs cleanup. Got: " + out);
        assertTrue(out.contains("No enabled auto-refresh schedule"), "Must say it is manual. Got: " + out);
    }

    @Test
    void path_withEnabledAutoRefresh_saysItHappensAutomatically() throws Exception {
        long id = projects.findByName("proj").id();
        new AutoRefresh(conn).add(id, "", 300, null);
        Path other = tempDir.resolve("moved");
        Files.createDirectory(other);
        String out = run("change_source", "proj", "--path", other.toString());
        assertTrue(out.contains("refresh --source proj"), "Must name the refresh needed. Got: " + out);
        assertTrue(out.contains("run automatically"), "Must mention auto-refresh. Got: " + out);
    }

    @Test
    void path_updatesRootClearsRevisionsAndHintsRefresh() throws Exception {
        Path newDir = Files.createDirectory(tempDir.resolve("moved"));
        long id = projects.findByName("proj").id();
        projects.updateSourceRevision(id, "abc123");
        AutoRefresh ar = new AutoRefresh(conn);
        AutoRefresh.Entry row = ar.add(id, "", 300, AutoRefresh.UPDATE_TYPE_GIT);
        ar.setLastRevision(row.id(), "abc123");

        String out = run("change_source", "proj", "--path", newDir.toString());

        Projects.Entry p = projects.findByName("proj");
        assertEquals(newDir.toAbsolutePath().normalize().toString(), p.path());
        assertNull(p.sourceRevision(), "source_revision must be cleared");
        assertNull(ar.listBySource(id).get(0).lastRevision(), "auto_refresh.last_revision must be reset");
        assertTrue(out.contains("refresh --source proj"), "Must hint to refresh. Got: " + out);
        assertNotNull(nodes.findByPath("proj/main.c"), "Path change must not touch nodes");
    }

    @Test
    void maxFileKb_isStored() throws Exception {
        String out = run("change_source", "proj", "--max_file_kb", "2048");
        assertEquals(2048, projects.findMaxFileKb("proj"));
        assertTrue(out.contains("max_file_kb"), "Must print summary. Got: " + out);
        run("change_source", "proj", "--max_file_kb", "0");
        assertEquals(0, projects.findMaxFileKb("proj"), "0 (= no limit) must be storable");
    }

    @Test
    void renameAndPath_inOneCall() throws Exception {
        Path newDir = Files.createDirectory(tempDir.resolve("moved"));
        run("change_source", "proj", "--name", "proj-develop", "--path", newDir.toString());
        Projects.Entry p = projects.findByName("proj-develop");
        assertNotNull(p);
        assertEquals(newDir.toAbsolutePath().normalize().toString(), p.path());
        assertNotNull(nodes.findByPath("proj-develop/main.c"));
    }

    @Test
    void unknownSource_reportsError() {
        assertTrue(run("change_source", "ghost", "--name", "x").contains("not found"));
    }

    @Test
    void nameTaken_reportsErrorAndChangesNothing() throws Exception {
        Path other = tempDir.resolve("other");
        Files.createDirectory(other);
        Files.writeString(other.resolve("x.c"), pad("int x;"));
        run("refresh", "--dir", other.toString(), "--source", "keep");
        Path newDir = Files.createDirectory(tempDir.resolve("moved"));
        String out = run("change_source", "proj", "--name", "keep", "--path", newDir.toString());
        assertTrue(out.contains("already exists"), "Got: " + out);
        assertUnchanged();
        assertEquals(srcDir.toAbsolutePath().normalize().toString(), projects.findByName("proj").path(),
            "Path must not change when another option fails validation");
    }

    @Test
    void slashInName_reportsError() throws Exception {
        assertTrue(run("change_source", "proj", "--name", "a/b").contains("'/'"));
        assertUnchanged();
    }

    @Test
    void nonExistentPath_reportsErrorAndChangesNothing() throws Exception {
        String out = run("change_source", "proj", "--name", "renamed",
            "--path", tempDir.resolve("nope").toString());
        assertTrue(out.contains("not an existing directory"), "Got: " + out);
        assertUnchanged();
        assertNull(projects.findByName("renamed"));
    }

    @Test
    void noOptions_reportsError() throws Exception {
        assertTrue(run("change_source", "proj").contains("Nothing to change"));
        assertUnchanged();
    }

    @Test
    void sameValues_reportsNoOp() throws Exception {
        assertTrue(run("change_source", "proj", "--name", "proj").contains("Nothing to change"));
        assertUnchanged();
    }

    @Test
    void description_setAloneAndPrintsSummary() throws Exception {
        String out = run("change_source", "proj", "--description", "My project");
        assertTrue(out.contains("description: (none) -> \"My project\""), "Must print old -> new. Got: " + out);
        assertEquals("My project", projects.findDescription("proj"));
        String out2 = run("change_source", "proj", "--description", "Other");
        assertTrue(out2.contains("\"My project\" -> \"Other\""), "Got: " + out2);
    }

    @Test
    void description_emptyClears() throws Exception {
        run("change_source", "proj", "--description", "My project");
        run("change_source", "proj", "--description", "");
        assertNull(projects.findDescription("proj"));
    }

    @Test
    void description_overCap_rejectedAndNothingChanges() throws Exception {
        run("change_source", "proj", "--description", "keep");
        String out = run("change_source", "proj", "--name", "renamed", "--description", "x".repeat(301));
        assertTrue(out.contains("too long") && out.contains("300"), "Got: " + out);
        assertEquals("keep", projects.findDescription("proj"));
        assertNull(projects.findByName("renamed"), "Nothing may change when validation fails");
    }

    @Test
    void description_unknownSource_errors() throws Exception {
        String out = run("change_source", "nope", "--description", "x");
        assertTrue(out.contains("not found"), "Got: " + out);
    }

    @Test
    void description_keptOnRenameAndRepath() throws Exception {
        run("change_source", "proj", "--description", "My project");
        Path other = tempDir.resolve("other");
        Files.createDirectory(other);
        run("change_source", "proj", "--name", "renamed", "--path", other.toString());
        assertEquals("My project", projects.findDescription("renamed"));
    }

    @Test
    void description_sameValueIsNothingToChange() throws Exception {
        run("change_source", "proj", "--description", "same");
        String out = run("change_source", "proj", "--description", "same");
        assertTrue(out.contains("Nothing to change"), "Got: " + out);
    }
}
