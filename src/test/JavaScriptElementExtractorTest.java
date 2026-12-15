// @file_purpose Tests for JavaScriptElementExtractor (javascript@1): sample elements, parameter names, arrow functions in constants, JSDoc, JSX, CommonJS (not elements), hashbang, ERROR tolerance, uniqueness and limits over the real agents JavaScript tree.
// @keywords JavaScriptElementExtractorTest realJavaScriptTree LYNX_REAL_TREE_DIR jsx commonJsAssignmentsAreNotElements hashbang minified assertUnique expiredDeadline
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import lynxindex.parsing.Element;
import lynxindex.parsing.ElementLimits;
import lynxindex.parsing.JavaScriptElementExtractor;
import lynxindex.parsing.ParseDeadline;
import lynxindex.parsing.TsParser;
import org.junit.jupiter.api.Test;

@org.junit.jupiter.api.Tag("slow")
class JavaScriptElementExtractorTest {
    private static final String SAMPLE = """
            #!/usr/bin/env node
            'use strict';
            import { Base } from './base.js';

            /** A client. */
            export class Client extends Base {
                /** The name. */
                name = 'x';
                static MAX;
                #secret = 1;
                handler = (e) => {};

                constructor(host, port = 80, ...rest) {
                    super();
                }

                /** Connects. */
                async connect(addr, { a, b }, [c], cb = () => {}) {
                    const inner = () => 1;
                }

                get size() { return 1; }
                set size(v) {}
                static create() { return null; }
                static { init(); }
                *gen() {}
                [Symbol.iterator]() {}
            }

            /** Makes. */
            export function make(a, b = 2) {}
            export default function () {}
            export const arrow = async x => x;
            const local = function named(y) {};
            let g = function* () {};
            var notFn = 1, f2 = (p, q) => p;
            const klass = class {};
            const { d } = obj;
            module.exports = { m() {} };
            exports.helper = function (z) {};
            Foo.prototype.bar = function () {};
            { function inBlock() {} }
            """;

    private static List<Element> js(String src) {
        return JavaScriptElementExtractor.extract(src.getBytes(StandardCharsets.UTF_8));
    }

    private static List<String> names(List<Element> es) {
        List<String> r = new ArrayList<>();
        for (Element e : es) {
            r.add(e.kind() + " " + e.qualifiedName());
        }
        return r;
    }

    private static Element find(List<Element> es, String qname) {
        return es.stream().filter(e -> e.qualifiedName().equals(qname)).findFirst()
                .orElseThrow(() -> new AssertionError(qname + " not in " + names(es)));
    }

    private static void assertUnique(List<Element> es) {
        Set<String> seen = new HashSet<>();
        for (Element e : es) {
            assertTrue(seen.add(e.kind() + "|" + e.qualifiedName() + "|" + e.startLine()), "duplicate " + e);
        }
    }

    @Test
    void sample_yieldsExpectedElements() {
        List<Element> es = js(SAMPLE);
        assertEquals(List.of(
                "cls Client", "fld Client.name", "fld Client.MAX", "fld Client.#secret", "mth Client.handler(e)",
                "ctor Client.constructor(host, port, ...rest)", "mth Client.connect(addr, {...}, [...], cb)",
                "prp Client.size", "prp Client.size", "mth Client.create()", "mth Client.gen()",
                "mth Client.[Symbol.iterator]()",
                "fn make(a, b)", "fn default()", "fn arrow(x)", "fn local(y)", "fn g()", "fn f2(p, q)"), names(es));
        assertUnique(es);
    }

    @Test
    void returnTypeIsNullExceptForConstructors() {
        for (Element e : js(SAMPLE)) {
            if (e.kind().equals("ctor")) {
                assertEquals("Client", e.returnType());
                continue;
            }
            assertNull(e.returnType(), e.toString());
        }
    }

    @Test
    void docsParentsAndRanges() {
        List<Element> es = js(SAMPLE);
        Element c = find(es, "Client");
        assertEquals("A client.", c.docText());
        assertNull(c.parentIndex());
        assertEquals(6, c.startLine()); // export keyword line
        assertEquals("The name.", find(es, "Client.name").docText());
        assertEquals("Connects.", find(es, "Client.connect(addr, {...}, [...], cb)").docText());
        assertEquals("Makes.", find(es, "make(a, b)").docText());
        assertEquals(0, find(es, "Client.name").parentIndex());
        assertNull(find(es, "make(a, b)").parentIndex());
        assertNull(find(es, "Client.handler(e)").docText());
        Element make = find(es, "make(a, b)");
        assertEquals(make.startLine(), make.endLine());
        assertTrue(make.docEndLine() < make.startLine());
    }

    @Test
    void commonJsAssignmentsAndNestedFunctionsAreNotElements() {
        List<Element> es = js("module.exports = { m() {} };\nexports.helper = function (z) {};\nFoo.prototype.bar = function () {};\n"
                + "function outer() { function inner() {} const f = () => 1; }\n{ function inBlock() {} }\n");
        assertEquals(List.of("fn outer()"), names(es));
    }

    @Test
    void functionDeclaredThenExportedIsAnElement() {
        assertEquals(List.of("fn f(a)"), names(js("function f(a) {}\nmodule.exports = f;\n")));
    }

    @Test
    void anonymousDefaultExports() {
        assertEquals(List.of("cls default", "mth default.m()"), names(js("export default class { m() {} }")));
        assertEquals(List.of("fn default(a)"), names(js("export default (a) => a;")));
        assertEquals(List.of(), names(js("export default { a() {} };")));
    }

    @Test
    void jsxSample_isParsedAndFunctionComponentsAreElements() {
        String src = """
                import React from 'react';
                /** Button. */
                export function Button({ label, onClick }) {
                    return <button onClick={onClick}>{label}</button>;
                }
                export const Card = ({ children }) => <div className="card">{children}</div>;
                class App extends React.Component {
                    render() { return <><Button label="x" /><Card>a</Card></>; }
                }
                export default App;
                """;
        List<Element> es = js(src);
        assertEquals(List.of("fn Button({...})", "fn Card({...})", "cls App", "mth App.render()"), names(es));
        assertEquals("Button.", es.get(0).docText());
    }

    @Test
    void multipleDeclaratorsGetOwnRanges() {
        List<Element> es = js("const a = () => 1,\n  b = () => 2;\n");
        assertEquals(List.of("fn a()", "fn b()"), names(es));
        assertEquals(1, es.get(0).startLine());
        assertEquals(1, es.get(0).endLine());
        assertEquals(2, es.get(1).startLine());
    }

    @Test
    void emptyAndStatementOnlyFilesGiveNoElements() {
        assertEquals(List.of(), js(""));
        assertEquals(List.of(), js("console.log(1);\n"));
        assertEquals(List.of(), js("// just a comment\n"));
    }

    @Test
    void mergeConflictMarkersInsideAClassDoNotInventMembers() {
        List<Element> es = js("class A {\n<<<<<<< HEAD\n  a() {}\n=======\n  b() {}\n>>>>>>> branch\n  c() {}\n}\n");
        assertEquals("cls A", names(es).get(0));
        assertUnique(es);
    }

    @Test
    void unparsableFileThrows() {
        assertThrows(lynxindex.parsing.TypeScriptElementExtractor.ExtractionException.class,
                () -> js("}}} ))) @@@ <<< >>>\n"));
    }

    @Test
    void minifiedLineIsStoppedByTheLineLimit() {
        String line = "function a(b){return b}".repeat(2000);
        assertTrue(line.length() > 20000);
        assertEquals(ElementLimits.LINE_TOO_LONG, ElementLimits.DEFAULTS.violation(line.getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void expiredDeadlineThrowsTimeout() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 200; i++) {
            sb.append("class S").append(i).append(" { a = 1; m() {} }\nfunction f").append(i).append("() {}\n");
        }
        assertThrows(ParseDeadline.ParseTimeoutException.class,
                () -> JavaScriptElementExtractor.extract(sb.toString().getBytes(StandardCharsets.UTF_8),
                        ParseDeadline.expiringAfterChecks(50, 1000L)));
    }

    /**
     * Real JavaScript tree: a directory of real sources given by the environment variable {@code LYNX_REAL_TREE_DIR} (read only).
     * Every {@code .js .mjs .cjs .jsx} file within the 512 KB and 20,000-byte line limits must extract without failure
     * and without duplicate key. Numbers per extension are printed.
     */
    @Test
    void realJavaScriptTree_everyFileExtracts_keysAreUnique() throws IOException {
        String dir = System.getenv("LYNX_REAL_TREE_DIR");
        assumeTrue(dir != null && !dir.isBlank(), "skipped: set LYNX_REAL_TREE_DIR to a directory of real JavaScript sources to run this test");
        Path root = Path.of(dir);
        assumeTrue(Files.isDirectory(root), "skipped: LYNX_REAL_TREE_DIR is not a directory: " + root);
        List<Path> files;
        try (Stream<Path> s = Files.walk(root)) {
            files = s.filter(p -> {
                String n = p.toString();
                return (n.endsWith(".js") || n.endsWith(".mjs") || n.endsWith(".cjs") || n.endsWith(".jsx"))
                        && Files.isRegularFile(p) && !Files.isSymbolicLink(p);
            }).sorted().toList();
        }
        assumeTrue(files.size() > 100, "expected a large JavaScript tree under " + root + ", found " + files.size());
        java.util.Map<String, long[]> stats = new java.util.TreeMap<>(); // ext -> files, elements, failures, empty, skipped, ms
        List<String> failures = new ArrayList<>();
        try (TsParser parser = TsParser.forJavascript()) {
            for (Path f : files) {
                String n = f.toString();
                String ext = n.substring(n.lastIndexOf('.'));
                long[] st = stats.computeIfAbsent(ext, k -> new long[6]);
                byte[] bytes = Files.readAllBytes(f);
                if (ElementLimits.DEFAULTS.violation(bytes) != null) {
                    st[4]++;
                    continue;
                }
                long t0 = System.nanoTime();
                try {
                    List<Element> es = JavaScriptElementExtractor.extract(parser, bytes, ParseDeadline.NONE);
                    assertUnique(es);
                    for (int i = 0; i < es.size(); i++) {
                        Element e = es.get(i);
                        assertTrue(e.startLine() <= e.endLine(), f + " " + e);
                        assertTrue(e.parentIndex() == null || e.parentIndex() < i, f + " " + e);
                        assertTrue(e.kind().equals("ctor") || e.returnType() == null, f + " " + e);
                        if (e.docStartLine() != null) {
                            assertTrue(e.docEndLine() <= e.startLine(), f + " " + e);
                        }
                    }
                    st[0]++;
                    st[1] += es.size();
                    if (es.isEmpty()) {
                        st[3]++;
                    }
                } catch (AssertionError | RuntimeException ex) {
                    st[2]++;
                    failures.add(f + ": " + ex.getMessage());
                }
                st[5] += (System.nanoTime() - t0) / 1_000_000;
            }
        }
        stats.forEach((ext, st) -> System.out.println("JavaScriptElementExtractorTest real tree " + root + " " + ext
                + ": files=" + st[0] + " elements=" + st[1] + " failures=" + st[2] + " emptyResults=" + st[3]
                + " skippedByLimits=" + st[4] + " ms=" + st[5]));
        assertTrue(failures.isEmpty(), failures.size() + " failures, first: " + failures.stream().limit(10).toList());
        assertTrue(stats.get(".js")[1] > 1000, "elements: " + stats.get(".js")[1]);
    }
}
