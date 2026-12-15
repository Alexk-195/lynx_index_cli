// @file_purpose Caches the Meilisearch reachability probe across the sources of one refresh_all run
// @keywords MeiliGate probe canAuthenticate refresh_all Meilisearch up connect timeout

package lynxindex.refresh;

import lynxindex.MeiliClient;

/**
 * Remembers the outcome of the Meilisearch probe across the sources of one {@code refresh_all}
 * run. Each source needs to know whether Meilisearch is usable, but an unreachable host can
 * cost a full connect timeout per probe — asking once per run instead of once per source keeps
 * a multi-source refresh from paying that repeatedly.
 */
public final class MeiliGate {
    private Boolean up;

    public boolean isUp(MeiliClient client) {
        if (up == null) up = client.canAuthenticate();
        return up;
    }
}
