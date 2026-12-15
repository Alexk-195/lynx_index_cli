// @file_purpose Tree-sitter syntax tree handle (AutoCloseable) owning the native tree and the arena of its node structs.
// @keywords TsTree ts_tree_delete ts_tree_root_node confined Arena node lifetime
package lynxindex.parsing;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;

/**
 * A parsed tree. Every {@link TsNode} obtained from it is only valid until {@link #close()},
 * which frees the native tree and the node structs allocated in this tree's confined arena.
 * Use from the creating thread only.
 */
public final class TsTree implements AutoCloseable {
    final TreeSitter ts;
    final Arena arena = Arena.ofConfined();
    private MemorySegment tree;

    TsTree(TreeSitter ts, MemorySegment tree) {
        this.ts = ts;
        this.tree = tree;
        TreeSitter.opened();
    }

    /** The root node (for Java: {@code program}). */
    public TsNode root() {
        if (tree == null) {
            throw new IllegalStateException("tree is closed");
        }
        try {
            return new TsNode(this, (MemorySegment) ts.treeRootNode.invokeExact((java.lang.foreign.SegmentAllocator) arena, tree));
        } catch (Throwable e) {
            throw new TreeSitterException("ts_tree_root_node failed", e);
        }
    }

    @Override
    public void close() {
        if (tree != null) {
            try {
                ts.treeDelete.invokeExact(tree);
            } catch (Throwable e) {
                throw new TreeSitterException("ts_tree_delete failed", e);
            } finally {
                tree = null;
                arena.close();
                TreeSitter.closed();
            }
        }
    }
}
