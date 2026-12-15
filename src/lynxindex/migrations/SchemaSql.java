// @file_purpose SQLite catalog probes (table/column/index exists) used by schema migration guards
// @keywords sqlite_master table_info tableExists columnExists indexExists idempotent guard migration
package lynxindex.migrations;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

/** Existence checks that let migrations be idempotent. */
final class SchemaSql {
    private SchemaSql() {}

    /** True if {@code table} has a column named {@code column}, generated columns included (via PRAGMA table_xinfo). */
    static boolean columnExists(Connection conn, String table, String column) throws SQLException {
        try (Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery("PRAGMA table_xinfo(" + table + ")")) {
            while (rs.next()) {
                if (column.equalsIgnoreCase(rs.getString("name"))) return true;
            }
        }
        return false;
    }

    /** True if {@code table} exists as a user table (not a SQLite internal). */
    static boolean tableExists(Connection conn, String table) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT 1 FROM sqlite_master WHERE type IN ('table','shadow') AND name = ?")) {
            ps.setString(1, table);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    /** True if an index named {@code index} exists. */
    static boolean indexExists(Connection conn, String index) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT 1 FROM sqlite_master WHERE type = 'index' AND name = ?")) {
            ps.setString(1, index);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    /** True if an object of {@code type} (table, index, trigger, view) named {@code name} exists. */
    static boolean objectExists(Connection conn, String type, String name) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT 1 FROM sqlite_master WHERE type = ? AND name = ?")) {
            ps.setString(1, type);
            ps.setString(2, name);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }
}
