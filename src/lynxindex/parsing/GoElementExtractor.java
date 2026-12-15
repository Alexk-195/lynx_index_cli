// @file_purpose Pure Go element extractor: Go source bytes (.go) in, list of Element out (package, structs, interfaces, functions, methods by receiver type, fields, interface methods) via Tree-sitter, no database.
// @keywords GoElementExtractor PARSER_VERSION ExtractionException package_clause method_declaration type_spec struct_type interface_type go:generate nolint
package lynxindex.parsing;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Extracts the structural elements of one Go file. Pure function of the bytes: no database, no files.
 *
 * <p>Rules (ticket 2510; they mirror {@link CElementExtractor} and {@link JavaElementExtractor} where they apply):
 * <ul>
 * <li>Kinds: {@code ns} the package clause, {@code st} a struct type, {@code ifc} an interface type, {@code fn}
 * function, {@code mth} method (also an interface method), {@code fld} struct field.</li>
 * <li>Qualified name: {@code <package>.<Name>} where the package is the name in the package clause (not the import
 * path; no prefix when the file has no package clause). Function: {@code pkg.Name(types)}. Method:
 * {@code pkg.Recv.Name(types)} where {@code Recv} is the receiver type with the pointer, parentheses and type
 * arguments removed: {@code func (r *Repo) Find(q string)}, {@code func (r Repo) Find(q string)} and
 * {@code func (r *Repo[T]) Find(q string)} are all {@code pkg.Repo.Find(string)}. Type parameters of functions and
 * types are never part of a name ({@code func Map[T, U any](xs []T)} is {@code pkg.Map([]T)}), because the name of a
 * receiver's type parameter is local to the method. Interface method: {@code pkg.Iface.Method(types)}. Struct field:
 * {@code pkg.Struct.field}; an embedded field is named by its type name without pointer, package and type
 * arguments ({@code *sync.Mutex} is {@code pkg.S.Mutex}); a field whose type is an anonymous struct has members
 * {@code pkg.S.field.member} with the field as parent. Blank fields ({@code _}) are skipped.</li>
 * <li>Parameter types as written, without names and in source order: grouped names repeat the type
 * ({@code a, b int} is {@code int, int}), variadic is {@code ...string}, unnamed parameters are kept
 * ({@code func(int, string)}). Whitespace inside a type is collapsed to one space (none kept just inside parentheses).</li>
 * <li>Return type: the source text of the result list as written ({@code string}, {@code (int, error)},
 * {@code (n int, err error)}), {@code void} when the function has none; null for non-callables.</li>
 * <li>Not elements: named types that are neither struct nor interface ({@code type ID int},
 * {@code type Handler func()}, {@code type Set[T comparable] map[T]struct{}}), type aliases
 * ({@code type A = B}), constants, variables, imports, embedded interfaces and type-set terms of an interface,
 * function literals, and anything declared inside a function body (local types). There is no kind code for a named
 * type; {@code cls} would claim a class. Methods of such a type are still elements named {@code pkg.ID.String()}.</li>
 * <li>Parents: the package element is the parent of every top-level element (as in Java); fields and interface
 * methods have the struct or interface as parent; a method has the package element as parent (its receiver type
 * may be declared later or in another file).</li>
 * <li>{@code init}: several {@code func init()} in one file are allowed by Go. The key is (kind, qualified name,
 * start line), so they stay distinct by their start line: they are {@code pkg.init()} elements without a numbering
 * suffix and the file does not fail. Only two declarations of the same name on the very same line would collide and
 * fail the file as a duplicate.</li>
 * <li>Line range: the declaration. A {@code type X struct {...}} spans from the {@code type} keyword; in a
 * parenthesized {@code type ( ... )} block each spec has its own range. A function or method spans from
 * {@code func}.</li>
 * <li>Doc comment (Go rule): a run of {@code //} comment lines, each on the line after the previous one, ending on
 * the line directly before the declaration. A blank line breaks the attachment; a {@code /* *}{@code /} comment is
 * never a doc and ends the run; a comment on the same line as a previous declaration is that declaration's trailing
 * comment and never a doc. Directive lines ({@code //go:generate}, {@code //nolint:x}, {@code //line}, {@code //export},
 * {@code //extern}: no space after the slashes, form {@code //word:word}) are part of the run for adjacency but are
 * left out of the text; a run of only directives is no doc. The doc range spans the whole run. Text: markers
 * {@code //} and one following space removed, lines joined by newlines, stripped. In a parenthesized type block the
 * spec's own comment is its doc, else the block's comment when it has exactly one spec. Fields and interface methods
 * use the same rule; the package clause can have a doc.</li>
 * <li>Errors: {@code ERROR} nodes inside a declaration are skipped with their content; a top-level {@code ERROR}
 * node is recovered (its children are handled as if they stood in its place). A non-blank file with nothing extracted
 * whose top level has no Go declaration (package clause, import, func, method, type, const, var) throws; any other
 * file without an element (only imports, constants, comments) yields an empty list.</li>
 * </ul>
 *
 * <p>The parser name is {@code go@<PARSER_VERSION>}. This constant is the single source of truth
 * ({@link ParserRegistry} reads it): ANY change to the rules above or to the Go grammar build bumps it, in the same
 * commit, so that stored elements are reparsed.
 */
public final class GoElementExtractor extends AbstractElementExtractor {
    private GoElementExtractor() {}

    /** The {@code <n>} of the parser name {@code go@<n>}. Bump on every rule or grammar change. */
    public static final int PARSER_VERSION = 1;

    /** Extracts the elements of a Go file given as UTF-8 bytes. */
    public static List<Element> extract(byte[] source) {
        return extract(source, ParseDeadline.NONE);
    }

    /**
     * Like {@link #extract(byte[])} under a {@link ParseDeadline} (ticket 2453): the native parse and the walk over
     * the tree stop with {@link ParseDeadline.ParseTimeoutException} once it has expired.
     */
    public static List<Element> extract(byte[] source, ParseDeadline deadline) {
        try (TsParser parser = TsParser.forGo()) {
            return extract(parser, source, deadline);
        }
    }

    /**
     * Like {@link #extract(byte[])} with a caller-owned Go parser (see {@link TsParser#forGo()}), so a batch can
     * reuse it.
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
            List<TsNode> top = run.flatten(root.namedChildren());
            run.program(top);
            if (run.out.isEmpty() && root.hasError() && !isBlank(source)
                    && top.stream().noneMatch(n -> DECLARATIONS.contains(n.type()))) {
                throw new ExtractionException("Go file cannot be parsed: no declaration recognised");
            }
            run.checkUnique();
            return List.copyOf(run.out);
        }
    }

    /** Top-level nodes that show the file is Go: a file with an error and none of them (and no element) is not Go. */
    private static final Set<String> DECLARATIONS = Set.of("package_clause", "import_declaration",
            "function_declaration", "method_declaration", "type_declaration", "const_declaration", "var_declaration");

    /** {@code //go:generate}, {@code //nolint:errcheck}, {@code //line x}, {@code //export F}, {@code //extern f}. */
    private static final Pattern DIRECTIVE = Pattern.compile("^//(line |extern |export |[a-z0-9]+:[a-z0-9]).*");

    private static final class Run extends Walk {
        /** {@code "<package>."} or empty. */
        String prefix = "";
        int pkg = -1;

        Run(byte[] src, ParseDeadline deadline) {
            super(src, deadline);
        }

        // ===== text helpers =====

        /** Type text as written, whitespace collapsed to one space and none kept just inside parentheses. */
        static String typeText(String s) {
            return collapse(s).replace("( ", "(").replace(" )", ")");
        }

        /** The children of the file; the children of an ERROR node stand in its place. */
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

        // ===== doc comments =====

        /** True when comment {@code k} starts on the line where the previous non-comment item ends. */
        boolean trailing(List<TsNode> items, int k) {
            int j = k - 1;
            while (j >= 0 && items.get(j).type().equals("comment")) {
                j--;
            }
            return j >= 0 && items.get(k).startLine() <= items.get(j).endLine();
        }

        Doc docFor(List<TsNode> items, int i) {
            int expectedEnd = items.get(i).startLine() - 1;
            List<TsNode> run = new ArrayList<>();
            for (int k = i - 1; k >= 0; k--) {
                TsNode c = items.get(k);
                if (!c.type().equals("comment") || !text(c).startsWith("//") || c.endLine() != expectedEnd
                        || trailing(items, k)) {
                    break;
                }
                run.add(0, c);
                expectedEnd = c.startLine() - 1;
            }
            if (run.isEmpty()) {
                return null;
            }
            StringBuilder sb = new StringBuilder();
            boolean any = false;
            for (TsNode c : run) {
                String s = text(c).stripTrailing();
                if (DIRECTIVE.matcher(s).matches()) {
                    continue;
                }
                String body = s.substring(2);
                if (body.startsWith(" ")) {
                    body = body.substring(1);
                }
                if (any) {
                    sb.append('\n');
                }
                sb.append(body);
                any = true;
            }
            if (!any) {
                return null;
            }
            return new Doc(sb.toString().strip(), run.get(0).startLine(), run.get(run.size() - 1).endLine());
        }

        // ===== declarations =====

        void program(List<TsNode> items) {
            for (int i = 0; i < items.size(); i++) {
                deadline.check();
                TsNode n = items.get(i);
                switch (n.type()) {
                    case "package_clause" -> {
                        if (pkg < 0) {
                            for (TsNode c : n.namedChildren()) {
                                if (c.type().equals("package_identifier") || c.type().equals("identifier")) {
                                    String name = text(c).trim();
                                    pkg = add("ns", name, null, n, docFor(items, i), -1);
                                    prefix = name + ".";
                                    break;
                                }
                            }
                        }
                    }
                    case "function_declaration" -> function(n, docFor(items, i));
                    case "method_declaration" -> method(n, docFor(items, i));
                    case "type_declaration" -> typeDeclaration(n, docFor(items, i));
                    default -> { }
                }
            }
        }

        void typeDeclaration(TsNode decl, Doc doc) {
            List<TsNode> items = decl.namedChildren();
            int specs = 0;
            for (TsNode c : items) {
                if (c.type().equals("type_spec") || c.type().equals("type_alias")) {
                    specs++;
                }
            }
            for (int i = 0; i < items.size(); i++) {
                deadline.check();
                TsNode spec = items.get(i);
                if (!spec.type().equals("type_spec")) {
                    continue;
                }
                boolean grouped = parenthesized(decl);
                Doc d = grouped ? docFor(items, i) : doc;
                if (grouped && d == null && specs == 1) {
                    d = doc;
                }
                typeSpec(spec, grouped ? spec : decl, d);
            }
        }

        /** True for {@code type ( ... )}: the first character after the {@code type} keyword is an opening parenthesis. */
        boolean parenthesized(TsNode decl) {
            int p = decl.startByte() + 4;
            while (p < decl.endByte() && Character.isWhitespace((char) (src[p] & 0xff))) {
                p++;
            }
            return p < decl.endByte() && src[p] == '(';
        }

        void typeSpec(TsNode spec, TsNode range, Doc doc) {
            TsNode nameNode = spec.childByFieldName("name");
            TsNode type = spec.childByFieldName("type");
            if (nameNode == null || type == null) {
                return;
            }
            String qname = prefix + text(nameNode).trim();
            switch (type.type()) {
                case "struct_type" -> {
                    int idx = add("st", qname, null, range, doc, pkg);
                    fields(type, qname, idx);
                }
                case "interface_type" -> {
                    int idx = add("ifc", qname, null, range, doc, pkg);
                    interfaceMethods(type, qname, idx);
                }
                default -> { }
            }
        }

        /** Fields of a struct type under {@code owner} (qualified name {@code qname}). */
        void fields(TsNode structType, String qname, int owner) {
            List<TsNode> items = new ArrayList<>();
            for (TsNode c : structType.namedChildren()) {
                if (c.type().equals("field_declaration_list")) {
                    items.addAll(c.namedChildren());
                }
            }
            for (int i = 0; i < items.size(); i++) {
                deadline.check();
                TsNode f = items.get(i);
                if (!f.type().equals("field_declaration")) {
                    continue;
                }
                TsNode type = f.childByFieldName("type");
                List<String> names = new ArrayList<>();
                for (TsNode c : f.namedChildren()) {
                    if (c.type().equals("field_identifier")) {
                        names.add(text(c).trim());
                    }
                }
                if (names.isEmpty() && type != null) {
                    String embedded = embeddedName(type);
                    if (embedded != null) {
                        names.add(embedded);
                    }
                }
                Doc doc = docFor(items, i);
                boolean first = true;
                for (String nm : names) {
                    if (nm.isEmpty() || nm.equals("_")) {
                        continue;
                    }
                    int idx = add("fld", qname + "." + nm, null, f, doc, owner);
                    if (first && type != null && type.type().equals("struct_type")) {
                        fields(type, qname + "." + nm, idx); // members once, under the first name
                    }
                    first = false;
                }
            }
        }

        /** The field name of an embedded type: pointer, package qualifier and type arguments removed. */
        String embeddedName(TsNode type) {
            String base = baseTypeName(type);
            return base == null || base.isEmpty() ? null : base;
        }

        /** Type name without pointer, parentheses, package and type arguments, or null when there is none. */
        String baseTypeName(TsNode t) {
            TsNode cur = t;
            for (int depth = 0; cur != null && depth < 16; depth++) {
                deadline.check();
                switch (cur.type()) {
                    case "type_identifier" -> {
                        return text(cur).trim();
                    }
                    case "qualified_type" -> {
                        TsNode n = cur.childByFieldName("name");
                        return n == null ? null : text(n).trim();
                    }
                    case "generic_type" -> cur = cur.childByFieldName("type");
                    case "pointer_type", "parenthesized_type" -> {
                        List<TsNode> kids = cur.namedChildren();
                        cur = kids.isEmpty() ? null : kids.get(kids.size() - 1);
                    }
                    default -> {
                        return null;
                    }
                }
            }
            return null;
        }

        void interfaceMethods(TsNode iface, String qname, int owner) {
            List<TsNode> items = iface.namedChildren();
            for (int i = 0; i < items.size(); i++) {
                deadline.check();
                TsNode m = items.get(i);
                if (!m.type().equals("method_elem")) {
                    continue;
                }
                TsNode name = m.childByFieldName("name");
                if (name == null) {
                    continue;
                }
                add("mth", qname + "." + text(name).trim() + "(" + params(m.childByFieldName("parameters")) + ")",
                        result(m), m, docFor(items, i), owner);
            }
        }

        void function(TsNode fn, Doc doc) {
            TsNode name = fn.childByFieldName("name");
            if (name == null) {
                return;
            }
            add("fn", prefix + text(name).trim() + "(" + params(fn.childByFieldName("parameters")) + ")",
                    result(fn), fn, doc, pkg);
        }

        void method(TsNode m, Doc doc) {
            TsNode name = m.childByFieldName("name");
            TsNode recv = m.childByFieldName("receiver");
            if (name == null) {
                return;
            }
            String recvType = null;
            if (recv != null) {
                for (TsNode p : recv.namedChildren()) {
                    if (p.type().equals("parameter_declaration") && p.childByFieldName("type") != null) {
                        recvType = baseTypeName(p.childByFieldName("type"));
                        break;
                    }
                }
            }
            String qname = prefix + (recvType == null ? "" : recvType + ".") + text(name).trim()
                    + "(" + params(m.childByFieldName("parameters")) + ")";
            add("mth", qname, result(m), m, doc, pkg);
        }

        /** The result list or type as written, {@code void} when there is none. */
        String result(TsNode fn) {
            TsNode r = fn.childByFieldName("result");
            return r == null ? "void" : typeText(text(r));
        }

        /** Parameter types as written, names removed, grouped names repeated, variadic as {@code ...T}. */
        String params(TsNode list) {
            if (list == null) {
                return "";
            }
            List<String> ps = new ArrayList<>();
            for (TsNode p : list.namedChildren()) {
                deadline.check();
                TsNode type = p.childByFieldName("type");
                if (type == null) {
                    continue;
                }
                String t = typeText(text(type));
                if (p.type().equals("variadic_parameter_declaration")) {
                    ps.add("..." + t);
                } else if (p.type().equals("parameter_declaration")) {
                    int names = 0;
                    for (TsNode c : p.namedChildren()) {
                        if (c.type().equals("identifier")) {
                            names++;
                        }
                    }
                    for (int k = 0; k < Math.max(1, names); k++) {
                        ps.add(t);
                    }
                }
            }
            return String.join(", ", ps);
        }
    }
}
