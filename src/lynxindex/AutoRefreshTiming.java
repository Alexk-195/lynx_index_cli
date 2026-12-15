// @file_purpose Pure helpers for auto_refresh rows: cron parsing, next_run_at computation, folder and update_type validation (no DB).
// @keywords AutoRefreshTiming parseCron firstRun nextRunAfterRun reenableNextRun normalizeFolder normalizeUpdateType checkInterval next_run_at slot missed-run-collapse
package lynxindex;

import java.sql.SQLException;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

/** Pure validation and schedule-time functions used by {@link AutoRefresh}; no database access. */
final class AutoRefreshTiming {

    private AutoRefreshTiming() {}

    /** Parses a cron expression, mapping a bad one to an {@link SQLException} that names the problem. */
    static CronSchedule parseCron(String cron) throws SQLException {
        try {
            return CronSchedule.parse(cron);
        } catch (IllegalArgumentException e) {
            throw new SQLException("Invalid cron expression: " + e.getMessage());
        }
    }

    /** Cron rows: first fire time strictly after {@code now}; interval rows ({@code cron} null): {@code now}. */
    static long firstRun(CronSchedule cron, long now, ZoneId zone) {
        return cron != null ? cron.nextAfter(now, zone) : now;
    }

    /** Re-enable: a long pause must not count as "missed" (cron: first fire after now; interval: now). */
    static long reenableNextRun(String cronText, long now, ZoneId zone) {
        return cronText != null ? CronSchedule.parse(cronText).nextAfter(now, zone) : now;
    }

    /**
     * Next due time after a run, from the row's scheduled slot (not the run's end): cron
     * {@code nextAfter(max(slot, now))}; interval {@code slot + interval_s}, advanced past now.
     */
    static long nextRunAfterRun(AutoRefresh.Entry row, long now, ZoneId zone) {
        long slot = row.nextRunAt();
        if (row.isCron()) {
            return CronSchedule.parse(row.cron()).nextAfter(Math.max(slot, now), zone);
        }
        long interval = row.intervalS();
        long next = slot + interval;
        if (next <= now) next = slot + interval * ((now - slot) / interval + 1);
        return next;
    }

    static void checkInterval(int intervalS) throws SQLException {
        if (intervalS < AutoRefresh.MIN_INTERVAL_S) {
            throw new SQLException("interval_s must be >= " + AutoRefresh.MIN_INTERVAL_S + " (got " + intervalS + ")");
        }
    }

    /** See {@link AutoRefresh#normalizeUpdateType}. */
    static String normalizeUpdateType(String updateType) throws SQLException {
        if (updateType == null || updateType.isBlank()) return null;
        String t = updateType.trim().toLowerCase();
        if (t.equals(AutoRefresh.UPDATE_TYPE_GIT)) return t;
        throw new SQLException("Unsupported update_type '" + updateType + "' (supported: git; empty = none)");
    }

    /** See {@link AutoRefresh#normalizeFolder}. */
    static String normalizeFolder(String folder) throws SQLException {
        if (folder == null) return null;
        String f = folder.trim();
        if (f.isEmpty() || f.equals(".")) return null;

        if (f.startsWith("/") || (f.length() >= 2 && f.charAt(1) == ':')) {
            // Leading '/' (POSIX absolute) — Windows drive-letter absolute paths are not a
            // supported deployment target but are rejected too for safety.
            throw new SQLException("Folder must be relative to the source root, not absolute: " + folder);
        }

        List<String> segments = new ArrayList<>();
        for (String part : f.split("/")) {
            if (part.isEmpty() || part.equals(".")) continue; // collapse repeated '/', drop leading "./"
            if (part.equals("..")) {
                throw new SQLException("Folder must not contain '..' segments: " + folder);
            }
            segments.add(part);
        }
        if (segments.isEmpty()) return null;
        return String.join("/", segments);
    }
}
