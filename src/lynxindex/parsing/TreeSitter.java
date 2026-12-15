// @file_purpose Foreign Function & Memory bindings to libtree-sitter: library loading, struct layouts, downcall handles.
// @keywords TreeSitter FFM libraryDir libraryPath checkAvailableOnce lynx.treesitter.dir tree_sitter_c loadRustLanguage loadPythonLanguage tree_sitter_python loadKotlinLanguage tree_sitter_kotlin loadJavascriptLanguage tree_sitter_javascript loadTypescriptLanguage loadTsxLanguage tree_sitter_tsx tree_sitter_typescript tree_sitter_java ts_parser_parse_string SymbolLookup downcallHandle TSTreeCursor ts_tree_cursor_new ts_node_is_named
package lynxindex.parsing;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemoryLayout;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.StructLayout;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;
import lynxindex.Log;

/**
 * Raw bindings to the C library {@code libtree-sitter}, loaded from an explicit path
 * (no C shim, no JNI). Package-private plumbing for {@link TsParser}, {@link TsTree}
 * and {@link TsNode}; callers use those classes.
 *
 * <p>The libraries are found in {@link #libraryDir()} (system property {@value #DIR_PROPERTY}, default the
 * {@code external/tree-sitter/<os>-<arch>} layout of the install). Native memory behind parsers and trees is freed
 * deterministically by their {@code close()}; {@link #liveHandles()} counts what is still open.
 */
public final class TreeSitter {
    /** System property with the directory holding libtree-sitter and the grammar libraries. */
    public static final String DIR_PROPERTY = "lynx.treesitter.dir";
    /** Library directory below an install root: {@code external/tree-sitter/<os>-<arch>}. */
    public static final String DEFAULT_LAYOUT = "external/tree-sitter";
    private static final Logger LOG = Log.get("treesitter");
    private static final AtomicBoolean AVAILABILITY_LOGGED = new AtomicBoolean();

    /** {@code TSNode}: uint32 context[4]; const void *id; const TSTree *tree (32 bytes). */
    static final StructLayout NODE = MemoryLayout.structLayout(
            MemoryLayout.sequenceLayout(4, ValueLayout.JAVA_INT),
            ValueLayout.ADDRESS, ValueLayout.ADDRESS);
    /** {@code TSTreeCursor}: const void *tree; const void *id; uint32 context[3] (32 bytes with padding). */
    static final StructLayout CURSOR = MemoryLayout.structLayout(
            ValueLayout.ADDRESS, ValueLayout.ADDRESS,
            MemoryLayout.sequenceLayout(3, ValueLayout.JAVA_INT), MemoryLayout.paddingLayout(4));
    /** {@code TSPoint}: uint32 row; uint32 column. */
    static final StructLayout POINT = MemoryLayout.structLayout(
            ValueLayout.JAVA_INT, ValueLayout.JAVA_INT);

    /** {@code TSInput}: void *payload; read callback; int encoding (padded to 8); decode callback (32 bytes). */
    static final StructLayout INPUT = MemoryLayout.structLayout(
            ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.JAVA_INT, MemoryLayout.paddingLayout(4),
            ValueLayout.ADDRESS);
    /** {@code TSParseOptions} (v0.27.2): void *payload; bool (*progress_callback)(TSParseState *) (16 bytes). */
    static final StructLayout PARSE_OPTIONS = MemoryLayout.structLayout(ValueLayout.ADDRESS, ValueLayout.ADDRESS);

    static final Linker LINKER = Linker.nativeLinker();
    private static final AtomicInteger LIVE = new AtomicInteger();
    private static volatile TreeSitter instance;

    final MethodHandle parserNew, parserDelete, parserSetLanguage, parserParseString, parserParseWithOptions, parserReset;
    final MethodHandle treeDelete, treeRootNode;
    final MethodHandle nodeType, nodeStartPoint, nodeEndPoint, nodeStartByte, nodeEndByte;
    final MethodHandle nodeNamedChildCount, nodeNamedChild, nodeHasError, nodeChildByFieldName, nodeIsNull;
    final MethodHandle nodeIsNamed, cursorNew, cursorDelete, cursorGotoFirstChild, cursorGotoNextSibling, cursorCurrentNode;

    private TreeSitter(Path lib) {
        SymbolLookup l = lookup(lib);
        MemoryLayout p = ValueLayout.ADDRESS, i = ValueLayout.JAVA_INT;
        parserNew = fn(l, "ts_parser_new", FunctionDescriptor.of(p));
        parserDelete = fn(l, "ts_parser_delete", FunctionDescriptor.ofVoid(p));
        parserSetLanguage = fn(l, "ts_parser_set_language", FunctionDescriptor.of(ValueLayout.JAVA_BOOLEAN, p, p));
        parserParseString = fn(l, "ts_parser_parse_string", FunctionDescriptor.of(p, p, p, p, i));
        parserParseWithOptions = fn(l, "ts_parser_parse_with_options",
                FunctionDescriptor.of(p, p, p, INPUT, PARSE_OPTIONS));
        parserReset = fn(l, "ts_parser_reset", FunctionDescriptor.ofVoid(p));
        treeDelete = fn(l, "ts_tree_delete", FunctionDescriptor.ofVoid(p));
        treeRootNode = fn(l, "ts_tree_root_node", FunctionDescriptor.of(NODE, p));
        nodeType = fn(l, "ts_node_type", FunctionDescriptor.of(p, NODE));
        nodeStartPoint = fn(l, "ts_node_start_point", FunctionDescriptor.of(POINT, NODE));
        nodeEndPoint = fn(l, "ts_node_end_point", FunctionDescriptor.of(POINT, NODE));
        nodeStartByte = fn(l, "ts_node_start_byte", FunctionDescriptor.of(i, NODE));
        nodeEndByte = fn(l, "ts_node_end_byte", FunctionDescriptor.of(i, NODE));
        nodeNamedChildCount = fn(l, "ts_node_named_child_count", FunctionDescriptor.of(i, NODE));
        nodeNamedChild = fn(l, "ts_node_named_child", FunctionDescriptor.of(NODE, NODE, i));
        nodeHasError = fn(l, "ts_node_has_error", FunctionDescriptor.of(ValueLayout.JAVA_BOOLEAN, NODE));
        nodeChildByFieldName = fn(l, "ts_node_child_by_field_name", FunctionDescriptor.of(NODE, NODE, p, i));
        nodeIsNull = fn(l, "ts_node_is_null", FunctionDescriptor.of(ValueLayout.JAVA_BOOLEAN, NODE));
        MemoryLayout bool = ValueLayout.JAVA_BOOLEAN;
        nodeIsNamed = fn(l, "ts_node_is_named", FunctionDescriptor.of(bool, NODE));
        cursorNew = fn(l, "ts_tree_cursor_new", FunctionDescriptor.of(CURSOR, NODE));
        cursorDelete = fn(l, "ts_tree_cursor_delete", FunctionDescriptor.ofVoid(p));
        cursorGotoFirstChild = fn(l, "ts_tree_cursor_goto_first_child", FunctionDescriptor.of(bool, p));
        cursorGotoNextSibling = fn(l, "ts_tree_cursor_goto_next_sibling", FunctionDescriptor.of(bool, p));
        cursorCurrentNode = fn(l, "ts_tree_cursor_current_node", FunctionDescriptor.of(NODE, p));
    }

    /**
     * The shared binding to {@code libtree-sitter} in {@link #libraryDir()}.
     *
     * @throws TreeSitterException if the library is missing or cannot be loaded
     */
    static TreeSitter get() {
        TreeSitter t = instance;
        if (t == null) {
            synchronized (TreeSitter.class) {
                if ((t = instance) == null) {
                    instance = t = new TreeSitter(libraryPath("tree-sitter"));
                }
            }
        }
        return t;
    }

    /** Platform directory name, e.g. {@code linux-x86_64}. */
    public static String platform() {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        os = os.startsWith("linux") ? "linux" : os.startsWith("mac") ? "darwin"
                : os.startsWith("windows") ? "windows" : os.replace(' ', '_');
        String arch = System.getProperty("os.arch", "").toLowerCase(Locale.ROOT);
        arch = arch.equals("amd64") ? "x86_64" : arch.equals("arm64") ? "aarch64" : arch;
        return os + "-" + arch;
    }

    /**
     * Directory of the native libraries: the system property {@value #DIR_PROPERTY} if set, else
     * {@code external/tree-sitter/<os>-<arch>} relative to the install (the directory above the compiled
     * classes, or the directory of the jar; for a checkout that is the repository root, for the dist
     * package the unpacked {@code dist/}).
     */
    public static Path libraryDir() {
        String dir = System.getProperty(DIR_PROPERTY);
        if (dir != null && !dir.isBlank()) {
            return Path.of(dir);
        }
        return installRoot().resolve(DEFAULT_LAYOUT).resolve(platform());
    }

    private static Path installRoot() {
        try {
            Path loc = Path.of(TreeSitter.class.getProtectionDomain().getCodeSource().getLocation().toURI())
                    .toAbsolutePath();
            Path parent = loc.getParent();
            return parent != null ? parent : loc;
        } catch (Exception e) {
            return Path.of("").toAbsolutePath();
        }
    }

    /** File name of a library on this OS, e.g. {@code tree-sitter-java} becomes {@code libtree-sitter-java.so}. */
    static String libraryFileName(String name) {
        return "lib" + name + (platform().startsWith("darwin") ? ".dylib" : ".so");
    }

    /** Path of the library {@code name} (for example {@code tree-sitter} or {@code tree-sitter-java}) in {@link #libraryDir()}. */
    public static Path libraryPath(String name) {
        return libraryDir().resolve(libraryFileName(name));
    }

    /** True if the core library file exists in {@link #libraryDir()}. */
    public static boolean isAvailable() {
        return Files.isRegularFile(libraryPath("tree-sitter"));
    }

    /**
     * Logs one WARNING line (once per JVM) if the native libraries are missing, so callers such as
     * refresh can continue without element indexing. Returns {@link #isAvailable()}.
     */
    public static boolean checkAvailableOnce() {
        boolean ok = isAvailable();
        if (!ok && AVAILABILITY_LOGGED.compareAndSet(false, true)) {
            LOG.warning("Tree-sitter libraries not found in " + libraryDir()
                    + "; element indexing is disabled (set -D" + DIR_PROPERTY + ")");
        }
        return ok;
    }

    /** Test hook: allows {@link #checkAvailableOnce()} to log again. */
    public static void resetAvailabilityLogForTests() {
        AVAILABILITY_LOGGED.set(false);
    }

    /**
     * Loads a grammar shared library and returns the {@code TSLanguage*} from its entry point
     * (for Java: {@code tree_sitter_java}). The library stays loaded for the life of the JVM.
     *
     * @throws TreeSitterException naming the path if the file is missing or has no such symbol
     */
    public static MemorySegment loadLanguage(Path grammarLib, String entryPoint) {
        SymbolLookup l = lookup(grammarLib);
        MemorySegment sym = l.find(entryPoint).orElseThrow(() -> new TreeSitterException(
                "Grammar library " + grammarLib + " has no symbol " + entryPoint));
        try {
            return (MemorySegment) LINKER.downcallHandle(sym,
                    FunctionDescriptor.of(ValueLayout.ADDRESS)).invokeExact();
        } catch (Throwable e) {
            throw new TreeSitterException("Calling " + entryPoint + " in " + grammarLib + " failed", e);
        }
    }

    /** Loads the Java grammar ({@code libtree-sitter-java}) from {@link #libraryDir()}. */
    public static MemorySegment loadJavaLanguage() {
        return loadLanguage(libraryPath("tree-sitter-java"), "tree_sitter_java");
    }

    /** Loads the C grammar ({@code libtree-sitter-c}) from {@link #libraryDir()}. */
    public static MemorySegment loadCLanguage() {
        return loadLanguage(libraryPath("tree-sitter-c"), "tree_sitter_c");
    }

    /**
     * Loads the grammar whose entry point is {@code entryPoint} (for example {@code tree_sitter_cpp}) from the library
     * named after it ({@code libtree-sitter-cpp}) in {@link #libraryDir()}. The naming rule covers every grammar that
     * is one library per entry point (Java, C, C++, Go, Rust, Python, JavaScript, TypeScript, TSX); a repository with several grammars
     * (tree-sitter-typescript) builds one library per grammar, so the rule holds for each of them.
     */
    public static MemorySegment loadGrammar(String entryPoint) {
        return loadLanguage(libraryPath(entryPoint.replace('_', '-')), entryPoint);
    }

    /** Loads the C++ grammar ({@code libtree-sitter-cpp}) from {@link #libraryDir()}. */
    public static MemorySegment loadCppLanguage() {
        return loadGrammar("tree_sitter_cpp");
    }

    /** Loads the Go grammar ({@code libtree-sitter-go}) from {@link #libraryDir()}. */
    public static MemorySegment loadGoLanguage() {
        return loadGrammar("tree_sitter_go");
    }

    /** Loads the Rust grammar ({@code libtree-sitter-rust}) from {@link #libraryDir()}. */
    public static MemorySegment loadRustLanguage() {
        return loadGrammar("tree_sitter_rust");
    }

    /** Loads the JavaScript grammar ({@code libtree-sitter-javascript}, includes JSX) from {@link #libraryDir()}. */
    public static MemorySegment loadJavascriptLanguage() {
        return loadGrammar("tree_sitter_javascript");
    }

    /** Loads the Kotlin grammar ({@code libtree-sitter-kotlin}, fwcd/tree-sitter-kotlin, pin in PINS.txt) from {@link #libraryDir()}. */
    public static MemorySegment loadKotlinLanguage() {
        return loadGrammar("tree_sitter_kotlin");
    }

    /** Loads the Python grammar ({@code libtree-sitter-python}) from {@link #libraryDir()}. */
    public static MemorySegment loadPythonLanguage() {
        return loadGrammar("tree_sitter_python");
    }

    /**
     * Loads the TypeScript grammar ({@code libtree-sitter-typescript}, entry point {@code tree_sitter_typescript}).
     * The tree-sitter-typescript repository holds two grammars (ticket 2530); each has its own library and entry
     * point, so the {@link #loadGrammar} naming rule applies to both.
     */
    public static MemorySegment loadTypescriptLanguage() {
        return loadGrammar("tree_sitter_typescript");
    }

    /** Loads the TSX grammar ({@code libtree-sitter-tsx}, entry point {@code tree_sitter_tsx}), TypeScript plus JSX. */
    public static MemorySegment loadTsxLanguage() {
        return loadGrammar("tree_sitter_tsx");
    }

    /** Number of parsers and trees created and not yet closed (leak check for tests). */
    public static int liveHandles() {
        return LIVE.get();
    }

    static void opened() {
        LIVE.incrementAndGet();
    }

    static void closed() {
        LIVE.decrementAndGet();
    }

    private static SymbolLookup lookup(Path lib) {
        if (!Files.isRegularFile(lib)) {
            throw new TreeSitterException("Tree-sitter library not found: " + lib);
        }
        try {
            return SymbolLookup.libraryLookup(lib, Arena.global());
        } catch (IllegalArgumentException e) {
            throw new TreeSitterException("Cannot load Tree-sitter library " + lib + ": " + e.getMessage(), e);
        }
    }

    private static MethodHandle fn(SymbolLookup l, String name, FunctionDescriptor d) {
        MemorySegment s = l.find(name).orElseThrow(() -> new TreeSitterException("Symbol not found: " + name));
        return LINKER.downcallHandle(s, d);
    }
}
