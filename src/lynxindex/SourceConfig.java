// @file_purpose DAL for the source_config table: per-source key/value settings (get/set/delete/list) with validated typed accessors for h_language.
// @keywords SourceConfig source_config KEY_H_LANGUAGE h_language checkHLanguage getHLanguage setHLanguage per-source key value
package lynxindex;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Per-source settings as key/value rows (docs/schema.md, {@code source_config}). The generic methods
 * are internal; user-facing commands only expose typed keys, currently {@link #KEY_H_LANGUAGE}.
 */
public class SourceConfig {

    /** Which language a source's {@code .h} files are: {@code c} (default when absent) or {@code cpp}. */
    public static final String KEY_H_LANGUAGE = "h_language";
    public static final String H_C = "c";
    public static final String H_CPP = "cpp";

    private final Connection conn;

    public SourceConfig(Connection conn) {
        this.conn = conn;
    }

    /** The value of {@code key} for the source, or {@code null} when not set. */
    public String get(long projectId, String key) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT value FROM source_config WHERE project_id = ? AND key = ?")) {
            ps.setLong(1, projectId);
            ps.setString(2, key);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    /** Inserts or replaces the value of {@code key} for the source. */
    public void set(long projectId, String key, String value) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT INTO source_config (project_id, key, value) VALUES (?, ?, ?)"
                + " ON CONFLICT(project_id, key) DO UPDATE SET value = excluded.value")) {
            ps.setLong(1, projectId);
            ps.setString(2, key);
            ps.setString(3, value);
            ps.executeUpdate();
        }
    }

    /** Removes {@code key} for the source; returns true when a row was removed. */
    public boolean delete(long projectId, String key) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "DELETE FROM source_config WHERE project_id = ? AND key = ?")) {
            ps.setLong(1, projectId);
            ps.setString(2, key);
            return ps.executeUpdate() > 0;
        }
    }

    /** All settings of the source, ordered by key. */
    public Map<String, String> list(long projectId) throws SQLException {
        Map<String, String> out = new LinkedHashMap<>();
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT key, value FROM source_config WHERE project_id = ? ORDER BY key")) {
            ps.setLong(1, projectId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) out.put(rs.getString(1), rs.getString(2));
            }
        }
        return out;
    }

    /** The stored {@code h_language} of the source ({@code c} or {@code cpp}), or {@code null} when unset. */
    public String getHLanguage(long projectId) throws SQLException {
        return get(projectId, KEY_H_LANGUAGE);
    }

    /**
     * Sets {@code h_language}; a null or blank value clears it.
     *
     * @throws IllegalArgumentException for a value other than {@code c} or {@code cpp}
     */
    public void setHLanguage(long projectId, String value) throws SQLException {
        String error = checkHLanguage(value);
        if (error != null) throw new IllegalArgumentException(error);
        if (value == null || value.isBlank()) delete(projectId, KEY_H_LANGUAGE);
        else set(projectId, KEY_H_LANGUAGE, value.strip());
    }

    /** Validation message for an {@code h_language} value, or {@code null} when valid (blank = clear). */
    public static String checkHLanguage(String value) {
        if (value == null || value.isBlank()) return null;
        String v = value.strip();
        if (v.equals(H_C) || v.equals(H_CPP)) return null;
        return "--h_language must be 'c' or 'cpp' (empty clears it), got '" + value + "'";
    }
}
