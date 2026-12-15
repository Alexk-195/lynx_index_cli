// @file_purpose Pure Java element extractor: Java source bytes in, list of Element out (package, types, enum values, constructors, methods, fields) via Tree-sitter, no database.
// @keywords JavaElementExtractor PARSER_VERSION ExtractionException extract anonymous-class local-class compact-constructor varargs ERROR doc-comment
package lynxindex.parsing;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Set;

/**
 * Extracts the structural elements of one Java file. Pure function of the bytes: no database, no files.
 *
 * <p>Rules (ticket 2391):
 * <ul>
 * <li>Kinds: {@code ns} package, {@code cls} class/record/anonymous/local class, {@code ifc} interface and annotation
 * type, {@code enm}, {@code ev} enum value, {@code ctor}, {@code mth}, {@code fld} (one per declarator).</li>
 * <li>Qualified name: package plus type nesting; callables append {@code (type, type)} as written, varargs
 * {@code String...}. Whitespace inside a type is collapsed to one space.</li>
 * <li>Return type: source text, {@code void}; a constructor returns the qualified name of its class; null otherwise.</li>
 * <li>Anonymous classes: {@code <enclosing type>$<n>} in source order (pre-order by start position) per enclosing
 * type; local classes: {@code <enclosing method qualified name>.<Name>}. Lambdas are not elements.</li>
 * <li>Doc comment: the nearest {@code /** ... *}{@code /} comment among the comments directly preceding the declaration;
 * line comments and plain block comments do not count but may sit in between.</li>
 * <li>Line range: the declaration from its first annotation or modifier; the doc has its own range.</li>
 * <li>Nodes of type {@code ERROR} are skipped with everything inside; a file with nothing recognisable throws.</li>
 * </ul>
 *
 * <p>The parser name is {@code java@<PARSER_VERSION>}. This constant is the single source of truth
 * ({@link ParserRegistry} reads it): ANY change to the rules above or to the Java grammar build bumps it, in the same
 * commit, so that stored elements are reparsed.
 */
public final class JavaElementExtractor extends AbstractElementExtractor {
    private JavaElementExtractor() {}

    /** The {@code <n>} of the parser name {@code java@<n>}. Bump on every rule or grammar change. */
    public static final int PARSER_VERSION = 1;

    /** Extracts the elements of a Java file given as UTF-8 bytes. */
    public static List<Element> extract(byte[] source) {
        return extract(source, ParseDeadline.NONE);
    }

    /**
     * Like {@link #extract(byte[])} under a {@link ParseDeadline} (ticket 2453): the native parse and the walk
     * over the tree stop with {@link ParseDeadline.ParseTimeoutException} once it has expired.
     */
    public static List<Element> extract(byte[] source, ParseDeadline deadline) {
        try (TsParser parser = TsParser.forJava()) {
            return extract(parser, source, deadline);
        }
    }

    /**
     * Like {@link #extract(byte[])} with a caller-owned Java parser (see {@link TsParser#forJava()}), so a
     * batch can reuse it.
     *
     * @throws ExtractionException if the file cannot be parsed at all or two elements share (kind, name, start line)
     */
    public static List<Element> extract(TsParser parser, byte[] source) {
        return extract(parser, source, ParseDeadline.NONE);
    }

    /** Like {@link #extract(TsParser, byte[])} under a {@link ParseDeadline}. */
    public static List<Element> extract(TsParser parser, byte[] source, ParseDeadline deadline) {
        try (TsTree tree = parser.parse(source, deadline)) {
            TsNode root = tree.root();
            Run run = new Run(source, deadline);
            if (root.type().equals("ERROR")) {
                throw new ExtractionException("Java file cannot be parsed: syntax error covers the whole file");
            }
            run.program(root);
            if (run.out.isEmpty() && root.hasError() && !isBlank(source)) {
                throw new ExtractionException("Java file cannot be parsed: no declaration recognised");
            }
            run.checkUnique();
            return List.copyOf(run.out);
        }
    }

    private static final Set<String> TYPE_NODES = Set.of("class_declaration", "interface_declaration",
            "enum_declaration", "record_declaration", "annotation_type_declaration");

    /** A type being filled: its qualified name, element index, anonymous counter and record components. */
    private static final class Scope {
        final String qname;
        final int index;
        int anon;
        String recordParams = "";

        Scope(String qname, int index) {
            this.qname = qname;
            this.index = index;
        }
    }

    /** Where nested classes found inside a body attach: enclosing type, parent element, local-class name prefix. */
    private record Ctx(Scope type, int parent, String prefix) {}

    private static final class Run extends Walk {
        Run(byte[] src, ParseDeadline deadline) {
            super(src, deadline);
        }

        // ===== text helpers =====

        String typeText(TsNode n) {
            return text(n).trim().replaceAll("\\s+", " ");
        }

        String compact(TsNode n) {
            return text(n).replaceAll("\\s+", "");
        }

        // ===== doc comments =====

        Doc docFor(List<TsNode> siblings, int i) {
            for (int j = i - 1; j >= 0; j--) {
                TsNode n = siblings.get(j);
                String t = n.type();
                if (!t.equals("block_comment") && !t.equals("line_comment") && !t.equals("comment")) {
                    return null;
                }
                String s = text(n);
                if (s.startsWith("/**") && !s.startsWith("/**/")) {
                    return new Doc(docText(s), n.startLine(), n.endLine());
                }
            }
            return null;
        }

        /** Raw comment text without the slash-star-star and star-slash markers and the leading star of each line. */
        static String docText(String comment) {
            String body = comment.substring(3);
            if (body.endsWith("*/")) {
                body = body.substring(0, body.length() - 2);
            }
            String[] lines = body.split("\\R", -1);
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < lines.length; i++) {
                String l = lines[i];
                if (i > 0) {
                    l = l.replaceFirst("^\\s*\\*+ ?", "");
                    if (l.equals(lines[i])) {
                        l = l.stripLeading();
                    }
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

        // ===== program and types =====

        void program(TsNode root) {
            List<TsNode> kids = root.namedChildren();
            String prefix = "";
            int parent = -1;
            for (int i = 0; i < kids.size(); i++) {
                deadline.check();
                TsNode n = kids.get(i);
                String t = n.type();
                if (t.equals("package_declaration")) {
                    TsNode name = packageName(n);
                    if (name != null && parent < 0) {
                        String q = compact(name);
                        parent = add("ns", q, null, n, docFor(kids, i), -1);
                        prefix = q + ".";
                    }
                } else if (TYPE_NODES.contains(t)) {
                    type(n, docFor(kids, i), parent, prefix);
                }
            }
        }

        TsNode packageName(TsNode pkg) {
            for (TsNode c : pkg.namedChildren()) {
                if (c.type().equals("identifier") || c.type().equals("scoped_identifier")) {
                    return c;
                }
            }
            return null;
        }

        /** Emits a type element and its members. {@code qnamePrefix} includes the trailing separator. */
        void type(TsNode n, Doc doc, int parent, String qnamePrefix) {
            TsNode nameNode = n.childByFieldName("name");
            if (nameNode == null) {
                return;
            }
            String kind = switch (n.type()) {
                case "interface_declaration", "annotation_type_declaration" -> "ifc";
                case "enum_declaration" -> "enm";
                default -> "cls";
            };
            String qname = qnamePrefix + text(nameNode).trim();
            int idx = add(kind, qname, null, n, doc, parent);
            Scope scope = new Scope(qname, idx);
            if (n.type().equals("record_declaration")) {
                TsNode ps = n.childByFieldName("parameters");
                if (ps != null) {
                    scope.recordParams = params(ps);
                }
            }
            TsNode body = n.childByFieldName("body");
            if (body != null) {
                members(body, scope);
            }
        }

        void members(TsNode body, Scope t) {
            List<TsNode> kids = body.namedChildren();
            for (int i = 0; i < kids.size(); i++) {
                deadline.check();
                TsNode n = kids.get(i);
                String ty = n.type();
                if (TYPE_NODES.contains(ty)) {
                    type(n, docFor(kids, i), t.index, t.qname + ".");
                } else if (ty.equals("field_declaration") || ty.equals("constant_declaration")) {
                    field(n, docFor(kids, i), t);
                } else if (ty.equals("method_declaration") || ty.equals("annotation_type_element_declaration")) {
                    method(n, docFor(kids, i), t);
                } else if (ty.equals("constructor_declaration") || ty.equals("compact_constructor_declaration")) {
                    constructor(n, docFor(kids, i), t);
                } else if (ty.equals("enum_constant")) {
                    enumConstant(n, docFor(kids, i), t);
                } else if (ty.equals("enum_body_declarations")) {
                    members(n, t);
                } else if (ty.equals("static_initializer") || ty.equals("block")) {
                    scan(n, new Ctx(t, t.index, t.qname));
                }
            }
        }

        void field(TsNode n, Doc doc, Scope t) {
            TsNode type = n.childByFieldName("type");
            if (type == null) {
                return;
            }
            for (TsNode d : n.namedChildren()) {
                if (!d.type().equals("variable_declarator")) {
                    continue;
                }
                TsNode name = d.childByFieldName("name");
                if (name == null) {
                    continue;
                }
                int idx = add("fld", t.qname + "." + text(name).trim(), null, n, doc, t.index);
                TsNode value = d.childByFieldName("value");
                if (value != null) {
                    scan(value, new Ctx(t, idx, t.qname));
                }
            }
        }

        void method(TsNode n, Doc doc, Scope t) {
            TsNode name = n.childByFieldName("name");
            TsNode type = n.childByFieldName("type");
            if (name == null || type == null) {
                return;
            }
            TsNode ps = n.childByFieldName("parameters");
            String ret = typeText(type) + dims(n);
            String qname = t.qname + "." + text(name).trim() + "(" + (ps == null ? "" : params(ps)) + ")";
            int idx = add("mth", qname, ret, n, doc, t.index);
            TsNode body = n.childByFieldName("body");
            if (body != null) {
                scan(body, new Ctx(t, idx, qname));
            }
        }

        void constructor(TsNode n, Doc doc, Scope t) {
            TsNode name = n.childByFieldName("name");
            if (name == null) {
                return;
            }
            TsNode ps = n.childByFieldName("parameters");
            String p = n.type().equals("compact_constructor_declaration") ? t.recordParams
                    : (ps == null ? "" : params(ps));
            String qname = t.qname + "." + text(name).trim() + "(" + p + ")";
            int idx = add("ctor", qname, t.qname, n, doc, t.index);
            TsNode body = n.childByFieldName("body");
            if (body != null) {
                scan(body, new Ctx(t, idx, qname));
            }
        }

        void enumConstant(TsNode n, Doc doc, Scope t) {
            TsNode name = n.childByFieldName("name");
            if (name == null) {
                return;
            }
            int idx = add("ev", t.qname + "." + text(name).trim(), null, n, doc, t.index);
            Ctx ctx = new Ctx(t, idx, t.qname);
            for (TsNode c : n.namedChildren()) {
                if (c.type().equals("class_body")) {
                    anonymous(c, List.of(), ctx);
                } else if (c.type().equals("argument_list")) {
                    scan(c, ctx);
                }
            }
        }

        // ===== callables =====

        /** Dimensions written after a name or parameter list ({@code int a[]}), appended to the type. */
        String dims(TsNode n) {
            for (TsNode c : n.namedChildren()) {
                if (c.type().equals("dimensions")) {
                    return compact(c);
                }
            }
            return "";
        }

        String params(TsNode formal) {
            List<String> ps = new ArrayList<>();
            for (TsNode p : formal.namedChildren()) {
                if (p.type().equals("formal_parameter")) {
                    TsNode type = p.childByFieldName("type");
                    if (type != null) {
                        ps.add(typeText(type) + dims(p));
                    }
                } else if (p.type().equals("spread_parameter")) {
                    for (TsNode c : p.namedChildren()) {
                        String t = c.type();
                        if (!t.equals("modifiers") && !t.equals("variable_declarator")) {
                            ps.add(typeText(c) + "...");
                            break;
                        }
                    }
                }
            }
            return String.join(", ", ps);
        }

        // ===== bodies: anonymous and local classes =====

        /**
         * An anonymous class body: named {@code <enclosing type>$<n>}. The number is taken before the creation
         * arguments are scanned, so numbering follows source order by start position.
         */
        void anonymous(TsNode body, List<TsNode> args, Ctx ctx) {
            Scope t = ctx.type();
            String qname = t.qname + "$" + (++t.anon);
            int idx = add("cls", qname, null, body, null, ctx.parent());
            for (TsNode c : args) {
                scan(c, ctx);
            }
            members(body, new Scope(qname, idx));
        }

        /** Walks a body in source order (iteratively, expressions can nest deeply) looking for classes. */
        void scan(TsNode start, Ctx ctx) {
            Deque<TsNode> stack = new ArrayDeque<>();
            stack.push(start);
            while (!stack.isEmpty()) {
                deadline.check();
                TsNode n = stack.pop();
                String ty = n.type();
                if (ty.equals("ERROR")) {
                    continue;
                }
                if (TYPE_NODES.contains(ty)) {
                    type(n, null, ctx.parent(), ctx.prefix() + ".");
                    continue;
                }
                List<TsNode> kids = n.namedChildren();
                if (ty.equals("object_creation_expression")) {
                    TsNode body = null;
                    for (TsNode c : kids) {
                        if (c.type().equals("class_body")) {
                            body = c;
                        }
                    }
                    if (body != null) {
                        List<TsNode> args = new ArrayList<>(kids);
                        args.remove(body);
                        anonymous(body, args, ctx);
                        continue;
                    }
                }
                for (int i = kids.size() - 1; i >= 0; i--) {
                    stack.push(kids.get(i));
                }
            }
        }
    }
}
