// @file_purpose Pure static helpers that build Meilisearch filter/sort expressions and parse sources, dates and search limits for search-like commands
// @keywords SearchFilters filter sort buildFilter resolveFilter parseSources buildSourceClause buildSort parseDate validateLimits Meilisearch date source ext quote

package lynxindex;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Filter, source, date, sort and limit handling for the search commands (extracted from SearchCommand,
 * ticket 2150). No command state; SearchCommand keeps thin delegates for its existing callers.
 */
public final class SearchFilters {
    private SearchFilters() {}

    /** Parses the date options and builds the Meili filter; messages name the offending option. */
    public static String resolveFilter(String source, String type, String ext,
            String dateAfter, String dateBefore) {
        Long after = null, before = null;
        if (dateAfter != null && !dateAfter.isBlank()) {
            try { after = parseDate(dateAfter); }
            catch (IllegalArgumentException e) { throw new IllegalArgumentException("--date_after: " + e.getMessage()); }
        }
        if (dateBefore != null && !dateBefore.isBlank()) {
            try { before = parseDate(dateBefore); }
            catch (IllegalArgumentException e) { throw new IllegalArgumentException("--date_before: " + e.getMessage()); }
        }
        return buildFilter(source, type, ext, after, before);
    }

    /** Default number of chunks fetched before collapsing (ticket 1700: 50 already reproduces distinct=path exactly). */
    public static final int DEFAULT_MAX_CHUNKS = 100;

    /**
     * Validates --limit / --max_chunks. max_chunks only matters when collapsing; without collapse
     * --limit is the number of chunks fetched and max_chunks is ignored.
     *
     * @throws IllegalArgumentException with a user-facing message
     */
    public static void validateLimits(int limit, int maxChunks, boolean collapse) {
        if (limit < 1) throw new IllegalArgumentException("--limit must be >= 1 (got " + limit + ")");
        if (collapse) {
            if (maxChunks < 1) throw new IllegalArgumentException("--max_chunks must be >= 1 (got " + maxChunks + ")");
            if (maxChunks > MeiliClient.MAX_LIMIT) {
                throw new IllegalArgumentException("--max_chunks must be <= " + MeiliClient.MAX_LIMIT
                    + " (got " + maxChunks + ")");
            }
            if (maxChunks < limit) {
                throw new IllegalArgumentException("--max_chunks (" + maxChunks + ") must be >= --limit ("
                    + limit + "): at most one file per fetched chunk can be returned");
            }
        } else if (limit > MeiliClient.MAX_LIMIT) {
            throw new IllegalArgumentException("--limit must be <= " + MeiliClient.MAX_LIMIT
                + " with --collapse false (got " + limit + ")");
        }
    }

    /**
     * Builds a Meilisearch filter expression from facet options and optional date range.
     * All parameters are optional (null/empty/blank = omitted).
     * {@code source} may be a single name or a comma-separated list; multiple sources emit
     * {@code source IN ["a","b"]}, a single name emits {@code source = "x"}.
     */
    public static String buildFilter(String source, String type, String ext,
            Long dateAfter, Long dateBefore) {
        List<String> clauses = new ArrayList<>();
        String sourceClause = buildSourceClause(parseSources(source));
        if (!sourceClause.isEmpty()) clauses.add(sourceClause);
        if (type   != null && !type.isBlank())   clauses.add("type = "   + quote(type));
        if (ext    != null && !ext.isBlank())     clauses.add("ext = "    + quote(normalizeExt(ext)));
        if (dateAfter  != null) clauses.add("mtime >= " + dateAfter);
        if (dateBefore != null) clauses.add("mtime <= " + dateBefore);
        return String.join(" AND ", clauses);
    }

    /** Convenience overload for callers that only use facet filters (no date range). */
    public static String buildFilter(String source, String type, String ext) {
        return buildFilter(source, type, ext, null, null);
    }

    /**
     * Parses a source string as a comma-separated list of project names.
     * Returns an empty list when the input is null/blank.
     */
    public static List<String> parseSources(String source) {
        if (source == null || source.isBlank()) return List.of();
        List<String> result = new ArrayList<>();
        String src = source.trim();
        if (src.startsWith("[") && src.endsWith("]")) {
            try {
                for (com.fasterxml.jackson.databind.JsonNode n :
                        new com.fasterxml.jackson.databind.ObjectMapper().readTree(src)) {
                    String t = n.asText().trim();
                    if (!t.isEmpty()) result.add(t);
                }
                return result;
            } catch (Exception e) { result.clear(); /* fall through to comma split */ }
        }
        for (String s : source.split(",")) {
            String trimmed = s.trim().replaceAll("^[\\[\\\\\"']+|[\\]\\\\\"']+$", "");
            if (!trimmed.isEmpty()) result.add(trimmed);
        }
        return result;
    }

    /**
     * Builds the Meilisearch source filter clause for a list of source names.
     * Returns "" for empty, {@code source = "X"} for one, {@code source IN ["X","Y"]} for many.
     * Each value is injection-safe via {@link #quote(String)}.
     */
    public static String buildSourceClause(List<String> sources) {
        if (sources == null || sources.isEmpty()) return "";
        if (sources.size() == 1) return "source = " + quote(sources.get(0));
        StringBuilder sb = new StringBuilder("source IN [");
        for (int i = 0; i < sources.size(); i++) {
            if (i > 0) sb.append(", ");
            sb.append(quote(sources.get(i)));
        }
        sb.append("]");
        return sb.toString();
    }

    /** Valid field names for sort expressions. */
    private static final Set<String> VALID_SORT_FIELDS = Set.of(
        "mtime", "size_bytes", "line_count", "version_num", "path_depth", "start_line"
    );

    /**
     * Parses a sort expression "{@code field:asc}" or "{@code field:desc}".
     *
     * @throws IllegalArgumentException with a clear message for unrecognized fields or directions
     */
    public static List<String> buildSort(String sortArg) {
        if (sortArg == null || sortArg.isBlank()) return List.of();
        String s = sortArg.trim();
        int colon = s.lastIndexOf(':');
        if (colon < 0) {
            throw new IllegalArgumentException(
                "Invalid sort expression '" + s + "': expected field:asc or field:desc");
        }
        String field = s.substring(0, colon).trim();
        String dir   = s.substring(colon + 1).trim().toLowerCase();
        if (!VALID_SORT_FIELDS.contains(field)) {
            throw new IllegalArgumentException(
                "Invalid sort field '" + field + "'. Valid fields: " + VALID_SORT_FIELDS);
        }
        if (!dir.equals("asc") && !dir.equals("desc")) {
            throw new IllegalArgumentException(
                "Invalid sort direction '" + dir + "': use asc or desc");
        }
        return List.of(field + ":" + dir);
    }

    /**
     * Parses a date string to Unix epoch seconds.
     * Accepts: ISO 8601 date ("2024-01-01"), ISO 8601 datetime ("2024-01-01T00:00:00Z"),
     * or a plain integer string representing epoch seconds directly.
     *
     * @throws IllegalArgumentException with a clear message for unrecognized formats
     */
    public static long parseDate(String dateStr) {
        if (dateStr == null || dateStr.isBlank()) {
            throw new IllegalArgumentException("Date is blank");
        }
        String s = dateStr.trim();
        try { return Long.parseLong(s); } catch (NumberFormatException ignored) {}
        if (s.contains("T")) {
            try { return java.time.Instant.parse(s).getEpochSecond(); }
            catch (DateTimeParseException ignored) {}
            try { return java.time.LocalDateTime.parse(s).toEpochSecond(ZoneOffset.UTC); }
            catch (DateTimeParseException ignored) {}
        }
        try { return LocalDate.parse(s).atStartOfDay(ZoneOffset.UTC).toEpochSecond(); }
        catch (DateTimeParseException ignored) {}
        throw new IllegalArgumentException(
            "Invalid date '" + dateStr + "': use ISO 8601 (2024-01-01 or 2024-01-01T00:00:00Z)"
            + " or a Unix epoch integer");
    }

    /** Returns epoch seconds for the first second of the given year (UTC). */
    public static long yearStart(int year) {
        return LocalDate.of(year, 1, 1).atStartOfDay(ZoneOffset.UTC).toEpochSecond();
    }

    /** Returns epoch seconds for the last second of the given year (UTC). */
    public static long yearEnd(int year) {
        return LocalDate.of(year, 12, 31).atTime(23, 59, 59).toEpochSecond(ZoneOffset.UTC);
    }

    /** Ensures extension starts with a dot (e.g. "c" → ".c"). */
    public static String normalizeExt(String ext) {
        return ext.startsWith(".") ? ext : "." + ext;
    }

    /** Wraps a filter value in double quotes, escaping any embedded quotes. */
    public static String quote(String value) {
        return "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }
}
