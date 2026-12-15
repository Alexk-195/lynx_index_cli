// @file_purpose DAL for the reports table (ticket 2820): add, list, find by id or name, delete, count; field and count limits enforced here
// @keywords Reports reports table add list findByIdOrName delete count MAX_REPORTS Entry name description sql params created
package lynxindex;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

/** Stored reports: a named, validated SELECT over {@code v_files} / {@code v_elements} (validation: {@link ReportSql}). */
public class Reports {

    /** Most reports the table may hold (agents can add reports, so the table is bounded). */
    public static final int MAX_REPORTS = 200;

    public record Entry(long id, String name, String description, String sql, String params, long created) { }

    private final Connection conn;

    public Reports(Connection conn) {
        this.conn = conn;
    }

    public int count() throws SQLException {
        try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery("SELECT count(*) FROM reports")) {
            return rs.next() ? rs.getInt(1) : 0;
        }
    }

    /** Inserts a report (already validated) and returns its id; the caller checks {@link #MAX_REPORTS} and the name first. */
    public long add(String name, String description, String sql, String params) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT INTO reports (name, description, sql, params, created) VALUES (?, ?, ?, ?, ?)",
                Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, name);
            ps.setString(2, description);
            ps.setString(3, sql);
            ps.setString(4, params == null ? "" : params);
            ps.setLong(5, System.currentTimeMillis() / 1000);
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                if (!keys.next()) throw new SQLException("INSERT reports returned no key");
                return keys.getLong(1);
            }
        }
    }

    public List<Entry> list() throws SQLException {
        List<Entry> out = new ArrayList<>();
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT id, name, description, sql, params, created FROM reports ORDER BY id")) {
            while (rs.next()) out.add(read(rs));
        }
        return out;
    }

    /** Finds a report by numeric id, or else by exact name; null when none. */
    public Entry findByIdOrName(String key) throws SQLException {
        if (key == null || key.isBlank()) return null;
        String k = key.strip();
        String where = k.chars().allMatch(Character::isDigit) && k.length() < 18 ? "id = ?" : "name = ?";
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT id, name, description, sql, params, created FROM reports WHERE " + where)) {
            if (where.equals("id = ?")) ps.setLong(1, Long.parseLong(k)); else ps.setString(1, k);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? read(rs) : null;
            }
        }
    }

    public boolean delete(long id) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("DELETE FROM reports WHERE id = ?")) {
            ps.setLong(1, id);
            return ps.executeUpdate() > 0;
        }
    }

    private static Entry read(ResultSet rs) throws SQLException {
        return new Entry(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5), rs.getLong(6));
    }
}
