// @file_purpose Tests that the WAL is checkpointed back into the database file when a run ends
// @keywords wal_checkpoint walPath writeBulk checkpoint close sidecar WAL
import lynxindex.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The schema puts SQLite in WAL mode, so writes land in a {@code <db>-wal} sidecar until a
 * checkpoint folds them into the database file. A run that ends without one leaves the changes
 * sitting in that sidecar — megabytes of it after a sizeable refresh — and leaves the database
 * file itself stale for anything that copies or reads it directly.
 */
public class DatabaseCheckpointTest {

    @TempDir
    Path tempDir;

    private Path dbPath;
    private Path walPath;

    @BeforeEach
    void setUp() {
        dbPath = tempDir.resolve("checkpoint.db");
        walPath = tempDir.resolve("checkpoint.db-wal");
    }

    @AfterEach
    void tearDown() {
        if (Database.isInitialized()) Database.close();
    }

    /** Writes enough rows that SQLite must grow the WAL beyond a page or two. */
    private static void writeBulk() throws Exception {
        var conn = Database.getConnection();
        try (var st = conn.createStatement()) {
            st.execute("CREATE TABLE IF NOT EXISTS probe (id INTEGER PRIMARY KEY, blob TEXT)");
        }
        try (var ps = conn.prepareStatement("INSERT INTO probe (blob) VALUES (?)")) {
            for (int i = 0; i < 5000; i++) {
                ps.setString(1, "x".repeat(200));
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    private long walSize() throws Exception {
        return Files.exists(walPath) ? Files.size(walPath) : 0L;
    }

    @Test
    void close_checkpointsWalIntoDatabaseFile() throws Exception {
        Database.initialize(new LynxIndexConfiguration(), dbPath.toString());
        writeBulk();
        assertTrue(walSize() > 0, "Precondition: the writes are sitting in the WAL");

        Database.close();

        assertEquals(0L, walSize(),
            "close() must checkpoint the WAL away, not leave it beside the database");
        assertTrue(Files.size(dbPath) > 0, "The database file must hold the data");
    }

    @Test
    void checkpoint_foldsWalWhileConnectionStaysOpen() throws Exception {
        Database.initialize(new LynxIndexConfiguration(), dbPath.toString());
        writeBulk();
        long before = walSize();
        assertTrue(before > 0, "Precondition: the writes are sitting in the WAL");

        Database.checkpoint();

        assertEquals(0L, walSize(), "An explicit checkpoint must truncate the WAL");
        assertTrue(Database.isInitialized(), "checkpoint() must not close the connection");
        // The data is still there and still readable through the same connection.
        try (var st = Database.getConnection().createStatement();
             var rs = st.executeQuery("SELECT COUNT(*) FROM probe")) {
            assertTrue(rs.next());
            assertEquals(5000, rs.getInt(1));
        }
    }

    @Test
    void close_isIdempotent_andCheckpointOnClosedDbIsSafe() throws Exception {
        Database.initialize(new LynxIndexConfiguration(), dbPath.toString());
        writeBulk();

        Database.close();
        Database.close();            // must not throw — the shutdown hook can land after this
        Database.checkpoint();       // likewise
        assertFalse(Database.isInitialized());
    }

    /**
     * The whole-process path: a CLI run that writes must leave no WAL behind once the CLI is
     * closed, which is what {@code main}'s finally block (and the shutdown hook) rely on.
     */
    @Test
    void cliClose_leavesNoWalBehind() throws Exception {
        Path srcDir = tempDir.resolve("src");
        Files.createDirectory(srcDir);
        StringBuilder body = new StringBuilder();
        for (int i = 0; i < 200; i++) body.append("// line ").append(i).append(" of content\n");
        for (int i = 0; i < 10; i++) Files.writeString(srcDir.resolve("f" + i + ".c"), body.toString());

        Database.initialize(new LynxIndexConfiguration(), dbPath.toString());
        LynxIndexCLI cli = new LynxIndexCLI();
        cli.initialize();
        cli.setConsole(new ConsoleOutput(new PrintStream(new ByteArrayOutputStream()), false));
        cli.initializeArgs(new String[]{"refresh", "--dir", srcDir.toString(), "--source", "walproj"});
        cli.runNonInteractive();

        cli.close();

        assertFalse(Database.isInitialized(), "cli.close() must close the database");
        assertEquals(0L, walSize(), "A finished CLI run must not leave a WAL sidecar behind");
    }
}
