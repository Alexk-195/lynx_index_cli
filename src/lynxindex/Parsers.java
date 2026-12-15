// @file_purpose DAL for the parsers table: insert-by-name upsert returning the parser id, cached per process.
// @keywords Parsers parsers idFor findName clearCache NAME upsert cache java@1 c@1
package lynxindex;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.regex.Pattern;

/**
 * Parser identity rows (docs/schema.md, {@code parsers}): the name is {@code <language>@<n>}. A row is
 * created when the parser is first used, never seeded by a migration. Ids are cached per connection
 * (the process-wide {@link Database} connection lives as long as the process). Callers that roll back
 * a transaction in which a parser was first inserted must call {@link #clearCache()}.
 */
public class Parsers {

    /** Allowed parser names, for example {@code java@1}. */
    public static final Pattern NAME = Pattern.compile("^[a-z]+@[0-9]+$");

    private static final Map<Connection, Map<String, Long>> CACHE = new WeakHashMap<>();

    private final Connection conn;

    public Parsers(Connection conn) {
        this.conn = conn;
    }

    /**
     * Returns the id of the parser with this name, inserting the row on first use. The same name always
     * yields the same id; a different name (for example {@code java@2}) gets its own row.
     *
     * @throws IllegalArgumentException if the name does not match {@link #NAME}
     */
    public long idFor(String name) throws SQLException {
        if (name == null || !NAME.matcher(name).matches()) {
            throw new IllegalArgumentException("Invalid parser name '" + name + "', expected <language>@<n>");
        }
        synchronized (CACHE) {
            Map<String, Long> m = CACHE.computeIfAbsent(conn, c -> new HashMap<>());
            Long cached = m.get(name);
            if (cached != null) return cached;
            try (PreparedStatement ps = conn.prepareStatement("INSERT OR IGNORE INTO parsers (name) VALUES (?)")) {
                ps.setString(1, name);
                ps.executeUpdate();
            }
            try (PreparedStatement ps = conn.prepareStatement("SELECT id FROM parsers WHERE name = ?")) {
                ps.setString(1, name);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) throw new SQLException("parsers row for '" + name + "' not found after insert");
                    long id = rs.getLong(1);
                    m.put(name, id);
                    return id;
                }
            }
        }
    }

    /** The id of the parser row with this name, or {@code null} when it was never used. Never inserts. */
    public Long findId(String name) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("SELECT id FROM parsers WHERE name = ?")) {
            ps.setString(1, name);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : null;
            }
        }
    }

    /** The parser name stored under {@code id}, or {@code null}. */
    public String findName(long id) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("SELECT name FROM parsers WHERE id = ?")) {
            ps.setLong(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    /** Forgets all cached ids (after a rollback, or when the database was replaced). */
    public static void clearCache() {
        synchronized (CACHE) { CACHE.clear(); }
    }
}
