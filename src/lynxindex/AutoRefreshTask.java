// @file_purpose Work of one auto_refresh scheduler request (origin AUTO, exclusive lane): runs the row's scoped refresh and records the outcome (tickets 1595, 1974)
// @keywords AutoRefreshTask GitUpdater STATUS_CANCELLED git update_type STATUS_UNCHANGED refreshOneSource storeLastRevision markRun ProgressPublisher folder_missing release
package lynxindex;

import lynxindex.commands.RefreshCommand;
import lynxindex.refresh.MeiliGate;
import lynxindex.refresh.ProgressListener;
import lynxindex.refresh.RefreshProgress;
import lynxindex.refresh.RefreshResult;

import java.nio.file.Path;
import java.sql.SQLException;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Submitted by {@link AutoRefreshScheduler#tick()} for one due {@link AutoRefresh.Entry}, as a
 * {@link RequestScheduler} request (origin AUTO, exclusive lane, ticket 1974). Runs
 * the #1593 scoped refresh for that row's source/folder and then always writes {@code
 * last_run_at}/{@code last_status} via {@link AutoRefresh#markRun}, regardless of outcome:
 * {@code ok}, {@code error: <short message>}, or {@code folder_missing}. Catches everything from
 * the refresh so an uncaught exception can never leave {@code last_run_at} stale (which would
 * cause a retry-storm, since the row would look due on every subsequent tick).
 *
 * <p>Cancelling the request stops the refresh at its next chunk boundary (it is cancellable like
 * a prompt {@code refresh}, DESIGN.md §9b); the run is then recorded as {@code cancelled} (the
 * row's revision is not advanced) and the request ends CANCELLED.
 */
final class AutoRefreshTask implements BackgroundTask {

    private static final Logger LOG = Log.get("auto_refresh_task");

    /** Keep stored error messages short and single-line for the schedule table. */
    private static final int MAX_ERROR_MESSAGE_LEN = 200;

    /** Minimum time between two progress writes within the same phase. */
    private static final long PROGRESS_INTERVAL_MS = 2_000;

    private final AutoRefreshScheduler scheduler;
    private final long rowId;
    private final long sourceId;
    private final String folder;
    private final long tickNow;
    private final String updateType;
    /** Row config the run started with; the revision is stored only if the row still has it. */
    private String runFolder;
    private String runUpdateType;

    static final String STATUS_UNCHANGED = "ok (unchanged)";
    static final String STATUS_CANCELLED = "cancelled";

    AutoRefreshTask(AutoRefreshScheduler scheduler, AutoRefresh.Entry row, long tickNow) {
        this.scheduler = scheduler;
        this.rowId = row.id();
        this.sourceId = row.sourceId();
        this.folder = row.folder();
        this.tickNow = tickNow;
        this.updateType = row.usesGit() ? AutoRefresh.UPDATE_TYPE_GIT : null;
    }

    @Override
    public String getName() {
        return "auto-refresh-row-" + rowId;
    }

    @Override
    public void run(LynxIndexCLI cli, Runnable checkpoint) throws Exception {
        try {
            runInternal(cli, checkpoint);
        } catch (InterruptedException e) {
            // close()/shutdown: propagate without writing a status — the process is stopping,
            // and touching the DB here would race the shutdown path.
            Thread.currentThread().interrupt();
            throw e;
        } catch (java.util.concurrent.CancellationException e) {
            // Request cancelled (#1973/#1974): every committed file is consistent; record it
            // as a run so the row waits its interval, then end the request CANCELLED.
            try (CancelToken.Scope ignored = CancelToken.shield()) {
                cli.getConsole().printWarning("Cancelled: auto-refresh row " + rowId + " - " + e.getMessage());
                recordOutcome(cli, STATUS_CANCELLED, false);
            }
            if (e instanceof CancelledException ce) ce.markReported();
            throw e;
        } catch (Throwable t) {
            if (isInterruptCause(t)) {
                Thread.currentThread().interrupt();
                throw t instanceof Exception ? (Exception) t : new RuntimeException(t);
            }
            recordOutcome(cli, "error: " + shorten(t.getMessage() != null ? t.getMessage() : t.toString()), true);
        } finally {
            scheduler.release(rowId);
        }
    }

    private void runInternal(LynxIndexCLI cli, Runnable checkpoint) throws Exception {
        Projects projects = new Projects(Database.getConnection());
        Projects.Entry source;
        try {
            source = BackgroundTaskRunner.withReadGate(checkpoint, () -> projects.findById(sourceId));
        } catch (java.util.concurrent.CancellationException e) {
            throw e;
        } catch (Exception e) {
            if (isInterruptCause(e)) {
                Thread.currentThread().interrupt();
                throw e;
            }
            recordOutcome(cli, "error: " + shorten(e.getMessage()), true);
            return;
        }
        if (source == null) {
            recordOutcome(cli, "error: source #" + sourceId + " no longer exists", true);
            return;
        }

        String pullWarning = null;
        String seenHead = null;
        if (updateType != null) {
            GitStep step = gitStep(source, checkpoint);
            if (step.unchanged) {
                recordOutcome(cli, STATUS_UNCHANGED, false);
                return;
            }
            pullWarning = step.warning;
            seenHead = step.head;
        }

        RefreshResult result = RefreshCommand.refreshOneSource(
            cli, source.name(), null, null, new MeiliGate(), folder, checkpoint, false,
            new ProgressPublisher());

        if (result.folderMissing()) {
            LOG.warning("auto-refresh row " + rowId + ": folder missing for source '" + source.name() + "': " + folder);
            cli.getConsole().printWarning("[auto-refresh row " + rowId + "] folder missing for source '"
                + source.name() + "': " + folder);
            recordOutcome(cli, "folder_missing", false);
        } else if (!result.ok()) {
            LOG.log(Level.SEVERE, "auto-refresh row " + rowId + " refresh failed: " + result.error());
            recordOutcome(cli, "error: " + shorten(result.error()), true);
        } else {
            if (seenHead != null) storeLastRevision(seenHead);
            recordOutcome(cli, pullWarning == null ? "ok" : "ok (git pull failed: " + pullWarning + ")", false);
        }
    }

    /** Result of the pre-refresh git step: skip the refresh, or refresh (optionally with a warning for last_status). */
    private record GitStep(boolean unchanged, String warning, String head) {}

    /**
     * {@code update_type = 'git'}: {@code git pull --ff-only} in the source root (not the row's
     * folder), then compare HEAD with this row's {@code last_revision}. Unchanged (and the pull
     * itself succeeded) means the refresh can be skipped; a failed pull still refreshes, with a
     * warning. A NULL stored revision or a {@code -dirty} HEAD counts as changed.
     */
    private GitStep gitStep(Projects.Entry source, Runnable checkpoint) throws Exception {
        Path root = Path.of(source.path());
        publishPhase("git pull");
        GitUpdater.PullResult pull = GitUpdater.pull(root);
        checkpoint.run();
        if (!pull.ok()) {
            // No confirmed sync: refresh, but do not record this HEAD as the row's revision.
            return new GitStep(false, shorten(pull.message()), null);
        }
        String head = GitUpdater.headRevision(root);
        // Read the row now, not at task creation: it may have been edited while queued.
        AutoRefresh.Entry fresh = BackgroundTaskRunner.withReadGate(checkpoint,
            () -> new AutoRefresh(Database.getConnection()).findById(rowId));
        if (fresh == null) throw new IllegalStateException("auto_refresh row #" + rowId + " no longer exists");
        runFolder = fresh.folder();
        runUpdateType = fresh.updateType();
        boolean unchanged = head != null && !head.endsWith("-dirty") && head.equals(fresh.lastRevision());
        return new GitStep(unchanged, null, head);
    }

    /** Records the HEAD seen before a successful refresh as this row's {@code last_revision}. */
    private void storeLastRevision(String head) {
        Database.acquireGate();
        try {
            AutoRefresh ar = new AutoRefresh(Database.getConnection());
            AutoRefresh.Entry now = ar.findById(rowId);
            // Row edited (folder / update_type) during the run: its revision was reset on
            // purpose, so this run's HEAD must not overwrite that.
            if (now != null && java.util.Objects.equals(now.folder(), runFolder)
                    && java.util.Objects.equals(now.updateType(), runUpdateType)) {
                ar.setLastRevision(rowId, head);
            }
        } catch (SQLException e) {
            LOG.log(Level.SEVERE, "auto-refresh row " + rowId + " failed to store last_revision: " + e.getMessage(), e);
        } finally {
            Database.releaseGate();
        }
    }

    private void publishPhase(String text) {
        Database.acquireGate();
        try {
            new AutoRefresh(Database.getConnection()).setProgress(rowId, text, System.currentTimeMillis() / 1000L);
        } catch (SQLException e) {
            // cosmetic only
        } finally {
            Database.releaseGate();
        }
    }

    /**
     * Writes the run's progress to this row's {@code progress} column so another process
     * ({@code auto_refresh_list}, {@code verify}) can show it. Throttled: a phase change is
     * written at once, progress within a phase at most every {@link #PROGRESS_INTERVAL_MS}.
     * Failures are swallowed — progress is cosmetic and must never fail the refresh.
     */
    private final class ProgressPublisher implements ProgressListener {
        private String lastPhase;
        private long lastWriteMs;

        @Override
        public void update(String phase, long done, long total, String unit) {
            long nowMs = System.currentTimeMillis();
            if (phase.equals(lastPhase) && nowMs - lastWriteMs < PROGRESS_INTERVAL_MS) return;
            lastPhase = phase;
            lastWriteMs = nowMs;
            String text = RefreshProgress.describeProgress(phase, done, total, unit);
            Database.acquireGate();
            try {
                new AutoRefresh(Database.getConnection()).setProgress(rowId, text, nowMs / 1000L);
            } catch (SQLException e) {
                // cosmetic only — ignore
            } finally {
                Database.releaseGate();
            }
        }
    }

    private void recordOutcome(LynxIndexCLI cli, String status, boolean warnOnStderr) {
        if (warnOnStderr) {
            LOG.log(Level.SEVERE, "auto-refresh row " + rowId + " " + status);
        }
        // One small gated unit of DB work, same pattern as every other DB access in the scoped
        // refresh (ticket #1591): acquire -> write -> release. No checkpoint call needed after —
        // this is the task's last DB access before it returns.
        Database.acquireGate();
        try {
            new AutoRefresh(Database.getConnection(), scheduler.getClock(), scheduler.getZone()).markRun(rowId, tickNow, status);
        } catch (SQLException e) {
            LOG.log(Level.SEVERE, "auto-refresh row " + rowId + " failed to record run outcome: " + e.getMessage(), e);
        } finally {
            Database.releaseGate();
        }
    }

    private static boolean isInterruptCause(Throwable t) {
        return t instanceof InterruptedException
            || t.getCause() instanceof InterruptedException
            || Thread.currentThread().isInterrupted();
    }

    private static String shorten(String message) {
        if (message == null) return "unknown error";
        String oneLine = message.replace('\n', ' ').replace('\r', ' ').trim();
        return oneLine.length() <= MAX_ERROR_MESSAGE_LEN ? oneLine : oneLine.substring(0, MAX_ERROR_MESSAGE_LEN) + "...";
    }
}
