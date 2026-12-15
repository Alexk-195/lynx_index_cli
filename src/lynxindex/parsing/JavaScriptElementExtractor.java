// @file_purpose Pure JavaScript element extractor: source bytes (.js .mjs .cjs .jsx) in, list of Element out (classes, functions, methods, constructors, fields, arrow functions in constants, JSDoc) via Tree-sitter, no database; shares its walk with TypeScriptElementExtractor.
// @keywords JavaScriptElementExtractor PARSER_VERSION ExtractionException tree_sitter_javascript field_definition jsx JSDoc CommonJS module.exports parameter names
package lynxindex.parsing;

import java.util.List;

/**
 * Extracts the structural elements of one JavaScript file ({@code .js}, {@code .mjs}, {@code .cjs}, {@code .jsx};
 * grammar {@code tree_sitter_javascript}, which includes JSX). Pure function of the bytes: no database, no files.
 *
 * <p>The walk is the one of {@link TypeScriptElementExtractor} (ticket 2530) in its JavaScript mode, so every rule
 * written there holds here (kinds, qualified names, line ranges, doc comments, ERROR handling, uniqueness); this
 * class lists what is specific to JavaScript (ticket 2431):
 * <ul>
 * <li>Kinds: {@code cls} class (declaration, {@code export}ed, {@code export default}), {@code fn} function,
 * {@code mth} method, {@code ctor} constructor, {@code prp} getter or setter, {@code fld} class field. {@code ifc},
 * {@code enm}, {@code ev}, {@code ns} do not exist in JavaScript. A top-level {@code { }} block is not an element.</li>
 * <li>Function values: {@code const|let|var name = <arrow function | function expression | generator>} directly in the
 * file (with or without {@code export}) is an {@code fn}; a class field with such a value is a {@code mth}
 * ({@code handle = (e) => {}} gives {@code Cls.handle(e)}). Nothing inside a function body or other block is an
 * element. {@code React.memo(() => ..)}, {@code styled.div}, class expressions assigned to a variable, destructuring
 * and object-literal members ({@code { fn() {} }}) are not elements.</li>
 * <li>Parameters: names, since there are no types. The names in source order, separated by {@code ", "}; a default
 * value is dropped ({@code (a, b = 2)} gives {@code a, b}); a rest parameter keeps its dots ({@code ...args}); a
 * destructured parameter is {@code {...}} (object pattern) or {@code [...]} (array pattern), defaults inside it
 * included, so a signature never contains an expression; an arrow function with one parameter without parentheses
 * ({@code x => 1}) gives {@code x}. Qualified names are {@code f(a, b)}, {@code Cls.m(a)}, {@code Cls.constructor(a)}.</li>
 * <li>{@code return_type} is {@code null} for everything except a constructor (JavaScript has no return types; JSDoc
 * {@code @returns} is not parsed). A constructor keeps the TypeScript rule: its return type is the qualified name of its
 * class, so constructors look the same in every language.</li>
 * <li>Doc comment: the JSDoc {@code /** *}{@code /} block as in TypeScript. Hashbang lines and {@code 'use strict'}
 * are ignored.</li>
 * <li>CommonJS ({@code module.exports = ..}, {@code exports.name = function () {}}, {@code Foo.prototype.bar = function}) and
 * other assignments to member expressions are NOT elements in this version (decision: they are expression
 * statements, the name is not a declaration and the same name can be assigned several times; only the declaring
 * forms above are cheap and unambiguous). Follow-up if measurements show the need. A function declared first and
 * then exported ({@code function f() {} module.exports = f}) is an element as the declaration.</li>
 * <li>Errors: as in TypeScript. A non-blank file with nothing extracted whose top level has no JavaScript statement
 * throws; flow-typed or otherwise partly unparsable files yield what the recovered tree contains.</li>
 * </ul>
 *
 * <p>The parser name is {@code javascript@<PARSER_VERSION>}. Any change to the rules above, to the shared walk where it
 * affects JavaScript, or to the grammar pin bumps {@link #PARSER_VERSION} in the same commit.
 */
public final class JavaScriptElementExtractor {
    private JavaScriptElementExtractor() {}

    /** The {@code <n>} of the parser name {@code javascript@<n>}. Bump on every rule or grammar change. */
    public static final int PARSER_VERSION = 1;

    /** Extracts the elements of a JavaScript file given as UTF-8 bytes. */
    public static List<Element> extract(byte[] source) {
        return extract(source, ParseDeadline.NONE);
    }

    /** Like {@link #extract(byte[])} under a {@link ParseDeadline} (ticket 2453). */
    public static List<Element> extract(byte[] source, ParseDeadline deadline) {
        try (TsParser parser = TsParser.forJavascript()) {
            return extract(parser, source, deadline);
        }
    }

    /**
     * Like {@link #extract(byte[], ParseDeadline)} with a caller-owned parser ({@link TsParser#forJavascript()}).
     *
     * @throws TypeScriptElementExtractor.ExtractionException if the file cannot be parsed at all or two elements share
     *         (kind, name, start line)
     */
    public static List<Element> extract(TsParser parser, byte[] source, ParseDeadline deadline) {
        return TypeScriptElementExtractor.extract(parser, source, deadline, true);
    }
}
