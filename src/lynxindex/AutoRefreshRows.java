// @file_purpose Row mapping and SQL helpers for the auto_refresh table (SELECT column list, ResultSet to Entry, nullable string binding).
// @keywords AutoRefreshRows SELECT mapRow setStringOrNull ResultSet auto_refresh columns wasNull
package lynxindex;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

/** JDBC plumbing shared by {@link AutoRefresh}; no business logic. */
final class AutoRefreshRows {

    private AutoRefreshRows() {}

    static final String SELECT =
        "SELECT id, source_id, folder, interval_s, enabled, last_run_at, last_status, progress, progress_at,"
        + " update_type, last_revision, cron, next_run_at FROM auto_refresh";

    static AutoRefresh.Entry mapRow(ResultSet rs) throws SQLException {
        long id = rs.getLong("id");
        long sourceId = rs.getLong("source_id");
        String folder = rs.getString("folder");
        int intervalSRaw = rs.getInt("interval_s");
        Integer intervalS = rs.wasNull() ? null : intervalSRaw;
        boolean enabled = rs.getInt("enabled") != 0;
        long lastRunAtRaw = rs.getLong("last_run_at");
        Long lastRunAt = rs.wasNull() ? null : lastRunAtRaw;
        String lastStatus = rs.getString("last_status");
        String progress = rs.getString("progress");
        long progressAtRaw = rs.getLong("progress_at");
        Long progressAt = rs.wasNull() ? null : progressAtRaw;
        String updateType = rs.getString("update_type");
        String lastRevision = rs.getString("last_revision");
        String cron = rs.getString("cron");
        long nextRunAt = rs.getLong("next_run_at");
        return new AutoRefresh.Entry(id, sourceId, folder, intervalS, enabled, lastRunAt, lastStatus, progress, progressAt,
            updateType, lastRevision, cron, nextRunAt);
    }

    static void setStringOrNull(PreparedStatement ps, int idx, String value) throws SQLException {
        if (value == null) ps.setNull(idx, java.sql.Types.VARCHAR);
        else               ps.setString(idx, value);
    }
}
