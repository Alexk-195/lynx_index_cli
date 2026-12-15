// @file_purpose Outcome record of reconciling one source, returned by SourceRefresher (via RefreshCommand.refreshOneSource)
// @keywords RefreshResult folderMissing elementFailures elementFiles elementsWritten refreshOneSource failure scanned metadataOnly

package lynxindex.refresh;

/**
 * Outcome of reconciling one source, returned by {@code RefreshCommand.refreshOneSource} so callers that
 * process multiple sources (e.g. {@code refresh_all}) can aggregate results without
 * re-parsing printed output. {@code error} is null when {@code ok} is true.
 * {@code elementFailures} (#2401) counts files whose element indexing failed, separately from chunk
 * work; 0 when element indexing is off. {@code elementFiles} and {@code elementsWritten} (#2403) count the
 * files parsed successfully and the element rows written in this run (hook and backfill).
 * {@code errorStateFailures} (#3230) counts unreadable files whose error state could not be recorded.
 */
public record RefreshResult(String source, boolean ok, String error,
                            int scanned, int added, int updated,
                            int metadataOnly, int removed, int unchanged,
                            boolean folderMissing, int elementFailures,
                            int elementFiles, int elementsWritten,
                            int errorStateFailures) {
    /** Constructor without {@code errorStateFailures} (0, ticket 3230), kept for existing callers. */
    public RefreshResult(String source, boolean ok, String error,
                         int scanned, int added, int updated,
                         int metadataOnly, int removed, int unchanged,
                         boolean folderMissing, int elementFailures,
                         int elementFiles, int elementsWritten) {
        this(source, ok, error, scanned, added, updated, metadataOnly, removed, unchanged, folderMissing, elementFailures, elementFiles, elementsWritten, 0);
    }

    /** Constructor without the element file/row counts (0), kept for existing callers. */
    public RefreshResult(String source, boolean ok, String error,
                         int scanned, int added, int updated,
                         int metadataOnly, int removed, int unchanged,
                         boolean folderMissing, int elementFailures) {
        this(source, ok, error, scanned, added, updated, metadataOnly, removed, unchanged, folderMissing, elementFailures, 0, 0, 0);
    }

    /**
     * Convenience constructor for the (far more common) non-scoped outcome, so every
     * existing call site that built a {@code RefreshResult} before {@code folderMissing}
     * was added keeps compiling unchanged, with {@code folderMissing} defaulting to false.
     */
    public RefreshResult(String source, boolean ok, String error,
                         int scanned, int added, int updated,
                         int metadataOnly, int removed, int unchanged) {
        this(source, ok, error, scanned, added, updated, metadataOnly, removed, unchanged, false, 0, 0, 0, 0);
    }

    /** Constructor without {@code elementFailures} (0). */
    public RefreshResult(String source, boolean ok, String error,
                         int scanned, int added, int updated,
                         int metadataOnly, int removed, int unchanged,
                         boolean folderMissing) {
        this(source, ok, error, scanned, added, updated, metadataOnly, removed, unchanged, folderMissing, 0, 0, 0, 0);
    }

    /** Failed outcome with no counts, e.g. a database or I/O error. */
    public static RefreshResult failure(String source, String error) {
        return new RefreshResult(source, false, error, 0, 0, 0, 0, 0, 0);
    }
}
