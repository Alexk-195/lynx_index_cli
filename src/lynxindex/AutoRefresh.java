// @file_purpose DAL for the auto_refresh table: background refresh schedule rows (source/folder/interval or cron, next_run_at). See docs/auto_refresh.md, #1590/#1592, #2272.
// @keywords AutoRefresh auto_refresh last_revision setLastRevision clearLastRevisionBySource update_type UPDATE_TYPE_GIT normalizeUpdateType normalizeFolder MIN_INTERVAL_S setProgress clearAllProgress requestRun markRun listEnabled listBySource checkFolderExists; timing in AutoRefreshTiming, SQL mapping in AutoRefreshRows
package lynxindex;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.function.LongSupplier;

public class AutoRefresh {

    /** Minimum allowed interval, in seconds — matches the scheduler's own wake tick. */
    public static final int MIN_INTERVAL_S = 60;

    /**
     * One schedule row. {@code progress}/{@code progressAt} describe a background run currently
     * in flight (see {@link #setProgress}); both are null while the row is idle.
     */
    public record Entry(long id, long sourceId, String folder, Integer intervalS, boolean enabled,
                        Long lastRunAt, String lastStatus, String progress, Long progressAt,
                        String updateType, String lastRevision, String cron, long nextRunAt) {
        /** Interval row without progress/git fields; {@code nextRunAt} is {@code coalesce(lastRunAt, 0) + intervalS}. */
        public Entry(long id, long sourceId, String folder, int intervalS, boolean enabled,
                     Long lastRunAt, String lastStatus) {
            this(id, sourceId, folder, Integer.valueOf(intervalS), enabled, lastRunAt, lastStatus, null, null, null, null,
                null, (lastRunAt == null ? 0L : lastRunAt) + intervalS);
        }

        /** True for a cron row (then {@link #intervalS} is null); false for an interval row. */
        public boolean isCron() {
            return cron != null;
        }

        /** True if the scheduler must run {@code git pull --ff-only} in the source root first. */
        public boolean usesGit() {
            return UPDATE_TYPE_GIT.equals(updateType);
        }
    }

    /** The only supported {@code update_type} besides none (NULL/empty). */
    public static final String UPDATE_TYPE_GIT = "git";

    /**
     * Validates and canonicalizes an {@code update_type}: blank/null becomes {@code null} (none),
     * {@code "git"} is kept, anything else is rejected.
     */
    public static String normalizeUpdateType(String updateType) throws SQLException {
        return AutoRefreshTiming.normalizeUpdateType(updateType);
    }

    private final Connection conn;
    private final LongSupplier clock;
    private final ZoneId zone;

    public AutoRefresh(Connection conn) {
        this(conn, () -> System.currentTimeMillis() / 1000L, ZoneId.systemDefault());
    }

    /** As {@link #AutoRefresh(Connection)} with an injectable clock (epoch seconds) and cron zone. */
    public AutoRefresh(Connection conn, LongSupplier clock, ZoneId zone) {
        this.conn = conn;
        this.clock = clock;
        this.zone = zone;
    }

    /**
     * Adds a new schedule row. {@code folder} is normalized (see {@link #normalizeFolder}) and must
     * exist under the source's {@code projects.path}; null/blank = whole root.
     *
     * @throws SQLException on an unknown source, an invalid folder, or {@code intervalS < MIN_INTERVAL_S}
     */
    public Entry add(long sourceId, String folder, int intervalS) throws SQLException {
        return add(sourceId, folder, intervalS, null);
    }

    /** As {@link #add(long, String, int)} with an {@code update_type} ({@code null}/blank = none, or {@code "git"}). */
    public Entry add(long sourceId, String folder, int intervalS, String updateType) throws SQLException {
        return add(sourceId, folder, intervalS, null, updateType);
    }

    /**
     * As {@link #add(long, String, int, String)} for either schedule mode: exactly one of
     * {@code intervalS} and {@code cron} must be non-null. A cron expression is validated by
     * {@link CronSchedule#parse} and stored trimmed, verbatim. {@code next_run_at} is the first
     * fire time after now for a cron row and now for an interval row.
     */
    public Entry add(long sourceId, String folder, Integer intervalS, String cron, String updateType)
            throws SQLException {
        String type = normalizeUpdateType(updateType);
        if ((intervalS == null) == (cron == null)) {
            throw new SQLException("Exactly one of interval_s and cron is required");
        }
        CronSchedule schedule = null;
        if (cron != null) {
            schedule = AutoRefreshTiming.parseCron(cron);
        } else {
            AutoRefreshTiming.checkInterval(intervalS);
        }
        Projects projects = new Projects(conn);
        Projects.Entry source = projects.findById(sourceId);
        if (source == null) {
            throw new SQLException("No source with id " + sourceId);
        }
        String normalized = normalizeFolder(folder);
        checkFolderExists(source, normalized);

        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT INTO auto_refresh (source_id, folder, interval_s, cron, next_run_at, enabled, update_type)"
                + " VALUES (?, ?, ?, ?, ?, 1, ?)",
                Statement.RETURN_GENERATED_KEYS)) {
            long nextRunAt = AutoRefreshTiming.firstRun(schedule, clock.getAsLong(), zone);
            String cronText = schedule == null ? null : schedule.expression();
            ps.setLong(1, sourceId);
            AutoRefreshRows.setStringOrNull(ps, 2, normalized);
            if (intervalS == null) ps.setNull(3, java.sql.Types.INTEGER);
            else                   ps.setInt(3, intervalS);
            AutoRefreshRows.setStringOrNull(ps, 4, cronText);
            ps.setLong(5, nextRunAt);
            AutoRefreshRows.setStringOrNull(ps, 6, type);
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                if (!keys.next()) throw new SQLException("INSERT auto_refresh returned no key");
                long id = keys.getLong(1);
                return new Entry(id, sourceId, normalized, intervalS, true, null, null, null, null, type, null,
                    cronText, nextRunAt);
            }
        }
    }

    /** Checks that normalized {@code folder} (null = whole root) is a directory under the source root. */
    private static void checkFolderExists(Projects.Entry source, String folder) throws SQLException {
        if (folder != null && !Files.isDirectory(Path.of(source.path()).resolve(folder))) {
            throw new SQLException("Folder '" + folder + "' does not exist under source root '"
                + source.path() + "'");
        }
    }

    private List<Entry> query(String where, Long arg) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(AutoRefreshRows.SELECT + where + " ORDER BY id")) {
            if (arg != null) ps.setLong(1, arg);
            try (ResultSet rs = ps.executeQuery()) {
                List<Entry> result = new ArrayList<>();
                while (rs.next()) result.add(AutoRefreshRows.mapRow(rs));
                return result;
            }
        }
    }

    /** Returns every schedule row, ordered by id. */
    public List<Entry> list() throws SQLException {
        return query("", null);
    }

    /** Returns every enabled schedule row, ordered by id (the order the scheduler queues due rows in). */
    public List<Entry> listEnabled() throws SQLException {
        return query(" WHERE enabled = 1", null);
    }

    /** Returns every schedule row for the given source, ordered by id. */
    public List<Entry> listBySource(long sourceId) throws SQLException {
        return query(" WHERE source_id = ?", sourceId);
    }

    /** Deletes the schedule row with the given id. No-op (returns false) if it does not exist. */
    public boolean remove(long id) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("DELETE FROM auto_refresh WHERE id = ?")) {
            ps.setLong(1, id);
            return ps.executeUpdate() > 0;
        }
    }

    /**
     * Updates the given options of an existing row; {@code null} / {@code false} flags leave a
     * field unchanged. Same validation as {@link #add}; update_type 'git' or empty (clears).
     *
     * @return false if the row does not exist
     * @throws SQLException on invalid values
     */
    public boolean update(long id, Integer intervalS, boolean setFolder, String folder,
                          Boolean enabled, boolean setUpdateType, String updateType) throws SQLException {
        return update(id, intervalS, null, setFolder, folder, enabled, setUpdateType, updateType);
    }

    /**
     * As above, plus {@code cron}. Passing {@code intervalS} or {@code cron} (not both) sets that
     * schedule mode and clears the other field. {@code next_run_at} is recomputed on a mode switch,
     * on a new cron expression and on re-enable (cron: first fire after now; interval: now). A new
     * interval on an interval row keeps its position: {@code coalesce(last_run_at, 0) + interval_s}.
     */
    public boolean update(long id, Integer intervalS, String cron, boolean setFolder, String folder,
                          Boolean enabled, boolean setUpdateType, String updateType) throws SQLException {
        Entry existing = findById(id);
        if (existing == null) return false;
        if (intervalS != null && cron != null) {
            throw new SQLException("Exactly one of interval_s and cron may be given");
        }
        if (intervalS != null) AutoRefreshTiming.checkInterval(intervalS);
        CronSchedule newCron = cron != null ? AutoRefreshTiming.parseCron(cron) : null;
        String normalized = existing.folder();
        if (setFolder) {
            normalized = normalizeFolder(folder);
            if (normalized != null) {
                Projects.Entry source = new Projects(conn).findById(existing.sourceId());
                if (source == null) throw new SQLException("No source with id " + existing.sourceId());
                checkFolderExists(source, normalized);
            }
        }
        String type = setUpdateType ? normalizeUpdateType(updateType) : existing.updateType();
        // A changed folder or update_type invalidates the row's recorded revision: force the next refresh.
        boolean resetRevision = !java.util.Objects.equals(normalized, existing.folder())
            || !java.util.Objects.equals(type, existing.updateType());
        boolean newEnabled = enabled != null ? enabled : existing.enabled();
        Integer newInterval = existing.intervalS();
        String newCronText = existing.cron();
        long nextRunAt = existing.nextRunAt();
        long now = clock.getAsLong();
        if (newCron != null) {
            newInterval = null;
            newCronText = newCron.expression();
            nextRunAt = newCron.nextAfter(now, zone);
        } else if (intervalS != null) {
            boolean switching = existing.isCron();
            newInterval = intervalS;
            newCronText = null;
            nextRunAt = switching ? now : (existing.lastRunAt() == null ? 0L : existing.lastRunAt()) + intervalS;
        }
        if (newEnabled && !existing.enabled()) { // re-enable: a long pause must not count as "missed"
            nextRunAt = AutoRefreshTiming.reenableNextRun(newCronText, now, zone);
        }
        try (PreparedStatement ps = conn.prepareStatement(
                "UPDATE auto_refresh SET interval_s = ?, cron = ?, next_run_at = ?, folder = ?, enabled = ?, update_type = ?"
                + (resetRevision ? ", last_revision = NULL" : "") + " WHERE id = ?")) {
            if (newInterval == null) ps.setNull(1, java.sql.Types.INTEGER);
            else                     ps.setInt(1, newInterval);
            AutoRefreshRows.setStringOrNull(ps, 2, newCronText);
            ps.setLong(3, nextRunAt);
            AutoRefreshRows.setStringOrNull(ps, 4, normalized);
            ps.setInt(5, newEnabled ? 1 : 0);
            AutoRefreshRows.setStringOrNull(ps, 6, type);
            ps.setLong(7, id);
            return ps.executeUpdate() > 0;
        }
    }

    /**
     * Enables or disables a schedule row. Re-enabling a disabled row recomputes {@code next_run_at}
     * from now. No-op (returns false) if it does not exist.
     */
    public boolean setEnabled(long id, boolean enabled) throws SQLException {
        Entry existing = findById(id);
        if (existing == null) return false;
        long nextRunAt = existing.nextRunAt();
        if (enabled && !existing.enabled()) {
            long now = clock.getAsLong();
            nextRunAt = AutoRefreshTiming.reenableNextRun(existing.cron(), now, zone);
        }
        try (PreparedStatement ps = conn.prepareStatement(
                "UPDATE auto_refresh SET enabled = ?, next_run_at = ? WHERE id = ?")) {
            ps.setInt(1, enabled ? 1 : 0);
            ps.setLong(2, nextRunAt);
            ps.setLong(3, id);
            return ps.executeUpdate() > 0;
        }
    }

    /**
     * Records the outcome of a run: {@code last_run_at} always advances (even on failure) and
     * {@code last_status} is set verbatim ({@code "ok"}, {@code "error: <msg>"}, {@code "folder_missing"}).
     * Clears the run's progress and advances {@code next_run_at} from the scheduled slot, not the
     * run's end (see {@link AutoRefreshTiming#nextRunAfterRun}); missed slots collapse into one run.
     * No-op (returns false) if the row does not exist.
     */
    public boolean markRun(long id, long epochSeconds, String status) throws SQLException {
        Entry row = findById(id);
        if (row == null) return false;
        long next = AutoRefreshTiming.nextRunAfterRun(row, clock.getAsLong(), zone);
        try (PreparedStatement ps = conn.prepareStatement(
                "UPDATE auto_refresh SET last_run_at = ?, last_status = ?, next_run_at = ?,"
                + " progress = NULL, progress_at = NULL WHERE id = ?")) {
            ps.setLong(1, epochSeconds);
            ps.setString(2, status);
            ps.setLong(3, next);
            ps.setLong(4, id);
            return ps.executeUpdate() > 0;
        }
    }

    /**
     * Brings the row's due time to "now": {@code next_run_at} is set to {@code now}, so the
     * scheduler submits it on its next tick (see {@link AutoRefreshScheduler#isDue}). After the
     * run a cron row goes back to its regular slots. {@code last_run_at}/{@code last_status} are
     * kept. No-op (returns false) if the row does not exist.
     */
    public boolean requestRun(long id, long nowEpochSeconds) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "UPDATE auto_refresh SET next_run_at = ? WHERE id = ?")) {
            ps.setLong(1, nowEpochSeconds);
            ps.setLong(2, id);
            return ps.executeUpdate() > 0;
        }
    }

    /**
     * Stores the git HEAD this row last refreshed successfully ({@code null} clears it, so the
     * next run counts as changed). No-op (returns false) if the row does not exist.
     */
    public boolean setLastRevision(long id, String revision) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "UPDATE auto_refresh SET last_revision = ? WHERE id = ?")) {
            AutoRefreshRows.setStringOrNull(ps, 1, revision);
            ps.setLong(2, id);
            return ps.executeUpdate() > 0;
        }
    }

    /** Clears last_revision of every row of the source, so the next git-row run counts as changed. */
    public int clearLastRevisionBySource(long sourceId) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "UPDATE auto_refresh SET last_revision = NULL WHERE source_id = ?")) {
            ps.setLong(1, sourceId);
            return ps.executeUpdate();
        }
    }

    /**
     * Publishes the live progress of a background run of this row, so another process
     * ({@code auto_refresh_list}, {@code verify}) can show it. {@code progress} null clears it.
     * No-op (returns false) if the row does not exist.
     */
    public boolean setProgress(long id, String progress, long epochSeconds) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "UPDATE auto_refresh SET progress = ?, progress_at = ? WHERE id = ?")) {
            AutoRefreshRows.setStringOrNull(ps, 1, progress);
            if (progress == null) ps.setNull(2, java.sql.Types.INTEGER);
            else                  ps.setLong(2, epochSeconds);
            ps.setLong(3, id);
            return ps.executeUpdate() > 0;
        }
    }

    /**
     * Clears the progress of every row. Called when a scheduler starts: a run that was in flight
     * when its process died never cleared its own progress, and no run can be in flight yet.
     */
    public int clearAllProgress() throws SQLException {
        try (Statement st = conn.createStatement()) {
            return st.executeUpdate(
                "UPDATE auto_refresh SET progress = NULL, progress_at = NULL WHERE progress IS NOT NULL");
        }
    }

    /** Returns the schedule row with the given id, or null if not found. */
    public Entry findById(long id) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(AutoRefreshRows.SELECT + " WHERE id = ?")) {
            ps.setLong(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? AutoRefreshRows.mapRow(rs) : null;
            }
        }
    }

    /**
     * Normalizes a folder path relative to a source root (strips "./" and slashes, collapses repeats);
     * {@code null} for null/blank/"." (whole root). Public so {@code refresh --folder} validates
     * identically to schedule rows.
     *
     * @throws SQLException if the folder is absolute or contains a {@code ".."} segment
     */
    public static String normalizeFolder(String folder) throws SQLException {
        return AutoRefreshTiming.normalizeFolder(folder);
    }
}
