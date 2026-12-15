// @file_purpose UidResolver: resolves a UID or plain number of a tool parameter to a node or chunk row, with the wrong-prefix hint and the not-found refresh hint
// @keywords UidResolver resolveFile resolveChunk uid parameter hint wrong prefix auto resolve not found refresh file UID chunk UID read_file_lines
package lynxindex;

import java.sql.Connection;
import java.sql.SQLException;

/**
 * Ticket 2880: the one place that turns the {@code uid} parameter of read_file_lines,
 * read_element, outline and list_folder into rows.
 * <ul>
 * <li>A plain number is read as the kind the tool expects.</li>
 * <li>A {@code C-} UID given to a file tool uses the chunk's file; the result carries a {@code Hint:} line that
 *     the command prints FIRST.</li>
  * <li>Decode errors are {@link Uid.InvalidUidException}; a valid UID without a row is a not-found
 *     {@link UidError} that points at background refresh and a new search.</li>
 * </ul>
 */
public final class UidResolver {

    /** A clear, user-facing resolution error (not found, file UID for a chunk tool). */
    public static final class UidError extends IllegalArgumentException {
        public UidError(String message) { super(message); }
    }

    /** The node a file tool works on; {@code hint} is null unless a chunk UID was auto resolved. */
    public record FileTarget(Nodes.Entry node, String hint) {}

    /** The chunk and its file; the file row is never null. */
    public record ChunkTarget(Chunks.Entry chunk, Nodes.Entry node) {}

    private UidResolver() {}

    /** Error text when neither or both of {@code path} and {@code uid} are given, else null. */
    public static String pathOrUidError(String path, String uid) {
        boolean hasPath = path != null && !path.isBlank();
        boolean hasUid = uid != null && !uid.isBlank();
        if (hasPath == hasUid) {
            return hasPath ? "Give either path or uid, not both." : "Give path (project-prefixed file path) or uid (F-... from " + PN.find_files + " or " + PN.list_folder + ").";
        }
        return null;
    }

    /** Resolves {@code text} (F- UID, C- UID or plain file id) to a node (file or folder). */
    public static FileTarget resolveFile(Connection conn, String text) throws SQLException {
        Uid.Parsed p = Uid.parse(Uid.Kind.FILE, text);
        if (p.kind() == Uid.Kind.FILE) {
            Nodes.Entry n = new Nodes(conn).findById(p.id());
            if (n == null) throw notFound(Uid.Kind.FILE, p.id());
            return new FileTarget(n, null);
        }
        Chunks.Entry c = new Chunks(conn).findById(p.id());
        if (c == null) throw notFound(Uid.Kind.CHUNK, p.id());
        Nodes.Entry n = new Nodes(conn).findById(c.fileId());
        if (n == null) throw notFound(Uid.Kind.CHUNK, p.id());
        return new FileTarget(n, "Hint: " + Uid.format(Uid.Kind.CHUNK, c.id()) + " is a chunk; showing its file "
            + Uid.format(Uid.Kind.FILE, n.id()) + ". Use " + PN.read_file_lines + "(uid=" + Uid.format(Uid.Kind.CHUNK, c.id()) + ") for the chunk with context.");
    }

    /** Resolves {@code text} (C- UID or plain chunk id) to a chunk and its file. */
    public static ChunkTarget resolveChunk(Connection conn, String text) throws SQLException {
        Uid.Parsed p = Uid.parse(Uid.Kind.CHUNK, text);
        if (p.kind() == Uid.Kind.FILE) {
            throw new UidError(Uid.format(Uid.Kind.FILE, p.id()) + " is a file UID, not a chunk UID (C-...).");
        }
        Chunks.Entry c = new Chunks(conn).findById(p.id());
        if (c == null) throw notFound(Uid.Kind.CHUNK, p.id());
        Nodes.Entry n = new Nodes(conn).findById(c.fileId());
        if (n == null) throw notFound(Uid.Kind.CHUNK, p.id());
        return new ChunkTarget(c, n);
    }

    /** Not-found error: ids can change after a background refresh, so search again. */
    static UidError notFound(Uid.Kind kind, long id) {
        String u = Uid.format(kind, id);
        return new UidError("Unknown " + kind.label + " UID " + u + ": no such " + kind.label + " in this index. "
            + "Ids can change after a background refresh (chunks are dropped or moved when a file is re-chunked), "
            + "and a UID is valid only for the database it was printed from. Search again ("
            + (kind == Uid.Kind.CHUNK ? PN.search : PN.find_files + " or " + PN.list_folder) + ") to get a current UID.");
    }
}
