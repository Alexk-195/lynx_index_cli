// @file_purpose Pure Python element extractor: Python source bytes (.py) in, list of Element out (classes, functions, methods, nested functions, class-level assignments, docstrings from the body) via Tree-sitter, no database.
// @keywords PythonElementExtractor PARSER_VERSION ExtractionException docstring cleandoc decorated_definition function_definition class_definition concatenated_string list_splat_pattern staticmethod IMPLICIT
package lynxindex.parsing;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Extracts the structural elements of one Python file. Pure function of the bytes: no database, no files.
 *
 * <p>Rules (ticket 2540; they mirror {@link JavaElementExtractor} and {@link RustElementExtractor} where they apply):
 * <ul>
 * <li>Kinds: {@code cls} class, {@code fn} function (module level, or nested in a function or in a block such as
 * {@code if}), {@code mth} method (a function whose enclosing scope is a class body, also under {@code if} or
 * {@code try} inside the class; {@code @property}, {@code @classmethod}, {@code @staticmethod} and {@code async def}
 * are still {@code mth}/{@code fn}), {@code fld} class-level assignment. {@code ns} is not used: a file is not an
 * element and there is no namespace construct.</li>
 * <li>Qualified name is <b>file-relative</b>: no module path. The extractor is a pure function of the bytes and does
 * not know the file path (the path is stored on the file node), the same rule as Rust's {@code crate::}. Names are
 * the dotted chain of the enclosing classes and functions and the element name: {@code Class.method(int, str)},
 * {@code Outer.Inner.m()}, {@code outer.inner(x)} (a nested function inside {@code outer}; the signature of the
 * enclosing function is not part of the prefix), {@code f(a, b)}, {@code Class.field}. Class bases, decorators and
 * default values are never part of a name.</li>
 * <li>Parameters, one stable rule: the annotation text when the parameter has one, otherwise the parameter name.
 * Defaults are dropped ({@code b: int = 3} is {@code int}, {@code b=3} is {@code b}). Annotation text is the source
 * text with whitespace collapsed. {@code *args} and {@code **kwargs} keep their stars ({@code *args},
 * {@code **kw}; annotated: {@code *int}, {@code **Any}); the keyword-only marker {@code *} and the positional-only
 * marker {@code /} are listed as written. The first parameter of a method is omitted when it is named {@code self},
 * {@code cls}, {@code mcs} or {@code metacls} (also when annotated) and the method is not a {@code @staticmethod};
 * a plain function keeps all parameters. A tuple parameter (Python 2) is its source text.
 * {@code def f(a, b: int = 3, *args, c, d: str = "x", **kw) -> int} is {@code f(a, int, *args, c, str, **kw)}.</li>
 * <li>Return type: the annotation text after {@code ->} (whitespace collapsed), {@code null} when there is none
 * ({@code void} is never used); {@code null} for classes and fields.</li>
 * <li>Docstring (doc comment): the first statement of a function or class body when it is a string literal
 * ({@code "..."}, {@code '...'}, triple quotes, prefix {@code r}/{@code u} allowed, implicit concatenation of such
 * literals allowed; {@code f} and {@code b} strings and any other statement are not docstrings). Comments are never
 * docs, also a comment before the docstring does not matter. Text: the literal's raw source content between the
 * quotes (escape sequences are NOT interpreted), then the {@code inspect.cleandoc} dedent: the first line is
 * stripped on the left, the common indentation of the following non-blank lines is removed, and the result is
 * stripped. An empty docstring is no doc. The module docstring and attribute docstrings (a string after an
 * assignment) are not stored (a module is not an element).</li>
 * <li>Doc range: the lines of the string literal. <b>Unlike the other languages the doc range lies inside the element
 * range</b> (the docstring is the first statement of the body): {@code start_line <= doc_start_line <= doc_end_line
 * <= end_line}; a one-line {@code def f(): "doc"} has all of them on one line. The element range is the whole
 * definition including the body, as for every language, so the full span of a Python element is
 * {@code start_line..end_line}; {@code COALESCE(doc_start_line, start_line)} must not be used as the start for
 * Python (it would cut off the signature).</li>
 * <li>Line range: from the first decorator line (a decorated definition starts at its first decorator, like Java
 * annotations) to the last line of the body. A field spans its statement.</li>
 * <li>Nesting and parents: a nested function or class is an element whose parent is the enclosing function or class
 * element; methods of a nested class are {@code Outer.Inner.m()}. Lambdas and comprehensions are not elements.
 * Definitions inside {@code if}/{@code elif}/{@code else}, {@code try}/{@code except}/{@code finally},
 * {@code for}, {@code while}, {@code with} and {@code match} blocks are elements of the enclosing scope, so
 * {@code if TYPE_CHECKING:} / {@code else:} branches and {@code if __name__ == "__main__":} bodies are indexed;
 * a name defined in two branches differs by start line, so the keys differ. {@code @overload} signatures are
 * elements like the implementation, told apart by start line.</li>
 * <li>Fields: assignments directly in a class body (also under {@code if}/{@code try} there): {@code x = 1},
 * {@code x: int = 1}, {@code x: int}; a tuple or list target gives one {@code fld} per name ({@code a, b = 1, 2},
 * {@code (a, b) = ...}, {@code [a, *b] = ...}); a chained assignment {@code a = b = 0} gives one per name; targets
 * that are attributes or subscripts ({@code self.x}, {@code d[k]}) and augmented assignments bind nothing. Instance attributes assigned in {@code __init__} through
 * {@code self.x} are not elements, and neither are module-level assignments (there is no variable kind), nor
 * assignments inside function bodies.</li>
 * <li>Errors: an {@code ERROR} node among the statements of a block is entered for definitions only (never for
 * fields: merge-conflict markers would produce fake fields). A non-blank file with nothing extracted whose top level
 * has no Python statement of the kinds {@code import}, {@code def}, {@code class} (not a Python file: a template,
 * a text file) throws {@link ExtractionException}; any other file without an element yields an empty list.</li>
 * </ul>
 *
 * <p>The parser name is {@code python@<PARSER_VERSION>}. This constant is the single source of truth
 * ({@link ParserRegistry} reads it): ANY change to the rules above or to the Python grammar build bumps it, in the
 * same commit, so that stored elements are reparsed.
 */
public final class PythonElementExtractor extends AbstractElementExtractor {
    private PythonElementExtractor() {}

    /** The {@code <n>} of the parser name {@code python@<n>}. Bump on every rule or grammar change. */
    public static final int PARSER_VERSION = 1;

    /** Extracts the elements of a Python file given as UTF-8 bytes. */
    public static List<Element> extract(byte[] source) {
        return extract(source, ParseDeadline.NONE);
    }

    /**
     * Like {@link #extract(byte[])} under a {@link ParseDeadline} (ticket 2453): the native parse and the walk over
     * the tree stop with {@link ParseDeadline.ParseTimeoutException} once it has expired.
     */
    public static List<Element> extract(byte[] source, ParseDeadline deadline) {
        try (TsParser parser = TsParser.forPython()) {
            return extract(parser, source, deadline);
        }
    }

    /**
     * Like {@link #extract(byte[])} with a caller-owned Python parser (see {@link TsParser#forPython()}), so a batch
     * can reuse it.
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
            List<TsNode> top = root.namedChildren();
            run.scan(top, new Scope("", -1, false), false);
            if (run.out.isEmpty() && root.hasError() && !isBlank(source)
                    && top.stream().noneMatch(n -> DECLARATIONS.contains(n.type()))) {
                throw new ExtractionException("Python file cannot be parsed: no declaration recognised");
            }
            run.checkUnique();
            return List.copyOf(run.out);
        }
    }

    /** Top-level nodes that show the file is Python: a file with an error and none of them (and no element) is not. */
    private static final Set<String> DECLARATIONS = Set.of("function_definition", "class_definition",
            "decorated_definition", "import_statement", "import_from_statement", "future_import_statement");

    /** Statement nodes that hold blocks of statements; definitions inside belong to the enclosing scope. */
    private static final Set<String> CONTAINERS = Set.of("if_statement", "elif_clause", "else_clause", "for_statement",
            "while_statement", "try_statement", "except_clause", "except_group_clause", "finally_clause",
            "with_statement", "match_statement", "case_clause", "block");

    /** Names of the implicit first parameter that a method does not list. */
    private static final Set<String> IMPLICIT = Set.of("self", "cls", "mcs", "metacls");

    /** The enclosing named scope: dotted path (empty at module level), element index of the parent, class body flag. */
    private record Scope(String path, int index, boolean inClass) {}

    private static final class Run extends Walk {
        Run(byte[] src, ParseDeadline deadline) {
            super(src, deadline);
        }

        // ===== text helpers =====

        /** Source text with whitespace collapsed to one space; none kept just inside brackets, no trailing comma before one. */
        String typeText(TsNode n) {
            return text(n).replaceAll("\\s+", " ").trim()
                    .replace("( ", "(").replace(" )", ")").replace("[ ", "[").replace(" ]", "]")
                    .replace(",)", ")").replace(",]", "]");
        }

        // ===== statements =====

        /** Handles the statements of a block; {@code fields} says whether class-level assignments count here. */
        void scan(List<TsNode> stmts, Scope sc, boolean fields) {
            for (TsNode n : stmts) {
                deadline.check();
                switch (n.type()) {
                    case "decorated_definition" -> {
                        TsNode def = n.childByFieldName("definition");
                        if (def != null) {
                            definition(def, n, sc);
                        }
                    }
                    case "function_definition", "class_definition" -> definition(n, n, sc);
                    case "ERROR" -> scan(n.namedChildren(), sc, false);
                    case "expression_statement" -> {
                        if (fields && sc.inClass()) {
                            field(n, sc);
                        }
                    }
                    default -> {
                        if (CONTAINERS.contains(n.type())) {
                            scan(n.namedChildren(), sc, fields);
                        }
                    }
                }
            }
        }

        /** A function or class {@code def}; {@code range} is the decorated definition or the definition itself. */
        void definition(TsNode def, TsNode range, Scope sc) {
            TsNode nameNode = def.childByFieldName("name");
            TsNode body = def.childByFieldName("body");
            if (nameNode == null || body == null) {
                return;
            }
            String name = text(nameNode).trim();
            String path = sc.path().isEmpty() ? name : sc.path() + "." + name;
            Doc doc = docstring(body);
            if (def.type().equals("class_definition")) {
                int idx = add("cls", path, null, range, doc, sc.index());
                scan(body.namedChildren(), new Scope(path, idx, true), true);
                return;
            }
            boolean method = sc.inClass();
            TsNode ret = def.childByFieldName("return_type");
            String qname = path + "(" + params(def.childByFieldName("parameters"),
                    method && !isStatic(range)) + ")";
            int idx = add(method ? "mth" : "fn", qname, ret == null ? null : typeText(ret), range, doc, sc.index());
            scan(body.namedChildren(), new Scope(path, idx, false), false);
        }

        /** True when a decorator of the definition is {@code @staticmethod}. */
        boolean isStatic(TsNode range) {
            if (!range.type().equals("decorated_definition")) {
                return false;
            }
            for (TsNode d : range.namedChildren()) {
                if (d.type().equals("decorator")) {
                    String t = text(d).substring(1).trim();
                    if (t.equals("staticmethod") || t.endsWith(".staticmethod")) {
                        return true;
                    }
                }
            }
            return false;
        }

        // ===== parameters =====

        /** Parameter list text: annotation or name, defaults dropped, stars and separators as written. */
        String params(TsNode list, boolean dropImplicit) {
            if (list == null) {
                return "";
            }
            List<String> ps = new ArrayList<>();
            boolean first = true;
            for (TsNode p : list.namedChildren()) {
                deadline.check();
                if (p.type().equals("comment")) {
                    continue;
                }
                if (first && dropImplicit && IMPLICIT.contains(paramName(p))) {
                    first = false;
                    continue;
                }
                first = false;
                ps.add(param(p));
            }
            return String.join(", ", ps);
        }

        /** The identifier a plain, typed or defaulted parameter binds, or empty. */
        String paramName(TsNode p) {
            switch (p.type()) {
                case "identifier" -> {
                    return text(p).trim();
                }
                case "typed_parameter" -> {
                    for (TsNode c : p.namedChildren()) {
                        if (c.type().equals("identifier")) {
                            return text(c).trim();
                        }
                    }
                    return "";
                }
                case "default_parameter", "typed_default_parameter" -> {
                    TsNode n = p.childByFieldName("name");
                    return n != null && n.type().equals("identifier") ? text(n).trim() : "";
                }
                default -> {
                    return "";
                }
            }
        }

        String param(TsNode p) {
            switch (p.type()) {
                case "typed_parameter", "typed_default_parameter" -> {
                    TsNode type = p.childByFieldName("type");
                    String t = type == null ? null : typeText(type);
                    TsNode bind = p.type().equals("typed_parameter") ? firstNonType(p) : p.childByFieldName("name");
                    String stars = "";
                    if (bind != null && bind.type().equals("list_splat_pattern")) {
                        stars = "*";
                    } else if (bind != null && bind.type().equals("dictionary_splat_pattern")) {
                        stars = "**";
                    }
                    if (t == null) {
                        return bind == null ? typeText(p) : typeText(bind);
                    }
                    return stars + t;
                }
                case "default_parameter" -> {
                    TsNode n = p.childByFieldName("name");
                    return n == null ? typeText(p) : typeText(n);
                }
                default -> {
                    return typeText(p); // identifier, *args, **kw, *, /, tuple pattern
                }
            }
        }

        TsNode firstNonType(TsNode p) {
            for (TsNode c : p.namedChildren()) {
                if (!c.type().equals("type")) {
                    return c;
                }
            }
            return null;
        }

        // ===== fields =====

        void field(TsNode stmt, Scope sc) {
            for (TsNode a : stmt.namedChildren()) {
                if (!a.type().equals("assignment")) {
                    continue;
                }
                List<String> names = new ArrayList<>();
                TsNode cur = a;
                while (cur != null && cur.type().equals("assignment")) {
                    deadline.check();
                    collectTargets(cur.childByFieldName("left"), names);
                    cur = cur.childByFieldName("right");
                }
                for (String nm : names) {
                    add("fld", sc.path() + "." + nm, null, stmt, null, sc.index());
                }
            }
        }

        /** Identifiers bound by an assignment target; attributes and subscripts bind nothing. */
        void collectTargets(TsNode t, List<String> names) {
            if (t == null) {
                return;
            }
            deadline.check();
            switch (t.type()) {
                case "identifier" -> names.add(text(t).trim());
                case "pattern_list", "tuple_pattern", "list_pattern", "list_splat_pattern", "parenthesized_expression" -> {
                    for (TsNode c : t.namedChildren()) {
                        collectTargets(c, names);
                    }
                }
                default -> { }
            }
        }

        // ===== docstrings =====

        /** The docstring of a body block: its first non-comment statement when it is a plain string literal. */
        Doc docstring(TsNode body) {
            TsNode first = null;
            for (TsNode c : body.namedChildren()) {
                if (!c.type().equals("comment")) {
                    first = c;
                    break;
                }
            }
            if (first == null || !first.type().equals("expression_statement")) {
                return null;
            }
            List<TsNode> kids = first.namedChildren();
            if (kids.size() != 1) {
                return null;
            }
            TsNode lit = kids.get(0);
            List<TsNode> parts = new ArrayList<>();
            if (lit.type().equals("string")) {
                parts.add(lit);
            } else if (lit.type().equals("concatenated_string")) {
                for (TsNode c : lit.namedChildren()) {
                    if (c.type().equals("string")) {
                        parts.add(c);
                    } else if (!c.type().equals("comment")) {
                        return null;
                    }
                }
            } else {
                return null;
            }
            StringBuilder sb = new StringBuilder();
            for (TsNode s : parts) {
                String content = content(s);
                if (content == null) {
                    return null;
                }
                sb.append(content);
            }
            String text = cleandoc(sb.toString());
            if (text.isEmpty()) {
                return null;
            }
            return new Doc(text, lit.startLine(), lit.endLine());
        }

        /** Raw content between the quotes of a string node, or null for f-strings and bytes. */
        String content(TsNode s) {
            TsNode start = null;
            TsNode end = null;
            for (TsNode c : s.namedChildren()) {
                if (c.type().equals("string_start")) {
                    start = c;
                } else if (c.type().equals("string_end")) {
                    end = c;
                }
            }
            if (start == null || end == null) {
                return null;
            }
            String opener = text(start);
            int q = 0;
            while (q < opener.length() && opener.charAt(q) != '"' && opener.charAt(q) != '\'') {
                q++;
            }
            String prefix = opener.substring(0, q).toLowerCase();
            if (prefix.contains("f") || prefix.contains("b") || prefix.contains("t")) {
                return null;
            }
            return new String(src, start.endByte(), Math.max(0, end.startByte() - start.endByte()),
                    StandardCharsets.UTF_8);
        }

        /** {@code inspect.cleandoc}: strip the first line on the left, remove the common indentation of the rest. */
        static String cleandoc(String raw) {
            String[] lines = raw.replace("\r\n", "\n").replace('\r', '\n').split("\n", -1);
            int margin = Integer.MAX_VALUE;
            for (int i = 1; i < lines.length; i++) {
                String l = lines[i];
                if (!l.isBlank()) {
                    int ind = 0;
                    while (ind < l.length() && (l.charAt(ind) == ' ' || l.charAt(ind) == '\t')) {
                        ind++;
                    }
                    margin = Math.min(margin, ind);
                }
            }
            StringBuilder sb = new StringBuilder(lines[0].stripLeading());
            for (int i = 1; i < lines.length; i++) {
                String l = lines[i];
                sb.append('\n');
                if (!l.isBlank() && margin != Integer.MAX_VALUE) {
                    sb.append(l.substring(Math.min(margin, l.length())));
                }
            }
            return sb.toString().strip();
        }
    }
}
