// @file_purpose Status section: per-source SQLite chunk count vs Meilisearch document count
// @keywords status sync SQLite chunks Meilisearch documents mismatch per source facet counts
package lynxindex.status;

import lynxindex.LynxIndexConfiguration;
import lynxindex.MeiliClient;
import lynxindex.Projects;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Cheap sync comparison (one facet request); the thorough variant with queue draining is the verify command. */
public final class StatusSyncSection {

    public enum State { NO_SOURCES, MEILI_UNREACHABLE, MEILI_ERROR, COMPARED }

    public record Row(String source, long sqlite, long meili) {
        public boolean ok() { return sqlite == meili; }
    }

    public record Result(State state, List<Row> rows, String message) {
        public boolean allOk() {
            for (Row r : rows) if (!r.ok()) return false;
            return true;
        }
    }

    private StatusSyncSection() {}

    public static Result collect(LynxIndexConfiguration config, MeiliClient meili, boolean reachable,
                                 List<Projects.SourceSummary> sources) {
        if (sources.isEmpty()) return new Result(State.NO_SOURCES, List.of(), null);
        if (!reachable) return new Result(State.MEILI_UNREACHABLE, List.of(), null);
        Map<String, Long> meiliCounts;
        try {
            meiliCounts = meili.facetCountsBySource(config.meili_index_name);
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            return new Result(State.MEILI_ERROR, List.of(), e.getMessage());
        }
        List<Row> rows = new ArrayList<>();
        for (Projects.SourceSummary s : sources) {
            rows.add(new Row(s.name(), s.chunkCount(), meiliCounts.getOrDefault(s.name(), 0L)));
        }
        return new Result(State.COMPARED, rows, null);
    }
}
