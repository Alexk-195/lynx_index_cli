// @file_purpose DAL for the nodes table: upsert files/folders with project/parent linkage. See docs/schema.md.
// @keywords nodes table addOrUpdate files folders project_id parent_id type_id state_id hash version listFilesByProjectUnderPrefix prefix range scan scoped refresh FilePathCursor openFilePathCursor streaming
package lynxindex;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;

public class Nodes {

    // Node type ids (mirrors node_types seed rows in schema.sql)
    public static final int TYPE_FILE    = 1;
    public static final int TYPE_DIR     = 2;
    public static final int TYPE_BOOK    = 3;
    public static final int TYPE_EXAMPLE = 4;
    public static final int TYPE_DOCS    = 5;

    // Index state ids (mirrors index_states seed rows in schema.sql)
    public static final int STATE_PENDING  = 1;
    public static final int STATE_INDEXED  = 2;
    public static final int STATE_STALE    = 3;
    public static final int STATE_ERROR    = 4;
    public static final int STATE_SKIPPED  = 5;

    public record Entry(long id, long projectId, Long parentId, int typeId, int stateId,
                        String path, Long sizeBytes, Long mtime, Long hash,
                        String summary, String version) {}

    public enum UpsertStatus { INSERTED, UPDATED, UNCHANGED }

    public record UpsertResult(Entry entry, UpsertStatus status) {}

    private final Connection conn;

    public Nodes(Connection conn) {
        this.conn = conn;
    }

    /**
     * Upserts a node by path (the unique key). If the path already exists, updates
     * parent_id, type_id, size_bytes, and mtime when any field has changed.
     * state_id is set to PENDING on insert and left untouched on update.
     * The {@code version} column is NOT compared and NOT touched on update.
     */
    public UpsertResult addOrUpdate(long projectId, Long parentId, int typeId, String path,
                                    Long sizeBytes, Long mtime) throws SQLException {
        return upsert(projectId, parentId, typeId, path, sizeBytes, mtime, null, false);
    }

    /**
     * Version-aware upsert: same as {@link #addOrUpdate(long, Long, int, String, Long, Long)}
     * but also stores and updates the {@code version} string on the node.
     */
    public UpsertResult addOrUpdate(long projectId, Long parentId, int typeId, String path,
                                    Long sizeBytes, Long mtime, String version) throws SQLException {
        return upsert(projectId, parentId, typeId, path, sizeBytes, mtime, version, true);
    }

    private UpsertResult upsert(long projectId, Long parentId, int typeId, String path,
                                Long sizeBytes, Long mtime, String version,
                                boolean withVersion) throws SQLException {
        Entry existing = findByPath(path);
        if (existing == null) {
            return new UpsertResult(insert(projectId, parentId, typeId, path, sizeBytes, mtime, version),
                                    UpsertStatus.INSERTED);
        }

        boolean changed = !Objects.equals(existing.parentId(), parentId)
                       || existing.typeId() != typeId
                       || !Objects.equals(existing.sizeBytes(), sizeBytes)
                       || !Objects.equals(existing.mtime(), mtime)
                       || (withVersion && !Objects.equals(existing.version(), version));

        if (!changed) return new UpsertResult(existing, UpsertStatus.UNCHANGED);

        try (PreparedStatement ps = conn.prepareStatement(
                "UPDATE nodes SET parent_id=?, type_id=?, size_bytes=?, mtime=?"
                + (withVersion ? ", version=?" : "") + " WHERE id=?")) {
            setLongOrNull(ps, 1, parentId);
            ps.setInt(2, typeId);
            setLongOrNull(ps, 3, sizeBytes);
            setLongOrNull(ps, 4, mtime);
            int idx = 5;
            if (withVersion) setStringOrNull(ps, idx++, version);
            ps.setLong(idx, existing.id());
            ps.executeUpdate();
        }
        Entry updated = new Entry(existing.id(), existing.projectId(), parentId,
                                  typeId, existing.stateId(), existing.path(),
                                  sizeBytes, mtime, existing.hash(), existing.summary(),
                                  withVersion ? version : existing.version());
        return new UpsertResult(updated, UpsertStatus.UPDATED);
    }

    /** Returns the node with the given id, or null if not found. */
    public Entry findById(long id) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(SELECT + " WHERE id = ?")) {
            ps.setLong(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? mapRow(rs) : null;
            }
        }
    }

    /** Returns the node with the given path, or null if not found. */
    public Entry findByPath(String path) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(SELECT + " WHERE path = ?")) {
            ps.setString(1, path);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? mapRow(rs) : null;
            }
        }
    }

    /** Largest number of paths bound in one {@link #idsByPath} statement (SQLite allows 32766 variables; stay well below). */
    private static final int IDS_BY_PATH_BATCH = 500;

    /**
     * Ticket 3030: node id per path for a set of paths (path is the unique key), in batches of
     * {@value #IDS_BY_PATH_BATCH} per statement. Unknown paths are absent from the result.
     */
    public java.util.Map<String, Long> idsByPath(java.util.Collection<String> paths) throws SQLException {
        java.util.Map<String, Long> out = new java.util.HashMap<>();
        java.util.List<String> all = new java.util.ArrayList<>(paths);
        for (int from = 0; from < all.size(); from += IDS_BY_PATH_BATCH) {
            java.util.List<String> part = all.subList(from, Math.min(all.size(), from + IDS_BY_PATH_BATCH));
            String marks = String.join(",", java.util.Collections.nCopies(part.size(), "?"));
            try (PreparedStatement ps = conn.prepareStatement("SELECT path, id FROM nodes WHERE path IN (" + marks + ")")) {
                for (int i = 0; i < part.size(); i++) ps.setString(i + 1, part.get(i));
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) out.put(rs.getString(1), rs.getLong(2));
                }
            }
        }
        return out;
    }

    /** Deletes the node with the given id. Callers must delete chunks first (FK constraint). */
    public void delete(long id) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("DELETE FROM nodes WHERE id = ?")) {
            ps.setLong(1, id);
            ps.executeUpdate();
        }
    }

    /** Deletes every node of the given project. Callers must delete its chunks first (FK constraint). */
    public void deleteByProject(long projectId) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("DELETE FROM nodes WHERE project_id = ?")) {
            ps.setLong(1, projectId);
            ps.executeUpdate();
        }
    }

    /**
     * Clears parent_id for every node of the project. Call before {@link #deleteByProject}
     * so the self-referential parent_id FK does not block a bulk node delete.
     */
    public void clearParentIds(long projectId) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "UPDATE nodes SET parent_id = NULL WHERE project_id = ?")) {
            ps.setLong(1, projectId);
            ps.executeUpdate();
        }
    }

    /**
     * Rewrites the source-name prefix of every node path in the project.
     * Every path in a project starts with the source name (root node = the name itself,
     * descendants = "name/..."), so replacing the leading {@code oldName} with
     * {@code newName} via SQL substr keeps the rest of each path intact.
     */
    public void updatePathPrefix(long projectId, String oldName, String newName) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "UPDATE nodes SET path = ? || substr(path, ?) WHERE project_id = ?")) {
            ps.setString(1, newName);
            ps.setInt(2, oldName.length() + 1);
            ps.setLong(3, projectId);
            ps.executeUpdate();
        }
    }

    /**
     * Returns the most recently modified file-type nodes, newest first.
     * {@code sourceNames} scopes to those project names (empty/null = all projects).
     */
    public List<Entry> listRecentFiles(List<String> sourceNames, int limit) throws SQLException {
        boolean filter = sourceNames != null && !sourceNames.isEmpty();
        String base = "SELECT n.id, n.project_id, n.parent_id, n.type_id, n.state_id, n.path,"
            + " n.size_bytes, n.mtime, n.hash, n.summary, n.version FROM nodes n";
        StringBuilder q = new StringBuilder(base)
            .append(" JOIN projects p ON p.id = n.project_id")
            .append(" WHERE n.type_id = ").append(TYPE_FILE);
        if (filter) {
            String placeholders = sourceNames.stream().map(s -> "?")
                .collect(Collectors.joining(", "));
            q.append(" AND p.name IN (").append(placeholders).append(")");
        }
        q.append(" ORDER BY n.mtime DESC, n.path LIMIT ?");
        return query(q.toString(), ps -> {
            int idx = 1;
            if (filter) for (String s : sourceNames) ps.setString(idx++, s);
            ps.setInt(idx, limit);
        });
    }

    /** Returns all file-type nodes for the given project, ordered by path. */
    public List<Entry> listFilesByProject(long projectId) throws SQLException {
        return query(SELECT + " WHERE project_id = ? AND type_id = ? ORDER BY path", ps -> {
            ps.setLong(1, projectId);
            ps.setInt(2, TYPE_FILE);
        });
    }

    /**
     * Forward-only cursor over the paths of a project's file nodes in path order (the same
     * order as {@link #listFilesByProject}), without materializing the rows: memory stays O(1)
     * however many files the project has. Only the {@code path} column is read. Must be closed.
     */
    public static final class FilePathCursor implements AutoCloseable {
        private final PreparedStatement ps;
        private final ResultSet rs;

        private FilePathCursor(PreparedStatement ps, ResultSet rs) {
            this.ps = ps;
            this.rs = rs;
        }

        /** Advances to the next file; returns false when exhausted. */
        public boolean next() throws SQLException { return rs.next(); }

        /** Project-prefixed path of the current file node. */
        public String path() throws SQLException { return rs.getString(1); }

        @Override
        public void close() throws SQLException {
            try { rs.close(); } finally { ps.close(); }
        }
    }

    /** Opens a streaming {@link FilePathCursor} over the file nodes of the project, ordered by path. */
    public FilePathCursor openFilePathCursor(long projectId) throws SQLException {
        // Skipped files (ticket 2720) have no indexed content: grep does not scan them.
        PreparedStatement ps = conn.prepareStatement(
            "SELECT path FROM nodes WHERE project_id = ? AND type_id = ? AND state_id <> " + STATE_SKIPPED
            + " ORDER BY path");
        try {
            ps.setLong(1, projectId);
            ps.setInt(2, TYPE_FILE);
            return new FilePathCursor(ps, ps.executeQuery());
        } catch (SQLException e) {
            ps.close();
            throw e;
        }
    }

    /**
     * Returns file-type nodes for the given project whose path falls under {@code pathPrefix},
     * filtered at the SQL level via a {@code path >= ? AND path < ?} range scan on the UNIQUE
     * {@code nodes.path} index (see {@code schema.sql}) — the whole project is never loaded and
     * filtered in Java. Used by scoped (subfolder) auto-refresh so a tick over a small
     * subfolder of a large source costs O(subfolder), not O(whole source).
     *
     * <p>{@code pathPrefix} must already be a directory prefix ending in {@code "/"} (e.g.
     * {@code "myrepo/src/"}) so that a sibling whose name merely starts with the same
     * characters (e.g. {@code "myrepo/src2/..."} for prefix {@code "myrepo/src/"}) does not
     * match: the upper bound is formed by incrementing the prefix's last character, which only
     * excludes such siblings when the prefix itself ends with the path separator.
     */
    public List<Entry> listFilesByProjectUnderPrefix(long projectId, String pathPrefix) throws SQLException {
        if (pathPrefix == null || pathPrefix.isEmpty() || !pathPrefix.endsWith("/")) {
            throw new IllegalArgumentException("pathPrefix must be non-empty and end with '/': " + pathPrefix);
        }
        String upperBound = pathPrefix.substring(0, pathPrefix.length() - 1) + '0'; // '/' + 1 == '0'
        return query(SELECT + " WHERE project_id = ? AND type_id = ?"
            + " AND path >= ? AND path < ? ORDER BY path", ps -> {
            ps.setLong(1, projectId);
            ps.setInt(2, TYPE_FILE);
            ps.setString(3, pathPrefix);
            ps.setString(4, upperBound);
        });
    }

    /**
     * Returns how many file-type nodes the given project has, without materializing them.
     * Use this when only the number is wanted — {@link #listFilesByProject} builds one
     * {@link Entry} per file, which is wasted work for a corpus with hundreds of thousands.
     */
    public long countFilesByProject(long projectId) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT COUNT(*) FROM nodes WHERE project_id = ? AND type_id = ?")) {
            ps.setLong(1, projectId);
            ps.setInt(2, TYPE_FILE);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : 0;
            }
        }
    }

    /**
     * Returns all direct children of the given parent node, ordered by type (dirs first)
     * then by path.
     */
    public List<Entry> listChildren(long parentId) throws SQLException {
        return query(SELECT + " WHERE parent_id = ? ORDER BY type_id, path",
                     ps -> ps.setLong(1, parentId));
    }

    /**
     * Marks a file node as skipped on index/refresh (ticket 2720): state {@link #STATE_SKIPPED} and
     * {@code skip_reason} (BINARY or TOO_LARGE). The node stays findable by name; it has no chunks.
     */
    public void setSkipped(long nodeId, String reason) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "UPDATE nodes SET state_id = ?, skip_reason = ? WHERE id = ?")) {
            ps.setInt(1, STATE_SKIPPED);
            ps.setString(2, reason);
            ps.setLong(3, nodeId);
            ps.executeUpdate();
        }
    }

    /** The skip reason of a node (BINARY, TOO_LARGE), or null when it is not skipped. */
    public String skipReason(long nodeId) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT skip_reason FROM nodes WHERE id = ? AND state_id = ?")) {
            ps.setLong(1, nodeId);
            ps.setInt(2, STATE_SKIPPED);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    /** Skip reason by node id for every skipped file node of a source (one query; ticket 2720). */
    public java.util.Map<Long, String> skipReasonsByProject(long projectId) throws SQLException {
        java.util.Map<Long, String> out = new java.util.HashMap<>();
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT id, skip_reason FROM nodes WHERE project_id = ? AND state_id = ?")) {
            ps.setLong(1, projectId);
            ps.setInt(2, STATE_SKIPPED);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) out.put(rs.getLong(1), rs.getString(2));
            }
        }
        return out;
    }

    /** Count of skipped file nodes of a source (ticket 2720). */
    public long countSkipped(long projectId) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT COUNT(*) FROM nodes WHERE project_id = ? AND state_id = ?")) {
            ps.setLong(1, projectId);
            ps.setInt(2, STATE_SKIPPED);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : 0;
            }
        }
    }

    /** Sets the index state for a node; any state but skipped clears {@code skip_reason}. */
    public void setState(long nodeId, int stateId) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "UPDATE nodes SET state_id = ?, skip_reason = NULL WHERE id = ?")) {
            ps.setInt(1, stateId);
            ps.setLong(2, nodeId);
            ps.executeUpdate();
        }
    }

    /**
     * Sets the index state for many nodes in one batched statement.
     * Used by {@code refresh} to flip a whole batch of nodes from STALE to INDEXED once
     * Meilisearch has confirmed their documents, instead of one UPDATE per file.
     */
    public void setStateForIds(Collection<Long> nodeIds, int stateId) throws SQLException {
        if (nodeIds.isEmpty()) return;
        try (PreparedStatement ps = conn.prepareStatement(
                "UPDATE nodes SET state_id = ? WHERE id = ?")) {
            for (Long id : nodeIds) {
                ps.setInt(1, stateId);
                ps.setLong(2, id);
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    /** Writes (or clears) the CRC32 content hash for a node. */
    public void setHash(long nodeId, Long hash) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "UPDATE nodes SET hash = ? WHERE id = ?")) {
            setLongOrNull(ps, 1, hash);
            ps.setLong(2, nodeId);
            ps.executeUpdate();
        }
    }

    /**
     * Cheap metadata-only UPDATE: refreshes parent_id and mtime without touching
     * hash, chunks, or Meilisearch. Used when content is unchanged but structure
     * metadata (e.g. parent_id after a re-parent, or mtime after a touch) differs.
     */
    public void updateMetadataOnly(long nodeId, Long parentId, Long mtime) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "UPDATE nodes SET parent_id = ?, mtime = ? WHERE id = ?")) {
            setLongOrNull(ps, 1, parentId);
            setLongOrNull(ps, 2, mtime);
            ps.setLong(3, nodeId);
            ps.executeUpdate();
        }
    }

    /**
     * Sets (or clears) the externally-provided summary for a node.
     * Passing null clears the existing summary.
     */
    public void setSummary(long nodeId, String summary) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "UPDATE nodes SET summary = ? WHERE id = ?")) {
            setStringOrNull(ps, 1, summary);
            ps.setLong(2, nodeId);
            ps.executeUpdate();
        }
    }

    // -------------------------------------------------------------------------
    // Private helpers
    // -------------------------------------------------------------------------

    private static final String SELECT =
        "SELECT id, project_id, parent_id, type_id, state_id, path, size_bytes, mtime, hash, summary, version FROM nodes";

    /** Binds the parameters of a prepared statement. */
    @FunctionalInterface
    private interface Binder {
        void bind(PreparedStatement ps) throws SQLException;
    }

    /** Runs a SELECT of node rows (full column list) and materializes all rows. */
    private List<Entry> query(String sql, Binder binder) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            binder.bind(ps);
            List<Entry> result = new ArrayList<>();
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) result.add(mapRow(rs));
            }
            return result;
        }
    }

    private Entry insert(long projectId, Long parentId, int typeId, String path,
                         Long sizeBytes, Long mtime, String version) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT INTO nodes (project_id, parent_id, type_id, state_id, path, size_bytes, mtime, version)"
                + " VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                Statement.RETURN_GENERATED_KEYS)) {
            ps.setLong(1, projectId);
            setLongOrNull(ps, 2, parentId);
            ps.setInt(3, typeId);
            ps.setInt(4, STATE_PENDING);
            ps.setString(5, path);
            setLongOrNull(ps, 6, sizeBytes);
            setLongOrNull(ps, 7, mtime);
            setStringOrNull(ps, 8, version);
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                if (!keys.next()) throw new SQLException("INSERT nodes returned no key");
                long id = keys.getLong(1);
                return new Entry(id, projectId, parentId, typeId, STATE_PENDING,
                                 path, sizeBytes, mtime, null, null, version);
            }
        }
    }

    private static Entry mapRow(ResultSet rs) throws SQLException {
        long id = rs.getLong("id");
        long projectId = rs.getLong("project_id");
        long parentIdRaw = rs.getLong("parent_id");
        Long parentId = rs.wasNull() ? null : parentIdRaw;
        int typeId = rs.getInt("type_id");
        int stateId = rs.getInt("state_id");
        String path = rs.getString("path");
        long sizeBytesRaw = rs.getLong("size_bytes");
        Long sizeBytes = rs.wasNull() ? null : sizeBytesRaw;
        long mtimeRaw = rs.getLong("mtime");
        Long mtime = rs.wasNull() ? null : mtimeRaw;
        long hashRaw = rs.getLong("hash");
        Long hash = rs.wasNull() ? null : hashRaw;
        String summary = rs.getString("summary");
        String version = rs.getString("version");
        return new Entry(id, projectId, parentId, typeId, stateId, path, sizeBytes, mtime, hash, summary, version);
    }

    private static void setLongOrNull(PreparedStatement ps, int idx, Long value)
            throws SQLException {
        if (value == null) ps.setNull(idx, Types.INTEGER);
        else               ps.setLong(idx, value);
    }

    private static void setStringOrNull(PreparedStatement ps, int idx, String value)
            throws SQLException {
        if (value == null) ps.setNull(idx, Types.VARCHAR);
        else               ps.setString(idx, value);
    }
}
