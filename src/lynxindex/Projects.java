// @file_purpose DAL for the projects table: ensure/find project rows and manage root_node_id.
// @keywords projects root_node_id source_revision ensureProject ensureWithRootNode updateRootNode clearRootNode SourceSummary updateSourceRevision listAllWithCounts updatePath
package lynxindex;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

public class Projects {

    public record Entry(long id, String name, String path, Long rootNodeId, String sourceRevision) {}

    /** Maximum length of a source description (shared by add_source and change_source). */
    public static final int MAX_DESCRIPTION_LENGTH = 300;

    /** Every projects column shown by {@code list_sources --detailed} (root_node_id is internal and omitted). */
    public record Info(String name, String description, String path, String sourceRevision,
                       boolean recursive, Integer maxFileKb, String hLanguage) {}

    private final Connection conn;

    public Projects(Connection conn) {
        this.conn = conn;
    }

    /**
     * Returns the existing project with the given name, or inserts a new one.
     * Does NOT set root_node_id — call ensureWithRootNode or updateRootNode separately.
     */
    public Entry ensureProject(String name, String path) throws SQLException {
        Entry existing = findByName(name);
        if (existing != null) return existing;

        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT INTO projects (name, path) VALUES (?, ?)",
                Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, name);
            ps.setString(2, path);
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                if (!keys.next()) throw new SQLException("INSERT projects returned no key");
                long id = keys.getLong(1);
                return new Entry(id, name, path, null, null);
            }
        }
    }

    /**
     * Ensures the project row exists and that it has a root dir node.
     * If the project is new or has no root_node_id, creates a dir node named after the source
     * and back-fills projects.root_node_id. All within the caller's transaction.
     *
     * @param nodes a Nodes instance sharing the same connection
     */
    public Entry ensureWithRootNode(String name, String path, Nodes nodes) throws SQLException {
        Entry proj = ensureProject(name, path);
        if (proj.rootNodeId() != null) return proj;

        // Create the root dir node (path = source name, no parent)
        Nodes.UpsertResult rootResult = nodes.addOrUpdate(
            proj.id(), null, Nodes.TYPE_DIR, name, null, null);
        long rootNodeId = rootResult.entry().id();
        nodes.setState(rootNodeId, Nodes.STATE_INDEXED);
        updateRootNode(proj.id(), rootNodeId);
        return new Entry(proj.id(), proj.name(), proj.path(), rootNodeId, proj.sourceRevision());
    }

    /** Updates projects.source_revision for the given project (called after each refresh). */
    public void updateSourceRevision(long projectId, String revision) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "UPDATE projects SET source_revision = ? WHERE id = ?")) {
            if (revision != null) ps.setString(1, revision); else ps.setNull(1, java.sql.Types.VARCHAR);
            ps.setLong(2, projectId);
            ps.executeUpdate();
        }
    }

    /**
     * The --max_file_kb last stored for the named source, or null if the source does not exist
     * or never had one (callers then fall back to the default).
     */
    public Integer findMaxFileKb(String name) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT max_file_kb FROM projects WHERE name = ?")) {
            ps.setString(1, name);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return null;
                int v = rs.getInt(1);
                return rs.wasNull() ? null : v;
            }
        }
    }

    /** Stores the source's --max_file_kb, reused by later refreshes that omit the flag. */
    public void setMaxFileKb(long projectId, int maxFileKb) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "UPDATE projects SET max_file_kb = ? WHERE id = ?")) {
            ps.setInt(1, maxFileKb);
            ps.setLong(2, projectId);
            ps.executeUpdate();
        }
    }

    /**
     * Validates a --description value: returns an error message when it is longer than
     * {@link #MAX_DESCRIPTION_LENGTH} characters, otherwise null (null and empty are valid).
     */
    public static String checkDescription(String description) {
        if (description != null && description.strip().length() > MAX_DESCRIPTION_LENGTH) {
            return "--description is too long (" + description.strip().length() + " characters, max "
                + MAX_DESCRIPTION_LENGTH + ")";
        }
        return null;
    }

    /** The stored description of the named source, or null if none / no such source. */
    public String findDescription(String name) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT description FROM projects WHERE name = ?")) {
            ps.setString(1, name);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    /** Sets projects.description; null or blank clears it (stored as NULL). Text is stripped. */
    public void setDescription(long projectId, String description) throws SQLException {
        String v = description == null || description.isBlank() ? null : description.strip();
        try (PreparedStatement ps = conn.prepareStatement(
                "UPDATE projects SET description = ? WHERE id = ?")) {
            if (v != null) ps.setString(1, v); else ps.setNull(1, java.sql.Types.VARCHAR);
            ps.setLong(2, projectId);
            ps.executeUpdate();
        }
    }

    /**
     * The size limit as {@code list_sources --detailed} shows it: {@code 512 (default)} when never
     * set, {@code none} for 0, else the number (KB). Shared with the TUI Sources view (ticket 1966).
     */
    public static String formatMaxFileKb(Integer maxFileKb) {
        return maxFileKb == null ? "512 (default)" : maxFileKb == 0 ? "none" : String.valueOf(maxFileKb);
    }

    /**
     * File and chunk count of one source ({@code [files, chunks]}), the same counts as
     * {@link #listAllWithCounts()} but for one project, so a caller can take one short read unit
     * per source (TUI Sources view, ticket 1966).
     */
    public long[] countFilesAndChunks(long projectId) throws SQLException {
        long[] out = new long[2];
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT (SELECT COUNT(*) FROM nodes n WHERE n.project_id = ? AND n.type_id = 1),"
                + " (SELECT COUNT(*) FROM chunks c JOIN nodes n ON n.id = c.file_id WHERE n.project_id = ?)")) {
            ps.setLong(1, projectId);
            ps.setLong(2, projectId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    out[0] = rs.getLong(1);
                    out[1] = rs.getLong(2);
                }
            }
        }
        return out;
    }

    /** Every source with all list_sources columns, ordered by name. No counting is done. */
    public List<Info> listInfo() throws SQLException {
        List<Info> result = new ArrayList<>();
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery(
                 "SELECT p.name, p.description, p.path, p.source_revision, p.recursive, p.max_file_kb,"
                 + " (SELECT c.value FROM source_config c WHERE c.project_id = p.id AND c.key = 'h_language') AS h_language"
                 + " FROM projects p ORDER BY p.name")) {
            while (rs.next()) {
                int kb = rs.getInt("max_file_kb");
                Integer maxKb = rs.wasNull() ? null : kb;
                result.add(new Info(rs.getString("name"), rs.getString("description"),
                    rs.getString("path"), rs.getString("source_revision"),
                    rs.getInt("recursive") != 0, maxKb, rs.getString("h_language")));
            }
        }
        return result;
    }

    /** Clears projects.root_node_id (used before deleting a project's nodes to avoid an FK violation). */
    public void clearRootNode(long projectId) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "UPDATE projects SET root_node_id = NULL WHERE id = ?")) {
            ps.setLong(1, projectId);
            ps.executeUpdate();
        }
    }

    /** Back-fills projects.root_node_id after the root dir node is created. */
    public void updateRootNode(long projectId, long rootNodeId) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "UPDATE projects SET root_node_id = ? WHERE id = ?")) {
            ps.setLong(1, rootNodeId);
            ps.setLong(2, projectId);
            ps.executeUpdate();
        }
    }

    /**
     * Validates a source argument (single, comma-separated or JSON array). Returns null if the argument is
     * blank or every named source exists; otherwise {@code Unknown source: X. Available: a, b, c}
     * (X = the first unknown name). Never silently narrows: one unknown name fails the whole list.
     * Skipped (null) when no database is initialized.
     */
    public static String checkSources(String sourceArg) throws SQLException {
        List<String> names = lynxindex.commands.SearchCommand.parseSources(sourceArg);
        if (names.isEmpty() || !Database.isInitialized()) return null;
        Projects projects = new Projects(Database.getConnection());
        List<String> available = new ArrayList<>();
        for (Entry e : projects.listAll()) available.add(e.name());
        for (String n : names) {
            if (!available.contains(n)) {
                java.util.Collections.sort(available);
                return "Unknown source: " + n + ". Available: " + String.join(", ", available);
            }
        }
        return null;
    }

    /** Returns the project with the given name, or null if not found. */
    public Entry findByName(String name) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT id, name, path, root_node_id, source_revision FROM projects WHERE name = ?")) {
            ps.setString(1, name);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return null;
                return mapRow(rs);
            }
        }
    }

    /** Deletes the project row with the given id. Callers must delete its nodes/chunks first (FK). */
    public void delete(long projectId) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("DELETE FROM projects WHERE id = ?")) {
            ps.setLong(1, projectId);
            ps.executeUpdate();
        }
    }

    /** Renames the project (updates projects.name only; node path rewrite is the caller's job). */
    public void rename(long projectId, String newName) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "UPDATE projects SET name = ? WHERE id = ?")) {
            ps.setString(1, newName);
            ps.setLong(2, projectId);
            ps.executeUpdate();
        }
    }

    /** Sets projects.path (the filesystem root). */
    public void updatePath(long projectId, String newPath) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "UPDATE projects SET path = ? WHERE id = ?")) {
            ps.setString(1, newPath);
            ps.setLong(2, projectId);
            ps.executeUpdate();
        }
    }

    /** Returns the project with the given id, or null if not found. */
    public Entry findById(long id) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT id, name, path, root_node_id, source_revision FROM projects WHERE id = ?")) {
            ps.setLong(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return null;
                return mapRow(rs);
            }
        }
    }

    private static Entry mapRow(ResultSet rs) throws SQLException {
        long id = rs.getLong("id");
        String name = rs.getString("name");
        String path = rs.getString("path");
        long rootNodeIdRaw = rs.getLong("root_node_id");
        Long rootNodeId = rs.wasNull() ? null : rootNodeIdRaw;
        String sourceRevision = rs.getString("source_revision");
        return new Entry(id, name, path, rootNodeId, sourceRevision);
    }

    /**
     * Returns every project row ordered by name, without touching the nodes or chunks
     * tables. This is the cheap counterpart to {@link #listAllWithCounts()} — a plain
     * scan of the (small) projects table, so it stays instant regardless of corpus size.
     */
    public List<Entry> listAll() throws SQLException {
        String sql = "SELECT id, name, path, root_node_id, source_revision"
                   + " FROM projects ORDER BY name";
        List<Entry> result = new ArrayList<>();
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery(sql)) {
            while (rs.next()) result.add(mapRow(rs));
        }
        return result;
    }

    /** Per-source summary row for list_sources: name, path, file-node count, chunk count, source revision. */
    public record SourceSummary(String name, String path, long fileCount, long chunkCount, String sourceRevision) {}

    /**
     * Returns one SourceSummary per project row, ordered by name.
     * fileCount = nodes with type_id=1 (TYPE_FILE); chunkCount = chunks rows.
     * Uses correlated subqueries — cheap on typical corpus sizes and avoids
     * JOIN fan-out that would inflate counts via cross-product.
     */
    public List<SourceSummary> listAllWithCounts() throws SQLException {
        String sql =
            "SELECT p.name, p.path, p.source_revision,"
            + " (SELECT COUNT(*) FROM nodes n"
            + "  WHERE n.project_id = p.id AND n.type_id = 1) AS file_count,"
            + " (SELECT COUNT(*) FROM chunks c"
            + "  JOIN nodes n ON n.id = c.file_id"
            + "  WHERE n.project_id = p.id) AS chunk_count"
            + " FROM projects p"
            + " ORDER BY p.name";
        List<SourceSummary> result = new ArrayList<>();
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery(sql)) {
            while (rs.next()) {
                result.add(new SourceSummary(
                    rs.getString("name"),
                    rs.getString("path"),
                    rs.getLong("file_count"),
                    rs.getLong("chunk_count"),
                    rs.getString("source_revision")));
            }
        }
        return result;
    }
}
