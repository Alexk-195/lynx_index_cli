// @file_purpose Tests for ParserRegistry: extension lookup (Java, C, C++, .h rule with h_language), parser name format, parsers id via registry (ticket 2381).
// @keywords ParserRegistryTest rust@1 kotlin@1 tree_sitter_kotlin javascript@1 tree_sitter_javascript tree_sitter_rust python@1 tree_sitter_python typescript@1 tsx@1 tree_sitter_typescript tree_sitter_tsx d.ts mts cts forPath forFile h_language hLanguage_cppMakesHNone extensionMatch_isCaseSensitive java@1 c@1 cpp@1 tree_sitter_java tree_sitter_c tree_sitter_cpp parserId extractors hasExtractor
import lynxindex.*;
import lynxindex.parsing.CppElementExtractor;
import lynxindex.parsing.ParserRegistry;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

public class ParserRegistryTest {

    @TempDir
    Path tempDir;

    @AfterEach
    void tearDown() {
        if (Database.isInitialized()) Database.close();
    }

    @Test
    void entries_haveExpectedNamesAndEntryPoints() {
        assertEquals("java@1", ParserRegistry.JAVA.name());
        assertEquals("tree_sitter_java", ParserRegistry.JAVA.entryPoint());
        assertEquals("c@1", ParserRegistry.C.name());
        assertEquals("tree_sitter_c", ParserRegistry.C.entryPoint());
        assertEquals("cpp@" + CppElementExtractor.PARSER_VERSION, ParserRegistry.CPP.name());
        assertEquals("tree_sitter_cpp", ParserRegistry.CPP.entryPoint());
        assertEquals("go@1", ParserRegistry.GO.name());
        assertEquals("tree_sitter_go", ParserRegistry.GO.entryPoint());
        assertEquals("rust@1", ParserRegistry.RUST.name());
        assertEquals("tree_sitter_rust", ParserRegistry.RUST.entryPoint());
        assertEquals("python@1", ParserRegistry.PYTHON.name());
        assertEquals("tree_sitter_python", ParserRegistry.PYTHON.entryPoint());
        assertEquals("kotlin@1", ParserRegistry.KOTLIN.name());
        assertEquals("tree_sitter_kotlin", ParserRegistry.KOTLIN.entryPoint());
        assertEquals("javascript@1", ParserRegistry.JAVASCRIPT.name());
        assertEquals("tree_sitter_javascript", ParserRegistry.JAVASCRIPT.entryPoint());
        assertEquals("typescript@1", ParserRegistry.TYPESCRIPT.name());
        assertEquals("tree_sitter_typescript", ParserRegistry.TYPESCRIPT.entryPoint());
        assertEquals("tsx@1", ParserRegistry.TSX.name());
        assertEquals("tree_sitter_tsx", ParserRegistry.TSX.entryPoint());
        assertEquals(ParserRegistry.TYPESCRIPT_PARSER_VERSION, ParserRegistry.TSX_PARSER_VERSION); // one extractor, one version
        for (ParserRegistry.Entry e : new ParserRegistry.Entry[] {ParserRegistry.JAVA, ParserRegistry.C, ParserRegistry.CPP, ParserRegistry.GO, ParserRegistry.RUST, ParserRegistry.PYTHON, ParserRegistry.KOTLIN, ParserRegistry.JAVASCRIPT, ParserRegistry.TYPESCRIPT, ParserRegistry.TSX}) {
            assertTrue(e.name().matches("^[a-z]+@[0-9]+$"), e.name());
        }
    }

    @Test
    void lookup_byExtension() {
        assertSame(ParserRegistry.JAVA, ParserRegistry.forPath("proj/src/A.java", null));
        assertSame(ParserRegistry.C, ParserRegistry.forPath("proj/main.c", null));
        assertSame(ParserRegistry.C, ParserRegistry.forPath("proj/main.h", null));
        assertNull(ParserRegistry.forPath("proj/README.md", null));
        for (String ext : new String[] {".cpp", ".cc", ".cxx", ".hpp", ".hh", ".hxx"}) {
            assertSame(ParserRegistry.CPP, ParserRegistry.forPath("proj/x" + ext, null), ext);
        }
        assertSame(ParserRegistry.GO, ParserRegistry.forPath("proj/x.go", null));
        assertSame(ParserRegistry.GO, ParserRegistry.forPath("proj/x.go", "cpp"));
        assertSame(ParserRegistry.RUST, ParserRegistry.forPath("proj/lib.rs", null));
        assertSame(ParserRegistry.RUST, ParserRegistry.forPath("proj/lib.rs", "cpp"));
        assertSame(ParserRegistry.PYTHON, ParserRegistry.forPath("proj/pkg/mod.py", null));
        assertSame(ParserRegistry.PYTHON, ParserRegistry.forPath("proj/mod.py", "cpp"));
        assertNull(ParserRegistry.forPath("proj/mod.pyi", null));
        assertNull(ParserRegistry.forPath("proj/mod.pyc", null));
        assertNull(ParserRegistry.forPath("proj/mod.PY", null));
        for (String ext : new String[] {".kt", ".kts"}) {
            assertSame(ParserRegistry.KOTLIN, ParserRegistry.forPath("proj/x" + ext, null), ext);
            assertSame(ParserRegistry.KOTLIN, ParserRegistry.forPath("proj/x" + ext, "cpp"), ext);
        }
        assertNull(ParserRegistry.forPath("proj/x.KT", null));
        assertNull(ParserRegistry.forPath("proj/x.ktm", null));
        for (String ext : new String[] {".js", ".mjs", ".cjs", ".jsx"}) {
            assertSame(ParserRegistry.JAVASCRIPT, ParserRegistry.forPath("proj/x" + ext, null), ext);
            assertSame(ParserRegistry.JAVASCRIPT, ParserRegistry.forPath("proj/x" + ext, "cpp"), ext);
        }
        assertNull(ParserRegistry.forPath("proj/x.map", null));
        assertNull(ParserRegistry.forPath("proj/x.JS", null));
        assertSame(ParserRegistry.TYPESCRIPT, ParserRegistry.forPath("proj/a.ts", null));
        assertSame(ParserRegistry.TYPESCRIPT, ParserRegistry.forPath("proj/types/a.d.ts", null));
        assertSame(ParserRegistry.TYPESCRIPT, ParserRegistry.forPath("proj/a.mts", null));
        assertSame(ParserRegistry.TYPESCRIPT, ParserRegistry.forPath("proj/a.cts", null));
        assertSame(ParserRegistry.TSX, ParserRegistry.forPath("proj/App.tsx", null));
        assertSame(ParserRegistry.TSX, ParserRegistry.forPath("proj/App.tsx", "cpp"));
        assertNull(ParserRegistry.forPath("proj/a.TS", null)); // extension match is case-sensitive
        assertNull(ParserRegistry.forPath("proj/App.TSX", null));
        assertNull(ParserRegistry.forPath("proj/a.tsc", null));
        assertNull(ParserRegistry.forPath("proj/a.mtsx", null));
        assertNull(ParserRegistry.forPath("proj/a.ts.map", null));
        assertNull(ParserRegistry.forPath("proj/a.js.map", null));
        assertNull(ParserRegistry.forPath("proj/a.jsonc", null));
        assertNull(ParserRegistry.forPath("proj/x.rst", null));
        assertNull(ParserRegistry.forPath("proj/x.mod", null));
        assertNull(ParserRegistry.forPath("proj/x.cp", null));
        assertNull(ParserRegistry.forPath("proj/Makefile", null));
        assertNull(ParserRegistry.forPath("proj/.gitignore", null));
        assertNull(ParserRegistry.forPath("proj/dir.java/file", null));
    }

    @Test
    void extensionMatch_isCaseSensitive() {
        assertNull(ParserRegistry.forPath("proj/MAIN.H", null));
        assertNull(ParserRegistry.forPath("proj/MAIN.C", null));
        assertNull(ParserRegistry.forPath("proj/A.JAVA", null));
        assertNull(ParserRegistry.forPath("proj/A.CPP", null));
        assertNull(ParserRegistry.forPath("proj/A.HPP", null));
        assertNull(ParserRegistry.forPath("proj/A.GO", null));
    }

    @Test
    void hLanguage_cppMakesHCpp_cStaysC_othersUnaffected() {
        assertSame(ParserRegistry.C, ParserRegistry.forPath("p/a.h", "c"));
        assertSame(ParserRegistry.C, ParserRegistry.forPath("p/a.h", ""));
        assertSame(ParserRegistry.CPP, ParserRegistry.forPath("p/a.h", "cpp"));
        assertNull(ParserRegistry.forPath("p/a.h", "rust"));
        assertNull(ParserRegistry.forPath("p/a.h", "go"));
        assertSame(ParserRegistry.CPP, ParserRegistry.forPath("p/a.hpp", "c"));
        assertSame(ParserRegistry.C, ParserRegistry.forPath("p/a.c", "cpp"));
        assertSame(ParserRegistry.JAVA, ParserRegistry.forPath("p/A.java", "cpp"));
    }

    @Test
    void forFile_readsSourceConfig() throws Exception {
        Database.initialize(new LynxIndexConfiguration(), tempDir.resolve("t.db").toString());
        long p = new Projects(Database.getConnection()).ensureProject("p", "/tmp/p").id();
        SourceConfig cfg = new SourceConfig(Database.getConnection());
        assertSame(ParserRegistry.C, ParserRegistry.forFile(cfg, p, "p/a.h"));
        cfg.setHLanguage(p, "cpp");
        assertSame(ParserRegistry.CPP, ParserRegistry.forFile(cfg, p, "p/a.h"));
        assertSame(ParserRegistry.C, ParserRegistry.forFile(cfg, p, "p/a.c"));
        cfg.setHLanguage(p, "");
        assertSame(ParserRegistry.C, ParserRegistry.forFile(cfg, p, "p/a.h"));
    }

    @Test
    void parserId_isStablePerEntry_andDistinctAcrossEntries() throws Exception {
        Database.initialize(new LynxIndexConfiguration(), tempDir.resolve("t.db").toString());
        Parsers parsers = new Parsers(Database.getConnection());
        long j = ParserRegistry.parserId(parsers, ParserRegistry.JAVA);
        long c = ParserRegistry.parserId(parsers, ParserRegistry.C);
        long cpp = ParserRegistry.parserId(parsers, ParserRegistry.CPP);
        assertNotEquals(j, c);
        assertNotEquals(c, cpp);
        assertNotEquals(j, cpp);
        assertEquals(j, ParserRegistry.parserId(parsers, ParserRegistry.JAVA));
        assertEquals("java@1", parsers.findName(j));
    }

    @Test
    void everyEntryHasAnExtractor_andNothingElseIsRegistered() {
        for (ParserRegistry.Entry e : new ParserRegistry.Entry[] {ParserRegistry.JAVA, ParserRegistry.C, ParserRegistry.CPP, ParserRegistry.GO, ParserRegistry.RUST, ParserRegistry.PYTHON, ParserRegistry.KOTLIN, ParserRegistry.JAVASCRIPT, ParserRegistry.TYPESCRIPT, ParserRegistry.TSX}) {
            assertTrue(ParserRegistry.hasExtractor(e), e.name());
        }
        assertFalse(ParserRegistry.hasExtractor(null));
        assertEquals(java.util.Set.of("java", "c", "cpp", "go", "rust", "python", "kotlin", "javascript", "typescript", "tsx"), ParserRegistry.extractors().keySet());
    }
}
