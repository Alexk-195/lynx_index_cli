// @file_purpose Doc comment attachment of the C++ extractor: picks the doc comment among the comments before a declaration (block docs, triple-slash and bang runs, plain block directly before) and strips its markers.
// @keywords CppDocComments docFor kindOf lineDocText docText Doc CommentKind BLOCK_DOC LINE_DOC TRAILING_MARK
package lynxindex.parsing;

import java.util.ArrayList;
import java.util.List;

/** Doc comment rules of {@link CppElementExtractor} (see there); a layer of the extraction walk. */
abstract class CppDocComments extends CFamilyWalk {
    CppDocComments(byte[] src, ParseDeadline deadline) {
        super(src, deadline);
    }

    private enum CommentKind { BLOCK_DOC, LINE_DOC, PLAIN_BLOCK, OTHER, TRAILING_MARK }

    static CommentKind kindOf(String s) {
        if (s.startsWith("/**<") || s.startsWith("/*!<") || s.startsWith("///<") || s.startsWith("//!<")) {
            return CommentKind.TRAILING_MARK;
        }
        if ((s.startsWith("/**") && !s.startsWith("/**/")) || s.startsWith("/*!")) {
            return CommentKind.BLOCK_DOC;
        }
        if ((s.startsWith("///") && !s.startsWith("////")) || s.startsWith("//!")) {
            return CommentKind.LINE_DOC;
        }
        return s.startsWith("/*") ? CommentKind.PLAIN_BLOCK : CommentKind.OTHER;
    }

    Doc docFor(List<TsNode> items, int i) {
        int j = i - 1;
        while (j >= 0 && items.get(j).type().equals("comment")) {
            j--;
        }
        TsNode prev = j >= 0 ? items.get(j) : null;
        int declStart = items.get(i).startLine();
        List<TsNode> cands = new ArrayList<>();
        List<CommentKind> kinds = new ArrayList<>();
        for (int k = j + 1; k < i; k++) {
            TsNode c = items.get(k);
            boolean trailing = prev != null && c.startLine() <= prev.endLine();
            CommentKind kind = kindOf(text(c));
            if (!trailing && kind != CommentKind.TRAILING_MARK) {
                cands.add(c);
                kinds.add(kind);
            }
        }
        int k = cands.size() - 1;
        while (k >= 0) {
            CommentKind kind = kinds.get(k);
            if (kind == CommentKind.BLOCK_DOC) {
                return new Doc(docText(text(cands.get(k))), cands.get(k).startLine(), cands.get(k).endLine());
            }
            if (kind == CommentKind.LINE_DOC) {
                int first = k;
                while (first > 0 && kinds.get(first - 1) == CommentKind.LINE_DOC
                        && cands.get(first - 1).endLine() + 1 >= cands.get(first).startLine()) {
                    first--;
                }
                if (cands.get(k).endLine() >= declStart - 1 && k == cands.size() - 1) {
                    StringBuilder sb = new StringBuilder();
                    for (int m = first; m <= k; m++) {
                        if (m > first) {
                            sb.append('\n');
                        }
                        sb.append(lineDocText(text(cands.get(m))));
                    }
                    return new Doc(sb.toString().strip(), cands.get(first).startLine(), cands.get(k).endLine());
                }
                k = first - 1; // a run that is not adjacent does not count, earlier block docs still can
                continue;
            }
            k--;
        }
        if (!cands.isEmpty()) {
            TsNode last = cands.get(cands.size() - 1);
            if (kinds.get(cands.size() - 1) == CommentKind.PLAIN_BLOCK && last.endLine() >= declStart - 1) {
                return new Doc(docText(text(last)), last.startLine(), last.endLine());
            }
        }
        return null;
    }

    /** One {@code ///} or {@code //!} line without its marker and one following space. */
    static String lineDocText(String comment) {
        String s = comment.substring(3);
        return (s.startsWith(" ") ? s.substring(1) : s).stripTrailing();
    }

    /** Block comment text without the markers and the leading star of each line. */
    static String docText(String comment) {
        String body = comment.startsWith("/**") || comment.startsWith("/*!") ? comment.substring(3)
                : comment.substring(2);
        if (body.endsWith("*/")) {
            body = body.substring(0, body.length() - 2);
        }
        String[] lines = body.split("\\R", -1);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < lines.length; i++) {
            String l = lines[i];
            String stripped = l.replaceFirst("^\\s*\\*+ ?", "");
            if (i > 0 || !stripped.equals(l)) {
                l = stripped.equals(l) ? l.stripLeading() : stripped;
            } else {
                l = l.stripLeading();
            }
            if (i > 0) {
                sb.append('\n');
            }
            sb.append(l.stripTrailing());
        }
        return sb.toString().strip();
    }
}
