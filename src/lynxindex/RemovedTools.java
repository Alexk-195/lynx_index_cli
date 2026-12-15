// @file_purpose Error text for removed MCP tools (read_chunk, read_file, read_lines, db_query, search_with_question): names the replacement; nothing is dispatched
// @keywords RemovedTools removed tool name notice unknown tool read_file_lines migration 9.11.0 ticket 3014
package lynxindex;

import java.util.Map;

/**
 * Ticket 3014: the one place that knows the three reader tools replaced by {@code read_file_lines} in 9.11.0.
 * This is error text only, not an alias: a call of a removed name is answered as an unknown tool with the
 * replacement hint, and never dispatched.
 */
public final class RemovedTools {
    private RemovedTools() {}

    private static final String REPLACEMENT = "Replaced by " + PN.read_file_lines + " in 9.11.0: " + PN.read_file_lines + "(uid=C-...) for a search hit,"
        + " " + PN.read_file_lines + "(path, start_line, end_line) for a range.";

    private static final String DB_QUERY = "Removed from MCP in 10.11.0 (it is still a CLI/TUI command): use " + PN.find_element + ", "
        + PN.outline + ", " + PN.read_element + " or " + PN.count + " instead.";

    private static final String SEARCH_WITH_QUESTION = "Removed in 10.12.0 (AI relevance scoring is not part of the product): use "
        + PN.search + " with good keywords and read the hits.";

    private static final Map<String, String> REMOVED = Map.of(
        "read_chunk", REPLACEMENT,
        "read_file", REPLACEMENT,
        "read_lines", REPLACEMENT,
        PN.db_query, DB_QUERY,
        "search_with_question", SEARCH_WITH_QUESTION);

    /** True when {@code name} is one of the removed tools. */
    public static boolean isRemoved(String name) {
        return name != null && REMOVED.containsKey(name);
    }

    /** {@code Unknown <noun>: name. Replaced by ...} for a removed name, else plain {@code Unknown <noun>: name}. */
    public static String unknownMessage(String noun, String name) {
        String base = "Unknown " + noun + ": " + name;
        return isRemoved(name) ? base + ". " + REMOVED.get(name) : base;
    }
}
