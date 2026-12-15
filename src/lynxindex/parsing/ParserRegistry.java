// @file_purpose Registry mapping a file path to its Tree-sitter parser (Java, C, C++, Go, Rust, Python, Kotlin, JavaScript, TypeScript, TSX): grammar entry point, parser name <language>@<n>, extensions, per-source .h rule, element extractor per language.
// @keywords ParserRegistry forPath forFile Entry parserId extractors hasExtractor CElementExtractor CppElementExtractor JAVA_PARSER_VERSION C_PARSER_VERSION CPP_PARSER_VERSION GO_PARSER_VERSION GoElementExtractor RUST_PARSER_VERSION RustElementExtractor PYTHON_PARSER_VERSION PythonElementExtractor KOTLIN_PARSER_VERSION KotlinElementExtractor tree_sitter_kotlin JAVASCRIPT_PARSER_VERSION JavaScriptElementExtractor tree_sitter_javascript tree_sitter_python TYPESCRIPT_PARSER_VERSION TSX_PARSER_VERSION TypeScriptElementExtractor tree_sitter_typescript tree_sitter_tsx tree_sitter_rust tree_sitter_go tree_sitter_java tree_sitter_c tree_sitter_cpp h_language
package lynxindex.parsing;

import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import lynxindex.Parsers;
import lynxindex.SourceConfig;

/**
 * Maps a file to its parser. Parsing and element extraction are separate tickets; this class only
 * decides which parser applies and what its name is.
 *
 * <p>Parser names are {@code <language>@<n>}. Bump the version constant of a language when its grammar
 * build or extraction logic changes, in the same commit as that change: a new name gets a new
 * {@code parsers} id, which triggers a reparse. Extension matching is case-sensitive.
 */
public final class ParserRegistry {
    private ParserRegistry() {}

    /**
     * The Java parser version lives in {@link JavaElementExtractor#PARSER_VERSION} (single source of truth,
     * ticket 2391): bump it there when the Java grammar build or any extraction rule changes.
     */
    public static final int JAVA_PARSER_VERSION = JavaElementExtractor.PARSER_VERSION;
    /**
     * The C parser version lives in {@link CElementExtractor#PARSER_VERSION} (single source of truth,
     * ticket 2490): bump it there when the C grammar build or any extraction rule changes.
     */
    public static final int C_PARSER_VERSION = CElementExtractor.PARSER_VERSION;

    /**
     * The C++ parser version lives in {@link CppElementExtractor#PARSER_VERSION} (single source of truth,
     * ticket 2500): bump it there when the C++ grammar build or any extraction rule changes.
     */
    public static final int CPP_PARSER_VERSION = CppElementExtractor.PARSER_VERSION;

    /**
     * The Go parser version lives in {@link GoElementExtractor#PARSER_VERSION} (single source of truth,
     * ticket 2510): bump it there when the Go grammar build or any extraction rule changes.
     */
    public static final int GO_PARSER_VERSION = GoElementExtractor.PARSER_VERSION;

    /**
     * The Rust parser version lives in {@link RustElementExtractor#PARSER_VERSION} (single source of truth,
     * ticket 2520): bump it there when the Rust grammar build or any extraction rule changes.
     */
    public static final int RUST_PARSER_VERSION = RustElementExtractor.PARSER_VERSION;

    /**
     * The Python parser version lives in {@link PythonElementExtractor#PARSER_VERSION} (single source of truth,
     * ticket 2540): bump it there when the Python grammar build or any extraction rule changes.
     */
    public static final int PYTHON_PARSER_VERSION = PythonElementExtractor.PARSER_VERSION;

    /**
     * The Kotlin parser version lives in {@link KotlinElementExtractor#PARSER_VERSION} (single source of truth,
     * ticket 2432): bump it there when the Kotlin grammar pin or any extraction rule changes.
     */
    public static final int KOTLIN_PARSER_VERSION = KotlinElementExtractor.PARSER_VERSION;

    /**
     * The JavaScript parser version lives in {@link JavaScriptElementExtractor#PARSER_VERSION} (single source of truth,
     * ticket 2431): bump it there when the JavaScript grammar build or any extraction rule changes. The shared walk in
     * {@link TypeScriptElementExtractor} is also covered: a change there that affects JavaScript bumps this too.
     */
    public static final int JAVASCRIPT_PARSER_VERSION = JavaScriptElementExtractor.PARSER_VERSION;

    /**
     * The TypeScript and TSX parser versions live in {@link TypeScriptElementExtractor#PARSER_VERSION} (single source
     * of truth, ticket 2530): one extractor and one grammar pin serve both {@code typescript@<n>} and {@code tsx@<n>},
     * so a rule or pin change bumps both names together.
     */
    public static final int TYPESCRIPT_PARSER_VERSION = TypeScriptElementExtractor.PARSER_VERSION;
    public static final int TSX_PARSER_VERSION = TypeScriptElementExtractor.PARSER_VERSION;

    /** One registered parser. {@code entryPoint} is the grammar's {@code tree_sitter_<lang>} symbol. */
    public record Entry(String language, String entryPoint, String name, List<String> extensions) {}

    public static final Entry JAVA = new Entry("java", "tree_sitter_java", "java@" + JAVA_PARSER_VERSION, List.of(".java"));
    public static final Entry C = new Entry("c", "tree_sitter_c", "c@" + C_PARSER_VERSION, List.of(".c", ".h"));

    /** {@code .h} is not in the extension list: it belongs to the language of the source's {@code h_language} (default {@code c}). */
    public static final Entry CPP = new Entry("cpp", "tree_sitter_cpp", "cpp@" + CPP_PARSER_VERSION,
        List.of(".cpp", ".cc", ".cxx", ".hpp", ".hh", ".hxx"));

    public static final Entry GO = new Entry("go", "tree_sitter_go", "go@" + GO_PARSER_VERSION, List.of(".go"));

    public static final Entry RUST = new Entry("rust", "tree_sitter_rust", "rust@" + RUST_PARSER_VERSION, List.of(".rs"));

    public static final Entry PYTHON = new Entry("python", "tree_sitter_python", "python@" + PYTHON_PARSER_VERSION, List.of(".py"));

    /** {@code .kt} and {@code .kts} (Kotlin script). */
    public static final Entry KOTLIN = new Entry("kotlin", "tree_sitter_kotlin", "kotlin@" + KOTLIN_PARSER_VERSION,
        List.of(".kt", ".kts"));

    /** {@code .js}, {@code .mjs}, {@code .cjs} and {@code .jsx} (the JavaScript grammar includes JSX). */
    public static final Entry JAVASCRIPT = new Entry("javascript", "tree_sitter_javascript",
        "javascript@" + JAVASCRIPT_PARSER_VERSION, List.of(".js", ".mjs", ".cjs", ".jsx"));

    /** {@code .ts} (also {@code .d.ts}, which ends in {@code .ts}), {@code .mts} and {@code .cts}: TypeScript without JSX. */
    public static final Entry TYPESCRIPT = new Entry("typescript", "tree_sitter_typescript",
        "typescript@" + TYPESCRIPT_PARSER_VERSION, List.of(".ts", ".mts", ".cts"));

    /** {@code .tsx}: TypeScript with JSX (grammar {@code tree_sitter_tsx}, same repository as TypeScript). */
    public static final Entry TSX = new Entry("tsx", "tree_sitter_tsx", "tsx@" + TSX_PARSER_VERSION, List.of(".tsx"));

    // ===== The registration point of a language: ALL (entry) and EXTRACTORS (extractor) below =====

    private static final List<Entry> ALL = List.of(JAVA, C, CPP, GO, RUST, PYTHON, KOTLIN, JAVASCRIPT, TYPESCRIPT, TSX);

    /** Element extractor per {@link Entry#language()}. A language without an entry here has no element indexing. */
    private static final Map<String, ElementIndexer.Extractor> EXTRACTORS = Map.of(
        "java", JavaElementExtractor::extract,
        "c", CElementExtractor::extract,
        "cpp", CppElementExtractor::extract,
        "go", GoElementExtractor::extract,
        "rust", RustElementExtractor::extract,
        "python", PythonElementExtractor::extract,
        "kotlin", KotlinElementExtractor::extract,
        "javascript", JavaScriptElementExtractor::extract,
        "typescript", (source, deadline) -> TypeScriptElementExtractor.extract(source, false, deadline),
        "tsx", (source, deadline) -> TypeScriptElementExtractor.extract(source, true, deadline));

    /** The element extractors by language, for {@link ElementIndexer}. */
    public static Map<String, ElementIndexer.Extractor> extractors() {
        return EXTRACTORS;
    }

    /**
     * The parser for a file path, or {@code null} when there is none. {@code hLanguage} is the source's
     * {@code h_language} ({@code null} = default {@code c}): {@code .h} resolves to the parser of that language
     * ({@code cpp} makes it C++ and no longer C).
     */
    public static Entry forPath(String path, String hLanguage) {
        String name = path.substring(Math.max(path.lastIndexOf('/'), path.lastIndexOf('\\')) + 1);
        int dot = name.lastIndexOf('.');
        if (dot < 0) return null;
        String ext = name.substring(dot);
        if (ext.equals(".h")) {
            String lang = hLanguage == null || hLanguage.isBlank() ? SourceConfig.H_C : hLanguage;
            for (Entry e : ALL) {
                if ((e == C || e == CPP) && e.language().equals(lang)) return e; // only C and C++ can own .h
            }
            return null;
        }
        for (Entry e : ALL) {
            if (e.extensions().contains(ext)) return e;
        }
        return null;
    }

    /** Like {@link #forPath(String, String)}, reading {@code h_language} from the source's configuration. */
    public static Entry forFile(SourceConfig config, long projectId, String path) throws SQLException {
        return forPath(path, config.getHLanguage(projectId));
    }

    /**
     * True when an element extractor is registered for the parser's language. A file whose parser has no
     * extractor is treated as "no parser" by the element indexer and the backfill (never read, no row written).
     */
    public static boolean hasExtractor(Entry entry) {
        return entry != null && EXTRACTORS.containsKey(entry.language());
    }

    /** The {@code parsers.id} of an entry, inserting the row on first use. */
    public static long parserId(Parsers parsers, Entry entry) throws SQLException {
        return parsers.idFor(entry.name());
    }
}
