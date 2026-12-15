// @file_purpose Immutable structural element (kind code, qualified name, return type, line ranges, doc, parent index) produced by the extractors.
// @keywords Element record kind qualifiedName returnType startLine endLine docText docStartLine docEndLine parentIndex elements
package lynxindex.parsing;

/**
 * One structural element of a source file, as stored in the {@code elements} table (schema v15, ticket 2370)
 * but independent of the database.
 *
 * @param kind          short kind code: {@code ns cls ifc enm ev ctor mth fld} (Java)
 * @param qualifiedName qualified name; callables include the parameter types, no return type
 * @param returnType    return type text, {@code void} for void, the class for a constructor; {@code null} for non-callables
 * @param startLine     1-based inclusive first line of the declaration (annotations and modifiers included, doc excluded)
 * @param endLine       1-based inclusive last line
 * @param docText       attached doc comment text without markers, or {@code null}
 * @param docStartLine  first line of the doc comment, {@code null} when there is no doc
 * @param docEndLine    last line of the doc comment, {@code null} when there is no doc
 * @param parentIndex   index of the parent element in the same list, or {@code null} for a root element
 */
public record Element(String kind, String qualifiedName, String returnType, int startLine, int endLine,
        String docText, Integer docStartLine, Integer docEndLine, Integer parentIndex) {
}
