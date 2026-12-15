// @file_purpose ReadTarget: the one resolution of the path/uid parameters of the read commands to node, chunk, project and disk path, with the shared error texts
// @keywords ReadTarget Resolved Want resolve diskPath UidError hint skipped not-indexed read_file_lines ticket 3011
package lynxindex;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;

/**
 * Ticket 3011: the shared front half of read_file_lines, outline, read_element and list_folder.
 * Order: path-or-uid check, UID resolution, path lookup, then (FILE only) folder / not-found and skipped errors,
 * then the project lookup. User-facing failures are {@link UidResolver.UidError}.
 */
public final class ReadTarget {
    private ReadTarget() { }

    /** What the caller needs: a readable FILE, a CHUNK with its file, or just a NODE (file or folder; null when a path is unknown). */
    public enum Want { FILE, CHUNK, NODE }

    /** The resolved target; {@code chunk} only for {@link Want#CHUNK}; {@code hint} is null unless a UID was auto resolved. */
    public record Resolved(Nodes.Entry node, Chunks.Entry chunk, Projects.Entry project, String hint) {
        /** On-disk location of the node's file. */
        public Path diskPath() { return NodeItemIterator.resolveDiskPath(project, node.path()); }
    }

    /** Error for a file that is known by name only (state skipped). */
    public static UidResolver.UidError skippedError(Nodes nodes, Nodes.Entry node) throws SQLException {
        return new UidResolver.UidError("file not indexed: " + nodes.skipReason(node.id()) + " (" + node.path()
            + " is known by name only; its content is not indexed or readable through this tool)");
    }

    /** Resolves {@code path} or {@code uid} (exactly one for FILE and NODE; the uid for CHUNK). */
    public static Resolved resolve(Connection conn, String path, String uid, Want want) throws SQLException {
        boolean hasUid = uid != null && !uid.isBlank();
        Nodes nodes = new Nodes(conn);
        Nodes.Entry node;
        Chunks.Entry chunk = null;
        String hint = null;
        if (want == Want.CHUNK) {
            UidResolver.ChunkTarget t = UidResolver.resolveChunk(conn, uid);
            node = t.node();
            chunk = t.chunk();
        } else {
            String argErr = UidResolver.pathOrUidError(path, uid);
            if (argErr != null) throw new UidResolver.UidError(argErr);
            if (hasUid) {
                UidResolver.FileTarget t = UidResolver.resolveFile(conn, uid);
                node = t.node();
                hint = t.hint();
            } else {
                node = nodes.findByPath(path);
            }
            if (want == Want.FILE) {
                String shown = node != null ? node.path() : path;
                if (node == null || node.typeId() == Nodes.TYPE_DIR) {
                    throw new UidResolver.UidError("Unknown or not-indexed path: " + shown);
                }
                if (node.stateId() == Nodes.STATE_SKIPPED) throw skippedError(nodes, node);
            }
        }
        Projects.Entry project = null;
        if (node != null) {
            project = new Projects(conn).findById(node.projectId());
            if (project == null) {
                throw new UidResolver.UidError("Project row " + node.projectId() + " of " + node.path()
                    + " is missing from the index; run " + PN.refresh + " and search again.");
            }
        }
        return new Resolved(node, chunk, project, hint);
    }
}
