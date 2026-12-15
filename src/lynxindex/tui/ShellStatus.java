// @file_purpose Snapshot of the process state shown in the terminal UI status bar: MCP HTTP port, database file, source count, running requests
// @keywords ShellStatus status bar mcpPort dbFile sourceCount runningRequests fromRuntime projects count AppRuntime activeRequests RequestScheduler activeCount
package lynxindex.tui;

import lynxindex.AppRuntime;
import lynxindex.Database;
import lynxindex.LynxIndexHttpMcpServer;
import lynxindex.RequestScheduler;

import java.nio.file.Path;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.function.Supplier;

/**
 * What the status bar shows (ticket 1964). Supplied fresh for every frame, so suppliers must be
 * cheap (no DB access per frame).
 *
 * @param mcpPort         HTTP MCP port, or {@code null} when MCP is off
 * @param dbFile          database file path ({@code null} = none)
 * @param sourceCount     number of indexed sources ({@code < 0} = unknown)
 * @param runningRequests requests running or queued (F10 asks for confirmation when {@code > 0})
 * @param activity        running-task indicator of the status bar, e.g. {@code 1 running, 2 queued: refresh},
 *                        or {@code null} for the plain {@code N running} (ticket 1967)
 */
public record ShellStatus(Integer mcpPort, String dbFile, int sourceCount, int runningRequests, String activity) {

    /** Status with nothing known (no runtime). */
    public static final ShellStatus NONE = new ShellStatus(null, null, -1, 0);

    public ShellStatus(Integer mcpPort, String dbFile, int sourceCount, int runningRequests) {
        this(mcpPort, dbFile, sourceCount, runningRequests, null);
    }

    /** Base name of {@link #dbFile()}, or {@code "-"}. */
    public String dbName() {
        if (dbFile == null || dbFile.isBlank()) return "-";
        Path p = Path.of(dbFile).getFileName();
        return p == null ? dbFile : p.toString();
    }

    /**
     * A supplier backed by a started {@link AppRuntime}: the MCP port and the queued + running
     * requests of the request scheduler (every origin) are read live, the source count once now (under the DB gate).
     */
    public static Supplier<ShellStatus> fromRuntime(AppRuntime runtime) {
        return fromRuntime(runtime, null);
    }

    /**
     * Like {@link #fromRuntime(AppRuntime)}, with a live source count (the Sources view's last load,
     * ticket 1966); while it is negative the count read at startup is shown.
     */
    public static Supplier<ShellStatus> fromRuntime(AppRuntime runtime, java.util.function.IntSupplier liveSources) {
        int sources = countSources();
        String db = Database.getPath();
        return () -> {
            LynxIndexHttpMcpServer mcp = runtime.getMcpServer();
            Integer port = mcp == null ? null : mcp.getPort();
            int live = liveSources == null ? -1 : liveSources.getAsInt();
            int active = activeRequests(runtime);
            return new ShellStatus(port, db, live >= 0 ? live : sources, active, activity(runtime, active));
        };
    }

    /**
     * The status bar's running-task indicator: {@code N running[, M queued]: <first running command>}
     * ({@code null} when idle or the scheduler is closed). Cheap: two short scheduler locks.
     */
    static String activity(AppRuntime runtime, int active) {
        if (active <= 0) return null;
        try {
            java.util.List<RequestScheduler.Request> running = runtime.getRequestScheduler().running();
            return activity(running, active - running.size());
        } catch (RuntimeException closed) {
            return null;
        }
    }

    /** {@link #activity(AppRuntime, int)} from its inputs (pure, for tests). */
    public static String activity(java.util.List<RequestScheduler.Request> running, int queued) {
        if (running.isEmpty() && queued <= 0) return null;
        StringBuilder sb = new StringBuilder();
        sb.append(running.size()).append(" running");
        if (queued > 0) sb.append(", ").append(queued).append(" queued");
        if (!running.isEmpty()) {
            String c = running.get(0).commandLine();
            sb.append(": ").append(c.length() > 28 ? c.substring(0, 27) + "…" : c);
        }
        return sb.toString();
    }

    /** Queued + running requests of every origin in the runtime's scheduler (0 when it is closed). */
    static int activeRequests(AppRuntime runtime) {
        try {
            RequestScheduler s = runtime.getRequestScheduler();
            int n = 0;
            for (RequestScheduler.Origin o : RequestScheduler.Origin.values()) n += s.activeCount(o);
            return n;
        } catch (RuntimeException closed) {
            return 0;
        }
    }

    private static int countSources() {
        if (!Database.isInitialized()) return -1;
        Database.acquireRead();
        try (Statement st = Database.getConnection().createStatement();
             ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM projects")) {
            return rs.next() ? rs.getInt(1) : -1;
        } catch (Exception e) {
            return -1;
        } finally {
            Database.releaseRead();
        }
    }
}
