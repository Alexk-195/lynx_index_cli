// @file_purpose Pure C element extractor: C source bytes (.c, .h) in, list of Element out (functions, structs/unions, enums, enum values, struct fields) via Tree-sitter, no database.
// @keywords CElementExtractor PARSER_VERSION ExtractionException extract function_definition struct_specifier enum_specifier K&R SYSCALL_DEFINE ifdef enumerator
package lynxindex.parsing;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Extracts the structural elements of one C file. Pure function of the bytes: no database, no files.
 *
 * <p>Rules (ticket 2490; they mirror {@link JavaElementExtractor} where they apply):
 * <ul>
 * <li>Kinds: {@code fn} function definition, {@code st} struct or union (by tag), {@code enm} enum,
 * {@code ev} enumerator, {@code fld} struct/union member (one per declarator). Prototypes, variables, typedefs and
 * macros are not elements.</li>
 * <li>Function qualified name: {@code name(type, type)} with the parameter types as written and the parameter
 * names removed ({@code sched_init(struct rq *, int)}, {@code (void)} stays {@code (void)}); K&amp;R definitions take
 * the types from their declaration list ({@code int} when undeclared). Return type: the specifiers without storage
 * class and attributes plus the declarator part around the name ({@code struct rq *}, {@code void (*)(int)}).</li>
 * <li>Struct, union and enum: named by the tag. {@code typedef struct {...} Name} (no tag) is named by the typedef
 * name; an untagged struct that is not under a typedef is not an element. A nested struct with a tag is an element
 * named by that tag (C scoping) whose parent is the enclosing struct. Members of an anonymous struct/union without
 * declarator are flattened into the enclosing struct; with a declarator ({@code struct {..} pos;}) they are named
 * {@code outer.pos.member} under the field {@code outer.pos}. Field name: {@code Struct.field}; unnamed bit-field
 * padding is skipped. Enumerator name: {@code Tag.NAME}, bare {@code NAME} for an anonymous enum (root element).</li>
 * <li>Line range: the whole declaration as the grammar sees it, so {@code static}, {@code inline}, {@code typedef}
 * and attribute macros that the grammar attaches to the declaration are included in {@code start_line}.</li>
 * <li>Doc comment: among the comments directly before the declaration (comments of one run, not the trailing
 * comment of the previous declaration, not {@code /**<}): the nearest {@code /** ... *}{@code /} (or
 * {@code /*!}), else the nearest plain block comment when it ends on the line before the declaration.
 * {@code //} comments never count. An {@code #ifdef}/{@code #else}/{@code #endif} line does not break the
 * attachment; any other preprocessor line ({@code #define}, {@code #include}) does.</li>
 * <li>{@code #ifdef}/{@code #if}/{@code #else} branches and {@code extern "C" {}} blocks are transparent: every
 * branch is indexed. Two elements with the same (kind, name, start line) fail the file.</li>
 * <li>A file that holds directives, macros or declarations but no element yields an empty list (no failure); only a
 * non-blank file with a syntax error whose top level is nothing but {@code ERROR} nodes and comments throws. This is
 * more tolerant than the Java rule on purpose: kernel style headers are full of macro-only content (ticket 2490
 * result, section on failures). A top-level {@code ERROR} node (an unbalanced {@code #if} or a stray brace can make
 * a whole file one {@code ERROR}) is recovered: its children are processed as if they stood in its place; ERROR
 * nodes deeper down are skipped with their content.</li>
 * <li>A member written as {@code MACRO(type name, ...)} is not a member (a function declarator directly on a member
 * name is not valid C): skipped. Members of {@code struct {..} a, b;} are listed once, under {@code a}.</li>
 * <li>Macro-wrapped definitions ({@code SYSCALL_DEFINE3(read, ...) { }}) are not functions to the grammar: no
 * element, the file does not fail. Nodes of type {@code ERROR} are skipped with everything inside.</li>
 * </ul>
 *
 * <p>The parser name is {@code c@<PARSER_VERSION>}. This constant is the single source of truth
 * ({@link ParserRegistry} reads it): ANY change to the rules above or to the C grammar build bumps it, in the same
 * commit, so that stored elements are reparsed.
 */
public final class CElementExtractor extends AbstractElementExtractor {
    private CElementExtractor() {}

    /** The {@code <n>} of the parser name {@code c@<n>}. Bump on every rule or grammar change. */
    public static final int PARSER_VERSION = 1;

    /** Extracts the elements of a C file given as UTF-8 bytes. */
    public static List<Element> extract(byte[] source) {
        return extract(source, ParseDeadline.NONE);
    }

    /**
     * Like {@link #extract(byte[])} under a {@link ParseDeadline} (ticket 2453): the native parse and the walk
     * over the tree stop with {@link ParseDeadline.ParseTimeoutException} once it has expired.
     */
    public static List<Element> extract(byte[] source, ParseDeadline deadline) {
        try (TsParser parser = TsParser.forC()) {
            return extract(parser, source, deadline);
        }
    }

    /**
     * Like {@link #extract(byte[])} with a caller-owned C parser (see {@link TsParser#forC()}), so a batch can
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
            // an unbalanced #if or a stray brace can make the whole file one ERROR node; its children are
            // still the recognised declarations, so they are processed like the children of the translation unit
            List<TsNode> top = run.items(root.namedChildren(), -1);
            if (run.out.isEmpty() && root.hasError() && !isBlank(source)
                    && top.stream().allMatch(n -> JUNK.contains(n.type()))) {
                throw new ExtractionException("C file cannot be parsed: no declaration or directive recognised");
            }
            run.checkUnique();
            return List.copyOf(run.out);
        }
    }

    /** Top-level nodes that carry no structure: a file of nothing else, with an error, is not C. */
    private static final Set<String> JUNK = Set.of("ERROR", "comment", "preproc_directive", "preproc_arg");
    private static final Set<String> AGGREGATES = Set.of("struct_specifier", "union_specifier", "enum_specifier");
    private static final Set<String> DECLARATORS = Set.of("identifier", "field_identifier", "type_identifier",
            "pointer_declarator", "array_declarator", "function_declarator", "parenthesized_declarator",
            "attributed_declarator", "init_declarator");
    private static final Set<String> NOT_RETURN_TYPE = Set.of("storage_class_specifier", "ERROR", "comment",
            "attribute_specifier", "attribute_declaration", "ms_declspec_modifier", "ms_call_modifier");

    private static final class Run extends CFamilyWalk {
        Run(byte[] src, ParseDeadline deadline) {
            super(src, deadline);
        }

        // ===== text helpers =====

        // ===== sibling lists and doc comments =====

        Doc docFor(List<TsNode> items, int i) {
            int j = i - 1;
            while (j >= 0 && items.get(j).type().equals("comment")) {
                j--;
            }
            TsNode prev = j >= 0 ? items.get(j) : null;
            List<TsNode> cands = new ArrayList<>();
            for (int k = j + 1; k < i; k++) {
                TsNode c = items.get(k);
                String s = text(c);
                boolean trailing = prev != null && c.startLine() <= prev.endLine();
                if (!trailing && !s.startsWith("/**<") && !s.startsWith("/*!<") && !s.startsWith("//")) {
                    cands.add(c);
                } else if (!trailing && s.startsWith("//")) {
                    cands.add(c); // kept as a candidate so that it blocks the plain-block fallback
                }
            }
            for (int k = cands.size() - 1; k >= 0; k--) {
                String s = text(cands.get(k));
                if ((s.startsWith("/**") && !s.startsWith("/**/")) || s.startsWith("/*!")) {
                    return new Doc(docText(s), cands.get(k).startLine(), cands.get(k).endLine());
                }
            }
            if (!cands.isEmpty()) {
                TsNode last = cands.get(cands.size() - 1);
                String s = text(last);
                if (s.startsWith("/*") && last.endLine() >= items.get(i).startLine() - 1) {
                    return new Doc(docText(s), last.startLine(), last.endLine());
                }
            }
            return null;
        }

        /** Comment text without the opening and closing markers and the leading star of each line. */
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

        // ===== declarations =====

        /** Handles the children of a translation unit (or an expanded block). */
        List<TsNode> items(List<TsNode> kids, int parent) {
            List<TsNode> items = flatten(kids, true);
            for (int i = 0; i < items.size(); i++) {
                deadline.check();
                TsNode n = items.get(i);
                switch (n.type()) {
                    case "function_definition" -> function(n, docFor(items, i));
                    case "declaration" -> {
                        TsNode t = n.childByFieldName("type");
                        if (t != null && AGGREGATES.contains(t.type())) {
                            aggregate(t, n, docFor(items, i), parent, null);
                        }
                    }
                    case "type_definition" -> {
                        TsNode t = n.childByFieldName("type");
                        if (t != null && AGGREGATES.contains(t.type())) {
                            TsNode d = n.childByFieldName("declarator");
                            TsNode name = d == null ? null : nameOf(d);
                            aggregate(t, n, docFor(items, i), parent, name == null ? null : text(name).trim());
                        }
                    }
                    case "struct_specifier", "union_specifier", "enum_specifier" ->
                        aggregate(n, n, docFor(items, i), parent, null);
                    default -> { }
                }
            }
            return items;
        }

        /**
         * A struct, union or enum with a body. {@code range} is the node whose lines the element spans.
         * {@code fallbackName} (typedef name) is used when the specifier has no tag.
         */
        void aggregate(TsNode spec, TsNode range, Doc doc, int parent, String fallbackName) {
            TsNode body = spec.childByFieldName("body");
            if (body == null) {
                return;
            }
            TsNode tagNode = spec.childByFieldName("name");
            String tag = tagNode != null ? text(tagNode).trim() : fallbackName;
            boolean isEnum = spec.type().equals("enum_specifier");
            if (tag == null || tag.isEmpty()) {
                if (isEnum) {
                    enumerators(body, null, -1);
                }
                return;
            }
            int idx = add(isEnum ? "enm" : "st", tag, null, range, doc, parent);
            if (isEnum) {
                enumerators(body, tag, idx);
            } else {
                members(body, tag, idx);
            }
        }

        void enumerators(TsNode body, String tag, int parent) {
            List<TsNode> items = flatten(body.namedChildren());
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
                add("ev", tag == null ? nm : tag + "." + nm, null, n, docFor(items, i), parent);
            }
        }

        /** Fields of a struct or union body under {@code prefix} with element index {@code owner} as parent. */
        void members(TsNode body, String prefix, int owner) {
            List<TsNode> items = flatten(body.namedChildren());
            for (int i = 0; i < items.size(); i++) {
                deadline.check();
                TsNode n = items.get(i);
                if (n.type().equals("field_declaration")) {
                    field(n, docFor(items, i), prefix, owner);
                }
            }
        }

        void field(TsNode f, Doc doc, String prefix, int owner) {
            TsNode type = f.childByFieldName("type");
            List<TsNode> decls = new ArrayList<>();
            for (TsNode c : f.namedChildren()) {
                if (DECLARATORS.contains(c.type()) && !same(c, type)) {
                    decls.add(c);
                }
            }
            TsNode body = type != null && AGGREGATES.contains(type.type()) ? type.childByFieldName("body") : null;
            boolean isEnum = body != null && type.type().equals("enum_specifier");
            boolean tagged = body != null && type.childByFieldName("name") != null;
            if (tagged) {
                aggregate(type, f, doc, owner, null);
            } else if (body != null && decls.isEmpty()) {
                if (isEnum) {
                    enumerators(body, null, -1);
                } else {
                    members(body, prefix, owner);
                }
                return;
            }
            boolean membersDone = false;
            for (TsNode d : decls) {
                if (d.type().equals("function_declarator") && d.childByFieldName("declarator") != null
                        && d.childByFieldName("declarator").type().equals("field_identifier")) {
                    continue; // "NAME(args)" member: a wrapper macro the grammar misreads, not a C member
                }
                TsNode name = nameOf(d);
                String nm = name == null ? "" : text(name).trim();
                if (nm.isEmpty()) {
                    continue;
                }
                int idx = add("fld", prefix + "." + nm, null, f, doc, owner);
                if (body != null && !tagged && !membersDone) {
                    membersDone = true; // "struct {..} a, b;": the members are listed once, under the first name
                    if (isEnum) {
                        enumerators(body, null, -1);
                    } else {
                        members(body, prefix + "." + nm, idx);
                    }
                }
            }
        }

        // ===== declarators =====

        /** Next declarator inside a declarator, or null. */
        TsNode inner(TsNode d) {
            TsNode x = d.childByFieldName("declarator");
            if (x != null) {
                return x;
            }
            if (d.type().equals("parenthesized_declarator") || d.type().equals("attributed_declarator")) {
                for (TsNode c : d.namedChildren()) {
                    if (!c.type().equals("comment") && !c.type().equals("attribute_declaration")
                            && !c.type().equals("attribute_specifier")) {
                        return c;
                    }
                }
            }
            return null;
        }

        /** The declared identifier of a declarator (innermost), or null for abstract declarators. */
        TsNode nameOf(TsNode d) {
            TsNode cur = d;
            while (cur != null) {
                String t = cur.type();
                if (t.equals("identifier") || t.equals("field_identifier") || t.equals("type_identifier")) {
                    return cur;
                }
                cur = inner(cur);
            }
            return null;
        }

        /** The function_declarator whose declarator is the plain function name. */
        TsNode functionDeclarator(TsNode d) {
            TsNode cur = d;
            while (cur != null) {
                if (cur.type().equals("function_declarator")) {
                    TsNode x = cur.childByFieldName("declarator");
                    if (x != null && x.type().equals("identifier")) {
                        return cur;
                    }
                }
                cur = inner(cur);
            }
            return null;
        }

        /** Source text of {@code n} with the bytes [cutFrom, cutTo) removed, whitespace collapsed. */
        String withoutRange(TsNode n, int cutFrom, int cutTo) {
            if (cutFrom < n.startByte() || cutTo > n.endByte()) {
                return collapse(text(n));
            }
            return collapse(text(n.startByte(), cutFrom) + text(cutTo, n.endByte()));
        }

        void function(TsNode fn, Doc doc) {
            TsNode decl = fn.childByFieldName("declarator");
            if (decl == null) {
                return;
            }
            TsNode fd = functionDeclarator(decl);
            if (fd == null) {
                return;
            }
            TsNode name = fd.childByFieldName("declarator");
            // return type: specifiers before the declarator + declarator text without "name(params)"
            StringBuilder ret = new StringBuilder();
            for (TsNode c : fn.namedChildren()) {
                if (c.startByte() >= decl.startByte()) {
                    break;
                }
                if (!NOT_RETURN_TYPE.contains(c.type())) {
                    ret.append(text(c)).append(' ');
                }
            }
            ret.append(withoutRange(decl, name.startByte(), fd.endByte()));
            String returnType = collapse(ret.toString());
            if (returnType.isEmpty()) {
                returnType = "int";
            }
            TsNode ps = fd.childByFieldName("parameters");
            String qname = text(name).trim() + "(" + (ps == null ? "" : params(ps, fn)) + ")";
            add("fn", qname, returnType, fn, doc, -1);
        }

        String params(TsNode list, TsNode fn) {
            List<String> ps = new ArrayList<>();
            Map<String, String> knr = null;
            for (TsNode p : list.namedChildren()) {
                switch (p.type()) {
                    case "parameter_declaration" -> {
                        TsNode d = p.childByFieldName("declarator");
                        TsNode name = d == null ? null : nameOf(d);
                        ps.add(name == null ? collapse(text(p)) : withoutRange(p, name.startByte(), name.endByte()));
                    }
                    case "variadic_parameter" -> ps.add("...");
                    case "identifier" -> {
                        if (knr == null) {
                            knr = knrTypes(fn);
                        }
                        ps.add(knr.getOrDefault(text(p).trim(), "int"));
                    }
                    default -> { }
                }
            }
            return String.join(", ", ps);
        }

        /** K&amp;R definition: parameter name to type from the declarations between declarator and body. */
        Map<String, String> knrTypes(TsNode fn) {
            Map<String, String> m = new HashMap<>();
            for (TsNode d : fn.namedChildren()) {
                if (!d.type().equals("declaration")) {
                    continue;
                }
                int specEnd = d.endByte();
                List<TsNode> decls = new ArrayList<>();
                for (TsNode c : d.namedChildren()) {
                    if (DECLARATORS.contains(c.type()) && !same(c, d.childByFieldName("type"))) {
                        decls.add(c);
                        specEnd = Math.min(specEnd, c.startByte());
                    }
                }
                String spec = collapse(text(d.startByte(), specEnd));
                for (TsNode dd : decls) {
                    TsNode name = nameOf(dd);
                    if (name != null) {
                        m.put(text(name).trim(), collapse(spec + " " + withoutRange(dd, name.startByte(),
                                name.endByte())));
                    }
                }
            }
            return m;
        }
    }
}
