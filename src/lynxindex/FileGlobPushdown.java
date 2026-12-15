// @file_purpose Translates FileGlob include/exclude lists into conservative Meilisearch filter fragments (ext, filename, path STARTS WITH) for search --include_files/--exclude_files
// @keywords FileGlobPushdown includeClause excludeClause STARTS_WITH_PUSHDOWN PATH_PREFIX_PUSHDOWN pushdown filename STARTS WITH ext != NOT path sourcesInScope conservative superset
package lynxindex;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Pure translator from globs to Meilisearch filter fragments (ticket 2281, rules of #2280).
 * Include clauses are supersets: every file the glob matches also satisfies the clause (the exact
 * check stays in Java). Exclude clauses are pushed only when exactly equivalent to the glob.
 * Values are quoted with {@link SearchFilters#quote(String)}. Fields: {@code ext} (".c", from the
 * last '.' of the filename), {@code filename}, {@code path} (project-prefixed).
 *
 * <p>Switches (Meilisearch behaviour / semantic mismatch, see ticket 2281 and 2280 results):
 * <ul>
 *   <li>{@link #STARTS_WITH_PUSHDOWN}: allow {@code filename STARTS WITH}. The spec requires that
 *       Meilisearch's {@code STARTS WITH} is case-insensitive; verified on Meilisearch 1.46 (ticket
 *       2280): {@code STARTS WITH} and {@code =} ignore case and {@code =} matches the whole string,
 *       so it is on.</li>
 *   <li>{@link #PATH_PREFIX_PUSHDOWN}: allow the {@code path STARTS WITH "<src>/<prefix>"} rule.
 *       It is only sound if "project may be left out" means the project name alone. {@link FileGlob}
 *       follows find_files (any leading directories: {@code net/*.c} matches
 *       {@code linux/drivers/net/a.c}), where that rule would drop files, so it is off by default.</li>
 * </ul>
 */
public final class FileGlobPushdown {
    private FileGlobPushdown() {}

    /** Allow {@code filename STARTS WITH "<literal prefix>"} include clauses. */
    public static final boolean STARTS_WITH_PUSHDOWN = true;
    /** Allow per-source {@code path STARTS WITH} include/exclude clauses (see class doc). */
    public static final boolean PATH_PREFIX_PUSHDOWN = false;

    /**
     * Include fragment (OR over the globs), or null if any glob has no safe clause (a single
     * unrestricted glob makes the whole OR unrestricted) or the list is empty.
     *
     * @param sourcesInScope resolved source names (the --source list, or all sources); empty means
     *                       unknown, which disables the path rule
     */
    public static String includeClause(List<FileGlob> globs, List<String> sourcesInScope) {
        return includeClause(globs, sourcesInScope, STARTS_WITH_PUSHDOWN, PATH_PREFIX_PUSHDOWN);
    }

    public static String includeClause(List<FileGlob> globs, List<String> sourcesInScope,
            boolean startsWith, boolean pathPrefix) {
        if (globs == null || globs.isEmpty()) return null;
        Set<String> parts = new LinkedHashSet<>();
        for (FileGlob g : globs) {
            String c = includeFor(g, sourcesInScope, startsWith, pathPrefix);
            if (c == null) return null;
            parts.add(c);
        }
        return parts.size() == 1 ? parts.iterator().next() : "(" + String.join(" OR ", parts) + ")";
    }

    /** Exclude fragment for case-insensitive matching (AND over the exactly translatable globs), or null. */
    public static String excludeClause(List<FileGlob> globs, List<String> sourcesInScope) {
        return excludeClause(globs, sourcesInScope, false, PATH_PREFIX_PUSHDOWN);
    }

    /**
     * Exclude fragment. With {@code caseSensitive} nothing is exact (Meilisearch matches
     * case-insensitively, the glob does not), so the result is null.
     */
    public static String excludeClause(List<FileGlob> globs, List<String> sourcesInScope,
            boolean caseSensitive, boolean pathPrefix) {
        if (globs == null || globs.isEmpty() || caseSensitive) return null;
        Set<String> parts = new LinkedHashSet<>();
        for (FileGlob g : globs) {
            String c = excludeFor(g, sourcesInScope, pathPrefix);
            if (c != null) parts.add(c);
        }
        return parts.isEmpty() ? null : String.join(" AND ", parts);
    }

    private static String includeFor(FileGlob g, List<String> sources, boolean startsWith, boolean pathPrefix) {
        String p = g.pattern();
        int first = firstWildcard(p);
        if (!g.isPathMode()) {
            if (first < 0) return "filename = " + q(p);
            String ext = literalExt(p);
            if (ext != null) return "ext = " + q(ext);
            if (startsWith && first > 0) return "filename STARTS WITH " + q(p.substring(0, first));
            return null;
        }
        if (pathPrefix && sources != null && !sources.isEmpty()) {
            String prefix = dirPrefix(p, first);
            if (!prefix.isEmpty()) return pathClause(prefix, sources, "", " OR ", true);
        }
        String ext = literalExt(p);
        return ext != null ? "ext = " + q(ext) : null;
    }

    private static String excludeFor(FileGlob g, List<String> sources, boolean pathPrefix) {
        String p = g.pattern();
        int first = firstWildcard(p);
        if (!g.isPathMode()) {
            if (first < 0) return "filename != " + q(p);
            // "*" + ".ext": ends with ".ext" with no further dot <=> ext == ".ext"
            if (first == 0 && p.length() > 2 && p.charAt(1) == '.' && firstWildcard(p.substring(1)) < 0
                    && p.indexOf('.', 2) < 0) {
                return "ext != " + q(p.substring(1));
            }
            return null;
        }
        // "dir/" + "*": everything below dir
        if (pathPrefix && sources != null && !sources.isEmpty() && first == p.length() - 1
                && first > 0 && p.charAt(first - 1) == '/' && p.charAt(first) == '*') {
            return pathClause(p.substring(0, first), sources, "NOT ", " AND ", false);
        }
        return null;
    }

    /** {@code [NOT ]path STARTS WITH "<src>/<prefix>"} per source plus the bare prefix, joined by {@code sep}. */
    private static String pathClause(String prefix, List<String> sources, String not, String sep, boolean paren) {
        Set<String> parts = new LinkedHashSet<>();
        for (String s : sources) parts.add(not + "path STARTS WITH " + q(s + "/" + prefix));
        parts.add(not + "path STARTS WITH " + q(prefix));
        String joined = String.join(sep, parts);
        return paren && parts.size() > 1 ? "(" + joined + ")" : joined;
    }

    /** Literal prefix up to and including the last '/' before the first wildcard (whole pattern if none). */
    private static String dirPrefix(String p, int first) {
        String head = first < 0 ? p : p.substring(0, first);
        return head.substring(0, head.lastIndexOf('/') + 1);
    }

    /**
     * Extension (".c") derivable from the literal tail after the last wildcard: every match ends with
     * the tail, so its last '.' segment is the tail's, provided the dot lies in the filename part.
     * Null if the tail has no dot followed by at least one char, or the dot precedes a '/'.
     */
    private static String literalExt(String p) {
        int lastWild = Math.max(p.lastIndexOf('*'), p.lastIndexOf('?'));
        String tail = p.substring(lastWild + 1);
        int dot = tail.lastIndexOf('.');
        if (dot < 0 || dot == tail.length() - 1 || dot < tail.lastIndexOf('/')) return null;
        return tail.substring(dot);
    }

    private static int firstWildcard(String p) {
        int a = p.indexOf('*'), b = p.indexOf('?');
        return a < 0 ? b : b < 0 ? a : Math.min(a, b);
    }

    private static String q(String v) { return SearchFilters.quote(v); }
}
