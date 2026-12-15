// @file_purpose Pre-parse macro blanking for the C++ extractor: overwrites export macros in class heads, __qualifier__ macros and leading all-caps macros with spaces so the grammar can read the declaration; offsets and lines never change.
// @keywords CppMacroBlanker blankMacros blankClassHeadMacros CV_EXPORTS DUNDER_QUALIFIER LEADING_MACRO CLASS_HEAD_MACRO GHC_INLINE
package lynxindex.parsing;

import java.nio.charset.StandardCharsets;

/** Macro blanking before parsing for {@link CppElementExtractor} (rules there, ticket 2434). */
final class CppMacroBlanker {
    private CppMacroBlanker() {}

    /** CUDA-style qualifier macros: lower-case {@code __name__} not followed by {@code (} ({@code __attribute__(( ))} stays). */
    private static final java.util.regex.Pattern DUNDER_QUALIFIER = java.util.regex.Pattern.compile(
            "\\b__[a-z][a-z0-9]*(?:_[a-z0-9]+)*__\\b(?!\\s*\\()");

    /** {@code GHC_INLINE path::path(...)}: an all-caps macro starting a line before an out-of-line {@code Qual::name(}. */
    private static final java.util.regex.Pattern LEADING_MACRO = java.util.regex.Pattern.compile(
            "(?m)^[ \\t]*([A-Z][A-Z0-9]*_[A-Z0-9_]*)[ \\t]+(?=[\\w:<>&*~ \\t]*::~?\\w+[ \\t]*\\()");

    /**
     * All blanking steps before parsing: {@link #blankClassHeadMacros}, {@code __qualifier__} macros and a leading
     * all-caps macro of an out-of-line member definition. Offsets and lines never change.
     */
    static byte[] blankMacros(byte[] source) {
        byte[] b = blankClassHeadMacros(source);
        String latin = new String(b, StandardCharsets.ISO_8859_1);
        byte[] copy = null;
        java.util.regex.Matcher m = DUNDER_QUALIFIER.matcher(latin);
        while (m.find()) {
            int ls = latin.lastIndexOf('\n', m.start()) + 1;
            if (latin.startsWith("#", firstNonBlank(latin, ls))) {
                continue; // #ifdef __linux__ keeps its name
            }
            if (copy == null) {
                copy = b.clone();
            }
            java.util.Arrays.fill(copy, m.start(), m.end(), (byte) ' ');
        }
        m = LEADING_MACRO.matcher(latin);
        while (m.find()) {
            if (copy == null) {
                copy = b.clone();
            }
            java.util.Arrays.fill(copy, m.start(1), m.end(1), (byte) ' ');
        }
        return copy == null ? b : copy;
    }

    private static int firstNonBlank(String s, int from) {
        int i = from;
        while (i < s.length() && (s.charAt(i) == ' ' || s.charAt(i) == '\t')) {
            i++;
        }
        return i;
    }

    /** {@code class CV_EXPORTS Foo : public Bar {}}: an all-caps macro between the keyword and the class name. */
    private static final java.util.regex.Pattern CLASS_HEAD_MACRO = java.util.regex.Pattern.compile(
            "\\b(?:class|struct|union)\\s+([A-Z][A-Z0-9_]+)\\s+(?!final\\b)[A-Za-z_]\\w*\\s*(?:final\\s*)?[:{]");

    /**
     * The grammar cannot read an export macro in a class head and turns the whole class into a function definition.
     * {@code class MACRO Name} followed by {@code :} or {@code {} is never valid C++ without the macro, so the macro
     * is overwritten by spaces before parsing. Byte offsets and lines stay the same, element text always comes from the
     * original bytes. Only this unambiguous position is handled; macros before return types are not.
     */
    static byte[] blankClassHeadMacros(byte[] source) {
        String latin = new String(source, StandardCharsets.ISO_8859_1); // one char per byte: offsets are byte offsets
        java.util.regex.Matcher m = CLASS_HEAD_MACRO.matcher(latin);
        byte[] copy = null;
        while (m.find()) {
            if (copy == null) {
                copy = source.clone();
            }
            java.util.Arrays.fill(copy, m.start(1), m.end(1), (byte) ' ');
        }
        return copy == null ? source : copy;
    }
}
