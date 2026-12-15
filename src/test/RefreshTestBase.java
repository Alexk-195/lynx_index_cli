// @file_purpose Shared fixture for the RefreshCommand test classes: temp source dir, database, CLI runner, file helpers
// @keywords refresh test fixture base TempDir Database initialize LynxIndexCLI run writeFile writeNestedFile makeLargeContent
import lynxindex.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;

/** Common setup of the Refresh*Test classes; contains no tests itself. */
public abstract class RefreshTestBase {

    @TempDir
    protected Path tempDir;

    /** Separate directory for source files, so the DB files in tempDir aren't walked. */
    protected Path srcDir;

    protected ByteArrayOutputStream baos;
    protected LynxIndexCLI cli;
    protected Connection conn;
    protected Chunks chunks;
    protected Nodes nodes;
    protected Projects projects;

    @BeforeEach
    void setUp() throws Exception {
        srcDir = tempDir.resolve("src");
        Files.createDirectory(srcDir);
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

    protected String run(String... args) {
        baos.reset();
        cli.initializeArgs(args);
        cli.runNonInteractive();
        return baos.toString();
    }

    protected Path writeFile(String name, String content) throws Exception {
        Path f = srcDir.resolve(name);
        Files.writeString(f, content);
        return f;
    }

    protected static String makeLargeContent(int approxBytes) {
        StringBuilder sb = new StringBuilder();
        String line = "// This is a line of source code for testing purposes.\n";
        while (sb.length() < approxBytes) sb.append(line);
        return sb.toString();
    }

    /** Creates a nested file at srcDir/<relPath> (creating parent dirs as needed). */
    protected Path writeNestedFile(String relPath, String content) throws Exception {
        Path f = srcDir.resolve(relPath);
        Files.createDirectories(f.getParent());
        Files.writeString(f, content);
        return f;
    }
}
