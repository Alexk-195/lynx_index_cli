// @file_purpose ElementLimits: per-file bounds of element parsing (deadline, size, line length), defaults and config parsing.
// @keywords ElementLimits FILE_TOO_LARGE LINE_TOO_LONG DEFAULT_MAX_FILE_KB DEFAULT_MAX_LINE_BYTES DEFAULT_TIMEOUT_MS violation fromConfig newDeadline element_parse_timeout_ms element_max_file_kb element_max_line_bytes
package lynxindex.parsing;

import lynxindex.LynxIndexConfiguration;

/**
 * Bounds applied to one file before and during element parsing (ticket 2453). A value of 0 disables that bound.
 *
 * @param timeoutMs    wall-clock budget of parse plus extraction ({@code element_parse_timeout_ms})
 * @param maxFileBytes size limit in bytes ({@code element_max_file_kb} times 1024)
 * @param maxLineBytes length limit of one line in bytes ({@code element_max_line_bytes})
 */
public record ElementLimits(long timeoutMs, long maxFileBytes, long maxLineBytes) {
    public static final long DEFAULT_TIMEOUT_MS = 5_000;
    /** Equal to the default per-source {@code max_file_kb}, so by default nothing the scanner admits is skipped. */
    public static final long DEFAULT_MAX_FILE_KB = 512;
    public static final long DEFAULT_MAX_LINE_BYTES = 20_000;

    /** parsed_files.error of a file above the size limit. */
    public static final String FILE_TOO_LARGE = "file too large for element parsing";
    /** parsed_files.error of a file with a line above the length limit. */
    public static final String LINE_TOO_LONG = "line too long";

    public static final ElementLimits DEFAULTS =
        new ElementLimits(DEFAULT_TIMEOUT_MS, DEFAULT_MAX_FILE_KB * 1024, DEFAULT_MAX_LINE_BYTES);

    /** No bound at all (tests of the unbounded path). */
    public static final ElementLimits NONE = new ElementLimits(0, 0, 0);

    /** The {@code element_*} settings of a configuration; unparsable or negative values fall back to the default. */
    public static ElementLimits fromConfig(LynxIndexConfiguration c) {
        return new ElementLimits(
            c.get_element_parse_timeout_ms(),
            c.get_element_max_file_kb() * 1024,
            c.get_element_max_line_bytes());
    }

    /** A fresh deadline for one file. */
    public ParseDeadline newDeadline() {
        return ParseDeadline.afterMillis(timeoutMs);
    }

    /**
     * The error text if the file must not be parsed, else {@code null}. Size is checked first, then the longest
     * line (one linear scan over the bytes; a line ends at {@code \n}).
     */
    public String violation(byte[] bytes) {
        if (maxFileBytes > 0 && bytes.length > maxFileBytes) {
            return FILE_TOO_LARGE;
        }
        if (maxLineBytes > 0 && bytes.length > maxLineBytes) {
            long run = 0;
            for (byte b : bytes) {
                if (b == '\n') {
                    run = 0;
                } else if (++run > maxLineBytes) {
                    return LINE_TOO_LONG;
                }
            }
        }
        return null;
    }
}
