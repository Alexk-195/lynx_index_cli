// @file_purpose Pure Kotlin element extractor: Kotlin source bytes in, list of Element out (package, classes, objects, interfaces, enums, enum entries, constructors, functions, extension functions, properties) via Tree-sitter, no database.
// @keywords KotlinElementExtractor PARSER_VERSION ExtractionException extract kotlin kt kts extension-function receiver companion-object data-class enum-entry primary-constructor KDoc vararg fwcd tree-sitter-kotlin
package lynxindex.parsing;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Extracts the structural elements of one Kotlin file ({@code .kt}, {@code .kts}). Pure function of the bytes: no
 * database, no files. Grammar: fwcd/tree-sitter-kotlin at the commit pinned in {@code PINS.txt}.
 *
 * <p>Rules (ticket 2432):
 * <ul>
 * <li>Kinds: {@code ns} the package, {@code cls} class, data/sealed/value/annotation/inner class, object and
 * companion object, {@code ifc} interface and {@code fun interface}, {@code enm} enum class, {@code ev} enum entry,
 * {@code ctor} primary and secondary constructor, {@code fn} top-level function, {@code mth} function in a class,
 * object, companion, interface or enum body, {@code prp} property (top-level, member, extension, and every
 * {@code val}/{@code var} parameter of a primary constructor). There is no {@code fld}: Kotlin has properties.</li>
 * <li>Qualified name: package plus nesting, joined by dots ({@code com.example.User.Factory.make(Int)}); a file
 * without package has no prefix. The name is written without backticks. A companion object without a name is
 * {@code Companion}. The members of an enum entry's body are named under the entry
 * ({@code Color.GREEN.x()}).</li>
 * <li>Callables append {@code (type, type)} with the parameter types as written (whitespace collapsed; default values
 * and parameter names dropped); a {@code vararg} parameter is {@code vararg String}; a function type is
 * {@code (Int) -> String}. An <b>extension function or property</b> is named by its receiver as written, in front of
 * the name: {@code String.shout(Int)}, {@code List<T>.second()}, {@code Int.double}. Type parameters of the function
 * itself ({@code fun <T> ...}) and {@code where} constraints are not part of the name.</li>
 * <li>Constructors: the primary constructor is {@code Cls.constructor(types)} (present only when the class header
 * has parentheses; the element range is the parenthesised list with any modifiers), a secondary constructor is
 * {@code Cls.constructor(types)} with its own range. {@code return_type} of a constructor is the qualified name of
 * its class.</li>
 * <li>{@code return_type}: the declared type text as written ({@code Int}, {@code T?}, {@code (Int) -> String});
 * NULL when the type is inferred ({@code fun f() = 5}, a block body without type, a property without type). The
 * declared type of a property or constructor parameter property is stored the same way. NULL for classes,
 * objects, enum entries and the package.</li>
 * <li>Doc: the nearest KDoc {@code /** ... *}{@code /} among the comments directly preceding the declaration
 * (siblings; line comments and plain block comments in between do not break it, any other node does). The doc has
 * its own range, above the element. Text is the comment without markers and the leading star of each line.</li>
 * <li>Element range: the whole declaration from its first annotation or modifier to its last character; the doc is
 * excluded.</li>
 * <li>Not elements: local functions, local classes and object expressions (anything inside a function, property
 * initializer, getter, setter or {@code init} block), getters and setters, {@code init} blocks, {@code typealias},
 * file annotations, imports, lambdas. A property with a destructuring declaration gives one {@code prp} per name.</li>
 * <li>{@code .kts} scripts: top-level statements are ignored, declarations in them are elements.</li>
 * <li>Nodes of type {@code ERROR} are skipped with everything inside; a file with nothing recognisable throws.</li>
 * </ul>
 *
 * <p>The parser name is {@code kotlin@<PARSER_VERSION>}. This constant is the single source of truth
 * ({@link ParserRegistry} reads it): ANY change to the rules above or to the Kotlin grammar pin bumps it, in the same
 * commit, so that stored elements are reparsed.
 */
public final class KotlinElementExtractor extends AbstractElementExtractor {
    private KotlinElementExtractor() {}

    /** The {@code <n>} of the parser name {@code kotlin@<n>}. Bump on every rule or grammar change. */
    public static final int PARSER_VERSION = 1;

    /** Extracts the elements of a Kotlin file given as UTF-8 bytes. */
    public static List<Element> extract(byte[] source) {
        return extract(source, ParseDeadline.NONE);
    }

    /**
     * Like {@link #extract(byte[])} under a {@link ParseDeadline} (ticket 2453): the native parse and the walk
     * over the tree stop with {@link ParseDeadline.ParseTimeoutException} once it has expired.
     */
    public static List<Element> extract(byte[] source, ParseDeadline deadline) {
        try (TsParser parser = TsParser.forKotlin()) {
            return extract(parser, source, deadline);
        }
    }

    /** Like {@link #extract(byte[])} with a caller-owned Kotlin parser (see {@link TsParser#forKotlin()}). */
    public static List<Element> extract(TsParser parser, byte[] source) {
        return extract(parser, source, ParseDeadline.NONE);
    }

    /**
     * Like {@link #extract(TsParser, byte[])} under a {@link ParseDeadline}.
     *
     * @throws ExtractionException if the file cannot be parsed at all or two elements share (kind, name, start line)
     */
    public static List<Element> extract(TsParser parser, byte[] source, ParseDeadline deadline) {
        try (TsTree tree = parser.parse(source, deadline)) {
            TsNode root = tree.root();
            Run run = new Run(source, deadline);
            if (root.type().equals("ERROR")) {
                throw new ExtractionException("Kotlin file cannot be parsed: syntax error covers the whole file");
            }
            run.sourceFile(root);
            if (run.out.isEmpty() && root.hasError() && !isBlank(source)) {
                throw new ExtractionException("Kotlin file cannot be parsed: no declaration recognised");
            }
            run.checkUnique();
            return List.copyOf(run.out);
        }
    }

    /** Nodes that are a type (as opposed to a default-value expression) when they follow a parameter name. */
    private static final Set<String> TYPE_NODES = Set.of("user_type", "nullable_type", "function_type",
            "parenthesized_type", "not_nullable_type");

    /** Where members attach: qualified name, element index of the owner, and whether it is the file level. */
    private record Scope(String qname, int index, boolean top) {}

    private static final class Run extends Walk {
        Run(byte[] src, ParseDeadline deadline) {
            super(src, deadline);
        }

        // ===== text helpers =====

        String typeText(String s) {
            return s.trim().replaceAll("\\s+", " ");
        }

        String name(TsNode n) {
            return text(n).trim().replace("`", "");
        }

        TsNode child(TsNode n, String type) {
            for (TsNode c : n.namedChildren()) {
                if (c.type().equals(type)) {
                    return c;
                }
            }
            return null;
        }

        // ===== doc comments =====

        Doc docFor(List<TsNode> siblings, int i) {
            for (int j = i - 1; j >= 0; j--) {
                TsNode n = siblings.get(j);
                String t = n.type();
                if (!t.equals("multiline_comment") && !t.equals("line_comment")) {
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

        // ===== file level =====

        void sourceFile(TsNode root) {
            List<TsNode> kids = root.namedChildren();
            String prefix = "";
            int parent = -1;
            for (int i = 0; i < kids.size(); i++) {
                deadline.check();
                TsNode n = kids.get(i);
                if (n.type().equals("package_header")) {
                    TsNode id = child(n, "identifier");
                    if (id != null && parent < 0) {
                        String q = text(id).replaceAll("\\s+", "").replace("`", "");
                        parent = add("ns", q, null, n, docFor(kids, i), -1);
                        prefix = q + ".";
                    }
                } else {
                    member(n, docFor(kids, i), new Scope(prefix.isEmpty() ? "" : prefix.substring(0, prefix.length() - 1),
                            parent, true));
                }
            }
        }

        /** The qualified-name prefix (with trailing dot, or empty) of a scope. */
        String prefix(Scope s) {
            return s.qname().isEmpty() ? "" : s.qname() + ".";
        }

        void member(TsNode n, Doc doc, Scope s) {
            switch (n.type()) {
                case "class_declaration" -> classDecl(n, doc, s);
                case "object_declaration" -> objectDecl(n, doc, s);
                case "companion_object" -> companion(n, doc, s);
                case "function_declaration" -> function(n, doc, s);
                case "property_declaration" -> property(n, doc, s);
                case "secondary_constructor" -> secondary(n, doc, s);
                default -> { }
            }
        }

        void body(TsNode type, Scope self) {
            TsNode body = child(type, "class_body");
            if (body == null) {
                body = child(type, "enum_class_body");
            }
            if (body == null) {
                return;
            }
            List<TsNode> kids = body.namedChildren();
            for (int i = 0; i < kids.size(); i++) {
                deadline.check();
                TsNode n = kids.get(i);
                if (n.type().equals("enum_entry")) {
                    enumEntry(n, docFor(kids, i), self);
                } else {
                    member(n, docFor(kids, i), self);
                }
            }
        }

        // ===== types =====

        void classDecl(TsNode n, Doc doc, Scope s) {
            TsNode nameNode = child(n, "type_identifier");
            if (nameNode == null) {
                return;
            }
            TsNode mods = child(n, "modifiers");
            // class, interface, fun interface and enum are keyword tokens between the modifiers and the name
            String keywords = text(mods == null ? n.startByte() : mods.endByte(), nameNode.startByte());
            boolean isEnum = keywords.matches("(?s).*\\benum\\b.*");
            boolean isInterface = keywords.matches("(?s).*\\binterface\\b.*");
            String kind = isInterface ? "ifc" : isEnum ? "enm" : "cls";
            String qname = prefix(s) + name(nameNode);
            int idx = add(kind, qname, null, n, doc, s.index());
            Scope self = new Scope(qname, idx, false);
            TsNode pc = child(n, "primary_constructor");
            if (pc != null) {
                primaryConstructor(pc, self);
            }
            body(n, self);
        }

        void objectDecl(TsNode n, Doc doc, Scope s) {
            TsNode nameNode = child(n, "type_identifier");
            if (nameNode == null) {
                return;
            }
            String qname = prefix(s) + name(nameNode);
            int idx = add("cls", qname, null, n, doc, s.index());
            body(n, new Scope(qname, idx, false));
        }

        void companion(TsNode n, Doc doc, Scope s) {
            TsNode nameNode = child(n, "type_identifier");
            String qname = prefix(s) + (nameNode == null ? "Companion" : name(nameNode));
            int idx = add("cls", qname, null, n, doc, s.index());
            body(n, new Scope(qname, idx, false));
        }

        void enumEntry(TsNode n, Doc doc, Scope s) {
            TsNode nameNode = child(n, "simple_identifier");
            if (nameNode == null) {
                return;
            }
            String qname = prefix(s) + name(nameNode);
            int idx = add("ev", qname, null, n, doc, s.index());
            body(n, new Scope(qname, idx, false));
        }

        // ===== constructors =====

        void primaryConstructor(TsNode pc, Scope cls) {
            List<TsNode> params = pc.namedChildren();
            String sig = paramList(params, true);
            add("ctor", cls.qname() + ".constructor(" + sig + ")", cls.qname(), pc, null, cls.index());
            for (TsNode p : params) {
                if (p.type().equals("class_parameter") && child(p, "binding_pattern_kind") != null) {
                    TsNode id = child(p, "simple_identifier");
                    if (id != null) {
                        String ty = paramType(p);
                        add("prp", cls.qname() + "." + name(id), ty, p, null, cls.index());
                    }
                }
            }
        }

        void secondary(TsNode n, Doc doc, Scope s) {
            TsNode ps = child(n, "function_value_parameters");
            String sig = ps == null ? "" : paramList(ps.namedChildren(), false);
            add("ctor", s.qname() + ".constructor(" + sig + ")", s.qname(), n, doc, s.index());
        }

        // ===== callables and properties =====

        void function(TsNode n, Doc doc, Scope s) {
            TsNode id = child(n, "simple_identifier");
            if (id == null) {
                return;
            }
            TsNode ps = child(n, "function_value_parameters");
            String sig = ps == null ? "" : paramList(ps.namedChildren(), false);
            TsNode recv = child(n, "receiver_type");
            String qname = prefix(s) + (recv == null ? "" : typeText(text(recv)) + ".") + name(id) + "(" + sig + ")";
            String ret = null;
            if (ps != null) {
                boolean after = false;
                for (TsNode c : n.namedChildren()) {
                    if (c == ps || (c.startByte() == ps.startByte() && c.endByte() == ps.endByte())) {
                        after = true;
                    } else if (after && TYPE_NODES.contains(c.type())) {
                        ret = typeText(text(c));
                        break;
                    } else if (after && (c.type().equals("function_body") || c.type().equals("type_constraints"))) {
                        break;
                    }
                }
            }
            add(s.top() ? "fn" : "mth", qname, ret, n, doc, s.index());
        }

        void property(TsNode n, Doc doc, Scope s) {
            TsNode recv = child(n, "receiver_type");
            String rp = recv == null ? "" : typeText(text(recv)) + ".";
            for (TsNode d : n.namedChildren()) {
                String t = d.type();
                if (t.equals("variable_declaration")) {
                    propertyName(n, d, rp, doc, s);
                } else if (t.equals("multi_variable_declaration")) {
                    for (TsNode v : d.namedChildren()) {
                        if (v.type().equals("variable_declaration")) {
                            propertyName(n, v, rp, doc, s);
                        }
                    }
                }
            }
        }

        void propertyName(TsNode prop, TsNode decl, String receiver, Doc doc, Scope s) {
            TsNode id = child(decl, "simple_identifier");
            if (id == null) {
                return;
            }
            String ret = null;
            for (TsNode c : decl.namedChildren()) {
                if (TYPE_NODES.contains(c.type())) {
                    ret = typeText(text(c));
                    break;
                }
            }
            add("prp", prefix(s) + receiver + name(id), ret, prop, doc, s.index());
        }

        // ===== parameters =====

        /**
         * The types of a parameter list, joined by comma. In this grammar a {@code vararg} (and any annotation) of a
         * function parameter is a sibling node in front of the parameter; a default value is a sibling after it.
         */
        String paramList(List<TsNode> kids, boolean classParams) {
            List<String> ps = new ArrayList<>();
            boolean vararg = false;
            for (TsNode p : kids) {
                String t = p.type();
                if (t.equals("parameter_modifiers")) {
                    vararg |= text(p).matches("(?s).*\\bvararg\\b.*");
                } else if (t.equals(classParams ? "class_parameter" : "parameter")) {
                    String ty = paramType(p);
                    if (ty != null) {
                        boolean v = vararg || (classParams && hasVararg(p));
                        ps.add(v ? "vararg " + ty : ty);
                    }
                    vararg = false;
                }
            }
            return String.join(", ", ps);
        }

        boolean hasVararg(TsNode classParam) {
            TsNode m = child(classParam, "modifiers");
            return m != null && text(m).matches("(?s).*\\bvararg\\b.*");
        }

        /** The declared type of a parameter or class parameter as written (type modifiers such as suspend included). */
        String paramType(TsNode p) {
            boolean afterName = false;
            int from = -1;
            for (TsNode c : p.namedChildren()) {
                if (c.type().equals("simple_identifier")) {
                    afterName = true;
                } else if (afterName && c.type().equals("type_modifiers")) {
                    from = c.startByte();
                } else if (afterName && TYPE_NODES.contains(c.type())) {
                    return typeText(text(from >= 0 ? from : c.startByte(), c.endByte()));
                }
            }
            return null;
        }
    }
}
