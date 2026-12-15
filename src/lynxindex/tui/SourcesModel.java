// @file_purpose Data of the TUI Sources view: immutable snapshot of the indexed sources (list_sources --detailed columns, auto-refresh schedule rows, file/chunk counts, optional Meilisearch counts) and the loader that reads it off the render thread in short DB read units
// @keywords SourcesModel Snapshot Source Schedule Loader DbLoader listInfo countFilesAndChunks facetCountsBySource verify state lastRefresh auto_refresh progress Phase LOADING COUNTING MEILI DONE listSourcesDetailedCells
package lynxindex.tui;

import lynxindex.AutoRefresh;
import lynxindex.Database;
import lynxindex.LynxIndexConfiguration;
import lynxindex.MeiliClient;
import lynxindex.Projects;
import org.jline.utils.AttributedString;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * What the Sources view shows (ticket 1966), as immutable values built on a loader thread.
 *
 * <p>The columns of a {@link Source} are the {@code projects} columns that {@code list_sources
 * --detailed} prints (from the same {@link Projects#listInfo()} query, formatted the same way, see
 * {@link #listSourcesDetailedCells}), plus the source's auto-refresh schedule rows, its file and
 * chunk counts ({@link Projects#countFilesAndChunks}, the counts of {@code verify}/{@code status})
 * and, when Meilisearch answers, its document count ({@code facetDistribution.source}, as
 * {@code verify} reads it, but without draining the task queue first).
 */
public final class SourcesModel {

    private SourcesModel() {}

    /** Loading progress of a snapshot. */
    public enum Phase {
        /** Nothing loaded yet. */
        LOADING,
        /** Rows loaded; file/chunk counts are coming one source at a time. */
        COUNTING,
        /** Counts loaded; asking Meilisearch. */
        MEILI,
        /** Everything loaded. */
        DONE
    }

    /** One auto-refresh schedule row of a source. */
    public record Schedule(long id, String folder, Integer intervalS, String cron, long nextRunAt, boolean enabled,
                           String updateType, Long lastRunAt, String lastStatus, String progress, Long progressAt) {

        /** Interval row; {@code nextRunAt} is {@code coalesce(lastRunAt, 0) + intervalS}. */
        public Schedule(long id, String folder, int intervalS, boolean enabled, String updateType,
                        Long lastRunAt, String lastStatus, String progress, Long progressAt) {
            this(id, folder, Integer.valueOf(intervalS), null, (lastRunAt == null ? 0L : lastRunAt) + intervalS, enabled,
                updateType, lastRunAt, lastStatus, progress, progressAt);
        }

        /** {@code every 3600s} or {@code cron 0 1/6 * * *}. */
        public String scheduleText() {
            return cron != null ? "cron " + cron : "every " + intervalS + "s";
        }
    }

    /**
     * One source.
     *
     * @param files  file count, {@code -1} while not counted
     * @param chunks chunk count, {@code -1} while not counted
     * @param meili  Meilisearch document count, {@code null} while unknown
     */
    public record Source(long id, String name, String description, String path, String revision,
                         boolean recursive, Integer maxFileKb, List<Schedule> schedules,
                         long files, long chunks, Long meili, String hLanguage) {

        /** A source without a stored h_language (means c). */
        public Source(long id, String name, String description, String path, String revision,
                      boolean recursive, Integer maxFileKb, List<Schedule> schedules,
                      long files, long chunks, Long meili) {
            this(id, name, description, path, revision, recursive, maxFileKb, schedules, files, chunks, meili, null);
        }

        Source withCounts(long f, long c) {
            return new Source(id, name, description, path, revision, recursive, maxFileKb, schedules, f, c, meili, hLanguage);
        }

        Source withMeili(Long m) {
            return new Source(id, name, description, path, revision, recursive, maxFileKb, schedules, files, chunks, m, hLanguage);
        }

        /** The progress text of a schedule row running right now, or null. */
        public String runningProgress() {
            for (Schedule s : schedules) if (s.progress() != null) return s.progress();
            return null;
        }

        /** Newest {@code last_run_at} of the schedule rows (epoch seconds), or null. */
        public Long lastRunAt() {
            Long best = null;
            for (Schedule s : schedules) {
                if (s.lastRunAt() != null && (best == null || s.lastRunAt() > best)) best = s.lastRunAt();
            }
            return best;
        }

        /** The status of the newest run, or null. */
        public String lastStatus() {
            Schedule best = null;
            for (Schedule s : schedules) {
                if (s.lastRunAt() != null && (best == null || s.lastRunAt() > best.lastRunAt())) best = s;
            }
            return best == null ? null : best.lastStatus();
        }
    }

    /**
     * A loaded state.
     *
     * @param meiliState null while not asked yet, {@code "ok"}, or why there are no Meilisearch counts
     * @param error      a database error, or null
     */
    public record Snapshot(List<Source> sources, Phase phase, String meiliState, Instant loadedAt, String error) {
        public static final Snapshot EMPTY = new Snapshot(List.of(), Phase.LOADING, null, null, null);

        Snapshot with(List<Source> s, Phase p) {
            return new Snapshot(List.copyOf(s), p, meiliState, loadedAt, error);
        }
    }

    // ------------------------------------------------------------------ formatting

    /** The cells {@code list_sources --detailed} prints for this source, in its column order. */
    public static List<String> listSourcesDetailedCells(Source s) {
        return List.of(s.name(), dashIfBlank(s.description()), s.path() != null ? s.path() : "-",
            s.revision() != null ? s.revision() : "-", s.recursive() ? "yes" : "no",
            Projects.formatMaxFileKb(s.maxFileKb()), s.hLanguage() != null ? s.hLanguage() : "c (default)");
    }

    static String dashIfBlank(String s) {
        return s == null || s.isBlank() ? "-" : s;
    }

    /** The verify column: counts compared, or why they cannot be. */
    static AttributedString verifyCell(Source s, String meiliState) {
        if (s.runningProgress() != null) return new AttributedString("⟳ refreshing", Text.WARN);
        if (s.chunks() < 0) return new AttributedString("…", Text.DIM);
        if (s.meili() == null) {
            if (meiliState == null) return new AttributedString("…", Text.DIM);
            return new AttributedString("? no meili", Text.DIM);
        }
        long diff = s.meili() - s.chunks();
        if (diff == 0) return new AttributedString("✔ ok", Text.OK);
        return new AttributedString(diff < 0 ? "✘ " + TableLayout.groupDigits(-diff) + " missing"
            : "✘ " + TableLayout.groupDigits(diff) + " extra", Text.BAD);
    }

    /** The last refresh column: a running auto-refresh, the newest run's age, or {@code -}. */
    static AttributedString lastRefreshCell(Source s, long nowEpochS) {
        String p = s.runningProgress();
        if (p != null) {
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("(\\d+)%").matcher(p);
            return new AttributedString("⟳ " + (m.find() ? m.group(1) + "%" : p), Text.WARN);
        }
        Long at = s.lastRunAt();
        if (at == null) return new AttributedString(s.schedules().isEmpty() ? "-" : "not yet", Text.DIM);
        String st = s.lastStatus();
        boolean ok = st == null || st.startsWith("ok");
        return new AttributedString(TableLayout.ago(nowEpochS - at), ok ? Text.DEFAULT : Text.BAD);
    }

    // ------------------------------------------------------------------ loading

    /** Reads the data; every method runs on the loader thread and may block. */
    public interface Loader {
        /** All sources with their schedules, counts not yet filled ({@code -1}). */
        List<Source> sources() throws Exception;

        /** {@code [files, chunks]} of one source. */
        long[] counts(Source s) throws Exception;

        /**
         * Meilisearch document count per source, or a message saying why there is none
         * (unreachable, not configured).
         */
        MeiliCounts meili();
    }

    /** Result of {@link Loader#meili()}: counts, or {@code null} counts with a reason. */
    public record MeiliCounts(Map<String, Long> counts, String state) {}

    /**
     * The real loader: the shared database (each step one short {@link Database#read} unit, so a
     * write chunk waits for at most one of them and the view never holds the gate across the
     * whole list) and the configured Meilisearch index.
     */
    public static final class DbLoader implements Loader {
        private final LynxIndexConfiguration config;

        public DbLoader(LynxIndexConfiguration config) {
            this.config = config;
        }

        @Override
        public List<Source> sources() throws Exception {
            if (!Database.isInitialized()) return List.of();
            return Database.read(() -> {
                Projects projects = new Projects(Database.getConnection());
                Map<String, Long> ids = new HashMap<>();
                for (Projects.Entry e : projects.listAll()) ids.put(e.name(), e.id());
                Map<Long, List<Schedule>> schedules = new HashMap<>();
                for (AutoRefresh.Entry r : new AutoRefresh(Database.getConnection()).list()) {
                    schedules.computeIfAbsent(r.sourceId(), k -> new ArrayList<>()).add(new Schedule(r.id(),
                        r.folder(), r.intervalS(), r.cron(), r.nextRunAt(), r.enabled(), r.updateType(), r.lastRunAt(), r.lastStatus(),
                        r.progress(), r.progressAt()));
                }
                List<Source> out = new ArrayList<>();
                for (Projects.Info i : projects.listInfo()) {
                    long id = ids.getOrDefault(i.name(), -1L);
                    out.add(new Source(id, i.name(), i.description(), i.path(), i.sourceRevision(), i.recursive(),
                        i.maxFileKb(), List.copyOf(schedules.getOrDefault(id, List.of())), -1, -1, null, i.hLanguage()));
                }
                return out;
            });
        }

        @Override
        public long[] counts(Source s) throws Exception {
            if (!Database.isInitialized() || s.id() < 0) return new long[] {-1, -1};
            return Database.read(() -> new Projects(Database.getConnection()).countFilesAndChunks(s.id()));
        }

        @Override
        public MeiliCounts meili() {
            if (config == null || config.meili_host == null || config.meili_host.isBlank()) {
                return new MeiliCounts(null, "Meilisearch not configured");
            }
            try {
                MeiliClient m = MeiliClient.fromConfig(config);
                if (!m.isReachable()) return new MeiliCounts(null, "Meilisearch unreachable at " + config.meili_host);
                return new MeiliCounts(m.facetCountsBySource(config.meili_index_name), "ok");
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return new MeiliCounts(null, "interrupted");
            } catch (Exception e) {
                return new MeiliCounts(null, "Meilisearch error: " + e.getMessage());
            }
        }
    }
}
