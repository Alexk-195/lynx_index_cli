// @file_purpose Detects installations still holding the pre-2.1.0 default Meilisearch index lynx_find and builds a one-line warning
// @keywords legacy index notice lynx_find lynx_index rename default meili_index_name migration warning ticket 1942

package lynxindex.refresh;

import lynxindex.PN;
import java.io.IOException;

import lynxindex.MeiliClient;

/**
 * Ticket 1942: the default Meilisearch index was renamed from {@code lynx_find} to
 * {@code lynx_index}. An installation that relied on the default would silently get an empty new
 * index; this notice tells the operator that the old one still exists.
 */
public final class LegacyIndexNotice {
    private LegacyIndexNotice() {}

    /** The default Meilisearch index name since 2.1.0. */
    public static final String DEFAULT_INDEX = "lynx_index";
    /** The default Meilisearch index name before 2.1.0. */
    public static final String LEGACY_INDEX = "lynx_find";

    /** Production check: new default {@code lynx_index} vs legacy {@code lynx_find}. */
    public static String check(MeiliClient meili, String effectiveIndex) {
        return check(meili, effectiveIndex, DEFAULT_INDEX, LEGACY_INDEX);
    }

    /**
     * Returns a one-line warning when {@code effectiveIndex} is the new default, does not exist,
     * and the legacy index does; otherwise null (explicit other names never warn; probe errors
     * are swallowed because this is advisory only).
     */
    public static String check(MeiliClient meili, String effectiveIndex,
                               String defaultIndex, String legacyIndex) {
        if (effectiveIndex == null || !effectiveIndex.equals(defaultIndex)) return null;
        try {
            if (meili.indexExists(defaultIndex) || !meili.indexExists(legacyIndex)) return null;
        } catch (IOException e) {
            return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        }
        return "Meilisearch index '" + defaultIndex + "' does not exist but the legacy index '"
            + legacyIndex + "' does (the default was renamed in 2.1.0): point meili_index_name to '"
            + legacyIndex + "' via --config to keep using it, or run '" + PN.reindex + "' to rebuild into '"
            + defaultIndex + "' (or rename the index in Meilisearch).";
    }
}
