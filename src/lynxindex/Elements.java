// @file_purpose DAL for the elements and parsed_files tables: replace a file's structural elements, record parse state (see docs/schema.md).
// @keywords parsed_files elements insertAll deleteForFile deleteParsed upsertParsed findParsed listForFile countForFile ParsedFile KeyCollisionException parent_id
package lynxindex;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import lynxindex.parsing.Element;

/**
 * Data access for {@code elements} and {@code parsed_files}. Never opens or closes a transaction:
 * the caller owns the boundary (docs/developer/04-data-layer-and-logging.md, "Data-access layer").
 */
public class Elements {

    /** A {@code parsed_files} row. {@code error} is null on success. */
    public record ParsedFile(long fileId, long parserId, String error) {}

    /** One stored element row (parent as row id, null for a root element). */
    public record Row(long id, long fileId, Long parentId, String kind, String qualifiedName, String returnType,
                      int startLine, int endLine, String docText, Integer docStartLine, Integer docEndLine) {}

    /** Thrown by {@link #insertAll} when a row violates the natural key (file_id, kind, qualified_name, start_line). */
    public static class KeyCollisionException extends SQLException {
        private final String key;
        public KeyCollisionException(String key, SQLException cause) {
            super("duplicate element key " + key, cause);
            this.key = key;
        }
        /** Human readable key, {@code kind qualified_name @line}. */
        public String key() { return key; }
    }

    private final Connection conn;

    public Elements(Connection conn) {
        this.conn = conn;
    }

    /** Deletes all elements of the file (children cascade). Returns the number of rows deleted. */
    public int deleteForFile(long fileId) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("DELETE FROM elements WHERE file_id = ?")) {
            ps.setLong(1, fileId);
            return ps.executeUpdate();
        }
    }

    /** Deletes the file's parsed_files row. Returns true when a row existed. */
    public boolean deleteParsed(long fileId) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("DELETE FROM parsed_files WHERE file_id = ?")) {
            ps.setLong(1, fileId);
            return ps.executeUpdate() > 0;
        }
    }

    /**
     * Inserts the elements in list order, resolving each {@code parentIndex} (always an earlier index) to
     * the inserted row id. Returns the count.
     *
     * @throws KeyCollisionException on a natural-key collision (the surrounding transaction must be rolled back by the caller)
     */
    public int insertAll(long fileId, List<Element> elements) throws SQLException {
        long[] ids = new long[elements.size()];
        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT INTO elements (file_id, parent_id, kind, qualified_name, return_type, start_line, end_line,"
                + " doc_text, doc_start_line, doc_end_line) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                Statement.RETURN_GENERATED_KEYS)) {
            for (int i = 0; i < elements.size(); i++) {
                Element e = elements.get(i);
                Integer pi = e.parentIndex();
                if (pi != null && (pi < 0 || pi >= i)) {
                    throw new IllegalArgumentException("element " + i + " has parentIndex " + pi + " not before it");
                }
                ps.setLong(1, fileId);
                if (pi == null) ps.setNull(2, java.sql.Types.INTEGER); else ps.setLong(2, ids[pi]);
                ps.setString(3, e.kind());
                ps.setString(4, e.qualifiedName());
                ps.setString(5, e.returnType());
                ps.setInt(6, e.startLine());
                ps.setInt(7, e.endLine());
                ps.setString(8, e.docText());
                setIntOrNull(ps, 9, e.docStartLine());
                setIntOrNull(ps, 10, e.docEndLine());
                try {
                    ps.executeUpdate();
                } catch (SQLException ex) {
                    String m = ex.getMessage();
                    if (m != null && m.contains("UNIQUE constraint failed")) {
                        throw new KeyCollisionException(
                            e.kind() + " " + e.qualifiedName() + " @" + e.startLine(), ex);
                    }
                    throw ex;
                }
                try (ResultSet keys = ps.getGeneratedKeys()) {
                    if (!keys.next()) throw new SQLException("INSERT elements returned no key");
                    ids[i] = keys.getLong(1);
                }
            }
        }
        return elements.size();
    }

    private static void setIntOrNull(PreparedStatement ps, int idx, Integer v) throws SQLException {
        if (v == null) ps.setNull(idx, java.sql.Types.INTEGER); else ps.setInt(idx, v);
    }

    /** Inserts or replaces the file's parsed_files row; {@code error} null means success. */
    public void upsertParsed(long fileId, long parserId, String error) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT INTO parsed_files (file_id, parser_id, error) VALUES (?, ?, ?)"
                + " ON CONFLICT(file_id) DO UPDATE SET parser_id = excluded.parser_id, error = excluded.error")) {
            ps.setLong(1, fileId);
            ps.setLong(2, parserId);
            ps.setString(3, error);
            ps.executeUpdate();
        }
    }

    /**
     * Ids of the project's files whose parsed_files error equals {@code marker} (ticket 2451: the
     * "parsing in progress" crash marker).
     */
    public List<Long> findMarked(long projectId, String marker) throws SQLException {
        List<Long> out = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT pf.file_id FROM parsed_files pf JOIN nodes n ON n.id = pf.file_id"
                + " WHERE n.project_id = ? AND pf.error = ?")) {
            ps.setLong(1, projectId);
            ps.setString(2, marker);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) out.add(rs.getLong(1));
            }
        }
        return out;
    }

    /** The file's parsed_files row, or null. */
    public ParsedFile findParsed(long fileId) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT file_id, parser_id, error FROM parsed_files WHERE file_id = ?")) {
            ps.setLong(1, fileId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? new ParsedFile(rs.getLong(1), rs.getLong(2), rs.getString(3)) : null;
            }
        }
    }

    /**
     * {@code file_id -> parser_id} of every parsed_files row of the project's files, in one query
     * (ticket 2402: the backfill compares in memory instead of one lookup per file).
     */
    public java.util.Map<Long, Long> parserIdsByProject(long projectId) throws SQLException {
        java.util.Map<Long, Long> out = new java.util.HashMap<>();
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT pf.file_id, pf.parser_id FROM parsed_files pf JOIN nodes n ON n.id = pf.file_id"
                + " WHERE n.project_id = ?")) {
            ps.setLong(1, projectId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) out.put(rs.getLong(1), rs.getLong(2));
            }
        }
        return out;
    }

    /** The file's elements ordered by row id (insertion order). */
    public List<Row> listForFile(long fileId) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT id, file_id, parent_id, kind, qualified_name, return_type, start_line, end_line,"
                + " doc_text, doc_start_line, doc_end_line FROM elements WHERE file_id = ? ORDER BY id")) {
            ps.setLong(1, fileId);
            List<Row> out = new ArrayList<>();
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    long parent = rs.getLong(3);
                    Long parentId = rs.wasNull() ? null : parent;
                    int ds = rs.getInt(10);
                    Integer docStart = rs.wasNull() ? null : ds;
                    int de = rs.getInt(11);
                    Integer docEnd = rs.wasNull() ? null : de;
                    out.add(new Row(rs.getLong(1), rs.getLong(2), parentId, rs.getString(4), rs.getString(5),
                        rs.getString(6), rs.getInt(7), rs.getInt(8), rs.getString(9), docStart, docEnd));
                }
            }
            return out;
        }
    }

    /** Number of elements of the file. */
    public int countForFile(long fileId) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("SELECT COUNT(*) FROM elements WHERE file_id = ?")) {
            ps.setLong(1, fileId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        }
    }
}
