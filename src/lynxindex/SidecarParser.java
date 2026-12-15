// @file_purpose Pure/static parser for summary sidecar files used by set_summary --bulk.
// @keywords sidecar TSV JSON summary set_summary parseJson parseTsv
// Supported formats: TSV (path<TAB>summary, one per line) and JSON ({"path": "summary", ...}).
// Kept pure/static so it can be unit-tested without any I/O or DB dependency.
package lynxindex;

import java.util.ArrayList;
import java.util.List;

public final class SidecarParser {

    private SidecarParser() {}

    public record Entry(String path, String summary) {}

    /**
     * Parses the content of a sidecar file, auto-detecting the format:
     * <ul>
     *   <li>JSON: content starts with '{' after trimming — parsed as a flat object whose
     *       keys are node paths and values are summary strings.</li>
     *   <li>TSV: one {@code path<TAB>summary} pair per line; blank lines and lines
     *       beginning with {@code #} are skipped.</li>
     * </ul>
     * <p>For TSV, if a line contains multiple tabs, everything after the first tab is
     * the summary (so summary text may itself contain tabs). A line with only a path
     * and no tab is skipped as malformed.
     * <p>In both formats, a blank or whitespace-only summary is treated as an explicit
     * clear (stored as {@code null} summary).
     *
     * @param content raw file text
     * @return ordered list of parsed entries; never null
     * @throws IllegalArgumentException if the content is malformed JSON
     */
    public static List<Entry> parse(String content) {
        if (content == null || content.isBlank()) return List.of();
        String trimmed = content.stripLeading();
        if (trimmed.startsWith("{")) {
            return parseJson(trimmed);
        }
        return parseTsv(content);
    }

    // -------------------------------------------------------------------------
    // TSV parser
    // -------------------------------------------------------------------------

    private static List<Entry> parseTsv(String content) {
        List<Entry> result = new ArrayList<>();
        for (String raw : content.split("\n", -1)) {
            String line = raw.stripTrailing();
            if (line.isBlank() || line.startsWith("#")) continue;
            int tab = line.indexOf('\t');
            if (tab < 0) continue; // malformed — no separator; skip silently
            String path = line.substring(0, tab).strip();
            String summary = line.substring(tab + 1); // preserve internal whitespace
            if (path.isEmpty()) continue;
            result.add(new Entry(path, summary.isBlank() ? null : summary));
        }
        return result;
    }

    // -------------------------------------------------------------------------
    // Minimal JSON parser — handles only flat {"key": "value"} objects
    // -------------------------------------------------------------------------

    private static List<Entry> parseJson(String content) {
        List<Entry> result = new ArrayList<>();
        // Strip outer braces
        String inner = content.trim();
        if (!inner.startsWith("{") || !inner.endsWith("}")) {
            throw new IllegalArgumentException(
                "JSON sidecar must be a flat object starting with '{' and ending with '}'");
        }
        inner = inner.substring(1, inner.length() - 1).trim();
        if (inner.isEmpty()) return result;

        // Simple recursive-descent tokeniser: handles string values only.
        int i = 0;
        while (i < inner.length()) {
            i = skipWhitespace(inner, i);
            if (i >= inner.length() || inner.charAt(i) == '}') break;
            if (inner.charAt(i) == ',') { i++; continue; }
            // Expect a quoted key
            if (inner.charAt(i) != '"') {
                throw new IllegalArgumentException("JSON sidecar: expected '\"' at position " + i);
            }
            StringAndPos key = readString(inner, i);
            i = key.next;
            i = skipWhitespace(inner, i);
            if (i >= inner.length() || inner.charAt(i) != ':') {
                throw new IllegalArgumentException("JSON sidecar: expected ':' after key '" + key.value + "'");
            }
            i++; // skip ':'
            i = skipWhitespace(inner, i);
            if (i >= inner.length()) {
                throw new IllegalArgumentException("JSON sidecar: missing value for key '" + key.value + "'");
            }
            if (inner.charAt(i) != '"') {
                throw new IllegalArgumentException("JSON sidecar: value for '" + key.value + "' must be a string");
            }
            StringAndPos val = readString(inner, i);
            i = val.next;
            String path    = key.value;
            String summary = val.value;
            if (!path.isEmpty()) {
                result.add(new Entry(path, summary.isBlank() ? null : summary));
            }
        }
        return result;
    }

    private static int skipWhitespace(String s, int i) {
        while (i < s.length() && Character.isWhitespace(s.charAt(i))) i++;
        return i;
    }

    private record StringAndPos(String value, int next) {}

    /** Reads a JSON-quoted string starting at {@code start} (which must be a '"'). */
    private static StringAndPos readString(String s, int start) {
        StringBuilder sb = new StringBuilder();
        int i = start + 1; // skip opening quote
        while (i < s.length()) {
            char c = s.charAt(i);
            if (c == '\\') {
                i++;
                if (i >= s.length()) break;
                char esc = s.charAt(i);
                switch (esc) {
                    case '"'  -> sb.append('"');
                    case '\\' -> sb.append('\\');
                    case '/'  -> sb.append('/');
                    case 'n'  -> sb.append('\n');
                    case 'r'  -> sb.append('\r');
                    case 't'  -> sb.append('\t');
                    default   -> { sb.append('\\'); sb.append(esc); }
                }
            } else if (c == '"') {
                i++; // skip closing quote
                return new StringAndPos(sb.toString(), i);
            } else {
                sb.append(c);
            }
            i++;
        }
        throw new IllegalArgumentException("JSON sidecar: unterminated string starting at " + start);
    }
}
