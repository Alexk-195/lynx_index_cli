// @file_purpose Opens SQLite connections and applies the lynx_index schema (versioned). See docs/schema.md.
// @keywords SCHEMA_VERSION openConnection initializeSchema SchemaMigrations user_version applySchemaFile parseStatements schema.sql
package lynxindex;

import lynxindex.migrations.SchemaMigrations;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

public class DatabaseSchema {

    /** Current schema version. Derived from the migration chain: add a {@code MigrationVNtoVN+1} class (see {@link SchemaMigrations}). */
    public static final int SCHEMA_VERSION = SchemaMigrations.LATEST_VERSION;

    /** Busy timeout of every index-db connection (ms). */
    public static final int BUSY_TIMEOUT_MS = 5_000;

    private static final String SCHEMA_FILE_PATH = "src/sql/schema.sql";

    /**
     * Opens a SQLite connection with foreign keys enabled and the schema applied
     * (on a fresh DB). No vector extension — lynx_index has no embeddings.
     */
    public static Connection openConnection(String dbPath) throws SQLException {
        String url = "jdbc:sqlite:" + dbPath;
        org.sqlite.SQLiteConfig cfg = new org.sqlite.SQLiteConfig();
        cfg.setBusyTimeout(BUSY_TIMEOUT_MS); // wait for a writer instead of failing with SQLITE_BUSY (ticket 3230)
        Connection connection = DriverManager.getConnection(url, cfg.toProperties());
        try (Statement stmt = connection.createStatement()) {
            stmt.execute("PRAGMA foreign_keys = ON");
            // WAL + NORMAL: a commit no longer fsyncs (only checkpoints do), which refresh pays
            // once per changed file. Still corruption-safe; a power cut can only lose the last
            // commits, and a lost file update keeps its old mtime, so the next refresh redoes it.
            stmt.execute("PRAGMA synchronous = NORMAL");
            // 64 MB page cache (default 2 MB) — the index B-trees of a multi-GB corpus are hot
            // on every per-file reconcile.
            stmt.execute("PRAGMA cache_size = -65536");
        }
        try {
            initializeSchema(connection);
        } catch (SQLException e) {
            try { connection.close(); } catch (SQLException ignored) {}
            throw e;
        }
        return connection;
    }

    public static void closeConnection(Connection connection) {
        if (connection != null) {
            try { connection.close(); } catch (SQLException ignored) {}
        }
    }

    /**
     * Applies the schema on a fresh DB and stamps {@code PRAGMA user_version}. On an
     * already-initialized DB this is a no-op when the version matches; mismatches
     * are reported. Older versions are upgraded through {@link SchemaMigrations}.
     */
    public static void initializeSchema(Connection connection) throws SQLException {
        int version = getUserVersion(connection);
        if (version == SCHEMA_VERSION) {
            return; // up to date
        }
        if (version == 0) {
            if (!isEmptyDatabase(connection)) {
                throw new SQLException("Database has tables but no schema version; refusing to apply v"
                    + SCHEMA_VERSION + " over unknown contents.");
            }
            applySchemaFile(connection);
            setUserVersion(connection, SCHEMA_VERSION);
            return;
        }
        if (version > SCHEMA_VERSION) {
            throw new SQLException("Database schema v" + version + " is newer than the supported v"
                + SCHEMA_VERSION + ".");
        }
        if (version < 1) {
            throw new SQLException("Database schema v" + version + " predates v" + SCHEMA_VERSION
                + " and no migration path is defined yet.");
        }
        SchemaMigrations.upgrade(connection, version);
        setUserVersion(connection, SCHEMA_VERSION);
    }

    private static int getUserVersion(Connection conn) throws SQLException {
        try (Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery("PRAGMA user_version")) {
            return rs.next() ? rs.getInt(1) : 0;
        }
    }

    private static void setUserVersion(Connection conn, int version) throws SQLException {
        try (Statement stmt = conn.createStatement()) {
            // PRAGMA user_version does not accept a bound parameter.
            stmt.execute("PRAGMA user_version = " + version);
        }
    }

    /** True when the DB holds no user tables (ignores SQLite internal/autoindex objects). */
    private static boolean isEmptyDatabase(Connection conn) throws SQLException {
        try (Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery(
                 "SELECT COUNT(*) FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%'")) {
            return !rs.next() || rs.getInt(1) == 0;
        }
    }

    private static void applySchemaFile(Connection connection) throws SQLException {
        try {
            String schema = loadSchemaFile();
            for (String sql : parseStatements(schema)) {
                String trimmed = sql.trim();
                if (trimmed.isEmpty() || isCommentOnly(trimmed)) continue;
                try (Statement stmt = connection.createStatement()) {
                    stmt.execute(trimmed);
                }
            }
        } catch (IOException e) {
            throw new SQLException("Failed to load schema file: " + e.getMessage(), e);
        }
    }

    private static String loadSchemaFile() throws IOException {
        try (var stream = DatabaseSchema.class.getResourceAsStream("/sql/schema.sql")) {
            if (stream != null) {
                return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
            }
        }
        Path schemaPath = Path.of(SCHEMA_FILE_PATH);
        if (!Files.exists(schemaPath)) {
            throw new IOException("Schema file not found: " + SCHEMA_FILE_PATH);
        }
        return Files.readString(schemaPath, StandardCharsets.UTF_8);
    }

    /**
     * Splits SQL content into individual statements, handling line/block comments,
     * single-quoted strings, and compound BEGIN…END blocks (triggers).
     */
    private static List<String> parseStatements(String sql) {
        List<String> statements = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        boolean inBlockComment = false;
        boolean inLineComment = false;
        boolean inString = false;

        for (String line : sql.split("\n")) {
            if (current.length() == 0 && line.trim().isEmpty()) continue;

            for (int i = 0; i < line.length(); i++) {
                char c = line.charAt(i);

                if (!inString && !inLineComment && !inBlockComment
                        && c == '/' && i + 1 < line.length() && line.charAt(i + 1) == '*') {
                    inBlockComment = true; i++; continue;
                }
                if (inBlockComment && c == '*' && i + 1 < line.length() && line.charAt(i + 1) == '/') {
                    inBlockComment = false; i++; continue;
                }
                if (!inString && !inBlockComment && c == '-' && i + 1 < line.length() && line.charAt(i + 1) == '-') {
                    inLineComment = true; break;
                }
                if (c == '\'' && !inBlockComment && !inLineComment) inString = !inString;
                if (!inBlockComment && !inLineComment) current.append(c);
            }

            inLineComment = false;
            String currentStr = current.toString().trim();
            if (currentStr.endsWith(";")) {
                String body = currentStr.substring(0, currentStr.length() - 1);
                if (isCompoundStatementComplete(body)) {
                    statements.add(body);
                    current = new StringBuilder();
                } else {
                    current.append("\n");
                }
            } else {
                current.append("\n");
            }
        }

        if (current.length() > 0) statements.add(current.toString().trim());
        return statements;
    }

    private static boolean isCompoundStatementComplete(String sql) {
        String upper = sql.toUpperCase();
        return countWholeWord(upper, "BEGIN") <= countWholeWord(upper, "END");
    }

    private static int countWholeWord(String text, String word) {
        int count = 0, index = 0;
        while ((index = text.indexOf(word, index)) != -1) {
            boolean before = index == 0 || !isIdentChar(text.charAt(index - 1));
            boolean after = index + word.length() >= text.length() || !isIdentChar(text.charAt(index + word.length()));
            if (before && after) count++;
            index += word.length();
        }
        return count;
    }

    private static boolean isIdentChar(char c) {
        return Character.isLetterOrDigit(c) || c == '_';
    }

    private static boolean isCommentOnly(String sql) {
        String t = sql.trim();
        return t.isEmpty() || t.startsWith("--") || t.startsWith("/*");
    }
}
