// @file_purpose Data access for grep_index_pending (ticket 3023): the file nodes whose grep index entry may be wrong, paged reads joined with their node, compare-and-delete clearing, counts and per-source reset.
// @keywords GrepPending grep_index_pending pending page compare and delete clear stamp hash size state type counts deleteByProject file nodes grep index exactness triggers ticket 3023
package lynxindex;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/**
 * The rows themselves are written only by the triggers on {@code nodes} (schema v23); this class reads them and clears them
 * after the index was written. A clear is <b>compare-and-delete</b>: the row goes only when the node still looks as it did when
 * its index entry was written (same hash, size, state and type, or still absent). If a node changed in between, its pending
 * row stays and the next flush indexes it again, so the index is never trusted for a node it does not describe.
 */
public final class GrepPending {

    private final Connection conn;

    public GrepPending(Connection conn) { this.conn = conn; }

    /**
     * One pending row with the current state of its node. {@code present} is false when the node no longer exists
     * (the other node fields are then meaningless). {@code hash} is -1 when NULL.
     */
    public record Row(long nodeId, boolean present, int typeId, int stateId, long hash, long size, String path) {
        /** True when the node is a file that grep scans and the index must describe. */
        public boolean indexable() { return present && typeId == Nodes.TYPE_FILE && stateId != Nodes.STATE_SKIPPED; }
    }

    /** What an index entry was written from: a pending row is cleared only while the node still matches. */
    public record Stamp(long nodeId, boolean present, int typeId, int stateId, long hash, long size) {
        public static Stamp of(Row r) { return new Stamp(r.nodeId(), r.present(), r.typeId(), r.stateId(), r.hash(), r.size()); }
    }

    /** Up to {@code limit} pending rows of the project with {@code node_id > afterId}, in node id order. */
    public List<Row> page(long projectId, long afterId, int limit) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT p.node_id, n.id, n.type_id, n.state_id, n.hash, n.size_bytes, n.path"
                + " FROM grep_index_pending p LEFT JOIN nodes n ON n.id = p.node_id"
                + " WHERE p.project_id = ? AND p.node_id > ? ORDER BY p.node_id LIMIT ?")) {
            ps.setLong(1, projectId);
            ps.setLong(2, afterId);
            ps.setInt(3, limit);
            List<Row> out = new ArrayList<>();
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    boolean present = rs.getObject(2) != null;
                    out.add(new Row(rs.getLong(1), present, present ? rs.getInt(3) : 0, present ? rs.getInt(4) : 0,
                        present && rs.getObject(5) != null ? rs.getLong(5) : -1L,
                        present && rs.getObject(6) != null ? rs.getLong(6) : -1L, present ? rs.getString(7) : null));
                }
            }
            return out;
        }
    }

    /** Deletes the pending rows whose node still matches its stamp; returns how many were deleted. Run inside one write chunk. */
    public int clear(Collection<Stamp> stamps) throws SQLException {
        int n = 0;
        try (PreparedStatement gone = conn.prepareStatement(
                 "DELETE FROM grep_index_pending WHERE node_id = ? AND NOT EXISTS (SELECT 1 FROM nodes WHERE id = ?)");
             PreparedStatement same = conn.prepareStatement(
                 "DELETE FROM grep_index_pending WHERE node_id = ? AND EXISTS (SELECT 1 FROM nodes WHERE id = ?"
                 + " AND type_id = ? AND state_id = ? AND COALESCE(hash, -1) = ? AND COALESCE(size_bytes, -1) = ?)")) {
            for (Stamp s : stamps) {
                PreparedStatement ps = s.present() ? same : gone;
                ps.setLong(1, s.nodeId());
                ps.setLong(2, s.nodeId());
                if (s.present()) {
                    ps.setInt(3, s.typeId());
                    ps.setInt(4, s.stateId());
                    ps.setLong(5, s.hash());
                    ps.setLong(6, s.size());
                }
                n += ps.executeUpdate();
            }
        }
        return n;
    }

    /** What grep needs of a source's pending rows: every pending node id, and the paths of those that still exist as scannable files. */
    public record GrepView(java.util.Set<Long> nodeIds, List<String> scanPaths) {}

    /**
     * The pending rows of the project for grep (ticket 3024): all node ids (their index entries must be ignored) and the node paths of
     * those that exist as files with {@code state_id <> skipped} (they are scanned in full). Paths are unsorted.
     */
    public GrepView forGrep(long projectId) throws SQLException {
        java.util.Set<Long> ids = new java.util.HashSet<>();
        List<String> paths = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT p.node_id, n.path FROM grep_index_pending p LEFT JOIN nodes n"
                + " ON n.id = p.node_id AND n.type_id = ? AND n.state_id <> ? WHERE p.project_id = ?")) {
            ps.setInt(1, Nodes.TYPE_FILE);
            ps.setInt(2, Nodes.STATE_SKIPPED);
            ps.setLong(3, projectId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    ids.add(rs.getLong(1));
                    String path = rs.getString(2);
                    if (path != null) paths.add(path);
                }
            }
        }
        return new GrepView(ids, paths);
    }

    /** Number of pending rows of the project. */
    public long count(long projectId) throws SQLException {
        return scalar("SELECT COUNT(*) FROM grep_index_pending WHERE project_id = ?", projectId);
    }

    /** Pending rows of the project whose node still exists as a file (they have, or had, an entry to supersede). */
    public long countPresent(long projectId) throws SQLException {
        return scalar("SELECT COUNT(*) FROM grep_index_pending p JOIN nodes n ON n.id = p.node_id WHERE p.project_id = ?", projectId);
    }

    /** Number of file nodes of the project that grep scans (state is not skipped): what a complete index describes. */
    public long countScannable(long projectId) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT COUNT(*) FROM nodes WHERE project_id = ? AND type_id = ? AND state_id <> ?")) {
            ps.setLong(1, projectId);
            ps.setInt(2, Nodes.TYPE_FILE);
            ps.setInt(3, Nodes.STATE_SKIPPED);
            try (ResultSet rs = ps.executeQuery()) { return rs.next() ? rs.getLong(1) : 0; }
        }
    }

    /** Removes every pending row of the project (index dropped, source removed, or a full build starts from the current nodes). */
    public int deleteByProject(long projectId) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("DELETE FROM grep_index_pending WHERE project_id = ?")) {
            ps.setLong(1, projectId);
            return ps.executeUpdate();
        }
    }

    /** Scannable file nodes of the project with {@code id > afterId}, in id order (build input): id, hash (-1 none), size, path, state. */
    public List<Row> scannableFiles(long projectId, long afterId, int limit) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT id, type_id, state_id, hash, size_bytes, path FROM nodes"
                + " WHERE project_id = ? AND type_id = ? AND state_id <> ? AND id > ? ORDER BY id LIMIT ?")) {
            ps.setLong(1, projectId);
            ps.setInt(2, Nodes.TYPE_FILE);
            ps.setInt(3, Nodes.STATE_SKIPPED);
            ps.setLong(4, afterId);
            ps.setInt(5, limit);
            List<Row> out = new ArrayList<>();
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new Row(rs.getLong(1), true, rs.getInt(2), rs.getInt(3),
                        rs.getObject(4) != null ? rs.getLong(4) : -1L, rs.getObject(5) != null ? rs.getLong(5) : -1L, rs.getString(6)));
                }
            }
            return out;
        }
    }

    private long scalar(String sql, long arg) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, arg);
            try (ResultSet rs = ps.executeQuery()) { return rs.next() ? rs.getLong(1) : 0; }
        }
    }
}
