// @file_purpose FolderListing: prints the header and the children tree of a folder or file node for list_folder
// @keywords FolderListing printHeader printChildren MAX_CHILDREN_PER_DIR children tree list_folder bytes skipped ticket 3011
package lynxindex;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Ticket 3011: the listing printer moved out of ListFolderCommand so other read tools can reuse it. */
public final class FolderListing {
    private FolderListing() { }

    /** Max children shown per directory level before truncation. */
    public static final int MAX_CHILDREN_PER_DIR = 200;

    public static void printHeader(ConsoleOutput console, Nodes.Entry node, Projects.Entry project) {
        String typeLabel = node.typeId() == Nodes.TYPE_DIR ? "dir" : "file";
        console.println(node.path() + "  [" + typeLabel + "]  " + Uid.format(Uid.Kind.FILE, node.id())
            + "  source: " + project.name());
    }

    public static void printChildren(ConsoleOutput console, Nodes nodes, Chunks chunks,
                                      Nodes.Entry parent, int maxDepth, int currentDepth)
            throws SQLException {
        if (currentDepth >= maxDepth) return;

        List<Nodes.Entry> children = nodes.listChildren(parent.id());
        if (children.isEmpty()) {
            if (currentDepth == 0) console.printInfo("(empty — no children)");
            return;
        }

        int total = children.size();
        boolean truncated = total > MAX_CHILDREN_PER_DIR;
        List<Nodes.Entry> visible = truncated ? children.subList(0, MAX_CHILDREN_PER_DIR) : children;

        // Batch-fetch line counts for file children in the visible set
        List<Long> fileIds = new ArrayList<>();
        for (Nodes.Entry child : visible) {
            if (child.typeId() != Nodes.TYPE_DIR) fileIds.add(child.id());
        }
        Map<Long, Integer> linesByNode = chunks.maxEndLineByNode(fileIds);

        String indent = "  ".repeat(currentDepth + 1);
        for (Nodes.Entry child : visible) {
            String typeLabel = child.typeId() == Nodes.TYPE_DIR ? "dir" : "file";
            StringBuilder sb = new StringBuilder(indent).append(child.path())
                    .append("  [").append(typeLabel).append("]  ").append(Uid.format(Uid.Kind.FILE, child.id()));
            if (child.typeId() != Nodes.TYPE_DIR) {
                if (child.sizeBytes() != null) sb.append("  ").append(child.sizeBytes()).append(" bytes");
                Integer lines = linesByNode.get(child.id());
                if (lines != null) sb.append("  ").append(lines).append(" lines");
            }
            if (child.stateId() == Nodes.STATE_SKIPPED) {
                sb.append("  [skipped: ").append(nodes.skipReason(child.id())).append(']');
            }
            console.println(sb.toString());
            if (child.typeId() == Nodes.TYPE_DIR) {
                printChildren(console, nodes, chunks, child, maxDepth, currentDepth + 1);
            }
        }
        if (truncated) {
            console.println(indent + "(" + (total - MAX_CHILDREN_PER_DIR)
                    + " more — use " + PN.list_folder + " <path> to list)");
        }
    }
}
