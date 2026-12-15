// @file_purpose Tests for TypeScriptElementExtractor (typescript@1 and tsx@1): sample elements, qualified names with parameter types, namespaces, enums, accessors, arrow functions in constants, docs and decorators, ERROR tolerance, uniqueness over a real TypeScript/TSX tree.
// @keywords TypeScriptElementExtractorTest realTypeScriptTree LYNX_REAL_TREE_DIR mergeConflictMarkers dTsStyleDeclarations expiredDeadline assertUnique anonymousDefaultExports parameterProperties_areFieldsOfTheClass
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import lynxindex.parsing.Element;
import lynxindex.parsing.ParseDeadline;
import lynxindex.parsing.ParserRegistry;
import lynxindex.parsing.TsParser;
import lynxindex.parsing.TypeScriptElementExtractor;
import org.junit.jupiter.api.Test;

@org.junit.jupiter.api.Tag("slow")
class TypeScriptElementExtractorTest {
    private static final String SAMPLE = """
            import { Base } from './base';

            /** A client. */
            export class Client<T> extends Base implements Closeable {
                /** The name. */
                private name: string = 'x';
                static readonly MAX?: number;
                #secret = 1;
                handler = (e: Event): void => {};
                cb: () => void;

                constructor(private host: string, port?: number, ...rest: string[]) {
                    super();
                }

                /** Connects. */
                async connect(addr: Array<T>, { a, b }: Opts, cb?: (x: number) => void): Promise<void> {
                    const inner = () => 1;
                }

                get size(): number { return 1; }
                set size(v: number) {}
                static create(): Client<any> { return null as any; }
            }

            /** Shape. */
            export interface Shape extends Base {
                id: number;
                label?: string;
                area(scale: number): number;
                (x: string): void;
                [key: string]: any;
            }

            export enum Color { Red = 1, Green, 'dark-blue' = 3 }
            export const enum Flag { A }
            type Alias = { a: string; m(): void };

            export namespace Net.Http {
                export function get(url: string): Promise<Response>;
                export class Req {}
            }

            export function make<T>(a: T, b = 2, [c]: number[]): void {}
            export const arrow = async (x: number): Promise<string> => 'x';
            const local = function (y) {};
            const notFn = 1;
            """;

    private static List<Element> ts(String src) {
        return TypeScriptElementExtractor.extract(src.getBytes(StandardCharsets.UTF_8), false);
    }

    private static List<Element> tsx(String src) {
        return TypeScriptElementExtractor.extract(src.getBytes(StandardCharsets.UTF_8), true);
    }

    /** kind|qualified_name|return_type|start-end|parent */
    private static String row(Element e) {
        return e.kind() + "|" + e.qualifiedName() + "|" + e.returnType() + "|" + e.startLine() + "-" + e.endLine()
                + "|" + e.parentIndex();
    }

    private static List<String> rows(List<Element> es) {
        return es.stream().map(TypeScriptElementExtractorTest::row).toList();
    }

    private static List<String> names(List<Element> es) {
        return es.stream().map(e -> e.kind() + " " + e.qualifiedName()).toList();
    }

    private static Element find(List<Element> es, String kind, String qname) {
        return es.stream().filter(e -> e.kind().equals(kind) && e.qualifiedName().equals(qname)).findFirst()
                .orElseThrow(() -> new AssertionError("missing " + kind + " " + qname + " in " + names(es)));
    }

    private static void assertUnique(List<Element> es) {
        Set<String> seen = new HashSet<>();
        for (Element e : es) {
            assertTrue(seen.add(e.kind() + "|" + e.qualifiedName() + "|" + e.startLine()), "duplicate " + row(e));
        }
    }

    // ===== sample =====

    @Test
    void sample_yieldsClassesMembersInterfacesEnumsNamespacesAndFunctions() {
        assertEquals(List.of(
                "cls|Client|null|4-24|null",
                "fld|Client.name|null|6-6|0",
                "fld|Client.MAX|null|7-7|0",
                "fld|Client.#secret|null|8-8|0",
                "mth|Client.handler(Event)|void|9-9|0",
                "fld|Client.cb|null|10-10|0",
                "ctor|Client.constructor(string, number?, ...string[])|Client|12-14|0",
                "fld|Client.host|null|12-12|0",
                "mth|Client.connect(Array<T>, Opts, (x: number) => void?)|Promise<void>|17-19|0",
                "prp|Client.size|number|21-21|0",
                "prp|Client.size|null|22-22|0",
                "mth|Client.create()|Client<any>|23-23|0",
                "ifc|Shape|null|27-33|null",
                "prp|Shape.id|null|28-28|12",
                "prp|Shape.label|null|29-29|12",
                "mth|Shape.area(number)|number|30-30|12",
                "enm|Color|null|35-35|null",
                "ev|Color.Red|null|35-35|16",
                "ev|Color.Green|null|35-35|16",
                "ev|Color.dark-blue|null|35-35|16",
                "enm|Flag|null|36-36|null",
                "ev|Flag.A|null|36-36|20",
                "ns|Net.Http|null|39-42|null",
                "fn|Net.Http.get(string)|Promise<Response>|40-40|22",
                "cls|Net.Http.Req|null|41-41|22",
                "fn|make(T, any, number[])|void|44-44|null",
                "fn|arrow(number)|Promise<string>|45-45|null",
                "fn|local(any)|null|46-46|null"),
                rows(ts(SAMPLE)).stream().map(r -> r).toList());
    }

    @Test
    void sample_docs() {
        List<Element> es = ts(SAMPLE);
        Element c = find(es, "cls", "Client");
        assertEquals("A client.", c.docText());
        assertEquals(3, c.docStartLine());
        assertEquals(3, c.docEndLine());
        assertEquals("The name.", find(es, "fld", "Client.name").docText());
        assertEquals("Connects.", find(es, "mth", "Client.connect(Array<T>, Opts, (x: number) => void?)").docText());
        assertEquals("Shape.", find(es, "ifc", "Shape").docText());
        assertNull(find(es, "fld", "Client.MAX").docText());
        assertNull(find(es, "enm", "Color").docText());
    }

    // ===== names and parameters =====

    @Test
    void parameters_typesAsWritten_namesAndDefaultsRemoved() {
        List<Element> es = ts("""
                function f(a: string, b?: number, ...c: boolean[]): void {}
                function g<T extends object>(this: Foo, x: Map<string, T[]>, { p, q }: Opts, [r]: number[], d: number = 3, cb: (n: number) => string) {}
                function h(x, y?) {}
                """);
        assertEquals(List.of(
                "fn|f(string, number?, ...boolean[])|void|1-1|null",
                "fn|g(Map<string, T[]>, Opts, number[], number, (n: number) => string)|null|2-2|null",
                "fn|h(any, any?)|null|3-3|null"), rows(es));
    }

    @Test
    void returnType_annotationTextOrNull() {
        List<Element> es = ts("""
                function a(): void {}
                function b() {}
                function c(x: unknown): x is string { return true; }
                function d(): Promise<Array<number>> { return null as any; }
                """);
        assertEquals("void", es.get(0).returnType());
        assertNull(es.get(1).returnType());
        assertEquals("x is string", es.get(2).returnType());
        assertEquals("Promise<Array<number>>", es.get(3).returnType());
    }

    @Test
    void constructor_returnTypeIsTheQualifiedClassName_andOverloadSignaturesCount() {
        List<Element> es = ts("""
                namespace N {
                    export class C {
                        constructor();
                        constructor(a: number);
                        constructor(a?: number) {}
                    }
                }
                """);
        assertEquals(List.of(
                "ns|N|null|1-7|null",
                "cls|N.C|null|2-6|0",
                "ctor|N.C.constructor()|N.C|3-3|1",
                "ctor|N.C.constructor(number)|N.C|4-4|1",
                "ctor|N.C.constructor(number?)|N.C|5-5|1"), rows(es));
    }

    @Test
    void overloads_shareNameDifferByTypesAndLine() {
        List<Element> es = ts("""
                export function over(a: string): void;
                export function over(a: number): void;
                export function over(a: any) {}
                """);
        assertEquals(List.of(
                "fn|over(string)|void|1-1|null",
                "fn|over(number)|void|2-2|null",
                "fn|over(any)|null|3-3|null"), rows(es));
    }

    @Test
    void sameSignatureTwice_differsByStartLine() {
        List<Element> es = ts("function f() {}\nfunction f() {}\n");
        assertEquals(List.of("fn|f()|null|1-1|null", "fn|f()|null|2-2|null"), rows(es));
        assertUnique(es);
    }

    @Test
    void sameKeyOnOneLine_failsAsDuplicate() {
        assertThrows(TypeScriptElementExtractor.ExtractionException.class, () -> ts("function f() {}; function f() {}\n"));
    }

    // ===== namespaces and ambient forms =====

    @Test
    void namespacesAndModules() {
        List<Element> es = ts("""
                declare module 'lodash' {
                    export function chunk<T>(a: T[], n?: number): T[][];
                }
                declare module '@scope/pkg';
                declare global {
                    interface Window { foo: string }
                }
                namespace A.B { namespace C { export class K {} } }
                module Legacy { export const f = () => 1; }
                declare namespace D { function g(): void; let v: number; }
                """);
        assertEquals(List.of(
                "ns|lodash|null|1-3|null",
                "fn|lodash.chunk(T[], number?)|T[][]|2-2|0",
                "ns|@scope/pkg|null|4-4|null",
                "ns|global|null|5-7|null",
                "ifc|global.Window|null|6-6|3",
                "prp|global.Window.foo|null|6-6|4",
                "ns|A.B|null|8-8|null",
                "ns|A.B.C|null|8-8|6",
                "cls|A.B.C.K|null|8-8|7",
                "ns|Legacy|null|9-9|null",
                "fn|Legacy.f()|null|9-9|9",
                "ns|D|null|10-10|null",
                "fn|D.g()|void|10-10|11"), rows(es).stream().map(r -> r).toList());
    }

    @Test
    void declareAndExportStartAtTheFirstKeyword() {
        List<Element> es = ts("""
                declare class A { m(): void; }
                export declare function f(): void;
                export abstract class B { abstract x: number; abstract get y(): string; protected abstract z(a: number): void; }
                """);
        assertEquals(List.of(
                "cls|A|null|1-1|null",
                "mth|A.m()|void|1-1|0",
                "fn|f()|void|2-2|null",
                "cls|B|null|3-3|null",
                "fld|B.x|null|3-3|3",
                "prp|B.y|string|3-3|3",
                "mth|B.z(number)|void|3-3|3"), rows(es));
    }

    @Test
    void dTsStyleDeclarations() {
        List<Element> es = ts("""
                export declare const enum E { A = 1 }
                export declare function f(x: number): string;
                export declare class C<T> { constructor(x: string); get v(): number; static bar: number; }
                declare const x: number;
                export {};
                """);
        assertEquals(List.of(
                "enm|E|null|1-1|null",
                "ev|E.A|null|1-1|0",
                "fn|f(number)|string|2-2|null",
                "cls|C|null|3-3|null",
                "ctor|C.constructor(string)|C|3-3|3",
                "prp|C.v|number|3-3|3",
                "fld|C.bar|null|3-3|3"), rows(es));
    }

    // ===== default exports =====

    @Test
    void anonymousDefaultExports_areCalledDefault() {
        assertEquals(List.of("cls|default|null|1-1|null", "mth|default.run()|null|1-1|0"),
                rows(ts("export default class { run() {} }\n")));
        assertEquals(List.of("fn|default(number)|null|1-1|null"), rows(ts("export default function (a: number) {}\n")));
        assertEquals(List.of("fn|default()|null|1-1|null"), rows(ts("export default () => {};\n")));
        assertEquals(List.of("cls|Named|null|1-1|null"), rows(ts("export default class Named {}\n")));
        assertEquals(List.of("fn|named()|null|1-1|null"), rows(ts("export default async function named() {}\n")));
        assertEquals(List.of("ifc|DI|null|1-1|null", "prp|DI.x|null|1-1|0"),
                rows(ts("export default interface DI { x: number }\n")));
        assertEquals(List.of(), rows(ts("const o = 1;\nexport default o;\nexport default { a() {} };\n")));
    }

    // ===== callables in variables =====

    @Test
    void arrowAndFunctionExpressionConstants_topLevelOrNamespaceOnly() {
        List<Element> es = ts("""
                export const a = (x: number) => x;
                let b = function () {};
                var c = async (): Promise<void> => {};
                const single = x => x;
                const wrapped = React.memo(() => 1);
                const cast = (() => 1) as Fn;
                const obj = { m() {}, p: () => 1 };
                const [d1, d2] = pair;
                const one = 1, two = () => {}, three = (z: string) => z;
                function outer() { const inner = () => 1; function nested() {} class Local {} }
                if (x) { const inIf = () => 1; }
                """);
        assertEquals(List.of(
                "fn|a(number)|null|1-1|null",
                "fn|b()|null|2-2|null",
                "fn|c()|Promise<void>|3-3|null",
                "fn|single(any)|null|4-4|null",
                "fn|two()|null|9-9|null",
                "fn|three(string)|null|9-9|null",
                "fn|outer()|null|10-10|null"), rows(es));
    }

    // ===== class members =====

    @Test
    void memberNames_asWritten() {
        List<Element> es = ts("""
                class K {
                    'quoted'() {}
                    [Symbol.iterator](): Iterator<number> { return null as any; }
                    123() {}
                    static async sm() {}
                    get() {}
                    static set(v: number) {}
                    static { init(); }
                    p = function () {};
                    q = 5;
                    abstract_: number;
                }
                """);
        assertEquals(List.of(
                "cls|K|null|1-12|null",
                "mth|K.quoted()|null|2-2|0",
                "mth|K.[Symbol.iterator]()|Iterator<number>|3-3|0",
                "mth|K.123()|null|4-4|0",
                "mth|K.sm()|null|5-5|0",
                "mth|K.get()|null|6-6|0",
                "mth|K.set(number)|null|7-7|0",
                "mth|K.p()|null|9-9|0",
                "fld|K.q|null|10-10|0",
                "fld|K.abstract_|null|11-11|0"), rows(es));
    }

    @Test
    void parameterProperties_areFieldsOfTheClass() {
        List<Element> es = ts("""
                class S {
                    constructor(
                        private readonly a: string,
                        public b: number,
                        readonly c: boolean,
                        @Inject(X) protected d: D,
                        plain: string,
                        e = 1,
                    ) {}
                }
                """);
        assertEquals(List.of(
                "cls|S|null|1-10|null",
                "ctor|S.constructor(string, number, boolean, D, string, any)|S|2-9|0",
                "fld|S.a|null|3-3|0",
                "fld|S.b|null|4-4|0",
                "fld|S.c|null|5-5|0",
                "fld|S.d|null|6-6|0"), rows(es));
    }

    @Test
    void interfaceMembers_propertiesAccessorsAndMethods() {
        List<Element> es = ts("""
                interface I<T> extends J<T> {
                    readonly a: string;
                    b?: (x: number) => void;
                    m?<U>(u: U): T;
                    get g(): number;
                    set g(v: number);
                    new (z: string): I<T>;
                    <V>(v: V): V;
                    readonly [i: number]: T;
                }
                """);
        assertEquals(List.of(
                "ifc|I|null|1-10|null",
                "prp|I.a|null|2-2|0",
                "prp|I.b|null|3-3|0",
                "mth|I.m(U)|T|4-4|0",
                "prp|I.g|number|5-5|0",
                "prp|I.g|null|6-6|0"), rows(es));
    }

    @Test
    void typeAliasesAreNotElements() {
        assertEquals(List.of(), rows(ts("type A = { a: string; m(): void };\nexport type B<T> = T | null;\n")));
    }

    // ===== docs and decorators =====

    @Test
    void decoratorsBeforeExport_startTheRange_docIsAboveThem() {
        List<Element> es = ts("""
                /** Doc. */
                @Component({ selector: 'x' })
                export class D1 {
                    /** Input doc. */
                    @Input()
                    name: string;

                    /** Method doc. */
                    @HostListener('click')
                    @Other()
                    onClick(e: Event) {}
                }
                @dec class D2 {}
                export @dec class D3 {}
                """);
        assertEquals(List.of(
                "cls|D1|null|2-12|null",
                "fld|D1.name|null|5-6|0",
                "mth|D1.onClick(Event)|null|9-11|0",
                "cls|D2|null|13-13|null",
                "cls|D3|null|14-14|null"), rows(es));
        assertEquals("Doc.", es.get(0).docText());
        assertEquals(1, es.get(0).docStartLine());
        assertEquals("Input doc.", es.get(1).docText());
        assertEquals(4, es.get(1).docStartLine());
        assertEquals("Method doc.", es.get(2).docText());
        assertEquals(8, es.get(2).docStartLine());
        assertEquals(8, es.get(2).docEndLine());
    }

    @Test
    void docRules() {
        List<Element> es = ts("""
                // line comment
                function a() {}
                /* plain block */
                function b() {}
                /** Real doc */
                // note in between
                function c() {}
                /** Multi
                 *  line
                 *
                 * doc.
                 */
                export function d() {}
                /**
                 * Blank line follows.
                 */

                function e() {}
                const x = 1; /** trailing of x */
                function f() {}
                /***/
                function g() {}
                /*** three stars */
                function h() {}
                """);
        assertNull(find(es, "fn", "a()").docText());
        assertNull(find(es, "fn", "b()").docText());
        assertNull(find(es, "fn", "c()").docText());
        assertEquals("Multi\n line\n\ndoc.", find(es, "fn", "d()").docText());
        assertEquals(8, find(es, "fn", "d()").docStartLine());
        assertEquals(12, find(es, "fn", "d()").docEndLine());
        assertEquals("Blank line follows.", find(es, "fn", "e()").docText());
        assertNull(find(es, "fn", "f()").docText());
        assertNull(find(es, "fn", "g()").docText());
        assertNull(find(es, "fn", "h()").docText());
    }

    @Test
    void docOnTheLineOfTheDeclaration_isADocWithEndLineEqualToStartLine() {
        List<Element> es = ts("/** Inline. */ function i() {}\ninterface J { /** P. */ p: string }\n");
        assertEquals("Inline.", es.get(0).docText());
        assertEquals(1, es.get(0).docEndLine());
        assertEquals(1, es.get(0).startLine());
        assertEquals("P.", find(es, "prp", "J.p").docText());
    }

    @Test
    void jsdocAboveExport_belongsToTheExportedDeclaration() {
        List<Element> es = ts("/** Exported. */\nexport const f = () => 1;\n");
        assertEquals("Exported.", es.get(0).docText());
        assertEquals(2, es.get(0).startLine());
    }

    // ===== TS/TSX grammars =====

    @Test
    void tsx_sampleWithJsxParsesAndYieldsComponents() {
        List<Element> es = tsx("""
                import React from 'react';

                /** Props. */
                interface Props { title: string; onClick?: () => void }

                /** The button. */
                export const Button = ({ title, onClick }: Props): JSX.Element => <button onClick={onClick}>{title}</button>;

                export function Card<T,>(props: { items: T[] }) {
                    return <div>{props.items.map(i => <span key={String(i)} />)}</div>;
                }

                const gen = <T,>(x: T) => x;

                export default class Page extends React.Component<Props> {
                    state = { a: 1 };
                    render() { return <><Button title="x" /></>; }
                }
                """);
        assertEquals(List.of(
                "ifc|Props|null|4-4|null",
                "prp|Props.title|null|4-4|0",
                "prp|Props.onClick|null|4-4|0",
                "fn|Button(Props)|JSX.Element|7-7|null",
                "fn|Card({ items: T[] })|null|9-11|null",
                "fn|gen(T)|null|13-13|null",
                "cls|Page|null|15-18|null",
                "fld|Page.state|null|16-16|6",
                "mth|Page.render()|null|17-17|6"), rows(es));
        assertEquals("The button.", find(es, "fn", "Button(Props)").docText());
        assertEquals("Props.", find(es, "ifc", "Props").docText());
    }

    @Test
    void ts_typeAssertionCastParsesWithTheTypeScriptGrammar() {
        List<Element> es = ts("export const c = <Foo>bar;\nexport function f(x: any) { return <string>x; }\n");
        assertEquals(List.of("fn|f(any)|null|2-2|null"), rows(es));
        // the same cast is not valid TSX (it reads as a JSX tag): the whole file is one syntax error and fails as not parsable
        assertThrows(TypeScriptElementExtractor.ExtractionException.class,
                () -> tsx("export const c = <Foo>bar;\nexport function f(x: any) { return 1; }\n"));
    }

    @Test
    void jsxInATsFile_isASyntaxErrorButRecovers() {
        assertDoesNotThrow(() -> ts("export function ok() { return 1; }\nconst x = <div>hi</div>;\n"));
    }

    // ===== errors =====

    @Test
    void mergeConflictMarkers_inAClassBody_dropTheBrokenMembersOnly() {
        List<Element> es = ts("""
                export class A {
                <<<<<<< HEAD
                  a(): void {}
                =======
                  b(): void {}
                >>>>>>> branch
                  c(): void {}
                }
                export function ok(x: number) {}
                """);
        assertTrue(names(es).contains("cls A"), names(es).toString());
        assertTrue(names(es).contains("mth A.b()"), names(es).toString());
        assertTrue(names(es).contains("mth A.c()"), names(es).toString());
        assertTrue(names(es).contains("fn ok(number)"), names(es).toString());
        assertFalse(names(es).contains("fld A.HEAD"), names(es).toString());
        assertFalse(names(es).contains("fld A.branch"), names(es).toString());
    }

    @Test
    void brokenDeclarationInTheMiddle_keepsTheRest() {
        List<Element> es = ts("function a() {}\n)))) ] }}\nfunction b() {}\n");
        assertTrue(names(es).contains("fn a()"), names(es).toString());
        assertTrue(names(es).contains("fn b()"), names(es).toString());
    }

    @Test
    void notTypeScript_throws_butEmptyAndCommentOnlyFilesAreEmpty() {
        assertThrows(TypeScriptElementExtractor.ExtractionException.class, () -> ts("@@@ ### not\n"));
        assertEquals(List.of(), ts(""));
        assertEquals(List.of(), ts("   \n"));
        assertEquals(List.of(), ts("// just a comment\n"));
        assertEquals(List.of(), ts("import a from 'b';\nconsole.log(a);\n"));
    }

    @Test
    void utf8_bytesAndLines() {
        List<Element> es = ts("// äöü 中文\n/** Döc. */\nexport function über(a: string) {}\n");
        assertEquals(1, es.size());
        assertEquals("über(string)", es.get(0).qualifiedName());
        assertEquals("Döc.", es.get(0).docText());
        assertEquals(3, es.get(0).startLine());
    }

    // ===== registry, deadline =====

    @Test
    void registry_hasBothEntriesWithOneVersion() {
        assertEquals("typescript@" + TypeScriptElementExtractor.PARSER_VERSION, ParserRegistry.TYPESCRIPT.name());
        assertEquals("tsx@" + TypeScriptElementExtractor.PARSER_VERSION, ParserRegistry.TSX.name());
        assertSame(ParserRegistry.TYPESCRIPT, ParserRegistry.forPath("src/a.ts", null));
        assertSame(ParserRegistry.TSX, ParserRegistry.forPath("src/a.tsx", null));
    }

    @Test
    void expiredDeadline_stopsTheExtraction() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 200; i++) {
            sb.append("class S").append(i).append(" { a: number; m() {} }\nfunction f").append(i).append("() {}\n");
        }
        assertThrows(ParseDeadline.ParseTimeoutException.class,
                () -> TypeScriptElementExtractor.extract(sb.toString().getBytes(StandardCharsets.UTF_8), false,
                        ParseDeadline.expiringAfterChecks(50, 1000L)));
    }

    // ===== real tree =====

    /** A TypeScript and a TSX parser, one pair per worker thread of {@link RealTreeParallel}. */
    private record TsPair(TsParser ts, TsParser tsx) implements AutoCloseable {
        @Override
        public void close() {
            ts.close();
            tsx.close();
        }
    }

    private static void addStats(java.util.Map<String, long[]> stats, String ext, long[] st) {
        synchronized (stats) {
            long[] sum = stats.computeIfAbsent(ext, k -> new long[6]);
            for (int i = 0; i < sum.length; i++) {
                sum[i] += st[i];
            }
        }
    }

    /**
     * Real TypeScript tree: a directory of real sources given by the environment variable {@code LYNX_REAL_TREE_DIR} (read only), mostly
     * TypeScript and TSX. Every {@code .ts}, {@code .tsx}, {@code .mts} and {@code .cts} file up to the 512 KB limit must
     * extract without failure and without a duplicate key. Numbers per extension are printed.
     */
    @Test
    void realTypeScriptTree_everyFileExtracts_keysAreUnique() throws Exception {
        String dir = System.getenv("LYNX_REAL_TREE_DIR");
        assumeTrue(dir != null && !dir.isBlank(), "skipped: set LYNX_REAL_TREE_DIR to a directory of real TypeScript sources to run this test");
        Path root = Path.of(dir);
        assumeTrue(Files.isDirectory(root), "skipped: LYNX_REAL_TREE_DIR is not a directory: " + root);
        List<Path> files;
        try (Stream<Path> s = Files.walk(root)) {
            files = s.filter(p -> {
                String n = p.toString();
                return (n.endsWith(".ts") || n.endsWith(".tsx") || n.endsWith(".mts") || n.endsWith(".cts"))
                        && Files.isRegularFile(p) && !Files.isSymbolicLink(p);
            }).sorted().toList();
        }
        assumeTrue(files.size() > 100, "expected a large TypeScript tree under " + root + ", found " + files.size());
        java.util.Map<String, long[]> stats = new java.util.TreeMap<>(); // ext -> files, elements, failures, empty, skipped, ms
        List<String> failures = Collections.synchronizedList(new ArrayList<>());
        RealTreeParallel.forEachFile(files, () -> new TsPair(TsParser.forTypescript(), TsParser.forTsx()), (pair, f) -> {
            TsParser tsParser = pair.ts();
            TsParser tsxParser = pair.tsx();
            String n = f.toString();
            String ext = n.substring(n.lastIndexOf('.'));
            long[] st = new long[6]; // this file's share: files, elements, failures, empty, skipped, ms
            if (Files.size(f) > 512 * 1024) {
                st[4]++;
                addStats(stats, ext, st);
                return;
            }
            long t0 = System.nanoTime();
            try {
                List<Element> es = TypeScriptElementExtractor.extract(ext.equals(".tsx") ? tsxParser : tsParser,
                        Files.readAllBytes(f), ParseDeadline.NONE);
                assertUnique(es);
                for (int i = 0; i < es.size(); i++) {
                    Element e = es.get(i);
                    assertTrue(e.startLine() <= e.endLine(), f + " " + row(e));
                    assertTrue(e.parentIndex() == null || e.parentIndex() < i, f + " " + row(e));
                    if (e.docStartLine() != null) {
                        assertTrue(e.docEndLine() <= e.startLine(), f + " " + row(e));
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
            addStats(stats, ext, st);
        });
        stats.forEach((ext, st) -> System.out.println("TypeScriptElementExtractorTest real tree " + root + " " + ext
                + ": files=" + st[0] + " elements=" + st[1] + " failures=" + st[2] + " emptyResults=" + st[3]
                + " skippedLarge=" + st[4] + " ms=" + st[5]));
        assertTrue(failures.isEmpty(), failures.size() + " failures, first: " + failures.stream().limit(10).toList());
        assertTrue(stats.get(".ts")[1] > 1000, "elements: " + stats.get(".ts")[1]);
    }
}
