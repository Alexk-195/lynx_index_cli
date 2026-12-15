// @file_purpose Pure C++ element extractor: C++ source bytes (.cpp .cc .cxx .hpp .hh .hxx, .h with h_language cpp) in, list of Element out (namespaces, classes, structs, enums, methods, constructors, functions, fields) via Tree-sitter, no database.
// @keywords CppElementExtractor PARSER_VERSION ExtractionException namespace_definition template_declaration qualified_identifier operator_cast CV_EXPORTS out-of-line
package lynxindex.parsing;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Extracts the structural elements of one C++ file. Pure function of the bytes: no database, no files. Mirrors
 * {@link CElementExtractor} and {@link JavaElementExtractor}; the rules below are what differs or is new.
 *
 * <p>Rules (ticket 2500; any change bumps {@link #PARSER_VERSION}):
 * <ul>
 * <li>Kinds: {@code ns} namespace, {@code cls} class, {@code st} struct and union, {@code enm} enum (also
 * {@code enum class}), {@code ev} enumerator, {@code mth} member function (also destructors, operators and conversion
 * operators), {@code ctor} constructor, {@code fn} function, {@code fld} data member. {@code prp} is not used.</li>
 * <li>Qualified names use {@code ::}: namespaces and class nesting are part of the name ({@code myapp::Client}),
 * members are {@code myapp::Client::port}. A function is {@code scope::name(param types)} with the parameter types as
 * written and the parameter names and default arguments removed, followed by the cv/ref qualifiers of the function
 * ({@code myapp::Client::connect(std::string) const}, {@code get() const &}). {@code noexcept}, {@code override},
 * {@code final}, {@code = 0}, {@code = default}, {@code = delete} and trailing return types are not part of the name.
 * The return type is the text of the specifiers (without storage class, {@code virtual}, {@code explicit},
 * {@code constexpr}, attributes) plus the declarator text around the name, or the trailing return type; a constructor's
 * return type is the qualified class name, a destructor's is {@code void}.</li>
 * <li>Templates: the {@code template <...>} header is not part of the name and not of anything else, but the element
 * range (start line, doc attachment) is the whole template declaration. {@code template<> class Box<int>} and
 * {@code Box<T*>} are named as written ({@code Box<int>}, {@code Box<T*>}), so every specialization has its own key;
 * {@code template<> void f<int>(int)} is {@code f<int>(int)}. A member of a class template defined out of line keeps
 * the qualifier as written ({@code Box<T>::get() const}).</li>
 * <li>Namespaces: one {@code ns} element per namespace definition ({@code namespace a::b {}} is one element named
 * {@code a::b}); reopened namespaces are separate elements, kept apart by their start line. An anonymous namespace is
 * named {@code (anonymous)} and its members {@code ns::(anonymous)::name}. Inline namespaces are ordinary ones.
 * Namespace aliases and {@code using}/{@code typedef}/alias declarations are not elements.</li>
 * <li>Out-of-line member definitions ({@code void Client::connect(...) const {...}}) are elements of their own, not merged
 * with the in-class declaration; inside {@code namespace myapp {}} the enclosing namespaces are prepended
 * ({@code myapp::Client::connect(...) const}), a leading {@code ::} suppresses that. Kind: {@code ctor} when the
 * name equals the last qualifier, {@code mth} otherwise, except {@code fn} when the qualifier is a namespace that this
 * file defined (a {@code void myapp::f() {}} whose namespace lives in a header is a {@code mth}: the grammar cannot
 * tell and the file has no declaration to ask). Their parent is the enclosing namespace element or none.</li>
 * <li>In-class declarations without body are elements ({@code mth}/{@code ctor}); namespace-scope function prototypes
 * are not (as in C), nor are variables and {@code friend} declarations (also friend functions defined in the class). Defaulted and
 * deleted members are ordinary elements. Function bodies are never scanned: lambdas and local classes are not elements.</li>
 * <li>Enumerators are named under the enum ({@code E::A}, {@code Color::Red}) for scoped and unscoped enums alike;
 * the enumerators of an anonymous enum are named in the enclosing scope. Anonymous struct/union members are flattened
 * into the enclosing class, with a declarator ({@code struct {int x;} pos;}) the members are {@code C::pos::x} under
 * the field; {@code typedef struct {...} Name} is a {@code st} named {@code Name}; any other unnamed class is not an
 * element. Nested types are elements named {@code Outer::Inner} with the enclosing class as parent.</li>
 * <li>Doc comment, among the comments directly before the declaration (one run, not the trailing comment of the
 * previous declaration, not {@code /**<}, {@code ///<}, {@code //!<}): the nearest of a {@code /** *}{@code /} or
 * {@code /*! *}{@code /} block (a blank line does not detach it, like Java) or a run of consecutive {@code ///}
 * / {@code //!} lines that ends on the line directly before the declaration; else the nearest plain block comment that ends
 * on the line directly before. Plain {@code //} comments (and {@code ////}) never count. Doc text of line comments:
 * the marker and one space removed per line, lines joined by newline. Preprocessor lines other than
 * {@code #if}/{@code #else}/{@code #endif} break the attachment.</li>
 * <li>Preprocessor branches and {@code extern "C" {}} are transparent: every branch is indexed. Macros are not
 * expanded, with the limits of {@link CElementExtractor}: macro-wrapped declarations produce nothing; an export macro in a class head
 * ({@code class CV_EXPORTS Foo : public Bar {...}}) makes the grammar read a function definition, so that class and its
 * members are lost; a macro before a function return type ({@code CV_EXPORTS void f()}) loses that function.
 * Ticket 2434 (PARSER_VERSION 2) overwrites more macro bytes with spaces before parsing: that class-head macro,
 * lower-case {@code __name__} qualifiers not followed by {@code (} ({@code __device__ __forceinline__ static bool f()}),
 * and an all-caps macro with an underscore starting a line before an out-of-line {@code Qual::name(} definition
 * ({@code GHC_INLINE path::path(..) : _x(..) {}}). A data member named like its class ({@code NON_COPYABLE(Foo)}) is
 * never emitted. A macro before the return type of a free function or in-class declaration is still a limit.
 * Two elements with the same (kind, name, start line) fail the file.</li>
 * <li>Errors: ERROR nodes are skipped with their content, a top-level ERROR node is recovered like in C; a file with
 * directives, macros or declarations but no element yields an empty list, only a non-blank file that is nothing
 * but ERROR nodes, comments and directive junk throws.</li>
 * </ul>
 *
 * <p>The parser name is {@code cpp@<PARSER_VERSION>}. This constant is the single source of truth
 * ({@link ParserRegistry} reads it): ANY change to the rules above or to the C++ grammar build bumps it, in the same
 * commit, so that stored elements are reparsed.
 */
public final class CppElementExtractor extends AbstractElementExtractor {
    private CppElementExtractor() {}

    /** The {@code <n>} of the parser name {@code cpp@<n>}. Bump on every rule or grammar change. */
    public static final int PARSER_VERSION = 2;

    /** Extracts the elements of a C++ file given as UTF-8 bytes. */
    public static List<Element> extract(byte[] source) {
        return extract(source, ParseDeadline.NONE);
    }

    /** Like {@link #extract(byte[])} under a {@link ParseDeadline}: parse and walk stop once it has expired. */
    public static List<Element> extract(byte[] source, ParseDeadline deadline) {
        try (TsParser parser = TsParser.forCpp()) {
            return extract(parser, source, deadline);
        }
    }

    /** Like {@link #extract(byte[])} with a caller-owned C++ parser (see {@link TsParser#forCpp()}). */
    public static List<Element> extract(TsParser parser, byte[] source) {
        return extract(parser, source, ParseDeadline.NONE);
    }

    /**
     * Like {@link #extract(TsParser, byte[])} under a {@link ParseDeadline}.
     *
     * @throws ExtractionException if the file cannot be parsed at all or two elements share (kind, name, start line)
     */
    public static List<Element> extract(TsParser parser, byte[] source, ParseDeadline deadline) {
        try (TsTree tree = parser.parse(CppMacroBlanker.blankMacros(source), deadline)) {
            TsNode root = tree.root();
            Run run = new Run(source, deadline);
            List<TsNode> top = run.items(root.namedChildren(), new Scope("", -1, null, null), true);
            if (run.out.isEmpty() && root.hasError() && !isBlank(source)
                    && top.stream().allMatch(n -> JUNK.contains(n.type()))) {
                throw new ExtractionException("C++ file cannot be parsed: no declaration or directive recognised");
            }
            run.checkUnique();
            return List.copyOf(run.out);
        }
    }

    /** Class name without template arguments and qualifiers. */
    private static String simpleName(String className) {
        if (className == null) {
            return "";
        }
        int lt = className.indexOf('<');
        String s = lt < 0 ? className : className.substring(0, lt);
        int c = s.lastIndexOf("::");
        return (c < 0 ? s : s.substring(c + 2)).trim();
    }

    private static final Set<String> JUNK = Set.of("ERROR", "comment", "preproc_directive", "preproc_arg");
    private static final Set<String> AGGREGATES = Set.of("struct_specifier", "union_specifier", "enum_specifier",
            "class_specifier");
    private static final Set<String> DECLARATORS = Set.of("identifier", "field_identifier", "type_identifier",
            "pointer_declarator", "array_declarator", "function_declarator", "parenthesized_declarator",
            "attributed_declarator", "init_declarator", "reference_declarator");

    /**
     * Where a declaration sits: {@code prefix} is the qualified name of the enclosing namespace or class (empty at
     * file level), {@code parent} its element index (-1 = none), {@code className} the simple name of the enclosing
     * class (null outside a class; decides constructors) and {@code classQname} its qualified name.
     */
    private record Scope(String prefix, int parent, String className, String classQname) {
        boolean inClass() {
            return className != null;
        }

        String join(String name) {
            return prefix.isEmpty() ? name : prefix + "::" + name;
        }
    }

    private static final class Run extends CppDeclarators {
        /** Qualified names of the namespaces defined so far in this file (to tell {@code ns::f} from {@code Class::f}). */
        final Set<String> namespaces = new HashSet<>();

        Run(byte[] src, ParseDeadline deadline) {
            super(src, deadline);
        }



        // ===== sibling lists and doc comments =====



        // ===== declarations =====

        /** Handles the children of a translation unit, namespace or class body. Returns the flattened items. */
        List<TsNode> items(List<TsNode> kids, Scope sc, boolean recover) {
            List<TsNode> items = flatten(kids, recover);
            for (int i = 0; i < items.size(); i++) {
                deadline.check();
                TsNode n = items.get(i);
                if (n.type().equals("comment")) {
                    continue;
                }
                declaration(n, n, null, i, items, sc);
            }
            return items;
        }

        /**
         * One declaration. {@code range} is the node whose lines the element spans (the outermost template
         * declaration for templated ones); the doc is computed once from the sibling list for the outermost node.
         */
        void declaration(TsNode n, TsNode range, Doc doc0, int index, List<TsNode> items, Scope sc) {
            switch (n.type()) {
                case "namespace_definition" -> namespace(n, docFor(items, index), sc);
                case "template_declaration" -> {
                    TsNode inner = null;
                    for (TsNode c : n.namedChildren()) {
                        String t = c.type();
                        if (!t.equals("template_parameter_list") && !t.equals("requires_clause")
                                && !t.equals("comment") && !t.equals("ERROR")) {
                            inner = c;
                        }
                    }
                    if (inner != null) {
                        declaration(inner, range, doc0 != null ? doc0 : docFor(items, index), index, items, sc);
                    }
                }
                case "function_definition" -> function(n, range, doc0 != null ? doc0 : docFor(items, index), sc);
                case "declaration" -> {
                    TsNode t = n.childByFieldName("type");
                    if (sc.inClass() && declaresFunction(n)) {
                        function(n, range, doc0 != null ? doc0 : docFor(items, index), sc);
                    } else if (t != null && AGGREGATES.contains(t.type())) {
                        aggregate(t, range, doc0 != null ? doc0 : docFor(items, index), sc, null, declaratorsOf(n, t));
                    }
                }
                case "field_declaration" -> {
                    if (declaresFunction(n)) {
                        function(n, range, doc0 != null ? doc0 : docFor(items, index), sc);
                    } else {
                        field(n, range, doc0 != null ? doc0 : docFor(items, index), sc);
                    }
                }
                case "type_definition" -> {
                    TsNode t = n.childByFieldName("type");
                    if (t != null && AGGREGATES.contains(t.type())) {
                        TsNode d = n.childByFieldName("declarator");
                        TsNode name = d == null ? null : nameOf(d);
                        aggregate(t, range, doc0 != null ? doc0 : docFor(items, index), sc,
                                name == null ? null : text(name).trim(), List.of());
                    }
                }
                case "struct_specifier", "union_specifier", "enum_specifier", "class_specifier" ->
                    aggregate(n, range, doc0 != null ? doc0 : docFor(items, index), sc, null, List.of());
                default -> { }
            }
        }

        void namespace(TsNode n, Doc doc, Scope sc) {
            TsNode nameNode = n.childByFieldName("name");
            if (nameNode == null) {
                for (TsNode c : n.namedChildren()) {
                    if (c.type().equals("namespace_identifier") || c.type().equals("nested_namespace_specifier")) {
                        nameNode = c;
                        break;
                    }
                }
            }
            String name = nameNode == null ? "(anonymous)" : collapse(text(nameNode));
            String qname = sc.join(name);
            int idx = add("ns", qname, null, n, doc, sc.parent);
            String path = sc.prefix;
            for (String part : name.split("::")) {
                path = path.isEmpty() ? part.trim() : path + "::" + part.trim();
                namespaces.add(path);
            }
            TsNode body = n.childByFieldName("body");
            if (body == null) {
                for (TsNode c : n.namedChildren()) {
                    if (c.type().equals("declaration_list")) {
                        body = c;
                    }
                }
            }
            if (body != null) {
                items(body.namedChildren(), new Scope(qname, idx, null, null), false);
            }
        }

        /** True when the declarator of a (field) declaration is a function, not a data member or function pointer. */
        boolean declaresFunction(TsNode n) {
            return functionDeclarator(n) != null || conversionOperator(n) != null;
        }

        /** Child declarators of a declaration that carry the declared names. */
        List<TsNode> declaratorsOf(TsNode decl, TsNode type) {
            List<TsNode> decls = new ArrayList<>();
            for (TsNode c : decl.namedChildren()) {
                if (DECLARATORS.contains(c.type()) && !same(c, type)) {
                    decls.add(c);
                }
            }
            return decls;
        }

        /**
         * A class, struct, union or enum with a body. {@code fallbackName} (typedef name) is used when the specifier
         * has no tag; {@code decls} are the declarators that follow the closing brace ({@code struct {..} a, b;}).
         */
        void aggregate(TsNode spec, TsNode range, Doc doc, Scope sc, String fallbackName, List<TsNode> decls) {
            TsNode body = spec.childByFieldName("body");
            if (body == null) {
                return;
            }
            boolean isEnum = spec.type().equals("enum_specifier");
            TsNode tagNode = spec.childByFieldName("name");
            String tag = tagNode != null ? collapse(text(tagNode)) : fallbackName;
            if (tag == null || tag.isEmpty()) {
                unnamed(spec, body, range, doc, sc, decls);
                return;
            }
            String kind = isEnum ? "enm" : spec.type().equals("class_specifier") ? "cls" : "st";
            String qname = sc.join(tag);
            int idx = add(kind, qname, null, range, doc, sc.parent);
            if (isEnum) {
                enumerators(body, qname, idx);
            } else {
                members(body, new Scope(qname, idx, simpleName(tag), qname));
            }
        }

        /** An aggregate without a tag and typedef name: its members belong to the enclosing scope or its declarator. */
        void unnamed(TsNode spec, TsNode body, TsNode range, Doc doc, Scope sc, List<TsNode> decls) {
            boolean isEnum = spec.type().equals("enum_specifier");
            if (decls.isEmpty()) {
                if (isEnum) {
                    enumerators(body, sc.prefix.isEmpty() ? null : sc.prefix, sc.parent, true);
                } else if (sc.inClass()) {
                    members(body, sc); // anonymous struct or union member: flattened into the class
                }
                return;
            }
            boolean membersDone = false;
            for (TsNode d : decls) {
                TsNode name = nameOf(d);
                String nm = name == null ? "" : text(name).trim();
                if (nm.isEmpty()) {
                    continue;
                }
                int idx = sc.inClass() ? add("fld", sc.join(nm), null, range, doc, sc.parent) : -1;
                if (!membersDone) {
                    membersDone = true;
                    if (isEnum) {
                        enumerators(body, sc.prefix.isEmpty() ? null : sc.prefix, sc.parent, true);
                    } else if (sc.inClass()) {
                        members(body, new Scope(sc.join(nm), idx, simpleName(nm), sc.join(nm)));
                    }
                }
            }
        }

        static String simpleName(String tag) {
            String t = tag;
            int lt = t.indexOf('<');
            if (lt >= 0) {
                t = t.substring(0, lt);
            }
            int c = t.lastIndexOf("::");
            return (c >= 0 ? t.substring(c + 2) : t).trim();
        }

        void enumerators(TsNode body, String qname, int parent) {
            enumerators(body, qname, parent, false);
        }

        /** {@code scopeOnly}: the names are {@code qname::NAME} of the enclosing scope (anonymous enum), not under an enum. */
        void enumerators(TsNode body, String qname, int parent, boolean scopeOnly) {
            List<TsNode> items = flatten(body.namedChildren(), false);
            for (int i = 0; i < items.size(); i++) {
                deadline.check();
                TsNode n = items.get(i);
                if (!n.type().equals("enumerator")) {
                    continue;
                }
                TsNode name = n.childByFieldName("name");
                if (name == null) {
                    continue;
                }
                String nm = text(name).trim();
                add("ev", qname == null ? nm : qname + "::" + nm, null, n, docFor(items, i), parent);
            }
        }

        /** Members of a class body; the scope is the class. */
        void members(TsNode body, Scope cls) {
            List<TsNode> items = flatten(body.namedChildren(), false);
            for (int i = 0; i < items.size(); i++) {
                deadline.check();
                TsNode n = items.get(i);
                if (n.type().equals("comment") || n.type().equals("friend_declaration")) {
                    continue;
                }
                declaration(n, n, null, i, items, cls);
            }
        }

        void field(TsNode f, TsNode range, Doc doc, Scope cls) {
            if (!cls.inClass()) {
                return;
            }
            TsNode type = f.childByFieldName("type");
            List<TsNode> decls = declaratorsOf(f, type);
            TsNode body = type != null && AGGREGATES.contains(type.type()) ? type.childByFieldName("body") : null;
            if (body != null) {
                // a type defined in the member declaration: tagged ones are elements, unnamed ones flatten or hang
                // under the declarator
                aggregate(type, range, doc, cls, null, decls);
                if (type.childByFieldName("name") == null) {
                    return;
                }
            }
            for (TsNode d : decls) {
                TsNode name = nameOf(d); // a function pointer member ("void (*cb)(int)") is a plain field
                String nm = name == null ? "" : text(name).trim();
                // NON_COPYABLE(Foo) in a class body reads as a declaration "Foo" of type NON_COPYABLE: not a member
                if (!nm.isEmpty() && !nm.equals(simpleName(cls.className()))) {
                    add("fld", cls.join(nm), null, range, doc, cls.parent);
                }
            }
        }


        // ===== functions =====


        void function(TsNode decl, TsNode range, Doc doc, Scope sc) {
            TsNode fd = functionDeclaratorOf(decl);
            TsNode cast = fd == null ? conversionOperatorOf(decl) : null;
            if (fd == null && cast == null) {
                return;
            }
            TsNode nameNode;
            TsNode paramsOwner;
            String castType = null;
            TsNode nameStartNode;
            if (fd != null) {
                nameNode = fd.childByFieldName("declarator");
                paramsOwner = fd;
                nameStartNode = nameNode;
            } else {
                nameNode = cast;
                paramsOwner = null;
                for (TsNode c : cast.namedChildren()) {
                    if (c.type().equals("abstract_function_declarator")) {
                        paramsOwner = c;
                    }
                }
                TsNode ct = cast.childByFieldName("type");
                castType = ct == null ? "" : collapse(text(ct));
                nameStartNode = cast;
                // a qualified conversion operator: the name node is the whole qualified_identifier
                for (TsNode c : decl.namedChildren()) {
                    if (c.type().equals("qualified_identifier")) {
                        nameNode = c;
                        nameStartNode = c;
                    }
                }
            }
            Name nm = splitName(nameNode);
            String simple;
            TsNode last = nm.last();
            switch (last.type()) {
                case "operator_cast" -> {
                    TsNode ct = last.childByFieldName("type");
                    simple = "operator " + (ct == null ? "" : collapse(text(ct)));
                }
                case "destructor_name" -> simple = collapse(text(last)).replaceAll("~\\s+", "~");
                default -> simple = collapse(text(last));
            }
            boolean destructor = simple.startsWith("~");
            // scope of the declaration and its kind
            String qual = String.join("::", nm.qualifiers());
            String prefixQ;
            String kind;
            String className;
            if (nm.qualifiers().isEmpty()) {
                prefixQ = sc.prefix;
                className = sc.className();
                if (sc.inClass()) {
                    kind = !destructor && simple.equals(className) ? "ctor" : "mth";
                } else {
                    kind = "fn";
                }
            } else {
                prefixQ = nm.global() ? qual : sc.join(qual);
                String lastQual = simpleName(nm.qualifiers().get(nm.qualifiers().size() - 1));
                className = lastQual;
                if (!destructor && simple.equals(lastQual)) {
                    kind = "ctor";
                } else if (namespaces.contains(prefixQ)) {
                    kind = "fn";
                } else {
                    kind = "mth";
                }
            }
            String classQname = sc.inClass() && nm.qualifiers().isEmpty() ? sc.classQname() : prefixQ;
            // parameter types and trailing cv/ref qualifiers
            TsNode ps = paramsOwner == null ? null : paramsOwner.childByFieldName("parameters");
            StringBuilder sig = new StringBuilder(simple).append('(').append(ps == null ? "" : params(ps)).append(')');
            if (paramsOwner != null) {
                for (TsNode c : paramsOwner.namedChildren()) {
                    if (c.type().equals("type_qualifier") || c.type().equals("ref_qualifier")) {
                        sig.append(' ').append(collapse(text(c)));
                    }
                }
            }
            String qname = (prefixQ.isEmpty() ? "" : prefixQ + "::") + sig;
            // return type
            String ret;
            if (kind.equals("ctor")) {
                ret = classQname;
            } else if (destructor) {
                ret = "void";
            } else if (cast != null) {
                ret = castType;
            } else {
                ret = returnType(decl, fd, nameNode);
            }
            add(kind, qname, ret == null || ret.isEmpty() ? null : ret, range, doc, sc.parent);
        }

        TsNode functionDeclaratorOf(TsNode decl) {
            return functionDeclarator(decl);
        }

        TsNode conversionOperatorOf(TsNode decl) {
            return conversionOperator(decl);
        }
    }
}
