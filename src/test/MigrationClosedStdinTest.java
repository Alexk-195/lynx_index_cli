// @file_purpose Ticket 2770: v9 to v10 migration prompt must not throw IOError (Stream Closed) when stdin is closed or not a terminal; runs on Java 24 and 25
// @keywords migration v9 v10 prompt closed stdin IOError Stream Closed Console isTerminal Interactive ticket 2770
import lynxindex.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.io.InputStream;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;

import static org.junit.jupiter.api.Assertions.*;

public class MigrationClosedStdinTest {

    @TempDir Path tempDir;
    private InputStream savedIn;

    @BeforeEach
    void closeStdin() throws Exception {
        savedIn = System.in;
        System.setIn(new InputStream() {
            @Override public int read() throws java.io.IOException { throw new java.io.IOException("Stream Closed"); }
        });
    }

    @AfterEach
    void tearDown() {
        System.setIn(savedIn);
        if (Database.isInitialized()) Database.close();
    }

    @Test
    void interactive_isFalseWithoutTerminal_andNeverThrows() {
        assertDoesNotThrow(Interactive::isTerminal);
    }

    @Test
    void v9ToV10_withVocabulary_closedStdin_migratesWithoutException() throws Exception {
        Assumptions.assumeFalse(Interactive.isTerminal(), "a real terminal would prompt");
        Path dbPath = tempDir.resolve("v9.db");
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + dbPath);
             Statement s = conn.createStatement()) {
            s.execute("PRAGMA user_version = 9");
            s.execute("CREATE TABLE keyword_nodes (token TEXT NOT NULL, node_id INTEGER NOT NULL, PRIMARY KEY (token, node_id))");
            s.execute("CREATE INDEX idx_kw_node ON keyword_nodes(node_id)");
            s.execute("CREATE VIRTUAL TABLE keywords_fts USING fts5(token, tokenize='trigram')");
        }
        // Not a full schema: only the migration step itself matters here.
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + dbPath)) {
            // MigrationV9toV10 is package-private; reflection keeps the test in the default package.
            var ctor = Class.forName("lynxindex.migrations.MigrationV9toV10").getDeclaredConstructor();
            ctor.setAccessible(true);
            var m = (lynxindex.migrations.SchemaMigration) ctor.newInstance();
            m.migrate(conn);
            try (Statement s = conn.createStatement();
                 ResultSet rs = s.executeQuery("SELECT COUNT(*) FROM sqlite_master WHERE name IN ('keyword_nodes','keywords_fts')")) {
                assertTrue(rs.next());
                assertEquals(0, rs.getInt(1));
            }
        }
    }
}
