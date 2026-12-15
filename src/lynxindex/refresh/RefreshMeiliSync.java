// @file_purpose Pushes a refresh run's delta to Meilisearch, then verifies and repairs source sync
// @keywords Meilisearch sync push documents delete orphan chunk ids drift resync count batch tasks waitForTasks refresh

package lynxindex.refresh;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import lynxindex.CancelToken;
import lynxindex.Chunks;
import lynxindex.ConsoleOutput;
import lynxindex.TextFileReader;
import lynxindex.Database;
import lynxindex.LynxIndexConfiguration;
import lynxindex.MeiliClient;
import lynxindex.MeiliCompaction;
import lynxindex.commands.ReindexCommand;

public final class RefreshMeiliSync {
    private RefreshMeiliSync() {}

    /** Node paths per {@code path IN [...]} delete task. */
    private static final int DELETE_PATH_BATCH = 200;
    /** Document ids per delete-batch task. */
    private static final int DELETE_ID_BATCH = 1000;

    /**
     * Pushes this run's delta to Meilisearch, then verifies the source is in sync and repairs it
     * if it is not.
     *
     * <p>Every task is enqueued before anything is awaited: Meilisearch processes an index's
     * tasks in enqueue order, so the old one-request-plus-one-poll-loop per changed file bought
     * nothing but latency (each {@code waitForTask} sleeps in {@code POLL_INTERVAL_MS} steps).
     * Deletes are enqueued first so that a chunk id freed in SQLite and immediately reused by a
     * later insert cannot have its fresh document deleted.
     *
     * <p>The closing count check is what makes {@code refresh} self-healing: if a previous run
     * could not reach Meilisearch, or died mid-sync, the unchanged files are never revisited by
     * the mtime pre-filter and the delta alone can never repair the index. Comparing SQLite's
     * chunk count for the source against Meilisearch's document count detects exactly that, and
     * the source is rebuilt in place instead of the user having to notice and run {@code reindex}.
     *
     * <p>{@code scoped} true (ticket #1593) skips that verify-and-rebuild step entirely: it
     * compares the WHOLE source's SQLite chunk count against Meilisearch, so running it after a
     * subfolder-only tick would misreport drift for files outside the folder never touched by
     * this run, and — worse — would rebuild the entire source on every scoped tick. A scoped run
     * still pushes/deletes its own changed chunks above; only the whole-source verify/rebuild is
     * skipped. Only whole-root runs (folder == null) do the drift check.
     */
    public static String syncMeili(ConsoleOutput console, RefreshProgress progress,
                                    LynxIndexConfiguration config,
                                    MeiliClient meili, Chunks chunks, String sourceName,
                                    List<String> changedNodePaths, List<String> removedNodePaths,
                                    List<Long> orphanChunkIds, boolean scoped) {
        String index = config.meili_index_name;
        progress.stage(String.format(
            "Syncing Meilisearch — %d file(s) to push, %d path(s) to delete",
            changedNodePaths.size(), removedNodePaths.size()));
        try {
            int batchSize = config.get_meili_batch_size();
            List<Long> tasks = new ArrayList<>();
            // Documents per push task, so the wait below can report progress in documents —
            // the unit the user cares about — and not just in opaque task ids.
            Map<Long, Integer> docsPerTask = new HashMap<>();
            int pushed;
            // Not cancellable (#1973): the whole delta of the files SQLite already committed is
            // enqueued, otherwise Meilisearch would silently keep stale content for them (a
            // same-size update is invisible to the closing count check). Its cost is bounded by
            // the files this run changed. The confirmation wait below is cancellable: once
            // every task is enqueued Meilisearch applies them whether or not anyone waits.
            try (CancelToken.Scope shielded = CancelToken.shield()) {
                // Create the index (or fix its settings) only when it actually needs it: the old
                // unconditional settings PATCH enqueued a task on every refresh, waited for it with
                // no deadline, and can make Meilisearch re-index the whole index.
                meili.ensureIndexWithSettingsIfNeeded(index);

                for (List<Long> batch : MeiliClient.partition(orphanChunkIds, DELETE_ID_BATCH)) {
                    tasks.add(meili.deleteDocumentsByIds(index, batch));
                }
                for (List<String> batch : MeiliClient.partition(removedNodePaths, DELETE_PATH_BATCH)) {
                    tasks.add(meili.deleteDocumentsByFilter(index, MeiliClient.buildPathInFilter(batch)));
                }

                pushed = pushDocumentsForPaths(meili, index, batchSize, chunks,
                                               changedNodePaths, console, progress, tasks,
                                               docsPerTask);
            }

            if (!tasks.isEmpty()) {
                progress.report("Meilisearch sync", 0, tasks.size(), "tasks");
                progress.step(String.format(
                    "waiting for Meilisearch to confirm %d task(s) (%d doc(s) pushed)",
                    tasks.size(), pushed));
            }
            // No deadline, as in reindex: on a large corpus the queue can legitimately take
            // minutes, and giving up early would report drift that is not there.
            //
            // Report each advance while waiting — this is the phase where the command has
            // nothing else to say. Note that progress comes from watching the queue drain, NOT
            // from waiting on one task at a time: Meilisearch auto-batches the tasks it is given
            // at once (a 20-task push measured as 2 indexing passes, versus 20 when awaited one
            // by one, 9 s versus 28 s), so serializing them to narrate them would cost ~3x.
            final int totalDocs = pushed;
            meili.waitForTasks(tasks, 0, (pendingUids, total) -> {
                progress.report("Meilisearch sync", total - pendingUids.size(), total, "tasks");
                // One task can only go 0/1 -> 1/1: the "waiting for" line above already says it all.
                if (total <= 1) return;
                int confirmedTasks = total - pendingUids.size();
                int docsPending = 0;
                for (Long uid : pendingUids) docsPending += docsPerTask.getOrDefault(uid, 0);
                String detail = (totalDocs > 0)
                    ? String.format(" — %d/%d doc(s)", totalDocs - docsPending, totalDocs) : "";
                progress.advance(confirmedTasks, total, String.format(
                    "confirmed %d/%d Meilisearch task(s)%s", confirmedTasks, total, detail));
            });

            // Ticket 2790: after a push of more than 10% of the index, compact (freed pages from the bulk load).
            if (pushed > 0 && !CancelToken.current().isCancelled()
                    && MeiliCompaction.worthCompacting(pushed, meili.countDocuments(index))) {
                progress.report("compacting Meilisearch", -1, -1, null);
                progress.step("compacting the Meilisearch index");
                try (CancelToken.Scope shielded = CancelToken.shield()) {
                    MeiliCompaction.run(meili, index, console);
                }
            }

            if (scoped || CancelToken.current().isCancelled()) {
                // A cancelled run (#1973) also skips it: its delta is enqueued, and the next
                // whole-root refresh repairs any drift.
                // Scoped run: its own delta is already pushed/confirmed above; the whole-source
                // drift check/rebuild is left to the next whole-root run (or a manual refresh).
                return "";
            }

            progress.report("verifying Meilisearch", -1, -1, null);
            progress.step("verifying '" + sourceName + "' against Meilisearch");
            long expected = Database.read(() -> chunks.countBySource(sourceName));
            long actual   = meili.countDocumentsForSource(index, sourceName);
            if (expected == actual) return "";

            console.printInfo(String.format(
                "Meilisearch out of sync for '%s' (SQLite %d chunk(s) vs %d doc(s)) — resyncing source",
                sourceName, expected, actual));
            progress.report("resyncing Meilisearch", -1, -1, null);
            // Not cancellable (#1973): it deletes the source's documents before pushing them again.
            try (CancelToken.Scope shielded = CancelToken.shield()) {
                ReindexCommand.resyncSource(meili, index, batchSize, chunks, sourceName, console);
            }
            long repaired = meili.countDocumentsForSource(index, sourceName);
            if (repaired != expected) {
                console.printError(String.format(
                    "Warning: '%s' is still out of sync after the resync (SQLite %d vs Meili %d)"
                    + " — chunks whose file cannot be read on disk cannot be pushed",
                    sourceName, expected, repaired));
                return "  [Meilisearch still out of sync]";
            }
            return "  [Meilisearch resynced]";
        } catch (IOException | SQLException | InterruptedException meiliEx) {
            if (meiliEx instanceof InterruptedException) Thread.currentThread().interrupt();
            console.printWarning("Meilisearch sync failed: " + meiliEx.getMessage()
                + " — the next refresh will detect the drift and resync");
            return "  [Meilisearch sync failed]";
        }
    }

    /**
     * Builds and enqueues search documents (docs/search_index.md) for the given node paths, appending each push task to
     * {@code tasks}.
     *
     * <p>Each file is read exactly once rather than re-opened per chunk, and documents are handed
     * to Meilisearch in batches instead of being accumulated for the whole run, so indexing a
     * large source does not hold every document in memory at once.
     *
     * <p>Documents are built by {@link ReindexCommand#buildDocument} so an incremental refresh and
     * a full reindex produce identical documents — refresh used to write its own reduced copy that
     * dropped {@code line_count}, {@code version} and {@code version_num}, which silently degraded
     * a file's searchability until the next reindex.
     */
    private static int pushDocumentsForPaths(MeiliClient meili, String index, int batchSize,
                                             Chunks chunks, List<String> nodePaths,
                                             ConsoleOutput console, RefreshProgress progress,
                                             List<Long> tasks, Map<Long, Integer> docsPerTask)
            throws SQLException, IOException, InterruptedException {
        int pushed = 0;
        int filesDone = 0;
        List<Map<String, Object>> docs = new ArrayList<>();
        for (String np : nodePaths) {
            progress.report("preparing Meilisearch docs", filesDone, nodePaths.size(), "files");
            filesDone++;
            progress.tick(String.format("%d/%d file(s) prepared, %d doc(s) submitted",
                filesDone, nodePaths.size(), pushed));
            // One short read unit per file; the file read and the push happen outside the gate.
            List<Chunks.ReindexRow> rows = Database.read(() -> chunks.listForReindexByPath(np));
            if (rows.isEmpty()) continue;
            Chunks.ReindexRow first = rows.get(0);
            byte[] fileBytes;
            try {
                String rel = first.nodePath().substring(first.source().length() + 1);
                fileBytes = TextFileReader.readUtf8(Path.of(first.projectPath()).resolve(rel));
            } catch (IOException ex) {
                console.printWarning("cannot read " + np + " for Meili push: " + ex.getMessage());
                continue;
            }
            for (Chunks.ReindexRow row : rows) {
                docs.add(ReindexCommand.buildDocument(row, sliceChunk(fileBytes, row)));
            }
            if (docs.size() >= batchSize) {
                pushed += enqueue(meili, index, batchSize, docs, tasks, docsPerTask);
                docs = new ArrayList<>();
            }
        }
        if (!docs.isEmpty()) {
            pushed += enqueue(meili, index, batchSize, docs, tasks, docsPerTask);
        }
        return pushed;
    }

    /** Submits one group of documents, recording its task and how many documents it carries. */
    private static int enqueue(MeiliClient meili, String index, int batchSize,
                               List<Map<String, Object>> docs, List<Long> tasks,
                               Map<Long, Integer> docsPerTask)
            throws IOException, InterruptedException {
        long task = meili.addOrUpdateDocuments(index, docs, batchSize);
        tasks.add(task);
        docsPerTask.merge(task, docs.size(), Integer::sum);
        return docs.size();
    }

    /** Decodes bytes [start_byte, end_byte) of an already-read file, clamped to its length. */
    private static String sliceChunk(byte[] fileBytes, Chunks.ReindexRow row) {
        int from = (int) Math.min(row.startByte(), fileBytes.length);
        int to   = (int) Math.min(row.endByte(), fileBytes.length);
        return new String(fileBytes, from, Math.max(to - from, 0), StandardCharsets.UTF_8);
    }

}
