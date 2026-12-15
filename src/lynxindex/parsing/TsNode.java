// @file_purpose Tree-sitter node view: type, named children, byte range and 1-based inclusive line range.
// @keywords TsNode ts_node_type ts_tree_cursor_new ts_tree_cursor_goto_next_sibling ts_node_child_by_field_name childByFieldName ts_node_has_error startLine endLine startByte endByte ts_node_start_point
package lynxindex.parsing;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.SegmentAllocator;
import java.lang.foreign.ValueLayout;
import java.util.ArrayList;
import java.util.List;

/** A node of a {@link TsTree}; valid only while that tree is open. The 32-byte TSNode is passed by value. */
public final class TsNode {
    private final TsTree tree;
    private final MemorySegment node;

    TsNode(TsTree tree, MemorySegment node) {
        this.tree = tree;
        this.node = node;
    }

    /** Grammar node type, e.g. {@code class_declaration}. */
    public String type() {
        try {
            MemorySegment s = (MemorySegment) tree.ts.nodeType.invokeExact(node);
            return s.reinterpret(Long.MAX_VALUE).getString(0);
        } catch (Throwable e) {
            throw new TreeSitterException("ts_node_type failed", e);
        }
    }

    /** UTF-8 byte offset of the node start. */
    public int startByte() {
        try {
            return (int) tree.ts.nodeStartByte.invokeExact(node);
        } catch (Throwable e) {
            throw new TreeSitterException("ts_node_start_byte failed", e);
        }
    }

    /** UTF-8 byte offset just after the node end. */
    public int endByte() {
        try {
            return (int) tree.ts.nodeEndByte.invokeExact(node);
        } catch (Throwable e) {
            throw new TreeSitterException("ts_node_end_byte failed", e);
        }
    }

    /** 1-based line of the first character. */
    public int startLine() {
        return point(true)[0] + 1;
    }

    /**
     * 1-based inclusive line of the last character. Tree-sitter's end point is exclusive, so a node
     * that ends right after a newline (end column 0) ends on the previous line.
     */
    public int endLine() {
        int[] s = point(true);
        int[] e = point(false);
        return (e[1] == 0 && e[0] > s[0]) ? e[0] : e[0] + 1;
    }

    /** True if this node or a descendant is a syntax error or missing token. */
    public boolean hasError() {
        try {
            return (boolean) tree.ts.nodeHasError.invokeExact(node);
        } catch (Throwable e) {
            throw new TreeSitterException("ts_node_has_error failed", e);
        }
    }

    /**
     * The named children (comments are named nodes in Tree-sitter grammars). Walks the children once with a tree
     * cursor, so the cost is linear in the child count ({@code ts_node_named_child(i)} restarts at the first child
     * on every call and is quadratic). The cursor lives in a confined arena and is deleted before returning.
     */
    public List<TsNode> namedChildren() {
        try (java.lang.foreign.Arena tmp = java.lang.foreign.Arena.ofConfined()) {
            List<TsNode> out = new ArrayList<>();
            MemorySegment cursor = (MemorySegment) tree.ts.cursorNew.invokeExact((SegmentAllocator) tmp, node);
            try {
                if (!(boolean) tree.ts.cursorGotoFirstChild.invokeExact(cursor)) {
                    return out;
                }
                do {
                    MemorySegment c = (MemorySegment) tree.ts.cursorCurrentNode.invokeExact(
                            (SegmentAllocator) tree.arena, cursor);
                    if ((boolean) tree.ts.nodeIsNamed.invokeExact(c)) {
                        out.add(new TsNode(tree, c));
                    }
                } while ((boolean) tree.ts.cursorGotoNextSibling.invokeExact(cursor));
                return out;
            } finally {
                tree.ts.cursorDelete.invokeExact(cursor);
            }
        } catch (Throwable e) {
            throw new TreeSitterException("ts_tree_cursor_* failed", e);
        }
    }

    /** The child stored under a grammar field name (e.g. {@code name}, {@code body}), or {@code null} if absent. */
    public TsNode childByFieldName(String field) {
        try (java.lang.foreign.Arena tmp = java.lang.foreign.Arena.ofConfined()) {
            byte[] b = field.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            MemorySegment name = tmp.allocate(Math.max(1, b.length));
            MemorySegment.copy(b, 0, name, ValueLayout.JAVA_BYTE, 0, b.length);
            MemorySegment child = (MemorySegment) tree.ts.nodeChildByFieldName.invokeExact(
                    (SegmentAllocator) tree.arena, node, name, b.length);
            if ((boolean) tree.ts.nodeIsNull.invokeExact(child)) {
                return null;
            }
            return new TsNode(tree, child);
        } catch (Throwable e) {
            throw new TreeSitterException("ts_node_child_by_field_name failed", e);
        }
    }

    /** Returns {row, column}, both 0-based, of the start or end point. */
    private int[] point(boolean start) {
        try {
            MemorySegment p = (MemorySegment) (start ? tree.ts.nodeStartPoint : tree.ts.nodeEndPoint)
                    .invokeExact((SegmentAllocator) tree.arena, node);
            return new int[] {p.get(ValueLayout.JAVA_INT, 0), p.get(ValueLayout.JAVA_INT, 4)};
        } catch (Throwable e) {
            throw new TreeSitterException("ts_node_*_point failed", e);
        }
    }

    @Override
    public String toString() {
        return type() + "[" + startLine() + "-" + endLine() + "]";
    }
}
