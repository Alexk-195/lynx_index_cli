// @file_purpose Tests that the committed Tree-sitter libraries match the SHA-256 values in MANIFEST.txt and that the pins file and manifest agree.
// @keywords TreeSitterLibrariesTest MULTI_GRAMMAR multiGrammarPins libtree-sitter-tsx.so libtree-sitter-typescript.so MANIFEST.txt PINS.txt sha256 committed binaries external/tree-sitter linux-x86_64 supply chain
import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import lynxindex.parsing.TreeSitter;
import org.junit.jupiter.api.Test;

class TreeSitterLibrariesTest {
    private static List<String[]> rows(Path file) throws Exception {
        return Files.readAllLines(file).stream()
                .filter(l -> !l.isBlank() && !l.startsWith("#"))
                .map(l -> java.util.Arrays.stream(l.split("\\|")).map(String::trim).toArray(String[]::new))
                .toList();
    }

    @Test
    void committedLibraries_matchManifestSha256() throws Exception {
        Path dir = TreeSitter.libraryDir();
        List<String[]> rows = rows(dir.resolve("MANIFEST.txt"));
        // one pin may yield several libraries (tree-sitter-typescript: libtree-sitter-typescript.so and libtree-sitter-tsx.so)
        List<String[]> pins = rows(dir.getParent().resolve("PINS.txt"));
        assertTrue(rows.size() >= pins.size(), "every pin has at least one manifest row");
        for (String[] pin : pins) {
            assertTrue(rows.stream().anyMatch(r -> r[1].equals(pin[1]) && r[2].equals(pin[2]) && r[3].equals(pin[3])),
                    "pin " + pin[0] + " has no manifest row");
        }
        for (String[] r : rows) {
            assertTrue(pins.stream().anyMatch(pin -> pin[1].equals(r[1]) && pin[2].equals(r[2]) && pin[3].equals(r[3])),
                    r[0] + " has no pin");
        }
        for (String[] r : rows) {
            assertEquals(5, r.length, String.join("|", r));
            byte[] bytes = Files.readAllBytes(dir.resolve(r[0]));
            String actual = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
            assertEquals(r[4], actual, "SHA-256 of " + r[0] + " differs from MANIFEST.txt");
            assertEquals(40, r[3].length(), "commit of " + r[0]);
        }
    }

    @Test
    void manifestPinsMatchPinsFile() throws Exception {
        Path dir = TreeSitter.libraryDir();
        List<String[]> pins = rows(dir.getParent().resolve("PINS.txt"));
        List<String[]> manifest = rows(dir.resolve("MANIFEST.txt"));
        for (String[] pin : pins) {
            String lib = "lib" + pin[0] + ".so";
            String[] m = manifest.stream().filter(r -> r[0].equals(lib)).findFirst().orElse(null);
            if (m == null) {
                // a repository with several grammars (tree-sitter-typescript) has no library named after the pin
                assertTrue(MULTI_GRAMMAR.containsKey(pin[0]), lib + " not in MANIFEST.txt");
                continue;
            }
            assertEquals(pin[1], m[1], lib + " repo");
            assertEquals(pin[2], m[2], lib + " tag");
            assertEquals(pin[3], m[3], lib + " commit");
        }
    }

    /** Pins that build one library per grammar directory (docs/tree_sitter_libraries.md, ticket 2530): pin name to libraries. */
    private static final java.util.Map<String, List<String>> MULTI_GRAMMAR = java.util.Map.of(
            "tree-sitter-typescript", List.of("libtree-sitter-typescript.so", "libtree-sitter-tsx.so"));

    /** Two libraries from one pin: both manifest lines carry the pin's repository, tag and commit. */
    @Test
    void multiGrammarPins_buildOneLibraryPerGrammarFromTheSamePin() throws Exception {
        Path dir = TreeSitter.libraryDir();
        List<String[]> pins = rows(dir.getParent().resolve("PINS.txt"));
        List<String[]> manifest = rows(dir.resolve("MANIFEST.txt"));
        for (var e : MULTI_GRAMMAR.entrySet()) {
            String[] pin = pins.stream().filter(p -> p[0].equals(e.getKey())).findFirst().orElseThrow();
            for (String lib : e.getValue()) {
                String[] m = manifest.stream().filter(r -> r[0].equals(lib)).findFirst()
                        .orElseThrow(() -> new AssertionError(lib + " not in MANIFEST.txt"));
                assertEquals(pin[1], m[1], lib + " repo");
                assertEquals(pin[2], m[2], lib + " tag");
                assertEquals(pin[3], m[3], lib + " commit");
                assertTrue(Files.isRegularFile(dir.resolve(lib)), lib);
            }
        }
    }

    /** The registry entries and the committed grammars move together (ticket 2500): no entry without its library. */
    @Test
    void everyRegisteredParserHasItsGrammarInTheManifestAndAsFile() throws Exception {
        Path dir = TreeSitter.libraryDir();
        List<String[]> manifest = rows(dir.resolve("MANIFEST.txt"));
        for (lynxindex.parsing.ParserRegistry.Entry e : List.of(lynxindex.parsing.ParserRegistry.JAVA,
                lynxindex.parsing.ParserRegistry.C, lynxindex.parsing.ParserRegistry.CPP,
                lynxindex.parsing.ParserRegistry.GO, lynxindex.parsing.ParserRegistry.RUST,
                lynxindex.parsing.ParserRegistry.PYTHON, lynxindex.parsing.ParserRegistry.KOTLIN,
                lynxindex.parsing.ParserRegistry.JAVASCRIPT,
                lynxindex.parsing.ParserRegistry.TYPESCRIPT, lynxindex.parsing.ParserRegistry.TSX)) {
            String lib = "lib" + e.entryPoint().replace('_', '-') + ".so";
            assertTrue(manifest.stream().anyMatch(r -> r[0].equals(lib)), lib + " not in MANIFEST.txt");
            assertTrue(Files.isRegularFile(dir.resolve(lib)), lib + " missing in " + dir);
        }
    }
}
