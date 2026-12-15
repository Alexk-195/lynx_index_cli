// @file_purpose Tree-sitter parser handle (AutoCloseable): set language, parse UTF-8 bytes into a TsTree.
// @keywords TsParser forC forCpp forGo forRust forPython forKotlin forJavascript forTypescript forTsx forJava ts_parser_new ts_parser_delete ts_parser_set_language ts_parser_parse_with_options ts_parser_reset TSParseOptions progress_callback ParseDeadline
package lynxindex.parsing;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.nio.charset.StandardCharsets;

/**
 * A native {@code TSParser}. Not thread-safe; use one per thread. Close it to free the native parser.
 */
public final class TsParser implements AutoCloseable {
    private final TreeSitter ts = TreeSitter.get();
    private MemorySegment parser;

    /**
     * Creates a parser for the given language.
     *
     * @param language a {@code TSLanguage*} from {@link TreeSitter#loadLanguage}
     * @throws TreeSitterException if the language ABI version is incompatible with the library
     */
    public TsParser(MemorySegment language) {
        try {
            parser = (MemorySegment) ts.parserNew.invokeExact();
            TreeSitter.opened();
            if (!(boolean) ts.parserSetLanguage.invokeExact(parser, language)) {
                close();
                throw new TreeSitterException("ts_parser_set_language rejected the language (ABI version mismatch)");
            }
        } catch (TreeSitterException e) {
            throw e;
        } catch (Throwable e) {
            throw new TreeSitterException("Creating Tree-sitter parser failed", e);
        }
    }

    /** Creates a parser for the C grammar from {@link TreeSitter#libraryDir()}. */
    public static TsParser forC() {
        return new TsParser(TreeSitter.loadCLanguage());
    }

    /** Creates a parser for the C++ grammar from {@link TreeSitter#libraryDir()}. */
    public static TsParser forCpp() {
        return new TsParser(TreeSitter.loadCppLanguage());
    }

    /** Creates a parser for the Go grammar from {@link TreeSitter#libraryDir()}. */
    public static TsParser forGo() {
        return new TsParser(TreeSitter.loadGoLanguage());
    }

    /** Creates a parser for the Rust grammar from {@link TreeSitter#libraryDir()}. */
    public static TsParser forRust() {
        return new TsParser(TreeSitter.loadRustLanguage());
    }

    /** Creates a parser for the Kotlin grammar (.kt, .kts) from {@link TreeSitter#libraryDir()}. */
    public static TsParser forKotlin() {
        return new TsParser(TreeSitter.loadKotlinLanguage());
    }

    /** Creates a parser for the Python grammar from {@link TreeSitter#libraryDir()}. */
    public static TsParser forPython() {
        return new TsParser(TreeSitter.loadPythonLanguage());
    }

    /** Creates a parser for the JavaScript grammar (JSX included) from {@link TreeSitter#libraryDir()}. */
    public static TsParser forJavascript() {
        return new TsParser(TreeSitter.loadJavascriptLanguage());
    }

    /** Creates a parser for the TypeScript grammar (no JSX) from {@link TreeSitter#libraryDir()}. */
    public static TsParser forTypescript() {
        return new TsParser(TreeSitter.loadTypescriptLanguage());
    }

    /** Creates a parser for the TSX grammar (TypeScript with JSX) from {@link TreeSitter#libraryDir()}. */
    public static TsParser forTsx() {
        return new TsParser(TreeSitter.loadTsxLanguage());
    }

    /** Creates a parser for the Java grammar from {@link TreeSitter#libraryDir()}. */
    public static TsParser forJava() {
        return new TsParser(TreeSitter.loadJavaLanguage());
    }

    /**
     * Parses UTF-8 source bytes. Tree-sitter works on byte offsets, so pass the file bytes
     * unchanged, never a re-encoded String of different content.
     *
     * @return the tree; the caller must close it
     */
    public TsTree parse(byte[] utf8) {
        if (parser == null) {
            throw new IllegalStateException("parser is closed");
        }
        try (Arena tmp = Arena.ofConfined()) {
            MemorySegment text = tmp.allocate(Math.max(1, utf8.length));
            MemorySegment.copy(utf8, 0, text, java.lang.foreign.ValueLayout.JAVA_BYTE, 0, utf8.length);
            MemorySegment tree = (MemorySegment) ts.parserParseString.invokeExact(
                    parser, MemorySegment.NULL, text, utf8.length);
            if (tree.equals(MemorySegment.NULL)) {
                throw new TreeSitterException("ts_parser_parse_string returned no tree");
            }
            return new TsTree(ts, tree);
        } catch (TreeSitterException e) {
            throw e;
        } catch (Throwable e) {
            throw new TreeSitterException("Parsing failed", e);
        }
    }

    /**
     * Parses UTF-8 source bytes under a {@link ParseDeadline} (ticket 2453): {@code ts_parser_parse_with_options}
     * with a progress callback that cancels the parse once the deadline has expired. After a cancel the parser is
     * reset and can be used again.
     *
     * @return the tree; the caller must close it
     * @throws ParseDeadline.ParseTimeoutException if the deadline expired before or during the parse
     */
    public TsTree parse(byte[] utf8, ParseDeadline deadline) {
        if (deadline == null || deadline == ParseDeadline.NONE) {
            return parse(utf8);
        }
        if (parser == null) {
            throw new IllegalStateException("parser is closed");
        }
        deadline.check();
        try (Arena tmp = Arena.ofConfined()) {
            MemorySegment text = tmp.allocate(Math.max(1, utf8.length));
            MemorySegment.copy(utf8, 0, text, ValueLayout.JAVA_BYTE, 0, utf8.length);
            MemorySegment input = tmp.allocate(TreeSitter.INPUT);
            input.set(ValueLayout.ADDRESS, 0, MemorySegment.NULL);
            input.set(ValueLayout.ADDRESS, 8, Upcalls.READ);
            input.set(ValueLayout.JAVA_INT, 16, 0); // TSInputEncodingUTF8
            input.set(ValueLayout.ADDRESS, 24, MemorySegment.NULL);
            MemorySegment opts = tmp.allocate(TreeSitter.PARSE_OPTIONS);
            opts.set(ValueLayout.ADDRESS, 0, MemorySegment.NULL);
            opts.set(ValueLayout.ADDRESS, 8, Upcalls.PROGRESS);
            State st = new State(text, utf8.length, deadline);
            State.CURRENT.set(st);
            MemorySegment tree;
            try {
                tree = (MemorySegment) ts.parserParseWithOptions.invokeExact(parser, MemorySegment.NULL, input, opts);
            } finally {
                State.CURRENT.remove();
            }
            if (tree.equals(MemorySegment.NULL)) {
                ts.parserReset.invokeExact(parser); // required before the parser parses another document
                if (st.cancelled) {
                    throw new ParseDeadline.ParseTimeoutException(deadline.budgetMillis());
                }
                throw new TreeSitterException("ts_parser_parse_with_options returned no tree");
            }
            return new TsTree(ts, tree);
        } catch (TreeSitterException | ParseDeadline.ParseTimeoutException e) {
            throw e;
        } catch (Throwable e) {
            throw new TreeSitterException("Parsing failed", e);
        }
    }

    /** Per-parse state the native callbacks read (thread-local: upcalls run on the thread that called the parse). */
    private static final class State {
        static final ThreadLocal<State> CURRENT = new ThreadLocal<>();
        final MemorySegment text;
        final long length;
        final ParseDeadline deadline;
        boolean cancelled;

        State(MemorySegment text, long length, ParseDeadline deadline) {
            this.text = text;
            this.length = length;
            this.deadline = deadline;
        }
    }

    /** The two upcall stubs, created once per JVM; they find their state through {@link State#CURRENT}. */
    private static final class Upcalls {
        static final MemorySegment READ;
        static final MemorySegment PROGRESS;

        static {
            try {
                MethodHandles.Lookup lk = MethodHandles.lookup();
                READ = TreeSitter.LINKER.upcallStub(lk.findStatic(Upcalls.class, "read", MethodType.methodType(
                        MemorySegment.class, MemorySegment.class, int.class, MemorySegment.class, MemorySegment.class)),
                        FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.JAVA_INT,
                                TreeSitter.POINT, ValueLayout.ADDRESS), Arena.global());
                PROGRESS = TreeSitter.LINKER.upcallStub(lk.findStatic(Upcalls.class, "progress",
                        MethodType.methodType(boolean.class, MemorySegment.class)),
                        FunctionDescriptor.of(ValueLayout.JAVA_BOOLEAN, ValueLayout.ADDRESS), Arena.global());
            } catch (ReflectiveOperationException e) {
                throw new ExceptionInInitializerError(e);
            }
        }

        /** TSInput.read: hands out the rest of the buffer from {@code byteIndex}, then end of input. */
        static MemorySegment read(MemorySegment payload, int byteIndex, MemorySegment point, MemorySegment bytesRead) {
            MemorySegment br = bytesRead.reinterpret(4);
            State st = State.CURRENT.get();
            if (st == null || byteIndex < 0 || byteIndex >= st.length) {
                br.set(ValueLayout.JAVA_INT, 0, 0);
                return MemorySegment.NULL;
            }
            br.set(ValueLayout.JAVA_INT, 0, (int) (st.length - byteIndex));
            return st.text.asSlice(byteIndex);
        }

        /** TSParseOptions.progress_callback: true cancels. Must never throw (an exception here kills the JVM). */
        static boolean progress(MemorySegment parseState) {
            State st = State.CURRENT.get();
            if (st == null) {
                return false;
            }
            try {
                if (st.deadline.pollNative()) {
                    st.cancelled = true;
                    return true;
                }
            } catch (Throwable t) {
                st.cancelled = true;
                return true;
            }
            return false;
        }
    }

    /** Parses a String as UTF-8. */
    public TsTree parse(String source) {
        return parse(source.getBytes(StandardCharsets.UTF_8));
    }

    @Override
    public void close() {
        if (parser != null) {
            try {
                ts.parserDelete.invokeExact(parser);
            } catch (Throwable e) {
                throw new TreeSitterException("ts_parser_delete failed", e);
            } finally {
                parser = null;
                TreeSitter.closed();
            }
        }
    }
}
