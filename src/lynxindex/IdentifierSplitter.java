// @file_purpose Pure logic that splits code identifiers (camelCase, PascalCase, acronyms, digits, snake_case) into lowercase words for the derived content_words search field
// @keywords identifier splitter camelCase PascalCase snake_case SCREAMING_CASE acronym digits content_words words derived field ticket 2550
package lynxindex;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Splits identifiers into lowercase words (ticket 2550). Meilisearch splits on punctuation but not on
 * camelCase, so {@code uploadWithRetry} is one token. {@link #splitText} scans a text for identifier
 * runs (letters, digits, {@code _}) and returns the words of every run that actually splits; runs that are
 * a single word are skipped because the same token is already in {@code content}. Runs that start with
 * a digit (numbers, hex, {@code 16kb}) are skipped as noise.
 *
 * <p>Rules: {@code _} separates; a lower to upper change splits ({@code uploadWith}); an acronym ends before
 * the last upper of an upper run followed by a lower ({@code HTTPServer} → {@code http server}); letter/digit
 * changes split ({@code HTTPServer2} → {@code http server 2}).
 */
public final class IdentifierSplitter {

    private IdentifierSplitter() {}

    /** Words of one identifier, lowercase, in order. A plain word returns a one-element list; empty input an empty list. */
    public static List<String> splitIdentifier(String ident) {
        List<String> out = new ArrayList<>();
        if (ident == null) return out;
        int n = ident.length();
        int segStart = 0;
        for (int i = 0; i <= n; i++) {
            if (i == n || ident.charAt(i) == '_') {
                splitCamel(ident, segStart, i, out);
                segStart = i + 1;
            }
        }
        return out;
    }

    private static void splitCamel(String s, int from, int to, List<String> out) {
        int start = from;
        for (int i = from + 1; i < to; i++) {
            char prev = s.charAt(i - 1);
            char cur = s.charAt(i);
            boolean boundary;
            if (Character.isDigit(prev) != Character.isDigit(cur)) {
                boundary = true;
            } else if (Character.isLowerCase(prev) && Character.isUpperCase(cur)) {
                boundary = true;
            } else {
                // acronym end: "HTTPServer" splits before the 'S' (upper, upper, lower)
                boundary = Character.isUpperCase(prev) && Character.isUpperCase(cur)
                    && i + 1 < to && Character.isLowerCase(s.charAt(i + 1));
            }
            if (boundary) {
                out.add(s.substring(start, i).toLowerCase());
                start = i;
            }
        }
        if (start < to) out.add(s.substring(start, to).toLowerCase());
    }

    /**
     * Space-joined distinct words (first occurrence order) of all identifiers in {@code text} that split
     * into two or more words. Empty string when there are none.
     */
    public static String splitText(String text) {
        if (text == null || text.isEmpty()) return "";
        Set<String> words = new LinkedHashSet<>();
        int n = text.length();
        int i = 0;
        while (i < n) {
            if (!isIdentChar(text.charAt(i))) { i++; continue; }
            int j = i;
            while (j < n && isIdentChar(text.charAt(j))) j++;
            if (!Character.isDigit(text.charAt(i))) {
                List<String> parts = splitIdentifier(text.substring(i, j));
                if (parts.size() > 1) words.addAll(parts);
            }
            i = j;
        }
        return String.join(" ", words);
    }

    private static boolean isIdentChar(char c) {
        return c == '_' || Character.isLetterOrDigit(c);
    }
}
