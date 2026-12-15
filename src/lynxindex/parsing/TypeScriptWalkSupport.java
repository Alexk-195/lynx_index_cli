// @file_purpose Shared helpers of the TypeScript and JavaScript walk: text access, names, doc comments with decorators, ERROR flattening, parameter and return type rendering; base class of the walk state in TypeScriptElementExtractor.
// @keywords TypeScriptWalkSupport Doc Head blockText flatten annotation nameOf params jsParams returnType typeText decorator doc comment
package lynxindex.parsing;

import java.util.ArrayList;
import java.util.List;

/**
 * The read-only helpers of one walk over a TypeScript or JavaScript tree (ticket 2530): text of nodes, names, doc
 * comments, ERROR recovery and the rendering of parameters and return types. The rules are written in
 * {@link TypeScriptElementExtractor}, whose private {@code Run} extends this class and adds the element list and the
 * statement, class, interface and enum walk. {@code js = true} is the JavaScript mode (see there).
 */
abstract class TypeScriptWalkSupport extends AbstractElementExtractor.Walk {
    final boolean js;

    TypeScriptWalkSupport(byte[] src, ParseDeadline deadline, boolean js) {
        super(src, deadline);
        this.js = js;
    }

    // ===== text helpers =====

    static String typeText(String s) {
        return s.replaceAll("\\s+", " ").trim().replace("( ", "(").replace(" )", ")");
    }

    /** An annotation node ({@code : T}) without its colon, or a bare type, whitespace collapsed. */
    String annotation(TsNode n) {
        String s = text(n).trim();
        if (s.startsWith(":")) {
            s = s.substring(1);
        }
        return typeText(s);
    }

    /** The name of a declaration or member as it is part of a qualified name. */
    String nameOf(TsNode name) {
        if (name == null) {
            return null;
        }
        String s = text(name);
        switch (name.type()) {
            case "string" -> {
                return s.length() >= 2 ? s.substring(1, s.length() - 1) : s;
            }
            case "nested_identifier", "member_expression" -> {
                return s.replaceAll("\\s+", "");
            }
            default -> {
                return typeText(s);
            }
        }
    }

    static String join(String scope, String name) {
        return scope.isEmpty() ? name : scope + "." + name;
    }

    /** The children of a list; the children of an ERROR node stand in its place. */
    List<TsNode> flatten(List<TsNode> kids) {
        List<TsNode> res = new ArrayList<>();
        for (TsNode n : kids) {
            deadline.check();
            if (n.type().equals("ERROR")) {
                List<TsNode> errKids = n.namedChildren();
                res.addAll(flatten(errKids));
                if (errKids.isEmpty()) {
                    res.add(n);
                }
            } else {
                res.add(n);
            }
        }
        return res;
    }

    // ===== doc comments and decorators =====

    /** Start line of the declaration (first decorator above it included) and its doc. */
    record Head(int startLine, Doc doc) {}

    static boolean isDoc(String s) {
        return s.startsWith("/**") && !s.startsWith("/***") && !s.startsWith("/**/");
    }

    /** True when comment {@code k} starts on the line where the previous non-comment item ends. */
    boolean trailing(List<TsNode> items, int k) {
        int j = k - 1;
        while (j >= 0 && items.get(j).type().equals("comment")) {
            j--;
        }
        return j >= 0 && items.get(k).startLine() <= items.get(j).endLine();
    }

    Head head(List<TsNode> items, int i) {
        int start = items.get(i).startLine();
        int first = i;
        for (int j = i - 1; j >= 0; j--) {
            deadline.check();
            TsNode c = items.get(j);
            if (c.type().equals("decorator")) {
                first = j;
                start = Math.min(start, c.startLine());
            } else if (!c.type().equals("comment")) {
                break;
            }
        }
        int k = first - 1;
        if (k >= 0 && items.get(k).type().equals("comment") && !trailing(items, k)) {
            TsNode c = items.get(k);
            String s = text(c);
            if (isDoc(s)) {
                return new Head(start, new Doc(blockText(s), c.startLine(), c.endLine()));
            }
        }
        return new Head(start, null);
    }

    static String blockText(String comment) {
        String body = comment.substring(3);
        if (body.endsWith("*/")) {
            body = body.substring(0, body.length() - 2);
        }
        String[] ls = body.split("\\R", -1);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < ls.length; i++) {
            String l = ls[i];
            if (i > 0) {
                l = l.stripLeading();
                if (l.startsWith("*")) {
                    l = l.substring(1);
                    if (l.startsWith(" ")) {
                        l = l.substring(1);
                    }
                }
                sb.append('\n');
            } else if (l.startsWith(" ")) {
                l = l.substring(1);
            }
            sb.append(l.stripTrailing());
        }
        return sb.toString().strip();
    }

    // ===== callables =====

    /** JavaScript parameter names (see {@link JavaScriptElementExtractor}); the grammar has no types. */
    String jsParams(TsNode fn) {
        TsNode single = fn.childByFieldName("parameter");
        TsNode list = fn.childByFieldName("parameters");
        if (list == null) {
            return single == null ? "" : jsParam(single);
        }
        List<String> ps = new ArrayList<>();
        for (TsNode p : list.namedChildren()) {
            deadline.check();
            if (!p.type().equals("comment")) {
                ps.add(jsParam(p));
            }
        }
        return String.join(", ", ps);
    }

    String jsParam(TsNode p) {
        switch (p.type()) {
            case "assignment_pattern" -> {
                TsNode left = p.childByFieldName("left");
                return left == null ? "" : jsParam(left);
            }
            case "rest_pattern" -> {
                List<TsNode> k = p.namedChildren();
                return "..." + (k.isEmpty() ? "" : jsParam(k.get(0)));
            }
            case "object_pattern" -> {
                return "{...}";
            }
            case "array_pattern" -> {
                return "[...]";
            }
            default -> {
                return typeText(text(p));
            }
        }
    }

    /** The annotated return type, or null without annotation. */
    String returnType(TsNode fn) {
        if (js) {
            return null;
        }
        TsNode r = fn.childByFieldName("return_type");
        return r == null ? null : annotation(r);
    }

    /** Parameter types as written (see class comment). */
    String params(TsNode fn) {
        if (js) {
            return jsParams(fn);
        }
        TsNode list = fn.childByFieldName("parameters");
        if (list == null) {
            return fn.childByFieldName("parameter") != null ? "any" : "";
        }
        List<String> ps = new ArrayList<>();
        for (TsNode p : list.namedChildren()) {
            deadline.check();
            if (!p.type().equals("required_parameter") && !p.type().equals("optional_parameter")) {
                continue;
            }
            TsNode pattern = p.childByFieldName("pattern");
            if (pattern == null && text(p).matches("(?s)this\\s*[:?].*")) {
                continue; // the this pseudo-parameter
            }
            if (pattern != null && pattern.type().equals("this")) {
                continue;
            }
            TsNode type = p.childByFieldName("type");
            String t = type == null ? "any" : annotation(type);
            boolean rest = pattern != null && pattern.type().equals("rest_pattern");
            ps.add((rest ? "..." : "") + t + (p.type().equals("optional_parameter") ? "?" : ""));
        }
        return String.join(", ", ps);
    }
}
