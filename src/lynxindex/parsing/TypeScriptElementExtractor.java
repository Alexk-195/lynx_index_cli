// @file_purpose Pure TypeScript and TSX element extractor: source bytes (.ts, .tsx) in, list of Element out (classes, interfaces, enums with members, namespaces and modules, functions, methods, constructors, properties, fields) via Tree-sitter, no database.
// @keywords TypeScriptElementExtractor PARSER_VERSION ExtractionException tree_sitter_typescript tree_sitter_tsx internal_module ambient_declaration export_statement public_field_definition enum_assignment parameterProperties
package lynxindex.parsing;

import java.util.ArrayList;
import java.util.List;

/**
 * Extracts the structural elements of one TypeScript file ({@code .ts}, grammar {@code tree_sitter_typescript}) or
 * one TSX file ({@code .tsx}, grammar {@code tree_sitter_tsx}). One extractor serves both grammars; they differ only
 * in the JSX syntax. Pure function of the bytes: no database, no files.
 *
 * <p>Rules (ticket 2530; they mirror {@link JavaElementExtractor}, {@link GoElementExtractor} and
 * {@link RustElementExtractor} where they apply):
 * <ul>
 * <li>Kinds: {@code cls} class (also abstract and {@code declare}d classes), {@code ifc} interface, {@code enm} enum
 * (also {@code const enum}), {@code ev} enum member, {@code ns} namespace or module, {@code fn} function,
 * {@code mth} method, {@code ctor} constructor, {@code prp} property (see below), {@code fld} class field.
 * {@code st} is not used.</li>
 * <li>Qualified name (exact writing, stable): the names of the enclosing namespaces and the element name, joined by
 * dots. {@code namespace A.B.C { class X {} }} is one {@code ns} named {@code A.B.C} and the class is
 * {@code A.B.C.X}; a nested {@code namespace Inner} inside {@code A} is {@code A.Inner}. {@code declare module 'x'}
 * is an {@code ns} named {@code x} (the string content without quotes, also {@code @scope/pkg}); {@code declare
 * global} is an {@code ns} named {@code global}. A file is not a namespace: top-level elements have no prefix.
 * Members: {@code Cls.method(param types)}, {@code Cls.field}, {@code Iface.prop}, {@code Enum.MEMBER}. Names that are
 * not identifiers are used as written: private {@code #x}, computed {@code [Symbol.iterator]}, numbers; a string
 * literal name {@code 'a-b'} gives its content {@code a-b}. Type parameters are never part of a name.</li>
 * <li>Parameters: the types as written (including generic arguments, whitespace collapsed, nothing kept just inside
 * parentheses), in source order, separated by {@code ", "}, without parameter names, patterns and default values.
 * An optional parameter gets {@code ?} appended ({@code number?}), a rest parameter {@code ...} prepended
 * ({@code ...string[]}). A destructured parameter is its annotated type ({@code {a, b}: Opts} gives {@code Opts}).
 * A parameter without annotation is {@code any}. The {@code this} pseudo-parameter ({@code this: Foo}) is not
 * listed (it is not a runtime argument), a constructor parameter property ({@code private a: string}) counts as
 * parameter {@code string}.</li>
 * <li>Return type: the annotation text as written without the colon ({@code Promise<T>}, {@code void} when annotated
 * void, {@code x is string} for a type predicate), {@code null} when there is no annotation. A constructor's
 * return type is the qualified name of its class. Properties and fields have {@code null}; a getter keeps its
 * annotation, a setter has none ({@code null}).</li>
 * <li>Callables: function declarations (also {@code async}, generators), {@code declare}d and overload signatures
 * ({@code function f(a: string): void;} is an element like the implementation, told apart by parameter types and
 * start line), methods (also abstract and overload signatures), constructors ({@code Cls.constructor(types)}, kind
 * {@code ctor}, overload signatures included). Interface methods are {@code mth}. Call, construct and index
 * signatures, class static blocks and object-literal methods are not elements.</li>
 * <li>Properties: a {@code prp} is a property signature of an interface ({@code a: string}, {@code a?: string}) or an
 * accessor, getter or setter, of a class or interface ({@code get g()} and {@code set g(v)} are two {@code prp}
 * elements {@code Cls.g} with different start lines). A {@code fld} is a class field ({@code x = 1}, {@code static
 * y: string}, {@code #p}, {@code abstract z: number}, {@code declare w}) and a constructor parameter property
 * ({@code constructor(private a: string)} gives {@code fld Cls.a} with the parameter's line range). A class field
 * whose value is an arrow function or function expression ({@code handle = (e: Event) => {}}) is a callable and
 * therefore {@code mth} {@code Cls.handle(Event)}; a field only typed as a function ({@code cb: () => void}) is a
 * {@code fld}.</li>
 * <li>Functions in variables: {@code const|let|var name = <arrow function | function expression>} is an {@code fn}
 * (name and parameters as for a function) when the statement is a direct statement of the file or of a namespace
 * body, with or without {@code export}. That is the exact rule for "top-level or exported": function bodies, class
 * bodies and other blocks are never scanned, so nothing declared inside them is an element, exported or not. Other
 * values ({@code React.memo(() => ...)}, {@code useCallback}, {@code styled.div}, an {@code as} cast, a plain
 * object) are not elements, nor are variables without function value, destructuring declarations and
 * object-literal members. With several declarators in one statement each element has its own declarator range
 * (the first starts at the statement start).</li>
 * <li>Not elements: {@code type} aliases and their members (no kind code; a follow-up may add {@code typ}),
 * {@code import}, {@code export {..}}/{@code export *}, {@code export =}, {@code export default <expression>}
 * (object, identifier, call), nested functions, local classes, anything inside a function body.</li>
 * <li>Anonymous default exports ({@code export default class {}}, {@code export default function () {}},
 * {@code export default () => {}}): the name is {@code default} ({@code cls default}, {@code fn default(types)};
 * members {@code default.method()}). Named default exports use their name. Constructor return types follow
 * the class name.</li>
 * <li>Parents: the enclosing element (namespace, class, interface, enum); members have their owner; for a
 * constructor parameter property the class. Top-level elements have no parent.</li>
 * <li>Line range: the whole statement. It starts at {@code export} (and {@code declare}, {@code abstract},
 * {@code default}, {@code async} are part of it), at the first decorator when the decorators come before
 * {@code export} ({@code @Component(..)\nexport class X}), as with Java annotations; a class member starts at its
 * first decorator, also when the decorator sits on a line above. The doc comment is not part of the range.</li>
 * <li>Doc comment: the {@code /** *}{@code /} comment that is the nearest comment node before the declaration (before
 * the {@code export} keyword, before its decorators; a blank line does not detach, as in Java). A plain {@code //}
 * or {@code /* *}{@code /} comment between the doc and the declaration, a comment on the line of the previous
 * statement (trailing comment), {@code /***} and {@code /**}{@code /} never count; {@code //} comments are never a doc.
 * Text: markers and leading {@code *} removed, lines joined by newlines, stripped. Parameter properties
 * have no doc.</li>
 * <li>Errors: {@code ERROR} nodes between top-level statements or namespace members are recovered (their children
 * stand in their place); in a class body a member that shares a line with an {@code ERROR} node is skipped
 * (merge-conflict markers). A non-blank file with nothing extracted whose top level has no TypeScript statement
 * throws; any other file without elements is an empty list.</li>
 * </ul>
 *
 * <p>The parser names are {@code typescript@<PARSER_VERSION>} and {@code tsx@<PARSER_VERSION>}. One constant serves
 * both (one extractor, one pin: a rule change affects both languages), so ANY change to the rules above or to the
 * grammar pin bumps both names, in the same commit, so that stored elements are reparsed.
 */
public final class TypeScriptElementExtractor extends AbstractElementExtractor {
    private TypeScriptElementExtractor() {}

    /** The {@code <n>} of the parser names {@code typescript@<n>} and {@code tsx@<n>}. Bump on every rule or grammar change. */
    public static final int PARSER_VERSION = 1;

    /** Extracts the elements of a {@code .ts} file ({@code tsx = false}) or a {@code .tsx} file given as UTF-8 bytes. */
    public static List<Element> extract(byte[] source, boolean tsx) {
        return extract(source, tsx, ParseDeadline.NONE);
    }

    /**
     * Like {@link #extract(byte[], boolean)} under a {@link ParseDeadline} (ticket 2453): the native parse and the walk
     * over the tree stop with {@link ParseDeadline.ParseTimeoutException} once it has expired.
     */
    public static List<Element> extract(byte[] source, boolean tsx, ParseDeadline deadline) {
        try (TsParser parser = tsx ? TsParser.forTsx() : TsParser.forTypescript()) {
            return extract(parser, source, deadline);
        }
    }

    /**
     * Like {@link #extract(byte[], boolean)} with a caller-owned parser ({@link TsParser#forTypescript()} or
     * {@link TsParser#forTsx()}).
     *
     * @throws ExtractionException if the file cannot be parsed at all or two elements share (kind, name, start line)
     */
    public static List<Element> extract(TsParser parser, byte[] source, ParseDeadline deadline) {
        return extract(parser, source, deadline, false);
    }

    /**
     * The shared walk. {@code js = true} is the JavaScript mode used by {@link JavaScriptElementExtractor} (ticket 2431):
     * the grammar has no types, so parameters are listed by name and there are no return types, a top-level block is not
     * a {@code declare global}, and class fields are {@code field_definition} nodes. Every other rule is the one
     * written above.
     */
    static List<Element> extract(TsParser parser, byte[] source, ParseDeadline deadline, boolean js) {
        try (TsTree tree = parser.parse(source, deadline)) {
            TsNode root = tree.root();
            Run run = new Run(source, deadline, js);
            List<TsNode> top = run.flatten(root.namedChildren());
            run.statements(top, "", -1);
            if (run.out.isEmpty() && root.hasError() && !isBlank(source)
                    && root.namedChildren().stream().allMatch(n -> n.type().equals("ERROR") || n.type().equals("comment"))) {
                throw new ExtractionException((js ? "JavaScript" : "TypeScript") + " file cannot be parsed: no statement recognised");
            }
            run.checkUnique();
            return List.copyOf(run.out);
        }
    }

    private static final class Run extends TypeScriptWalkSupport {
        Run(byte[] src, ParseDeadline deadline, boolean js) {
            super(src, deadline, js);
        }

        // ===== statements (file and namespace bodies) =====

        /** The declaration inside export/declare wrappers, or null. {@code deflt}[0] is set for an {@code export default <value>}. */
        TsNode unwrap(TsNode n, boolean[] deflt) {
            TsNode cur = n;
            for (int depth = 0; cur != null && depth < 6; depth++) {
                switch (cur.type()) {
                    case "export_statement" -> {
                        TsNode d = cur.childByFieldName("declaration");
                        if (d == null) {
                            d = cur.childByFieldName("value");
                            deflt[0] = d != null;
                        }
                        cur = d;
                    }
                    case "ambient_declaration" -> {
                        TsNode next = null;
                        for (TsNode c : cur.namedChildren()) {
                            if (!c.type().equals("comment")) {
                                next = c;
                                break;
                            }
                        }
                        cur = next;
                    }
                    case "expression_statement" -> {
                        List<TsNode> kids = cur.namedChildren();
                        cur = kids.size() == 1 && kids.get(0).type().equals("internal_module") ? kids.get(0) : null;
                    }
                    default -> {
                        return cur;
                    }
                }
            }
            return null;
        }

        /** The statements of a file or a namespace body under {@code scope}; parent is -1 at the top. */
        void statements(List<TsNode> items, String scope, int parent) {
            for (int i = 0; i < items.size(); i++) {
                deadline.check();
                TsNode n = items.get(i);
                boolean[] deflt = {false};
                TsNode core = unwrap(n, deflt);
                if (core == null) {
                    continue;
                }
                switch (core.type()) {
                    case "class_declaration", "abstract_class_declaration", "class" ->
                        classDecl(core, n, head(items, i), scope, parent);
                    case "interface_declaration" -> interfaceDecl(core, n, head(items, i), scope, parent);
                    case "enum_declaration" -> enumDecl(core, n, head(items, i), scope, parent);
                    case "function_declaration", "generator_function_declaration", "function_signature" ->
                        function(core, nameOf(core.childByFieldName("name")), n, head(items, i), scope, parent);
                    case "function_expression", "generator_function", "arrow_function" -> {
                        if (deflt[0]) {
                            TsNode nm = core.childByFieldName("name");
                            function(core, nm == null ? "default" : nameOf(nm), n, head(items, i), scope, parent);
                        }
                    }
                    case "internal_module", "module" -> module(core, nameOf(core.childByFieldName("name")), n,
                            head(items, i), scope, parent);
                    case "statement_block" -> {
                        if (!js) {
                            module(core, "global", n, head(items, i), scope, parent);
                        }
                    }
                    case "lexical_declaration", "variable_declaration" -> variables(core, n, head(items, i), scope, parent);
                    default -> { }
                }
            }
        }

        void module(TsNode core, String name, TsNode stmt, Head h, String scope, int parent) {
            if (name == null || name.isEmpty()) {
                return;
            }
            String qname = join(scope, name);
            int idx = add("ns", qname, null, h.startLine(), stmt.endLine(), h.doc(), parent);
            TsNode body = core.type().equals("statement_block") ? core : core.childByFieldName("body");
            if (body != null) {
                statements(flatten(body.namedChildren()), qname, idx);
            }
        }

        void function(TsNode core, String name, TsNode stmt, Head h, String scope, int parent) {
            if (name == null || name.isEmpty()) {
                return;
            }
            add("fn", join(scope, name) + "(" + params(core) + ")", returnType(core), h.startLine(), stmt.endLine(),
                    h.doc(), parent);
        }

        void variables(TsNode decl, TsNode stmt, Head h, String scope, int parent) {
            List<TsNode> ds = new ArrayList<>();
            for (TsNode d : decl.namedChildren()) {
                if (d.type().equals("variable_declarator")) {
                    ds.add(d);
                }
            }
            for (int i = 0; i < ds.size(); i++) {
                deadline.check();
                TsNode d = ds.get(i);
                TsNode name = d.childByFieldName("name");
                TsNode value = d.childByFieldName("value");
                if (name == null || value == null || !name.type().equals("identifier")) {
                    continue;
                }
                String vt = value.type();
                if (!vt.equals("arrow_function") && !vt.equals("function_expression")
                        && !vt.equals("generator_function")) {
                    continue;
                }
                boolean single = ds.size() == 1;
                int start = single || i == 0 ? h.startLine() : d.startLine();
                int end = single ? stmt.endLine() : d.endLine();
                add("fn", join(scope, nameOf(name)) + "(" + params(value) + ")", returnType(value), start, end,
                        i == 0 ? h.doc() : null, parent);
            }
        }

        // ===== classes, interfaces, enums =====

        void classDecl(TsNode core, TsNode stmt, Head h, String scope, int parent) {
            TsNode nm = core.childByFieldName("name");
            String qname = join(scope, nm == null ? "default" : nameOf(nm));
            int idx = add("cls", qname, null, h.startLine(), stmt.endLine(), h.doc(), parent);
            TsNode body = core.childByFieldName("body");
            if (body != null) {
                classMembers(body, qname, idx);
            }
        }

        /** True when the member {@code m} shares a line with an ERROR node of the same body. */
        static boolean onErrorLine(TsNode m, List<TsNode> errors) {
            for (TsNode e : errors) {
                if (m.startLine() <= e.endLine() && m.endLine() >= e.startLine()) {
                    return true;
                }
            }
            return false;
        }

        void classMembers(TsNode body, String owner, int ownerIdx) {
            List<TsNode> items = body.namedChildren();
            List<TsNode> errors = new ArrayList<>();
            for (TsNode c : items) {
                if (c.type().equals("ERROR")) {
                    errors.add(c);
                }
            }
            for (int i = 0; i < items.size(); i++) {
                deadline.check();
                TsNode m = items.get(i);
                switch (m.type()) {
                    case "method_definition", "method_signature", "abstract_method_signature" -> {
                        if (errors.isEmpty() || !onErrorLine(m, errors)) {
                            method(m, items, i, owner, ownerIdx);
                        }
                    }
                    case "public_field_definition", "field_definition" -> {
                        if (errors.isEmpty() || !onErrorLine(m, errors)) {
                            field(m, items, i, owner, ownerIdx);
                        }
                    }
                    default -> { }
                }
            }
        }

        /** True for a getter or setter: the text between the member start and its name ends with the word get or set. */
        boolean isAccessor(TsNode m, TsNode name) {
            String prefix = text(m.startByte(), name.startByte()).stripTrailing();
            return prefix.matches("(?s).*(^|[\\s*])(get|set)");
        }

        boolean isGetter(TsNode m, TsNode name) {
            String prefix = text(m.startByte(), name.startByte()).stripTrailing();
            return prefix.matches("(?s).*(^|[\\s*])get");
        }

        void method(TsNode m, List<TsNode> items, int i, String owner, int ownerIdx) {
            TsNode nm = m.childByFieldName("name");
            if (nm == null) {
                return;
            }
            Head h = head(items, i);
            String name = nameOf(nm);
            if (nm.type().equals("property_identifier") && name.equals("constructor")) {
                add("ctor", owner + ".constructor(" + params(m) + ")", owner, h.startLine(), m.endLine(), h.doc(), ownerIdx);
                parameterProperties(m, owner, ownerIdx);
            } else if (isAccessor(m, nm)) {
                add("prp", owner + "." + name, isGetter(m, nm) ? returnType(m) : null, h.startLine(), m.endLine(), h.doc(),
                        ownerIdx);
            } else {
                add("mth", owner + "." + name + "(" + params(m) + ")", returnType(m), h.startLine(), m.endLine(), h.doc(),
                        ownerIdx);
            }
        }

        void field(TsNode f, List<TsNode> items, int i, String owner, int ownerIdx) {
            TsNode nm = f.childByFieldName(js ? "property" : "name");
            if (nm == null) {
                return;
            }
            Head h = head(items, i);
            String name = nameOf(nm);
            TsNode value = f.childByFieldName("value");
            if (value != null && (value.type().equals("arrow_function") || value.type().equals("function_expression")
                    || value.type().equals("generator_function"))) {
                add("mth", owner + "." + name + "(" + params(value) + ")", returnType(value), h.startLine(), f.endLine(),
                        h.doc(), ownerIdx);
            } else {
                add("fld", owner + "." + name, null, h.startLine(), f.endLine(), h.doc(), ownerIdx);
            }
        }

        /** {@code constructor(private a: string, readonly b: number)}: one {@code fld} per parameter property. */
        void parameterProperties(TsNode ctor, String owner, int ownerIdx) {
            TsNode list = ctor.childByFieldName("parameters");
            if (list == null) {
                return;
            }
            for (TsNode p : list.namedChildren()) {
                deadline.check();
                if (!p.type().equals("required_parameter") && !p.type().equals("optional_parameter")) {
                    continue;
                }
                TsNode pattern = p.childByFieldName("pattern");
                if (pattern == null || !pattern.type().equals("identifier")) {
                    continue;
                }
                boolean property = false;
                int from = p.startByte();
                for (TsNode c : p.namedChildren()) {
                    if (c.type().equals("accessibility_modifier") || c.type().equals("override_modifier")) {
                        property = true;
                    } else if (c.type().equals("decorator")) {
                        from = Math.max(from, c.endByte());
                    }
                }
                if (!property && text(from, pattern.startByte()).matches("(?s).*\\breadonly\\b.*")) {
                    property = true;
                }
                if (property) {
                    add("fld", owner + "." + text(pattern).trim(), null, p.startLine(), p.endLine(), null, ownerIdx);
                }
            }
        }

        void interfaceDecl(TsNode core, TsNode stmt, Head h, String scope, int parent) {
            TsNode nm = core.childByFieldName("name");
            if (nm == null) {
                return;
            }
            String qname = join(scope, nameOf(nm));
            int idx = add("ifc", qname, null, h.startLine(), stmt.endLine(), h.doc(), parent);
            TsNode body = core.childByFieldName("body");
            if (body == null) {
                return;
            }
            List<TsNode> items = body.namedChildren();
            for (int i = 0; i < items.size(); i++) {
                deadline.check();
                TsNode m = items.get(i);
                switch (m.type()) {
                    case "method_signature" -> method(m, items, i, qname, idx);
                    case "property_signature" -> {
                        TsNode pn = m.childByFieldName("name");
                        if (pn != null) {
                            Head mh = head(items, i);
                            add("prp", qname + "." + nameOf(pn), null, mh.startLine(), m.endLine(), mh.doc(), idx);
                        }
                    }
                    default -> { }
                }
            }
        }

        void enumDecl(TsNode core, TsNode stmt, Head h, String scope, int parent) {
            TsNode nm = core.childByFieldName("name");
            if (nm == null) {
                return;
            }
            String qname = join(scope, nameOf(nm));
            int idx = add("enm", qname, null, h.startLine(), stmt.endLine(), h.doc(), parent);
            TsNode body = core.childByFieldName("body");
            if (body == null) {
                return;
            }
            List<TsNode> items = body.namedChildren();
            for (int i = 0; i < items.size(); i++) {
                deadline.check();
                TsNode m = items.get(i);
                TsNode name;
                switch (m.type()) {
                    case "enum_assignment" -> name = m.childByFieldName("name");
                    case "property_identifier", "string", "computed_property_name", "number" -> name = m;
                    default -> name = null;
                }
                if (name != null) {
                    Head mh = head(items, i);
                    add("ev", qname + "." + nameOf(name), null, mh.startLine(), m.endLine(), mh.doc(), idx);
                }
            }
        }
    }
}
