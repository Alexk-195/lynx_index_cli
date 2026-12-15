// @file_purpose Ticket 3230: busy_timeout on index-db connections and no swallowed error-state failures in Reconciler
// @keywords busy_timeout SQLITE_BUSY recordErrorState errorStateFailures Reconciler DatabaseSchema warning log
import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import lynxindex.Chunks;
import lynxindex.ConsoleOutput;
import lynxindex.Database;
import lynxindex.DatabaseSchema;
import lynxindex.Log;
import lynxindex.LynxIndexConfiguration;
import lynxindex.Nodes;
import lynxindex.NodesFts;
import lynxindex.Projects;
import lynxindex.refresh.Reconciler;
import lynxindex.refresh.RefreshProgress;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ErrorStateAndBusyTimeoutTest {
    @TempDir Path tempDir;
    private Path db;

    @BeforeEach
    void setUp() throws Exception {
        db = tempDir.resolve("t.db");
        Database.initialize(new LynxIndexConfiguration(), db.toString());
    }

    @AfterEach
    void tearDown() {
        if (Database.isInitialized()) Database.close();
    }

    @Test
    void openConnectionSetsBusyTimeout() throws Exception {
        try (Connection c = DatabaseSchema.openConnection(tempDir.resolve("x.db").toString());
             Statement st = c.createStatement();
             var rs = st.executeQuery("PRAGMA busy_timeout")) {
            assertTrue(rs.next());
            assertEquals(DatabaseSchema.BUSY_TIMEOUT_MS, rs.getInt(1));
        }
    }

    @Test
    void writerWaitsForLockHolderInsteadOfSqliteBusy() throws Exception {
        try (Connection holder = DatabaseSchema.openConnection(db.toString());
             Connection waiter = DatabaseSchema.openConnection(db.toString())) {
            try (Statement st = holder.createStatement()) {
                st.execute("CREATE TABLE IF NOT EXISTS t3230(x INTEGER)");
                st.execute("BEGIN IMMEDIATE");
            }
            CountDownLatch started = new CountDownLatch(1);
            Thread releaser = new Thread(() -> {
                try {
                    started.await();
                    Thread.sleep(700);
                    try (Statement st = holder.createStatement()) { st.execute("COMMIT"); }
                } catch (Exception e) { throw new RuntimeException(e); }
            });
            releaser.start();
            long t0 = System.nanoTime();
            started.countDown();
            try (Statement st = waiter.createStatement()) {
                st.execute("INSERT INTO t3230(x) VALUES (1)"); // would throw SQLITE_BUSY without busy_timeout
            }
            long ms = (System.nanoTime() - t0) / 1_000_000;
            releaser.join();
            assertTrue(ms >= 500, "the writer must have waited for the lock holder, waited " + ms + " ms");
        }
    }

    @Test
    void failedErrorStateTransactionIsLoggedAndCounted() throws Exception {
        Projects.Entry proj = Database.writeChunk(() -> new Projects(Database.getConnection())
            .ensureWithRootNode("src", tempDir.toString(), new Nodes(Database.getConnection())));
        Connection closed = DatabaseSchema.openConnection(tempDir.resolve("other.db").toString());
        closed.close(); // every statement on it fails
        ConsoleOutput console = new ConsoleOutput(new PrintStream(new ByteArrayOutputStream()), false);
        Reconciler rec = new Reconciler(new Nodes(closed), new Chunks(closed), new NodesFts(closed), proj, console,
            new RefreshProgress(console, null), () -> {});

        List<LogRecord> records = new ArrayList<>();
        Handler h = new Handler() {
            @Override public void publish(LogRecord r) { records.add(r); }
            @Override public void flush() {}
            @Override public void close() {}
        };
        Logger log = Log.get("refresh");
        log.addHandler(h);
        try {
            Path f = tempDir.resolve("unreadable.txt");
            rec.recordErrorState(f, "src/unreadable.txt", 1, 1, new HashMap<>());
        } finally {
            log.removeHandler(h);
        }
        assertEquals(1, rec.errorStateFailures);
        assertTrue(records.stream().anyMatch(r -> r.getLevel() == Level.WARNING
            && r.getMessage().contains("unreadable.txt") && r.getThrown() != null), "warning with path and exception expected");
    }
}
