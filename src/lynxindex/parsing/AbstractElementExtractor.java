// @file_purpose AbstractElementExtractor: common base of the Tree-sitter element extractors (ticket 3350): the shared ExtractionException, the Walk state (source bytes, ParseDeadline, element list, text access, element creation, uniqueness check) and the Doc record.
// @keywords AbstractElementExtractor ExtractionException Walk Doc checkUnique add text collapse same isBlank ParseDeadline deadline check element list
package lynxindex.parsing;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Base of the per-language element extractors ({@code JavaElementExtractor}, {@code PythonElementExtractor} and so
 * on, ticket 3350). It carries what every language does the same way, so an extractor keeps only its node-kind
 * mapping and its naming rules:
 * <ul>
 * <li>{@link ExtractionException}: one exception type for "cannot be parsed" and "elements not unique". The
 * extractors inherit it, so {@code JavaElementExtractor.ExtractionException} and the like stay valid names.</li>
 * <li>{@link Walk}: the state of one walk over a tree. It holds the source bytes, the {@link ParseDeadline} (the
 * walk calls {@code deadline.check()} once per loop iteration; the native parse has its own check), the result
 * list, node text access, element creation ({@code add}) and the uniqueness check on (kind, name, start line).</li>
 * </ul>
 * A time budget is therefore enforced on one path: {@link ParseDeadline} (parse, extractor checkpoints) and the
 * limits of {@link ElementLimits} that create it.
 */
public abstract class AbstractElementExtractor {
    AbstractElementExtractor() {}

    /** Thrown when a file cannot be parsed or its elements are not unique. */
    public static final class ExtractionException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        public ExtractionException(String message) {
            super(message);
        }
    }

    /** True when the bytes hold nothing but whitespace (such a file may legitimately have no element). */
    static boolean isBlank(byte[] source) {
        return new String(source, StandardCharsets.UTF_8).isBlank();
    }

    /** The state of one walk over a tree: source, deadline, result list; common text and element helpers. */
    abstract static class Walk {
        final byte[] src;
        final ParseDeadline deadline;
        final List<Element> out = new ArrayList<>();

        Walk(byte[] src, ParseDeadline deadline) {
            this.src = src;
            this.deadline = deadline;
        }

        /** The doc comment attached to an element: text without markers and its first and last line. */
        record Doc(String text, int start, int end) {}

        // ===== text helpers =====

        String text(TsNode n) {
            return text(n.startByte(), n.endByte());
        }

        String text(int from, int to) {
            return new String(src, from, Math.max(0, to - from), StandardCharsets.UTF_8);
        }

        static String collapse(String s) {
            return s.replaceAll("\\s+", " ").trim();
        }

        /** Same node: equal byte range and type. */
        static boolean same(TsNode a, TsNode b) {
            return b != null && a.startByte() == b.startByte() && a.endByte() == b.endByte()
                    && a.type().equals(b.type());
        }

        // ===== elements =====

        /** Appends an element spanning the lines of {@code node}; returns its index. {@code parent < 0} = none. */
        int add(String kind, String qname, String ret, TsNode node, Doc doc, int parent) {
            return add(kind, qname, ret, node.startLine(), node.endLine(), doc, parent);
        }

        /** Appends an element with explicit lines; returns its index. {@code parent < 0} = none. */
        int add(String kind, String qname, String ret, int startLine, int endLine, Doc doc, int parent) {
            out.add(new Element(kind, qname, ret, startLine, endLine,
                    doc == null ? null : doc.text(), doc == null ? null : doc.start(), doc == null ? null : doc.end(),
                    parent < 0 ? null : parent));
            return out.size() - 1;
        }

        /** @throws ExtractionException if two elements share (kind, name, start line) */
        void checkUnique() {
            Set<String> seen = new HashSet<>();
            for (Element e : out) {
                if (!seen.add(e.kind() + "\u0000" + e.qualifiedName() + "\u0000" + e.startLine())) {
                    throw new ExtractionException("Duplicate element " + e.kind() + " " + e.qualifiedName()
                            + " at line " + e.startLine());
                }
            }
        }
    }
}
