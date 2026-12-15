// @file_purpose Immutable file-name glob (* ? dialect of find_files) with project-prefixed path matching, optional case sensitivity and list parsing
// @keywords FileGlob include_files exclude_files glob matcher whole-name path-mode leading-directories case_sensitive_files parseList globToLike isGlob SQL-LIKE
package lynxindex;

import java.util.List;

/**
 * Glob over project-prefixed file paths (ticket 2281), same dialect as {@code find_files}
 * ({@link #isGlob}/{@link #globToLike}): {@code *} is any run of characters
 * (including {@code /} and empty), {@code ?} exactly one character, everything else literal
 * (including {@code . _ % \}).
 * <ul>
 *   <li>Pattern without {@code /}: matches the filename (text after the last {@code /}) as a whole.</li>
 *   <li>Pattern with {@code /}: matches the whole path, or the path starting right after any
 *       {@code /} (find_files' {@code path LIKE p OR path LIKE '%/'||p}). So
 *       {@code drivers/net/*.c} matches {@code linux/drivers/net/a.c}, and so does {@code net/*.c};
 *       {@code et/*.c} does not.</li>
 *   <li>Difference to find_files: a pattern without wildcards is a literal whole-name match here,
 *       not a substring search.</li>
 *   <li>Case-insensitive by default; like SQLite LIKE only ASCII letters are folded.</li>
 * </ul>
 */
public final class FileGlob {
    private final String pattern;
    private final int[] pat;
    private final boolean pathMode;

    private FileGlob(String pattern) {
        this.pattern = pattern;
        this.pat = pattern.codePoints().toArray();
        this.pathMode = pattern.indexOf('/') >= 0;
    }

    /** @throws IllegalArgumentException if the pattern is null or blank */
    public static FileGlob parse(String pattern) {
        if (pattern == null || pattern.isBlank()) throw new IllegalArgumentException("Empty file glob");
        return new FileGlob(pattern.trim());
    }

    /** Parses one string holding comma-separated globs or a JSON array (same parser as the {@code source} param). */
    public static List<FileGlob> parseList(String raw) {
        return SearchFilters.parseSources(raw).stream().map(FileGlob::parse).toList();
    }

    /** True if the text contains a glob wildcard ({@code *} or {@code ?}). The one place that defines the dialect. */
    public static boolean isGlob(String query) {
        return query != null && (query.indexOf('*') >= 0 || query.indexOf('?') >= 0);
    }

    /** Translates a glob into a SQL LIKE pattern: {@code *} to {@code %}, {@code ?} to {@code _}; literal {@code % _ \} escaped with {@code \}. Used by find_files (NodesFts). */
    public static String globToLike(String glob) {
        StringBuilder sb = new StringBuilder();
        for (char c : glob.toCharArray()) {
            switch (c) {
                case '*' -> sb.append('%');
                case '?' -> sb.append('_');
                case '%', '_', '\\' -> sb.append('\\').append(c);
                default -> sb.append(c);
            }
        }
        return sb.toString();
    }

    public String pattern() { return pattern; }

    /** True if the pattern contains a slash, i.e. it is matched against the path, not the filename. */
    public boolean isPathMode() { return pathMode; }

    /** True if the pattern contains {@code *} or {@code ?}. */
    public boolean hasWildcard() { return isGlob(pattern); }

    /** Matches a project-prefixed path such as {@code linux/drivers/net/a.c}. */
    public boolean matches(String projectPrefixedPath, boolean caseSensitive) {
        if (projectPrefixedPath == null) return false;
        if (!pathMode) {
            return match(projectPrefixedPath.substring(projectPrefixedPath.lastIndexOf('/') + 1), caseSensitive);
        }
        if (match(projectPrefixedPath, caseSensitive)) return true;
        for (int i = projectPrefixedPath.indexOf('/'); i >= 0; i = projectPrefixedPath.indexOf('/', i + 1)) {
            if (match(projectPrefixedPath.substring(i + 1), caseSensitive)) return true;
        }
        return false;
    }

    /** Whole-string glob match with backtracking over the last {@code *}. */
    private boolean match(String text, boolean cs) {
        int[] t = text.codePoints().toArray();
        int p = 0, i = 0, star = -1, mark = 0;
        while (i < t.length) {
            if (p < pat.length && pat[p] == '*') { star = p++; mark = i; }
            else if (p < pat.length && (pat[p] == '?' || same(pat[p], t[i], cs))) { p++; i++; }
            else if (star >= 0) { p = star + 1; i = ++mark; }
            else return false;
        }
        while (p < pat.length && pat[p] == '*') p++;
        return p == pat.length;
    }

    private static boolean same(int a, int b, boolean cs) {
        return a == b || (!cs && fold(a) == fold(b));
    }

    private static int fold(int c) { return c >= 'A' && c <= 'Z' ? c + 32 : c; }

    @Override public String toString() { return pattern; }
    @Override public boolean equals(Object o) { return o instanceof FileGlob g && g.pattern.equals(pattern); }
    @Override public int hashCode() { return pattern.hashCode(); }
}
