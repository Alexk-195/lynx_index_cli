// @file_purpose CFamilyWalk: walk base shared by the C and C++ extractors (ticket 3350): sibling list flattening with preprocessor branches and extern "C" blocks expanded in place.
// @keywords CFamilyWalk flatten TRANSPARENT preproc_ifdef linkage_specification declaration_list recover ERROR CElementExtractor CppText
package lynxindex.parsing;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** Sibling-list handling the C and C++ walks have in common. */
abstract class CFamilyWalk extends AbstractElementExtractor.Walk {
    /** Nodes whose children stand in their place (preprocessor branches, {@code extern "C"} blocks). */
    private static final Set<String> TRANSPARENT = Set.of("preproc_ifdef", "preproc_if", "preproc_else",
            "preproc_elif", "preproc_elifdef", "linkage_specification", "declaration_list");

    CFamilyWalk(byte[] src, ParseDeadline deadline) {
        super(src, deadline);
    }

    /**
     * The children of a container in source order, with preprocessor branches and {@code extern "C"} blocks
     * expanded in place (their condition is dropped). Other nodes stay as they are: they act as barriers for
     * doc attachment.
     */
    List<TsNode> flatten(List<TsNode> kids) {
        return flatten(kids, false);
    }

    /** {@code recover}: top level, the children of an ERROR node are taken as if they stood in its place. */
    List<TsNode> flatten(List<TsNode> kids, boolean recover) {
        List<TsNode> res = new ArrayList<>();
        for (TsNode n : kids) {
            deadline.check();
            if (recover && n.type().equals("ERROR")) {
                List<TsNode> errKids = n.namedChildren();
                res.addAll(flatten(errKids, true));
                if (errKids.isEmpty()) {
                    res.add(n);
                }
            } else if (TRANSPARENT.contains(n.type())) {
                TsNode skipName = n.childByFieldName("name");
                TsNode skipCond = n.childByFieldName("condition");
                TsNode skipValue = n.childByFieldName("value");
                List<TsNode> inner = new ArrayList<>();
                for (TsNode c : n.namedChildren()) {
                    if (same(c, skipName) || same(c, skipCond) || same(c, skipValue)) {
                        continue;
                    }
                    inner.add(c);
                }
                res.addAll(flatten(inner, recover));
            } else {
                res.add(n);
            }
        }
        return res;
    }
}
