// @file_purpose Implementation of command for hotword "remove_source"
// @keywords remove delete source project bulk chunks nodes
// Partially generated from commands/groups/*.def and commands/commands.jtl.
// To change hotword/description/parameters: edit commands/groups/*.def and regenerate with: ./run.sh generate
// To change command behavior: edit ONLY the manual sections in this file, which are marked with "//--jtl--"

package lynxindex.commands;
import lynxindex.*;

//--jtl--imports--begin--*
import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
//--jtl--imports--end--*

public class RemoveSourceCommand extends Command {

    // Argument declarations (generated) 
    private final StringArg source = new StringArg("source", true, null, "Name of the source/project to remove entirely");

    public RemoveSourceCommand() {
        super("source_remove", "Delete an entire indexed source (all its files, chunks, FTS rows, and Meili docs) in one step");
        args.setTextArgument(source);
    }

    /**
     * User-editable command body. The Arg<T> fields above are populated by
     * the base-class dispatcher before this method is called; read values
     * via {@code <name>.get()}.
     */
    @Override
    protected void executeImpl(LynxIndexCLI cli) {
//--jtl--execute--begin--*
        ConsoleOutput console = cli.getConsole();
        String sourceName = this.source.get();

        Connection conn = Database.getConnection();
        Projects projects = new Projects(conn);
        Chunks chunks = new Chunks(conn);
        Nodes nodes = new Nodes(conn);
        NodesFts nodesFts = new NodesFts(conn);

        // Every phase below can take a while on a large source, and the command used to run all
        // of them in silence — a slow one was indistinguishable from a hang. Each phase now
        // announces itself before it starts and reports its own duration when it finishes.
        Phases phases = new Phases(console);

        try {
            Projects.Entry project = Database.read(() -> projects.findByName(sourceName));
            if (project == null) {
                console.printError("Source '" + sourceName + "' not found. See " + PN.list_sources + ".");
                return;
            }
            long projectId = project.id();

            List<Nodes.Entry> files = Database.read(() -> nodes.listFilesByProject(projectId));
            long fileCount = files.size();
            console.printInfo("Removing source '" + sourceName + "' (id " + projectId + ", "
                + fileCount + " file(s))...");

            // Ticket 1975: delete in write chunks of db_gate_write_chunk_rows files, each one
            // short transaction (a file's chunks, its nodes_fts row, its node — the same unit
            // refresh's prune uses), so MCP reads are served between chunks instead of waiting
            // for the whole source. Interrupted half-way, the source is consistent, just smaller;
            // re-running remove_source finishes it.
            int perChunk = Database.writeChunkRows(cli.getConfig());
            phases.begin("files (" + perChunk + " per write chunk)");
            for (int from = 0; from < files.size(); from += perChunk) {
                List<Nodes.Entry> batch = files.subList(from, Math.min(files.size(), from + perChunk));
                Database.writeChunk(() -> {
                    for (Nodes.Entry f : batch) {
                        chunks.removeByPath(f.path());
                        nodesFts.delete(f.id());
                        nodes.delete(f.id());
                    }
                });
                phases.waiting();
            }
            phases.end(fileCount + " file(s)");

            // What is left is small: directory nodes, non-file nodes, the project
            // row. Deleted in FK-safe order in one last write chunk.
            Database.writeChunk(() -> {
                phases.begin("directories + project row");
                chunks.deleteByProject(projectId);
                nodesFts.deleteByProject(projectId);
                projects.clearRootNode(projectId);   // break projects → root node FK
                nodes.clearParentIds(projectId);      // break self-referential parent_id FK
                nodes.deleteByProject(projectId);
                projects.delete(projectId);
                phases.end(null);

                phases.begin("commit");
            });
            phases.end(null);

            // Ticket 3023: the grep index directory and the pending rows the delete triggers left (no IO under the gate).
            try {
                GrepIndexMaintainer.drop(projectId, () -> { });
            } catch (IOException | SQLException e) {
                console.printWarning("Grep index of '" + sourceName + "' not removed: " + e.getMessage());
            }

            // Best-effort Meilisearch cleanup
            LynxIndexConfiguration config = cli.getConfig();
            MeiliClient meili = MeiliClient.fromConfig(config);
            phases.begin("Meilisearch reachability check (" + config.meili_host + ")");
            boolean reachable = meili.isReachable();
            phases.end(reachable ? "reachable" : "unreachable");

            if (!reachable) {
                console.printSuccess("Removed source '" + sourceName + "' ("
                    + fileCount + " file(s)) from SQLite + FTS in " + phases.totalSeconds() + "s.");
                console.printWarning("Meilisearch unreachable — its documents for '" + sourceName
                    + "' remain; run '" + PN.reindex + "' to clean them up.");
                return;
            }

            String filter = "source = " + lynxindex.SearchFilters.quote(sourceName);
            phases.begin("Meilisearch delete-by-filter on index '" + config.meili_index_name + "'");
            long task = meili.deleteDocumentsByFilter(config.meili_index_name, filter);
            phases.end("task " + task + " enqueued");

            phases.begin("waiting for Meilisearch task " + task);
            try {
                // Deleting the documents of a big source is not a 60-second job on a busy
                // instance, and the wait is the one part of this command that legitimately takes
                // minutes — so the budget is generous and the wait says how long it has been
                // waiting instead of going quiet.
                meili.waitForTasks(List.of(task), MEILI_WAIT_MS, (pending, total) -> phases.waiting());
                phases.end(null);
                console.printSuccess("Removed source '" + sourceName + "' ("
                    + fileCount + " file(s)) from SQLite + FTS + Meilisearch in "
                    + phases.totalSeconds() + "s.");
            } catch (IOException waitFailed) {
                // waitForTasks reports both "budget spent" and "task ended badly" as IOException;
                // only the former leaves work still running, so they get different advice.
                boolean timedOut = waitFailed.getMessage() != null
                    && waitFailed.getMessage().startsWith("Timeout waiting");
                phases.end(timedOut ? "still running" : "failed");
                console.printSuccess("Removed source '" + sourceName + "' ("
                    + fileCount + " file(s)) from SQLite + FTS in " + phases.totalSeconds() + "s.");
                if (timedOut) {
                    console.printWarning("Meilisearch task " + task + " has not finished within "
                        + (MEILI_WAIT_MS / 1000) + "s — it keeps running server-side; its documents"
                        + " for '" + sourceName + "' disappear when it completes.");
                } else {
                    console.printWarning("Meilisearch delete task " + task + " did not succeed: "
                        + waitFailed.getMessage() + " — run '" + PN.reindex + "' to clean up the leftover"
                        + " documents for '" + sourceName + "'.");
                }
            }

        } catch (SQLException e) {
            console.printError("Database error: " + e.getMessage());
        } catch (IOException | InterruptedException e) {
            console.printError("Meilisearch error: " + e.getMessage());
        }
//--jtl--execute--end--*
    }

//--jtl--helpers--begin--*

    /** Ticket 1975: SQLite rows go in write chunks; the Meilisearch wait holds no gate. */
    @Override
    public boolean isChunked() { return true; }

    /**
     * How long to wait for the Meilisearch delete task before handing the run back to the user.
     * Generous on purpose: on a busy instance the delete of a large source is queued behind
     * whatever else is indexing, and the SQLite side is already committed by then, so a wait
     * that ends early is a false alarm rather than a failure.
     */
    private static final long MEILI_WAIT_MS = 600_000;

    /**
     * Phase logger: announces a phase before it runs and prints its duration when it ends,
     * so a long remove_source shows where the time goes instead of looking hung.
     *
     * <p>Deliberately not throttled the way {@code RefreshCommand}'s progress printer is —
     * remove_source has a handful of phases, not one line per file, and the phase that used to
     * eat the whole run (the vocabulary cleanup) is exactly the one a user needs to see named.
     */
    private static final class Phases {
        /** Heartbeat interval while blocked on an external wait. */
        private static final long HEARTBEAT_MS = 5_000;

        private final ConsoleOutput console;
        private final long startedAt = System.currentTimeMillis();
        private long phaseStartedAt;
        private long lastHeartbeat;
        private String current;

        Phases(ConsoleOutput console) {
            this.console = console;
        }

        void begin(String what) {
            current = what;
            phaseStartedAt = System.currentTimeMillis();
            lastHeartbeat = phaseStartedAt;
            open();
        }

        /** Closes the open phase, optionally with a detail to append to its timing line. */
        void end(String detail) {
            if (current == null) return;
            long ms = System.currentTimeMillis() - phaseStartedAt;
            console.println("done in " + format(ms) + (detail == null ? "" : " (" + detail + ")"));
            current = null;
        }

        /** Prints a heartbeat if the open phase has been blocked for a while. */
        void waiting() {
            long now = System.currentTimeMillis();
            if (now - lastHeartbeat < HEARTBEAT_MS) return;
            lastHeartbeat = now;
            console.println("still running after " + format(now - phaseStartedAt));
            open();
        }

        /**
         * Writes the phase label and leaves the line open for its result. Flushed explicitly:
         * an unterminated line is not flushed on its own, and a phase name that only appears
         * once the phase is over would say nothing about where a slow run is spending its time.
         */
        private void open() {
            console.print("      " + current + " ... ");
            console.getOut().flush();
        }

        /** Seconds elapsed since the command started, for the closing summary. */
        String totalSeconds() {
            return String.format("%.1f", (System.currentTimeMillis() - startedAt) / 1000.0);
        }

        private static String format(long ms) {
            return ms < 1000 ? ms + "ms" : String.format("%.1fs", ms / 1000.0);
        }
    }

//--jtl--helpers--end--*

    // Internal name (the entity name; hidden alias, never listed), group and aliases (generated from
    // command(...) / group(...) / alias(...) in commands/groups/*.def)
    @Override
    public String getInternalName() {
        return "remove_source";
    }

    @Override
    public String getGroup() {
        return "sources";
    }

    @Override
    public String getGroupTitle() {
        return "Sources";
    }

}
