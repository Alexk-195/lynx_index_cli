// @file_purpose Tests for the v20 to v21 migration: nodes and chunks rebuilt with AUTOINCREMENT, same DDL as fresh, ids and rows kept, foreign keys clean, nodes_fts and views intact, idempotent, ids never reused (ticket 2881).
// @keywords DatabaseSchemaV20toV21Test AUTOINCREMENT sqlite_sequence nodes chunks migration v21 non-reuse foreign_key_check nodes_fts views idempotent user_version
import lynxindex.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.*;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

public class DatabaseSchemaV20toV21Test {

    @TempDir
    Path tempDir;

    @AfterEach
    void tearDown() {
        if (Database.isInitialized()) Database.close();
    }

    private Path fresh(String name) throws Exception {
        Path db = tempDir.resolve(name);
        Database.initialize(new LynxIndexConfiguration(), db.toString());
        Database.close();
        return db;
    }

    private static Connection open(Path db) throws SQLException {
        return DriverManager.getConnection("jdbc:sqlite:" + db);
    }

    /** A v20 database: nodes and chunks without AUTOINCREMENT (as before the migration), views absent, rows with gaps in the ids. */
    private Path buildV20(String name) throws Exception {
        Path db = fresh(name);
        try (Connection c = open(db); Statement s = c.createStatement()) {
            s.execute("PRAGMA foreign_keys = OFF");
            for (String v : new String[] {"v_nodes", "v_chunks", "v_files", "v_elements"}) s.execute("DROP VIEW " + v);
            s.execute("DROP TABLE chunks");
            s.execute("DROP TABLE nodes");
            s.execute("CREATE TABLE nodes (id INTEGER PRIMARY KEY, project_id INTEGER NOT NULL REFERENCES projects(id),"
                + " parent_id INTEGER REFERENCES nodes(id), type_id INTEGER NOT NULL REFERENCES node_types(id),"
                + " state_id INTEGER NOT NULL REFERENCES index_states(id), path TEXT NOT NULL UNIQUE, hash INTEGER,"
                + " size_bytes INTEGER, mtime INTEGER, summary TEXT, version TEXT, skip_reason TEXT)");
            s.execute("CREATE INDEX idx_nodes_project ON nodes(project_id)");
            s.execute("CREATE INDEX idx_nodes_parent  ON nodes(parent_id)");
            s.execute("CREATE INDEX idx_nodes_state   ON nodes(state_id)");
            s.execute("CREATE INDEX idx_nodes_project_path ON nodes(project_id, path)");
            s.execute("CREATE TABLE chunks (id INTEGER PRIMARY KEY, file_id INTEGER NOT NULL REFERENCES nodes(id),"
                + " start_byte INTEGER NOT NULL, end_byte INTEGER NOT NULL, start_line INTEGER NOT NULL,"
                + " end_line INTEGER NOT NULL, partial INTEGER NOT NULL DEFAULT 0)");
            s.execute("CREATE INDEX idx_chunks_file ON chunks(file_id)");
            s.execute("INSERT INTO projects (id, name, path, root_node_id) VALUES (1, 'p', '/p', 5)");
            s.execute("INSERT INTO nodes (id, project_id, parent_id, type_id, state_id, path, hash, size_bytes, mtime, summary, version, skip_reason) VALUES"
                + " (5, 1, NULL, 2, 2, 'p', NULL, NULL, 1, NULL, NULL, NULL),"
                + " (7, 1, 5, 1, 2, 'p/widget_clock.cc', 123, 40, 2, 'a clock', '1.2.0', NULL),"
                + " (42, 1, 5, 1, 5, 'p/blob.bin', NULL, 99, 3, NULL, NULL, 'BINARY')");
            s.execute("INSERT INTO chunks (id, file_id, start_byte, end_byte, start_line, end_line, partial) VALUES"
                + " (3, 7, 0, 20, 1, 3, 0), (9, 7, 20, 40, 4, 6, 1), (100, 7, 40, 41, 7, 7, 0)");
            s.execute("INSERT INTO nodes_fts (rowid, filename, path) VALUES (7, 'widget_clock.cc', 'p/widget_clock.cc'), (42, 'blob.bin', 'p/blob.bin')");
            s.execute("INSERT INTO parsers (id, name) VALUES (1, 'cpp@1')");
            s.execute("INSERT INTO parsed_files (file_id, parser_id) VALUES (7, 1)");
            s.execute("INSERT INTO elements (id, file_id, kind, qualified_name, start_line, end_line) VALUES (1, 7, 'cls', 'gui::Widget_Clock', 1, 6)");
            s.execute("PRAGMA user_version = 20");
        }
        return db;
    }

    private static long scalar(Connection c, String sql) throws SQLException {
        try (Statement s = c.createStatement(); ResultSet rs = s.executeQuery(sql)) {
            return rs.next() ? rs.getLong(1) : -1;
        }
    }

    /** Stored DDL without comments, quoting and layout (a renamed table is stored with a quoted name). */
    private static String ddl(Connection c, String type, String name) throws SQLException {
        try (Statement s = c.createStatement();
             ResultSet rs = s.executeQuery("SELECT sql FROM sqlite_master WHERE type = '" + type + "' AND name = '" + name + "'")) {
            assertTrue(rs.next(), name);
            return rs.getString(1).replaceAll("--[^\\n]*", "").replace("\"", "").replaceAll("\\s+", " ")
                .replace("( ", "(").replace(" )", ")").trim();
        }
    }

    private static List<String> columns(Connection c, String table) throws SQLException {
        List<String> out = new ArrayList<>();
        try (Statement s = c.createStatement(); ResultSet rs = s.executeQuery("PRAGMA table_xinfo(" + table + ")")) {
            while (rs.next()) out.add(rs.getString("name") + " " + rs.getString("type") + " nn=" + rs.getInt("notnull") + " pk=" + rs.getInt("pk"));
        }
        return out;
    }

    private static List<String> objectNames(Connection c) throws SQLException {
        List<String> out = new ArrayList<>();
        try (Statement s = c.createStatement(); ResultSet rs = s.executeQuery(
                "SELECT type || ' ' || name FROM sqlite_master WHERE name NOT LIKE 'nodes_fts%' ORDER BY 1")) {
            while (rs.next()) out.add(rs.getString(1));
        }
        return out;
    }

    private void migrate(Path db) throws Exception {
        Database.initialize(new LynxIndexConfiguration(), db.toString());
        Database.close();
    }

    @Test
    void freshHasAutoincrementAndMigratedMatchesFresh() throws Exception {
        Path migrated = buildV20("v20.db");
        migrate(migrated);
        try (Connection m = open(migrated); Connection f = open(fresh("fresh.db"))) {
            assertEquals(23, scalar(m, "PRAGMA user_version"));
            for (String t : new String[] {"nodes", "chunks"}) {
                assertTrue(ddl(f, "table", t).contains("INTEGER PRIMARY KEY AUTOINCREMENT"), ddl(f, "table", t));
                assertEquals(ddl(f, "table", t), ddl(m, "table", t), t + ": schema.sql and MigrationV20toV21 define the same table");
                assertEquals(columns(f, t), columns(m, t));
            }
            for (String i : new String[] {"idx_nodes_project", "idx_nodes_parent", "idx_nodes_state", "idx_nodes_project_path", "idx_chunks_file"}) {
                assertEquals(ddl(f, "index", i), ddl(m, "index", i), i);
            }
            for (String v : new String[] {"v_nodes", "v_chunks", "v_files", "v_elements"}) {
                assertEquals(ddl(f, "view", v), ddl(m, "view", v), v);
            }
            assertEquals(objectNames(f), objectNames(m), "no leftover _new tables, same objects as fresh");
        }
    }

    @Test
    void migrationKeepsRowsIdsForeignKeysFtsAndViews() throws Exception {
        Path db = buildV20("v20_rows.db");
        migrate(db);
        try (Connection c = open(db); Statement s = c.createStatement()) {
            assertEquals(3, scalar(c, "SELECT count(*) FROM nodes"));
            assertEquals(3, scalar(c, "SELECT count(*) FROM chunks"));
            assertEquals("5,7,42", ids(c, "nodes"));
            assertEquals("3,9,100", ids(c, "chunks"));
            assertEquals(42, scalar(c, "SELECT seq FROM sqlite_sequence WHERE name = 'nodes'"));
            assertEquals(100, scalar(c, "SELECT seq FROM sqlite_sequence WHERE name = 'chunks'"));
            try (ResultSet rs = s.executeQuery("PRAGMA foreign_key_check")) { assertFalse(rs.next(), "foreign key check clean"); }
            // the node keeps all its columns
            try (ResultSet rs = s.executeQuery("SELECT parent_id, hash, size_bytes, mtime, summary, version, skip_reason FROM nodes WHERE id = 42")) {
                assertTrue(rs.next());
                assertEquals(5, rs.getLong(1));
                assertNull(rs.getString(2));
                assertEquals(99, rs.getLong(3));
                assertEquals("BINARY", rs.getString(7));
            }
            // nodes_fts keyed by the node id still finds the same rows
            try (ResultSet rs = s.executeQuery("SELECT n.id FROM nodes_fts f JOIN nodes n ON n.id = f.rowid WHERE nodes_fts MATCH 'idget_cl'")) {
                assertTrue(rs.next());
                assertEquals(7, rs.getLong(1));
                assertFalse(rs.next());
            }
            // views work
            assertEquals(3, scalar(c, "SELECT count(*) FROM v_nodes"));
            assertEquals(3, scalar(c, "SELECT count(*) FROM v_chunks"));
            assertEquals(3, scalar(c, "SELECT count(*) FROM v_files"));
            assertEquals(3, scalar(c, "SELECT chunk_count FROM v_files WHERE id = 7"));
            assertEquals(1, scalar(c, "SELECT count(*) FROM v_elements"));
        }
        // the migration restored foreign keys on the application connection
        Database.initialize(new LynxIndexConfiguration(), db.toString());
        assertEquals(1, scalar(Database.getConnection(), "PRAGMA foreign_keys"));
    }

    @Test
    void migratedIdsAreNeverReused() throws Exception {
        Path db = buildV20("v20_reuse.db");
        migrate(db);
        try (Connection c = open(db); Statement s = c.createStatement()) {
            s.execute("PRAGMA foreign_keys = ON");
            s.execute("DELETE FROM chunks WHERE id = 100");
            s.execute("INSERT INTO chunks (file_id, start_byte, end_byte, start_line, end_line) VALUES (7, 0, 1, 1, 1)");
            assertEquals(101, scalar(c, "SELECT max(id) FROM chunks"));
            s.execute("DELETE FROM nodes WHERE id = 42");
            s.execute("INSERT INTO nodes (project_id, type_id, state_id, path) VALUES (1, 1, 2, 'p/new.cc')");
            assertEquals(43, scalar(c, "SELECT max(id) FROM nodes"));
        }
    }

    @Test
    void migrationIsIdempotent() throws Exception {
        Path db = buildV20("v20_twice.db");
        migrate(db);
        String before;
        try (Connection c = open(db)) {
            before = ddl(c, "table", "nodes") + ddl(c, "table", "chunks") + objectNames(c);
            try (Statement s = c.createStatement()) { s.execute("PRAGMA user_version = 20"); }
        }
        migrate(db);
        try (Connection c = open(db)) {
            assertEquals(23, scalar(c, "PRAGMA user_version"));
            assertEquals(before, ddl(c, "table", "nodes") + ddl(c, "table", "chunks") + objectNames(c));
            assertEquals("5,7,42", ids(c, "nodes"));
            assertEquals(42, scalar(c, "SELECT seq FROM sqlite_sequence WHERE name = 'nodes'"));
            assertEquals(1, scalar(c, "SELECT count(*) FROM sqlite_sequence WHERE name = 'nodes'"));
        }
    }

    @Test
    void emptyV20DatabaseMigrates() throws Exception {
        Path db = buildV20("v20_empty.db");
        try (Connection c = open(db); Statement s = c.createStatement()) {
            s.execute("PRAGMA foreign_keys = OFF");
            s.execute("DELETE FROM elements");
            s.execute("DELETE FROM parsed_files");
            s.execute("DELETE FROM chunks");
            s.execute("DELETE FROM nodes");
            s.execute("UPDATE projects SET root_node_id = NULL");
        }
        migrate(db);
        try (Connection c = open(db); Statement s = c.createStatement()) {
            assertTrue(ddl(c, "table", "nodes").contains("AUTOINCREMENT"));
            s.execute("INSERT INTO nodes (project_id, type_id, state_id, path) VALUES (1, 1, 2, 'p/a.cc')");
            assertEquals(1, scalar(c, "SELECT max(id) FROM nodes"));
        }
    }

    /** Non-reuse on a fresh (schema.sql) database: delete the highest row, insert again, the new id is higher. */
    @Test
    void freshDatabaseNeverReusesNodeAndChunkIds() throws Exception {
        Path db = fresh("fresh_reuse.db");
        try (Connection c = open(db); Statement s = c.createStatement()) {
            s.execute("PRAGMA foreign_keys = ON");
            s.execute("INSERT INTO projects (id, name, path) VALUES (1, 'p', '/p')");
            s.execute("INSERT INTO nodes (project_id, type_id, state_id, path) VALUES (1, 1, 2, 'p/a.cc'), (1, 1, 2, 'p/b.cc')");
            long highNode = scalar(c, "SELECT max(id) FROM nodes");
            s.execute("INSERT INTO chunks (file_id, start_byte, end_byte, start_line, end_line) VALUES (1, 0, 1, 1, 1), (1, 1, 2, 2, 2)");
            long highChunk = scalar(c, "SELECT max(id) FROM chunks");
            s.execute("DELETE FROM chunks WHERE id = " + highChunk);
            s.execute("DELETE FROM nodes WHERE id = " + highNode);
            s.execute("INSERT INTO nodes (project_id, type_id, state_id, path) VALUES (1, 1, 2, 'p/c.cc')");
            long newNode = scalar(c, "SELECT max(id) FROM nodes");
            s.execute("INSERT INTO chunks (file_id, start_byte, end_byte, start_line, end_line) VALUES (1, 2, 3, 3, 3)");
            long newChunk = scalar(c, "SELECT max(id) FROM chunks");
            assertTrue(newNode > highNode, "node id " + newNode + " must be higher than deleted " + highNode);
            assertTrue(newChunk > highChunk, "chunk id " + newChunk + " must be higher than deleted " + highChunk);
            // deleting everything does not restart the numbering either
            s.execute("DELETE FROM chunks");
            s.execute("INSERT INTO chunks (file_id, start_byte, end_byte, start_line, end_line) VALUES (1, 0, 1, 1, 1)");
            assertTrue(scalar(c, "SELECT max(id) FROM chunks") > newChunk);
        }
    }

    private static String ids(Connection c, String table) throws SQLException {
        StringBuilder sb = new StringBuilder();
        try (Statement s = c.createStatement(); ResultSet rs = s.executeQuery("SELECT id FROM " + table + " ORDER BY id")) {
            while (rs.next()) sb.append(sb.length() == 0 ? "" : ",").append(rs.getLong(1));
        }
        return sb.toString();
    }
}
