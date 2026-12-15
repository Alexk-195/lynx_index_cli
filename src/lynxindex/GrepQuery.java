// @file_purpose Compiled grep query (regex, whole-buffer needle, required-literal byte pre-filter, index query tree) plus the ASCII/byte helpers behind it; pure string logic, no file scanning.
// @keywords GrepQuery compile regexNeedsNewline requiredLiteral prefilter needle Latin1 ignore case ASCII lowerAscii indexOfIgnoreAsciiCase surrogates fixed multi-line indexTree ticket 2090 3025
package lynxindex;

import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * A compiled search: the regex, the optional whole-buffer needle and the optional byte pre-filter.
 * Extracted from {@link GrepScanner} by ticket 2090; behaviour is unchanged. {@code GrepScanner}
 * keeps thin delegates for {@code compile}, {@code regexNeedsNewline} and {@code requiredLiteral}.
 */
public final class GrepQuery {
    private static final int MIN_PREFILTER_LEN = 3;

    final Pattern regex;
    final boolean ignoreCase;
    /** Non-null: case-sensitive fixed pattern (UTF-8 bytes) -> whole-buffer path, may contain newlines. */
    final byte[] needle;
    final String needleLatin1;
    /** Non-null: every matching file contains these bytes (ASCII-case-insensitive if ignoreCase). */
    final byte[] preBytes;
    final String preLatin1;
    /** What the grep index is asked for (ticket 3025); ANY when the pattern has no usable literal. */
    final GrepQueryTree indexTree;

    GrepQuery(Pattern regex, boolean ignoreCase, String fixedNeedle, String requiredLiteral, GrepQueryTree indexTree) {
        this.regex = regex;
        this.indexTree = indexTree;
        this.ignoreCase = ignoreCase;
        byte[] nb = null;
        String nl = null;
        if (fixedNeedle != null) {
            nb = fixedNeedle.getBytes(StandardCharsets.UTF_8);
            nl = new String(nb, StandardCharsets.ISO_8859_1);
        }
        this.needle = nb;
        this.needleLatin1 = nl;
        byte[] pb = null;
        String pl = null;
        if (requiredLiteral != null && requiredLiteral.length() >= MIN_PREFILTER_LEN
                && (!ignoreCase || isAscii(requiredLiteral))
                && noSurrogates(requiredLiteral)) {
            pb = requiredLiteral.getBytes(StandardCharsets.UTF_8);
            if (ignoreCase) {
                for (int i = 0; i < pb.length; i++) pb[i] = lowerAscii(pb[i]);
            } else {
                pl = new String(pb, StandardCharsets.ISO_8859_1);
            }
        }
        this.preBytes = pb;
        this.preLatin1 = pl;
    }

    /** True when the file cannot match, judged on raw bytes only (valid for any encoding state). */
    boolean rejects(byte[] data) {
        if (preBytes == null) return false;
        if (!ignoreCase) {
            return new String(data, StandardCharsets.ISO_8859_1).indexOf(preLatin1) < 0;
        }
        return indexOfIgnoreAsciiCase(data, preBytes) < 0;
    }

    /**
     * Compiles the query; throws {@link PatternSyntaxException} for an invalid regex and
     * {@link IllegalArgumentException} for a multi-line {@code --fixed} pattern combined with
     * {@code ignoreCase} (multi-line needles are byte-exact).
     */
    public static GrepQuery compile(String pattern, boolean fixed, boolean ignoreCase) {
        if (fixed && ignoreCase && pattern.indexOf('\n') >= 0) {
            throw new IllegalArgumentException(
                "a --fixed pattern containing a newline is a multi-line needle and is case-sensitive; drop --ignore_case");
        }
        int flags = 0;
        if (fixed) flags |= Pattern.LITERAL;
        if (ignoreCase) flags |= Pattern.CASE_INSENSITIVE;
        Pattern regex = Pattern.compile(pattern, flags);
        String required = fixed ? pattern : requiredLiteral(pattern);
        String needle = null;
        if (fixed && !ignoreCase && !pattern.isEmpty() && noSurrogates(pattern)) needle = pattern;
        GrepQueryTree tree = fixed ? GrepQueryTree.ofLiteral(pattern, ignoreCase) : GrepQueryTree.extract(pattern, ignoreCase);
        return new GrepQuery(regex, ignoreCase, needle, required, tree);
    }

    /**
     * True when a (non-fixed) regex contains an explicit newline outside a character class: lines never
     * contain {@code \n}, so such a pattern cannot match anything line-based; use {@code --fixed} for
     * multi-line needles.
     */
    public static boolean regexNeedsNewline(String re) {
        int depth = 0;
        for (int i = 0; i < re.length(); i++) {
            char c = re.charAt(i);
            if (c == '\\') {
                if (i + 1 < re.length() && re.charAt(i + 1) == 'n' && depth == 0) return true;
                i++;
            } else if (c == '[') depth++;
            else if (c == ']' && depth > 0) depth--;
            else if (c == '\n' && depth == 0) return true;
        }
        return false;
    }

    /**
     * Extracts the longest literal run that every match of the (flag-free) regex must contain, or
     * null when the pattern is not a plain concatenation (alternation, groups, classes, \Q..\E or
     * surrogates make it bail out). Quantified atoms are dropped from the run ({@code *}, {@code ?},
     * {@code {..}}) or end it ({@code +}).
     */
    public static String requiredLiteral(String re) {
        if (re.indexOf("\\Q") >= 0 || !noSurrogates(re)) return null;
        for (int k = 0; k < re.length(); k++) {
            char ch = re.charAt(k);
            if (ch == '\\') k++;                                   // escaped char: literal or class, handled below
            else if (ch == '|' || ch == '(' || ch == '[') return null; // alternation, group, class
        }
        String best = "";
        StringBuilder run = new StringBuilder();
        int n = re.length();
        int i = 0;
        while (i < n) {
            char c = re.charAt(i);
            if (c == '\\') {
                if (i + 1 >= n) return null;
                char d = re.charAt(i + 1);
                if (Character.isLetterOrDigit(d)) { // \d \w \b \t \1 ... : not a plain literal
                    if (run.length() > best.length()) best = run.toString();
                    run.setLength(0);
                } else {
                    run.append(d);
                }
                i += 2;
                continue;
            }
            switch (c) {
                case '*', '?' -> {
                    if (run.length() > 0) run.setLength(run.length() - 1);
                    if (run.length() > best.length()) best = run.toString();
                    run.setLength(0);
                }
                case '{' -> {
                    if (run.length() > 0) run.setLength(run.length() - 1);
                    if (run.length() > best.length()) best = run.toString();
                    run.setLength(0);
                    int close = re.indexOf('}', i);
                    if (close < 0) return null;
                    i = close;
                }
                case '+', '.', '^', '$', '}', ')' -> {
                    if (run.length() > best.length()) best = run.toString();
                    run.setLength(0);
                }
                default -> run.append(c);
            }
            i++;
        }
        if (run.length() > best.length()) best = run.toString();
        return best.isEmpty() ? null : best;
    }

    private static boolean isAscii(String s) {
        for (int i = 0; i < s.length(); i++) if (s.charAt(i) > 0x7f) return false;
        return true;
    }

    private static boolean noSurrogates(String s) {
        for (int i = 0; i < s.length(); i++) if (Character.isSurrogate(s.charAt(i))) return false;
        return true;
    }

    private static byte lowerAscii(byte b) {
        return (b >= 'A' && b <= 'Z') ? (byte) (b + 32) : b;
    }

    /** Index of {@code lowerNeedle} (already ASCII-lowercased) in data, folding ASCII case; -1 if absent. */
    static int indexOfIgnoreAsciiCase(byte[] data, byte[] lowerNeedle) {
        int m = lowerNeedle.length;
        byte first = lowerNeedle[0];
        int last = data.length - m;
        for (int i = 0; i <= last; i++) {
            if (lowerAscii(data[i]) != first) continue;
            int k = 1;
            while (k < m && lowerAscii(data[i + k]) == lowerNeedle[k]) k++;
            if (k == m) return i;
        }
        return -1;
    }
}
