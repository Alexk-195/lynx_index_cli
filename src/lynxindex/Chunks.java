// @file_purpose DAL for the chunks table: add/list/remove chunk rows (see docs/schema.md).
// @keywords chunks startByte endByte startLine endLine file_id partial replaceForNode ReindexRow meilisearch
package lynxindex;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

public class Chunks {

    public record Entry(long id, long fileId, long startByte, long endByte,
                        int startLine, int endLine, boolean partial) {}

    /**
     * Enriched row for reindex: joins chunks with nodes, projects, and node_types
     * to supply all fields needed for a Meilisearch document (docs/search_index.md).
     */
    public record ReindexRow(
        long chunkId,
        long startByte, long endByte,
        int startLine, int endLine,
        boolean partial,
        String nodePath,      // project-prefixed path stored in nodes.path
        Long sizeBytes,       // nodes.size_bytes
        Long mtime,           // nodes.mtime (epoch seconds)
        long lineCount,       // max end_line across all chunks for this file (≈ total file lines)
        String source,        // projects.name → Meili `source` facet
        String projectPath,   // projects.path → filesystem root for content reads
        String nodeTypeName,  // node_types.name: 'file' | 'book' | 'example' | 'docs'
        String version        // nodes.version: semver string set at ingest time (nullable)
    ) {}

    private final Connection conn;

    public Chunks(Connection conn) {
        this.conn = conn;
    }

    /** Inserts a single chunk row and returns the persisted entry (with generated id). */
    public Entry add(long fileId, long startByte, long endByte,
                     int startLine, int endLine, boolean partial) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT INTO chunks (file_id, start_byte, end_byte, start_line, end_line, partial)"
                + " VALUES (?, ?, ?, ?, ?, ?)",
                Statement.RETURN_GENERATED_KEYS)) {
            ps.setLong(1, fileId);
            ps.setLong(2, startByte);
            ps.setLong(3, endByte);
            ps.setInt(4, startLine);
            ps.setInt(5, endLine);
            ps.setInt(6, partial ? 1 : 0);
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                if (!keys.next()) throw new SQLException("INSERT chunks returned no key");
                long id = keys.getLong(1);
                return new Entry(id, fileId, startByte, endByte, startLine, endLine, partial);
            }
        }
    }

    /**
     * Returns all chunks for the node with the given file path, ordered by start_byte.
     * Resolves path via a JOIN on nodes.
     */
    public List<Entry> listByPath(String path) throws SQLException {
        String sql = "SELECT c.id, c.file_id, c.start_byte, c.end_byte,"
                   + "       c.start_line, c.end_line, c.partial"
                   + " FROM chunks c"
                   + " JOIN nodes n ON n.id = c.file_id"
                   + " WHERE n.path = ?"
                   + " ORDER BY c.start_byte";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, path);
            return collectRows(ps);
        }
    }

    /**
     * Ticket 3030: {@code chunk id -> file node id} for a set of chunk ids, in batches of 500 ids per statement.
     * Unknown ids (chunk dropped since the search) are absent from the result.
     */
    public java.util.Map<Long, Long> fileIdsOf(java.util.Collection<Long> chunkIds) throws SQLException {
        java.util.Map<Long, Long> out = new java.util.HashMap<>();
        List<Long> all = new ArrayList<>(chunkIds);
        for (int from = 0; from < all.size(); from += 500) {
            List<Long> part = all.subList(from, Math.min(all.size(), from + 500));
            String marks = String.join(",", java.util.Collections.nCopies(part.size(), "?"));
            try (PreparedStatement ps = conn.prepareStatement("SELECT id, file_id FROM chunks WHERE id IN (" + marks + ")")) {
                for (int i = 0; i < part.size(); i++) ps.setLong(i + 1, part.get(i));
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) out.put(rs.getLong(1), rs.getLong(2));
                }
            }
        }
        return out;
    }

    /** Returns the chunk with the given id, or null if not found. */
    public Entry findById(long id) throws SQLException {
        String sql = "SELECT id, file_id, start_byte, end_byte, start_line, end_line, partial"
                   + " FROM chunks WHERE id = ?";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, id);
            List<Entry> rows = collectRows(ps);
            return rows.isEmpty() ? null : rows.get(0);
        }
    }

    /** Returns all chunks for the given node id, ordered by start_byte. */
    public List<Entry> listByNode(long nodeId) throws SQLException {
        String sql = "SELECT id, file_id, start_byte, end_byte, start_line, end_line, partial"
                   + " FROM chunks WHERE file_id = ? ORDER BY start_byte";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, nodeId);
            return collectRows(ps);
        }
    }

    /**
     * Outcome of {@link #replaceForNode}: the chunk row ids the file now owns (in chunk order)
     * and the ids that were dropped because the new chunking needs fewer rows. The dropped ids
     * are exactly the Meilisearch documents that are now orphaned.
     */
    public record ReplaceResult(List<Long> currentIds, List<Long> droppedIds) {}

    /**
     * Re-chunks a file in place, reusing existing chunk row ids instead of deleting and
     * re-inserting them.
     *
     * <p>The first {@code min(old, new)} rows are UPDATEd to the new offsets, extra chunks are
     * INSERTed, and surplus rows are DELETEd. Chunk ids therefore survive an edit, which matters
     * twice over: the Meilisearch document id is the chunk id, so a re-push overwrites the same
     * documents instead of requiring a delete-then-add cycle for the whole file; and ids an agent
     * is holding from an earlier {@code search} stay resolvable in {@code read_file_lines}.
     *
     * @return the current chunk ids in chunk order, plus the ids that no longer exist
     */
    public ReplaceResult replaceForNode(long nodeId, List<Chunker.Chunk> pieces) throws SQLException {
        List<Entry> existing = listByNode(nodeId);
        List<Long> currentIds = new ArrayList<>(pieces.size());
        int reused = Math.min(existing.size(), pieces.size());

        if (reused > 0) {
            String sql = "UPDATE chunks SET start_byte = ?, end_byte = ?, start_line = ?,"
                       + " end_line = ?, partial = ? WHERE id = ?";
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                for (int i = 0; i < reused; i++) {
                    Chunker.Chunk c = pieces.get(i);
                    long id = existing.get(i).id();
                    ps.setLong(1, c.startByte());
                    ps.setLong(2, c.endByte());
                    ps.setInt(3, c.startLine());
                    ps.setInt(4, c.endLine());
                    ps.setInt(5, c.partial() ? 1 : 0);
                    ps.setLong(6, id);
                    ps.addBatch();
                    currentIds.add(id);
                }
                ps.executeBatch();
            }
        }

        for (int i = reused; i < pieces.size(); i++) {
            Chunker.Chunk c = pieces.get(i);
            currentIds.add(add(nodeId, c.startByte(), c.endByte(),
                               c.startLine(), c.endLine(), c.partial()).id());
        }

        List<Long> dropped = new ArrayList<>();
        for (int i = pieces.size(); i < existing.size(); i++) dropped.add(existing.get(i).id());
        if (!dropped.isEmpty()) {
            StringBuilder sql = new StringBuilder("DELETE FROM chunks WHERE id IN (");
            for (int i = 0; i < dropped.size(); i++) sql.append(i > 0 ? ",?" : "?");
            try (PreparedStatement ps = conn.prepareStatement(sql.append(')').toString())) {
                for (int i = 0; i < dropped.size(); i++) ps.setLong(i + 1, dropped.get(i));
                ps.executeUpdate();
            }
        }
        return new ReplaceResult(currentIds, dropped);
    }

    /**
     * Removes all chunks whose owning file node has the given path.
     * No-op if the path is unknown.
     */
    public void removeByPath(String path) throws SQLException {
        String sql = "DELETE FROM chunks WHERE file_id IN"
                   + " (SELECT id FROM nodes WHERE path = ?)";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, path);
            ps.executeUpdate();
        }
    }

    /**
     * Removes all chunks belonging to any file node of the given project.
     * Used by {@code remove_source} to drop a whole corpus in one statement.
     */
    public void deleteByProject(long projectId) throws SQLException {
        String sql = "DELETE FROM chunks WHERE file_id IN"
                   + " (SELECT id FROM nodes WHERE project_id = ?)";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, projectId);
            ps.executeUpdate();
        }
    }

    /**
     * Returns ReindexRows for all chunks of the node with the given project-prefixed path.
     * Returns an empty list if the path is unknown or has no chunks.
     */
    public List<ReindexRow> listForReindexByPath(String nodePath) throws SQLException {
        String sql = "SELECT c.id, c.start_byte, c.end_byte, c.start_line, c.end_line, c.partial,"
                   + "       n.path, n.size_bytes, n.mtime, n.version,"
                   + "       MAX(c.end_line) OVER (PARTITION BY n.id) AS line_count,"
                   + "       p.name AS source, p.path AS project_path,"
                   + "       t.name AS type_name"
                   + " FROM chunks c"
                   + " JOIN nodes n ON n.id = c.file_id"
                   + " JOIN projects p ON p.id = n.project_id"
                   + " JOIN node_types t ON t.id = n.type_id"
                   + " WHERE n.path = ?"
                   + " ORDER BY c.start_byte";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, nodePath);
            return collectReindexRows(ps);
        }
    }

    /**
     * Returns all chunk rows enriched with node/project metadata needed to build Meili docs (docs/search_index.md).
     * Pass null for {@code sourceName} to include all sources; otherwise filtered to one project.
     */
    public List<ReindexRow> listForReindex(String sourceName) throws SQLException {
        String sql = "SELECT c.id, c.start_byte, c.end_byte, c.start_line, c.end_line, c.partial,"
                   + "       n.path, n.size_bytes, n.mtime, n.version,"
                   + "       MAX(c.end_line) OVER (PARTITION BY n.id) AS line_count,"
                   + "       p.name AS source, p.path AS project_path,"
                   + "       t.name AS type_name"
                   + " FROM chunks c"
                   + " JOIN nodes n ON n.id = c.file_id"
                   + " JOIN projects p ON p.id = n.project_id"
                   + " JOIN node_types t ON t.id = n.type_id";
        if (sourceName != null) {
            sql += " WHERE p.name = ?";
        }
        sql += " ORDER BY p.name, n.path, c.start_byte";

        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            if (sourceName != null) ps.setString(1, sourceName);
            return collectReindexRows(ps);
        }
    }

    /**
     * Returns distinct project/source names that have at least one chunk row.
     */
    public List<String> listDistinctSources() throws SQLException {
        String sql = "SELECT DISTINCT p.name FROM chunks c"
                   + " JOIN nodes n ON n.id = c.file_id"
                   + " JOIN projects p ON p.id = n.project_id"
                   + " ORDER BY p.name";
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery(sql)) {
            List<String> result = new ArrayList<>();
            while (rs.next()) result.add(rs.getString(1));
            return result;
        }
    }

    /**
     * Returns a map from node id to max end_line for all given file node ids.
     * Nodes with no chunks are absent from the map.
     */
    public java.util.Map<Long, Integer> maxEndLineByNode(java.util.Collection<Long> nodeIds)
            throws SQLException {
        java.util.Map<Long, Integer> result = new java.util.HashMap<>();
        if (nodeIds.isEmpty()) return result;
        String placeholders = nodeIds.stream().map(id -> "?").collect(
                java.util.stream.Collectors.joining(","));
        String sql = "SELECT file_id, MAX(end_line) AS max_line FROM chunks"
                   + " WHERE file_id IN (" + placeholders + ") GROUP BY file_id";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            int idx = 1;
            for (Long id : nodeIds) ps.setLong(idx++, id);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) result.put(rs.getLong("file_id"), rs.getInt("max_line"));
            }
        }
        return result;
    }

    /** Returns the total number of rows in the chunks table. */
    public long count() throws SQLException {
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM chunks")) {
            return rs.next() ? rs.getLong(1) : 0L;
        }
    }

    /**
     * Returns the number of chunk rows belonging to one source. This is the SQLite side of the
     * drift check {@code refresh} runs against the Meilisearch document count for that source.
     */
    public long countBySource(String sourceName) throws SQLException {
        String sql = "SELECT COUNT(*) FROM chunks c"
                   + " JOIN nodes n ON n.id = c.file_id"
                   + " JOIN projects p ON p.id = n.project_id"
                   + " WHERE p.name = ?";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, sourceName);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : 0L;
            }
        }
    }

    // -------------------------------------------------------------------------
    // Private helpers
    // -------------------------------------------------------------------------

    private List<ReindexRow> collectReindexRows(PreparedStatement ps) throws SQLException {
        List<ReindexRow> result = new ArrayList<>();
        try (ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                long sizeRaw = rs.getLong("size_bytes");
                Long sizeBytes = rs.wasNull() ? null : sizeRaw;
                long mtimeRaw = rs.getLong("mtime");
                Long mtime = rs.wasNull() ? null : mtimeRaw;
                long lineCount = rs.getLong("line_count");
                result.add(new ReindexRow(
                    rs.getLong("id"),
                    rs.getLong("start_byte"),
                    rs.getLong("end_byte"),
                    rs.getInt("start_line"),
                    rs.getInt("end_line"),
                    rs.getInt("partial") != 0,
                    rs.getString("path"),
                    sizeBytes,
                    mtime,
                    lineCount,
                    rs.getString("source"),
                    rs.getString("project_path"),
                    rs.getString("type_name"),
                    rs.getString("version")
                ));
            }
        }
        return result;
    }

    private List<Entry> collectRows(PreparedStatement ps) throws SQLException {
        List<Entry> result = new ArrayList<>();
        try (ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                result.add(new Entry(
                    rs.getLong("id"),
                    rs.getLong("file_id"),
                    rs.getLong("start_byte"),
                    rs.getLong("end_byte"),
                    rs.getInt("start_line"),
                    rs.getInt("end_line"),
                    rs.getInt("partial") != 0));
            }
        }
        return result;
    }
}
