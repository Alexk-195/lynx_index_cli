// @file_purpose Pure Rust element extractor: Rust source bytes (.rs) in, list of Element out (inline modules, structs, unions, enums with variants, traits, free functions, impl and trait methods, named fields) via Tree-sitter, no database.
// @keywords RustElementExtractor PARSER_VERSION ExtractionException crate:: impl_item trait_item mod_item struct_item enum_variant function_signature_item line_comment block_comment cfg attribute_item trait impl collision
package lynxindex.parsing;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Extracts the structural elements of one Rust file. Pure function of the bytes: no database, no files.
 *
 * <p>Rules (ticket 2520; they mirror {@link GoElementExtractor}, {@link CppElementExtractor} and
 * {@link JavaElementExtractor} where they apply):
 * <ul>
 * <li>Kinds: {@code ns} an inline or out-of-line {@code mod}, {@code st} a struct or union, {@code enm} enum,
 * {@code ev} enum variant, {@code ifc} trait, {@code fn} free function, {@code mth} method of an {@code impl}
 * block or of a trait (declaration with or without default body), {@code fld} named field of a struct, union or
 * struct-like variant. {@code cls} and {@code ctor} are not used.</li>
 * <li>Qualified name (exact writing, stable): {@code crate::} + the inline module path + the item name. The
 * extractor sees one file, so it cannot know the file's own place in the module tree: {@code crate} means "the
 * root of this file" and only {@code mod name { ... }} blocks written in the file nest
 * ({@code crate::outer::inner::Name}); a file {@code net.rs} gives {@code crate::Client}, not
 * {@code crate::net::Client}. Struct, enum, trait, union: {@code crate::net::Client}. Variant:
 * {@code crate::net::Kind::A}. Field (also of a struct-like variant): {@code crate::net::Client::name},
 * {@code crate::net::Kind::C::x}. Free function: {@code crate::net::helper(&str)}. Method:
 * {@code crate::net::Client::connect(&str)}. A bodiless {@code mod inner;} is an {@code ns} too.</li>
 * <li>Impl methods are named under the impl's self type: generics, lifetimes and the path are dropped
 * ({@code impl<'a, T> Foo<'a, T>}, {@code impl a::Foo} and {@code impl &Foo} all give {@code Foo}; the module
 * part is the module the {@code impl} block is written in). A self type that is not a name is used as written
 * ({@code impl [u8]} gives {@code [u8]}, {@code impl dyn Tr} gives {@code Tr}). The trait of
 * {@code impl Trait for Type} is NOT part of the name, with one exception, the collision rule: the uniqueness
 * key is (kind, qualified name, start line) (ticket 2370), so methods of two trait impls normally differ by their
 * start line. Only when two elements would have the very same key (two trait impls with the same method name on
 * one source line) every colliding trait-impl method gets the trait, as written (whitespace collapsed), between
 * angle brackets after the type: {@code crate::X::<Display>::fmt(&mut Formatter)} and
 * {@code crate::X::<From<A>>::from(A)}. Elements of inherent impls keep the plain name; if the keys still
 * collide the file fails as a duplicate. Trait methods are {@code crate::Trait::method(types)}.</li>
 * <li>Parameters: types as written, without parameter names or patterns, in source order, whitespace collapsed
 * (none kept just inside parentheses). The self parameter ({@code self}, {@code &self}, {@code &mut self},
 * {@code mut self}, {@code self: Box<Self>}) is not listed: the owner type is already part of the name and Rust
 * has no overloading, so {@code fn connect(&self, addr: &str)} is {@code connect(&str)}. Generic parameters
 * and {@code where} clauses are not part of the name; {@code impl Fn(i32) -> i32} parameter types are kept as
 * written.</li>
 * <li>Return type: the source text after {@code ->} as written ({@code Result<Self, Error>}, {@code ()} stays
 * {@code ()}), {@code void} when the function has no return type; null for non-callables.</li>
 * <li>Not elements: {@code use}, {@code const}, {@code static}, {@code type} aliases, associated consts and
 * types, {@code macro_rules!} and macro invocations (items produced by macros are not seen), {@code extern}
 * block declarations (like C prototypes), tuple struct and tuple variant fields (positional), anything inside a
 * function body (local functions, local types) and anything inside a {@code macro_rules!}. Unit and tuple
 * structs are {@code st} elements without fields.</li>
 * <li>Parents: the enclosing module element (null at the top level of the file); fields have their struct,
 * union or variant; variants their enum; trait methods their trait; an impl method has the enclosing module as
 * parent (there is no element for an {@code impl} block, and the type may be declared elsewhere).</li>
 * <li>{@code #[cfg(...)]}: all branches are indexed, like {@code #ifdef}. Same name in several branches differs by
 * start line.</li>
 * <li>Line range: starts at the first attribute ({@code #[...]}) directly above the item (attributes are part of
 * the item, like Java annotations; visibility, {@code async}, {@code unsafe}, {@code const}, {@code pub(crate)}
 * are part of the item node anyway), ends at the closing line. A doc comment is not part of the range.</li>
 * <li>Doc comment: a run of {@code ///} or {@code //!} lines, each directly on the line after the previous one,
 * ending directly above the item or above its attributes (attributes between the doc and the item are allowed; an
 * attribute above the doc is not part of the item); or a {@code /** *}{@code /} or {@code /*! *}{@code /} comment which is the
 * nearest comment above (a blank line does not detach it, as in Java). {@code ////}, {@code /***} and plain
 * {@code //}, {@code /* *}{@code /} comments never count and end the search; a comment on the line of the
 * previous item is its trailing comment. {@code #[doc = "..."]} attributes are ignored (not text). Text: markers
 * removed (one space after {@code ///}, leading {@code *} in block lines), lines joined by newlines, stripped.</li>
 * <li>Errors: {@code ERROR} nodes in a list of items are recovered (their children stand in their place);
 * broken items are skipped. A non-blank file with nothing extracted whose top level has no Rust item node throws;
 * any other file without an element yields an empty list. A top-level expression (a data file for
 * {@code include!}, such as a bare array literal) or macro invocation counts as Rust and gives an empty list.</li>
 * </ul>
 *
 * <p>The parser name is {@code rust@<PARSER_VERSION>}. This constant is the single source of truth
 * ({@link ParserRegistry} reads it): ANY change to the rules above or to the Rust grammar build bumps it, in the
 * same commit, so that stored elements are reparsed.
 */
public final class RustElementExtractor extends AbstractElementExtractor {
    private RustElementExtractor() {}

    /** The {@code <n>} of the parser name {@code rust@<n>}. Bump on every rule or grammar change. */
    public static final int PARSER_VERSION = 1;

    /** Extracts the elements of a Rust file given as UTF-8 bytes. */
    public static List<Element> extract(byte[] source) {
        return extract(source, ParseDeadline.NONE);
    }

    /**
     * Like {@link #extract(byte[])} under a {@link ParseDeadline} (ticket 2453): the native parse and the walk over
     * the tree stop with {@link ParseDeadline.ParseTimeoutException} once it has expired.
     */
    public static List<Element> extract(byte[] source, ParseDeadline deadline) {
        try (TsParser parser = TsParser.forRust()) {
            return extract(parser, source, deadline);
        }
    }

    /**
     * Like {@link #extract(byte[])} with a caller-owned Rust parser (see {@link TsParser#forRust()}).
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
            run.items(top, "crate", -1);
            if (run.out.isEmpty() && root.hasError() && !isBlank(source)
                    && top.stream().noneMatch(n -> ITEMS.contains(n.type()))) {
                throw new ExtractionException("Rust file cannot be parsed: no item recognised");
            }
            run.resolveCollisions();
            run.checkUnique();
            return List.copyOf(run.elements());
        }
    }

    /** Top-level nodes that show the file is Rust: a file with an error and none of them (and no element) is not Rust. */
    private static final Set<String> ITEMS = Set.of("function_item", "struct_item", "enum_item", "union_item",
            "trait_item", "impl_item", "mod_item", "use_declaration", "const_item", "static_item", "type_item",
            "macro_definition", "extern_crate_declaration", "foreign_mod_item", "attribute_item",
            "inner_attribute_item", "expression_statement", "macro_invocation");

    private static final class Run extends Walk {
        /** The result; parallel to {@link #traitOf}. */
        /** Per element: the trait text of an {@code impl Trait for Type} method, else null. */
        final List<String> traitOf = new ArrayList<>();
        /** Per element: the type prefix (without trailing {@code ::}) of a trait-impl method, else null. */
        final List<String> ownerOf = new ArrayList<>();

        Run(byte[] src, ParseDeadline deadline) {
            super(src, deadline);
        }

        List<Element> elements() {
            return out;
        }

        // ===== text helpers =====

        static String typeText(String s) {
            return s.replaceAll("\\s+", " ").trim().replace("( ", "(").replace(" )", ")");
        }

        int add(String kind, String qname, String ret, TsNode node, int startLine, Doc doc, int parent) {
            return add(kind, qname, ret, node, startLine, doc, parent, null, null);
        }

        int add(String kind, String qname, String ret, TsNode node, int startLine, Doc doc, int parent,
                String trait, String owner) {
            int index = add(kind, qname, ret, startLine, node.endLine(), doc, parent);
            traitOf.add(trait);
            ownerOf.add(owner);
            return index;
        }

        /** Trait-impl methods whose key collides get the trait in the name (see class comment). */
        void resolveCollisions() {
            Map<String, List<Integer>> groups = new HashMap<>();
            for (int i = 0; i < out.size(); i++) {
                Element e = out.get(i);
                groups.computeIfAbsent(e.kind() + "\u0000" + e.qualifiedName() + "\u0000" + e.startLine(),
                        k -> new ArrayList<>()).add(i);
            }
            for (List<Integer> g : groups.values()) {
                if (g.size() < 2) {
                    continue;
                }
                for (int i : g) {
                    if (traitOf.get(i) == null) {
                        continue;
                    }
                    Element e = out.get(i);
                    String owner = ownerOf.get(i);
                    String rest = e.qualifiedName().substring(owner.length() + 2);
                    out.set(i, new Element(e.kind(), owner + "::<" + traitOf.get(i) + ">::" + rest, e.returnType(),
                            e.startLine(), e.endLine(), e.docText(), e.docStartLine(), e.docEndLine(),
                            e.parentIndex()));
                }
            }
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

        // ===== attributes and doc comments =====

        /** Start line of the item (first attribute above it) and its doc. */
        record Head(int startLine, Doc doc) {}

        boolean isComment(TsNode n) {
            return n.type().equals("line_comment") || n.type().equals("block_comment");
        }

        static boolean isLineDoc(String s) {
            return (s.startsWith("///") && !s.startsWith("////")) || s.startsWith("//!");
        }

        static boolean isBlockDoc(String s) {
            return (s.startsWith("/**") && !s.startsWith("/***") && !s.startsWith("/**/")) || s.startsWith("/*!");
        }

        /** True when comment {@code k} starts on the line where the previous non-comment item ends. */
        boolean trailing(List<TsNode> items, int k) {
            int j = k - 1;
            while (j >= 0 && isComment(items.get(j))) {
                j--;
            }
            return j >= 0 && items.get(k).startLine() <= items.get(j).endLine();
        }

        Head head(List<TsNode> items, int i) {
            int start = items.get(i).startLine();
            int expected = start;
            List<TsNode> lines = new ArrayList<>();
            Doc block = null;
            for (int k = i - 1; k >= 0; k--) {
                deadline.check();
                TsNode c = items.get(k);
                if (c.type().equals("attribute_item")) {
                    if (!lines.isEmpty() || c.endLine() < expected - 1) {
                        break;
                    }
                    expected = c.startLine();
                    start = Math.min(start, c.startLine());
                } else if (isComment(c)) {
                    String s = text(c);
                    if (trailing(items, k)) {
                        break;
                    }
                    if (c.type().equals("line_comment") && isLineDoc(s) && c.endLine() >= expected - 1) {
                        lines.add(0, c);
                        expected = c.startLine();
                    } else if (c.type().equals("block_comment") && isBlockDoc(s) && lines.isEmpty()) {
                        block = new Doc(blockText(s), c.startLine(), c.endLine());
                        break;
                    } else {
                        break;
                    }
                } else {
                    break;
                }
            }
            if (block != null) {
                return new Head(start, block);
            }
            if (lines.isEmpty()) {
                return new Head(start, null);
            }
            StringBuilder sb = new StringBuilder();
            for (TsNode c : lines) {
                if (c != lines.get(0)) {
                    sb.append('\n');
                }
                String s = text(c).stripTrailing().substring(3);
                sb.append(s.startsWith(" ") ? s.substring(1) : s);
            }
            return new Head(start, new Doc(sb.toString().strip(), lines.get(0).startLine(),
                    lines.get(lines.size() - 1).endLine()));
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

        // ===== items =====

        /** The items of a file or module body under {@code scope} (e.g. {@code crate::net}); parent is -1 at the top. */
        void items(List<TsNode> items, String scope, int parent) {
            for (int i = 0; i < items.size(); i++) {
                deadline.check();
                TsNode n = items.get(i);
                switch (n.type()) {
                    case "mod_item" -> module(n, head(items, i), items, scope, parent);
                    case "struct_item", "union_item" -> struct(n, head(items, i), scope, parent);
                    case "enum_item" -> enumeration(n, head(items, i), scope, parent);
                    case "trait_item" -> trait(n, head(items, i), scope, parent);
                    case "impl_item" -> impl(n, scope, parent);
                    case "function_item" -> {
                        TsNode name = n.childByFieldName("name");
                        if (name != null) {
                            Head h = head(items, i);
                            add("fn", scope + "::" + text(name).trim() + "(" + params(n) + ")", result(n), n,
                                    h.startLine, h.doc, parent);
                        }
                    }
                    default -> { }
                }
            }
        }

        void module(TsNode n, Head h, List<TsNode> siblings, String scope, int parent) {
            TsNode name = n.childByFieldName("name");
            if (name == null) {
                return;
            }
            String qname = scope + "::" + text(name).trim();
            int idx = add("ns", qname, null, n, h.startLine, h.doc, parent);
            TsNode body = n.childByFieldName("body");
            if (body != null) {
                items(flatten(body.namedChildren()), qname, idx);
            }
        }

        void struct(TsNode n, Head h, String scope, int parent) {
            TsNode name = n.childByFieldName("name");
            if (name == null) {
                return;
            }
            String qname = scope + "::" + text(name).trim();
            int idx = add("st", qname, null, n, h.startLine, h.doc, parent);
            TsNode body = n.childByFieldName("body");
            if (body != null && body.type().equals("field_declaration_list")) {
                fields(body, qname, idx);
            }
        }

        void fields(TsNode list, String qname, int owner) {
            List<TsNode> items = flatten(list.namedChildren());
            for (int i = 0; i < items.size(); i++) {
                deadline.check();
                TsNode f = items.get(i);
                if (!f.type().equals("field_declaration")) {
                    continue;
                }
                TsNode name = f.childByFieldName("name");
                if (name != null) {
                    Head h = head(items, i);
                    add("fld", qname + "::" + text(name).trim(), null, f, h.startLine, h.doc, owner);
                }
            }
        }

        void enumeration(TsNode n, Head h, String scope, int parent) {
            TsNode name = n.childByFieldName("name");
            if (name == null) {
                return;
            }
            String qname = scope + "::" + text(name).trim();
            int idx = add("enm", qname, null, n, h.startLine, h.doc, parent);
            TsNode body = n.childByFieldName("body");
            if (body == null) {
                return;
            }
            List<TsNode> items = flatten(body.namedChildren());
            for (int i = 0; i < items.size(); i++) {
                deadline.check();
                TsNode v = items.get(i);
                TsNode vn = v.type().equals("enum_variant") ? v.childByFieldName("name") : null;
                if (vn == null) {
                    continue;
                }
                Head vh = head(items, i);
                String vq = qname + "::" + text(vn).trim();
                int vidx = add("ev", vq, null, v, vh.startLine, vh.doc, idx);
                TsNode vb = v.childByFieldName("body");
                if (vb != null && vb.type().equals("field_declaration_list")) {
                    fields(vb, vq, vidx);
                }
            }
        }

        void trait(TsNode n, Head h, String scope, int parent) {
            TsNode name = n.childByFieldName("name");
            if (name == null) {
                return;
            }
            String qname = scope + "::" + text(name).trim();
            int idx = add("ifc", qname, null, n, h.startLine, h.doc, parent);
            TsNode body = n.childByFieldName("body");
            if (body != null) {
                methods(flatten(body.namedChildren()), qname, idx, null, null);
            }
        }

        /** Methods of a trait or impl body; {@code owner} is the type or trait prefix. */
        void methods(List<TsNode> items, String owner, int parent, String trait, String ownerForTrait) {
            for (int i = 0; i < items.size(); i++) {
                deadline.check();
                TsNode m = items.get(i);
                if (!m.type().equals("function_item") && !m.type().equals("function_signature_item")) {
                    continue;
                }
                TsNode name = m.childByFieldName("name");
                if (name == null) {
                    continue;
                }
                Head h = head(items, i);
                add("mth", owner + "::" + text(name).trim() + "(" + params(m) + ")", result(m), m, h.startLine,
                        h.doc, parent, trait, ownerForTrait);
            }
        }

        void impl(TsNode n, String scope, int parent) {
            TsNode type = n.childByFieldName("type");
            TsNode body = n.childByFieldName("body");
            if (type == null || body == null) {
                return;
            }
            String owner = scope + "::" + selfName(type);
            TsNode trait = n.childByFieldName("trait");
            String traitText = trait == null ? null : typeText(text(trait));
            methods(flatten(body.namedChildren()), owner, parent, traitText, traitText == null ? null : owner);
        }

        /** The self type of an impl without generics, lifetimes, path, references and {@code dyn}. */
        String selfName(TsNode t) {
            TsNode cur = t;
            for (int depth = 0; cur != null && depth < 16; depth++) {
                switch (cur.type()) {
                    case "type_identifier" -> {
                        return text(cur).trim();
                    }
                    case "scoped_type_identifier" -> {
                        TsNode nm = cur.childByFieldName("name");
                        return nm == null ? typeText(text(cur)) : text(nm).trim();
                    }
                    case "generic_type", "reference_type", "pointer_type" -> cur = cur.childByFieldName("type");
                    case "dynamic_type" -> cur = cur.childByFieldName("trait");
                    default -> {
                        return typeText(text(cur));
                    }
                }
            }
            return t == null ? "" : typeText(text(t));
        }

        /** The return type as written, {@code void} when there is none. */
        String result(TsNode fn) {
            TsNode r = fn.childByFieldName("return_type");
            return r == null ? "void" : typeText(text(r));
        }

        /** Parameter types as written, names and the self parameter removed. */
        String params(TsNode fn) {
            TsNode list = fn.childByFieldName("parameters");
            if (list == null) {
                return "";
            }
            List<String> ps = new ArrayList<>();
            for (TsNode p : list.namedChildren()) {
                deadline.check();
                if (!p.type().equals("parameter")) {
                    continue;
                }
                TsNode pattern = p.childByFieldName("pattern");
                TsNode type = p.childByFieldName("type");
                if (type == null || (pattern != null && pattern.type().equals("self"))) {
                    continue;
                }
                ps.add(typeText(text(type)));
            }
            return String.join(", ", ps);
        }
    }
}
