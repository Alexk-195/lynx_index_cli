// @file_purpose Status section: auto-refresh scheduler state and schedule rows with due-in
// @keywords status auto-refresh scheduler schedule rows last status due in enabled
package lynxindex.status;

import lynxindex.AutoRefresh;
import lynxindex.ConfigValues;
import lynxindex.LynxIndexConfiguration;
import lynxindex.Projects;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import lynxindex.PN;

/** Reports whether the scheduler runs in this process and one line per schedule row. */
public final class StatusAutoRefreshSection {

    /** {@code lines} are the indented schedule-row lines; {@code error}/{@code note} are optional extra messages. */
    public record Result(boolean enabled, List<String> lines, String error, String note) {}

    private StatusAutoRefreshSection() {}

    /** @param nowSeconds current time in epoch seconds (injectable for tests) */
    public static Result collect(LynxIndexConfiguration config, Connection conn, long nowSeconds) {
        boolean enabled = config.get_auto_refresh_enabled();
        if (!enabled) return new Result(false, List.of(), null, null);

        List<AutoRefresh.Entry> rows;
        try {
            rows = new AutoRefresh(conn).list();
        } catch (SQLException e) {
            return new Result(true, List.of(), "Database error reading auto_refresh schedule: " + e.getMessage(), null);
        }
        if (rows.isEmpty()) {
            return new Result(true, List.of(), null, "  No auto_refresh schedule rows - see " + PN.auto_refresh_add + ".");
        }
        Projects projects = new Projects(conn);
        List<String> lines = new ArrayList<>();
        for (AutoRefresh.Entry row : rows) {
            String sourceName;
            try {
                Projects.Entry proj = projects.findById(row.sourceId());
                sourceName = proj != null ? proj.name() : ("#" + row.sourceId());
            } catch (SQLException e) {
                sourceName = "#" + row.sourceId();
            }
            String folder = row.folder() == null ? "<root>" : row.folder();
            lines.add("  [" + row.id() + "] " + sourceName + "/" + folder
                + " " + (row.isCron() ? "cron " + row.cron() : "every " + row.intervalS() + "s")
                + (row.enabled() ? "" : " (disabled)")
                + " - status: " + (row.lastStatus() == null ? "-" : row.lastStatus())
                + ", due in: " + formatDueIn(row, nowSeconds));
        }
        return new Result(true, lines, null, null);
    }

    static String formatDueIn(AutoRefresh.Entry row, long now) {
        long remaining = row.nextRunAt() - now;
        return remaining <= 0 ? "now" : remaining + "s";
    }
}
