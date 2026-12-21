// @file_purpose Orchestrates one source's refresh: resolve limits and root, scan disk, reconcile, sync Meilisearch, print summary
// @keywords refresh source orchestrator scan reconcile prune meilisearch scoped folder TreeSitter ElementIndexer elementFailures

package lynxindex.refresh;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import lynxindex.*;

/**
 * The engine behind {@code refresh}, {@code refresh_all}, {@code add_source} and auto-refresh;
 * {@code RefreshCommand.refreshOneSource} delegates here.
 */
public final class SourceRefresher {

    private SourceRefresher() {}

    /**
     * The parameters of one {@link #refresh} run. {@code dirStr} null/empty reads the directory
     * from the database; {@code maxFileKb} null reuses the source's last limit; {@code listener}
     * is nullable. See {@link #refresh} for {@code folder}, {@code checkpoint} and {@code verbose}.
     */
    public record Request(LynxIndexCLI cli, String sourceName, String dirStr, Integer maxFileKb,
                          MeiliGate meiliGate, String folder, Runnable checkpoint, boolean verbose,
                          ProgressListener listener) {
        /** True for a run narrowed to a subfolder of the source root. */
        boolean scoped() {
            return folder != null && !folder.isEmpty();
        }
    }

    /** A source that cannot be refreshed (unknown, root missing): printed as an error, returned as a failure. */
    private static final class SourceProblem extends Exception {
        SourceProblem(String message) {
            super(message);
        }
    }

    /** The Meilisearch sync outcome: the note for the summary line and whether Meilisearch was up. */
    private record MeiliOutcome(String note, boolean up) {}

    /**
     * Full form: the entire body of {@code refresh}/{@code refresh_all}, and — via {@code folder}
     * and {@code checkpoint} — of the scoped, gate-aware background auto-refresh (#1590/#1595).
     * {@code folder} null/empty means the whole source root: same walk root, same
     * {@code Nodes.listFilesByProject} indexed-files load, same end-of-run drift repair as
     * before this ticket. A non-null/non-empty {@code folder} narrows all three to that
     * subfolder and skips the whole-source drift repair (ticket #1593).
     * {@code checkpoint} is called after every gated unit of DB work (one file's reconcile
     * transaction, one pruned node, one lookup) — see {@link BackgroundTaskRunner#withGate};
     * foreground callers pass a no-op. Every DB access is its own short unit (ticket 1975): a
     * read unit on the shared read side or a write chunk on the exclusive write side, with the
     * disk walk, file reads, git and Meilisearch calls outside the gate — so MCP reads are
     * served between any two units, whether the refresh runs in the background or was typed
     * at the prompt.
     * {@code verbose} false (background auto-refresh) prints only warnings and errors — no
     * stage/progress lines and no summary; the explicit refresh commands pass true.
     * {@code listener} (nullable) receives structured progress, independent of {@code verbose}.
     */
    public static RefreshResult refresh(Request req) {
        LynxIndexCLI cli = req.cli();
        String sourceName = req.sourceName();
        ConsoleOutput console = req.verbose() ? cli.getConsole() : cli.getConsole().quiet();
        // Ticket 2382: without the native Tree-sitter libraries element indexing is off (one log line); refresh goes on.
        final boolean elementsOn = lynxindex.parsing.TreeSitter.checkAvailableOnce();
        // Ticket 1973: the request's cancel token (CancelToken.NONE for background and shielded
        // callers). It is polled only between units, so a cancelled run leaves every file fully
        // old or fully new, and the changed files' delta still reaches Meilisearch.
        final CancelToken cancel = CancelToken.current();
        final String notStarted = "stopped before '" + sourceName + "' was scanned; no file was changed";
        try {
            long maxSizeBytes = resolveMaxSizeBytes(req);

            cancel.throwIfCancelled(notStarted);
            Path rootDir = resolveRootDir(req, console);

            // Scoped run: the walk is narrowed to <projects.path>/<folder>, but node paths stay
            // relative to the project root (rootDir) so they still match the "<source>/<rel>"
            // scheme the whole index uses — see walkRoot/scanRoot in refreshRoot.
            Path scanRoot = req.scoped() ? rootDir.resolve(req.folder()) : rootDir;
            if (req.scoped() && !Files.isDirectory(scanRoot)) {
                // Do NOT walk (an empty tree) or touch the index: a missing scoped folder must
                // prune nothing. Whole-root "projects.path itself is missing" is handled above,
                // unchanged.
                String msg = "Folder not found under source '" + sourceName + "': " + req.folder();
                console.printWarning(msg);
                return new RefreshResult(sourceName, true, null, 0, 0, 0, 0, 0, 0, true);
            }
            return refreshRoot(req, console, elementsOn, notStarted, rootDir, scanRoot, maxSizeBytes);
        } catch (SourceProblem e) {
            console.printError(e.getMessage());
            return RefreshResult.failure(sourceName, e.getMessage());
        } catch (IOException e) {
            console.printError("I/O error: " + e.getMessage());
            return RefreshResult.failure(sourceName, "I/O error: " + e.getMessage());
        } catch (SQLException e) {
            console.printError("Database error: " + e.getMessage());
            return RefreshResult.failure(sourceName, "Database error: " + e.getMessage());
        }
    }

    /** The size limit in bytes: the given --max_file_kb, else the source's last one, else the default. */
    private static long resolveMaxSizeBytes(Request req) throws SQLException {
        // No --max_file_kb: reuse the limit the source was last indexed with. Falling back to the
        // 512 KB default instead would prune every larger file a source indexed with e.g.
        // --max_file_kb 1024 holds — on each plain refresh, refresh_all and auto-refresh tick.
        Integer effectiveKb = req.maxFileKb();
        if (effectiveKb == null) {
            effectiveKb = RefreshDb.gatedRead(req.checkpoint(),
                () -> new Projects(Database.getConnection()).findMaxFileKb(req.sourceName()));
        }
        return (effectiveKb != null && effectiveKb > 0)
            ? effectiveKb * 1024L
            : (effectiveKb != null && effectiveKb == 0 ? 0L : CorpusFilter.DEFAULT_MAX_FILE_SIZE_BYTES);
    }

    /** The source root: from the request or from the database; it must be an existing directory. */
    private static Path resolveRootDir(Request req, ConsoleOutput console) throws SourceProblem, SQLException {
        String sourceName = req.sourceName();
        Path rootDir;
        if (req.dirStr() != null && !req.dirStr().isEmpty()) {
            rootDir = Path.of(req.dirStr());
        } else {
            // Read directory from database for this source
            Projects lookupProjects = new Projects(Database.getConnection());
            Projects.Entry existingProject =
                RefreshDb.gatedRead(req.checkpoint(), () -> lookupProjects.findByName(sourceName));
            if (existingProject == null) {
                throw new SourceProblem("Source '" + sourceName
                    + "' not found in database; pass --dir to index it for the first time");
            }
            rootDir = Path.of(existingProject.path());
            console.printInfo("Using directory from database: " + rootDir);
        }
        if (!Files.isDirectory(rootDir)) {
            throw new SourceProblem("Not a directory: " + rootDir);
        }
        return rootDir;
    }

    /** Prepare, scan, reconcile, sync Meilisearch and report for a source whose roots are resolved. */
    private static RefreshResult refreshRoot(Request req, ConsoleOutput console, boolean elementsOn,
                                             String notStarted, Path rootDir, Path scanRoot,
                                             long maxSizeBytes) throws IOException, SQLException {
        LynxIndexCLI cli = req.cli();
        String sourceName = req.sourceName();
        Runnable checkpoint = req.checkpoint();
        final CancelToken cancel = CancelToken.current();
        Connection conn = Database.getConnection();
        Nodes nodes = new Nodes(conn);
        Chunks chunks = new Chunks(conn);
        NodesFts nodesFts = new NodesFts(conn);
        Projects projects = new Projects(conn);
        // walkRoot = the project root: every node path is computed relative to THIS, whole-source
        // or scoped, so a scoped run's node paths stay "<source>/<folder>/..." not "<source>/...".
        final Path walkRoot = rootDir;
        final RefreshProgress progress = new RefreshProgress(console, req.listener());

        Projects.Entry proj = ensureProject(req, nodes, projects, walkRoot);
        Map<String, Nodes.Entry> indexedFiles = loadIndexedFiles(req, nodes, proj);
        cancel.throwIfCancelled(notStarted);

        progress.stage("Scanning " + scanRoot);
        DiskScanner.ScanResult scan = DiskScanner.scan(walkRoot, scanRoot, sourceName, maxSizeBytes,
            indexedFiles, progress, console);
        Map<String, DiskScanner.DiskFile> diskFiles = scan.diskFiles();

        Reconciler rec;
        try (GrepIndexMaintainer grepIndex = beginGrepIndex(req, console, proj, indexedFiles)) {
            rec = reconcile(cli, nodes, chunks, nodesFts, proj, console, progress, checkpoint,
                elementsOn, scan, indexedFiles, grepIndex);
            syncGrepIndex(req, console, progress, proj, grepIndex, rec);
        }

        MeiliOutcome meili = syncMeili(req, console, progress, chunks, rec, diskFiles.size());

        if (rec.cancelled) {
            throw new CancelledException(String.format(
                "'%s' stopped after %d of %d file(s) (added=%d updated=%d meta_only=%d removed=%d"
                + " unchanged=%d); every file is fully old or fully new%s - the next 'refresh"
                + " --source %s' finishes the rest",
                sourceName, rec.processedFiles, diskFiles.size(), rec.added, rec.updated, rec.metadataOnly,
                rec.removed, rec.unchanged, meili.up() ? " and its changes are queued in Meilisearch" : "",
                sourceName));
        }
        return reportSummary(console, sourceName, rec, scan, meili.note());
    }

    /** Ensure the project with this root dir as its path (one short write chunk) and record its git revision. */
    private static Projects.Entry ensureProject(Request req, Nodes nodes, Projects projects, Path walkRoot)
            throws IOException, SQLException {
        // Capture git HEAD SHA for provenance; append -dirty if working tree is unclean.
        // Runs git (process IO), so it happens before the write chunk, not inside it.
        String revision = GitRevision.resolveGitRevision(walkRoot);
        Integer maxFileKbVal = req.maxFileKb();
        return RefreshDb.gatedWrite(req.checkpoint(), () -> {
            Projects.Entry p = projects.ensureWithRootNode(req.sourceName(), walkRoot.toString(), nodes);
            projects.updateSourceRevision(p.id(), revision);
            if (maxFileKbVal != null) projects.setMaxFileKb(p.id(), maxFileKbVal);
            return p;
        });
    }

    /**
     * Loaded before the walk so the walk can recognise unchanged files (see visitFile).
     * Load indexed file nodes of this source once, instead of one point query per file
     * on disk. The prune pass needs the same list anyway. A scoped run loads only
     * nodes under the folder prefix, at the SQL level (ticket #1592's
     * listFilesByProjectUnderPrefix) — never the whole source loaded then filtered in
     * Java — so a tick over a small subfolder of a large source stays O(subfolder).
     */
    private static Map<String, Nodes.Entry> loadIndexedFiles(Request req, Nodes nodes, Projects.Entry proj)
            throws SQLException {
        Map<String, Nodes.Entry> indexedFiles = new HashMap<>();
        List<Nodes.Entry> indexedFileList = RefreshDb.gatedRead(req.checkpoint(), () -> req.scoped()
            ? nodes.listFilesByProjectUnderPrefix(proj.id(), req.sourceName() + "/" + req.folder() + "/")
            : nodes.listFilesByProject(proj.id()));
        for (Nodes.Entry node : indexedFileList) {
            indexedFiles.put(node.path(), node);
        }
        return indexedFiles;
    }

    /** Reconcile the scan against the index: crash markers, files, skipped files, prune, element backfill. */
    private static Reconciler reconcile(LynxIndexCLI cli, Nodes nodes, Chunks chunks, NodesFts nodesFts,
                                        Projects.Entry proj, ConsoleOutput console, RefreshProgress progress,
                                        Runnable checkpoint, boolean elementsOn, DiskScanner.ScanResult scan,
                                        Map<String, Nodes.Entry> indexedFiles, GrepIndexMaintainer grepIndex) throws SQLException {
        Map<String, DiskScanner.DiskFile> diskFiles = scan.diskFiles();
        lynxindex.parsing.ElementIndexer elementIndexer = elementsOn
            ? lynxindex.parsing.ElementIndexer.fromConfig(cli.getConfig(), checkpoint) : null; // #2452: parse worker per refresh
        Reconciler rec = new Reconciler(nodes, chunks, nodesFts, proj, console, progress, checkpoint, elementIndexer);
        rec.setGrepIndex(grepIndex);
        rec.setParallel(Reconciler.effectiveParallel(cli.getConfig(), Runtime.getRuntime().availableProcessors()));
        try {
            rec.convertCrashMarkers(); // #2451: before the per-file hook and the backfill
            rec.reconcile(diskFiles, indexedFiles);
            if (!rec.cancelled) rec.reconcileSkipped(scan.skippedFiles(), indexedFiles); // #2720
            if (!rec.cancelled) rec.prune(diskFiles, scan.skippedFiles(), indexedFiles);
            if (!rec.cancelled) rec.backfillElements(diskFiles, indexedFiles); // #2402, after prune
        } finally {
            if (elementIndexer != null) elementIndexer.close(); // ends the parse worker process
        }
        return rec;
    }

    /**
     * Starts the grep index side of the run (ticket 3023); null when the database is not a file or the index could not be opened
     * (a warning is printed: the index is a derived sidecar, the refresh goes on and grep scans what is pending).
     */
    private static GrepIndexMaintainer beginGrepIndex(Request req, ConsoleOutput console, Projects.Entry proj,
                                                      Map<String, Nodes.Entry> indexedFiles) {
        try {
            return GrepIndexMaintainer.begin(proj, req.checkpoint(), Database.writeChunkRows(req.cli().getConfig()),
                req.scoped(), indexedFiles.isEmpty() && !req.scoped());
        } catch (IOException | RuntimeException e) {
            console.printWarning("Grep index of '" + req.sourceName() + "' not maintained in this run: " + e.getMessage());
            return null;
        }
    }

    /**
     * Flushes the delta of this run into the grep index and clears its pending rows; a source that has no usable index gets a full
     * build when the run covered the whole source (the first refresh after the schema upgrade, or after a corrupt index). Background
     * runs (auto-refresh) also merge segments when the policy asks. Failures only warn: the pending rows keep grep exact.
     */
    private static void syncGrepIndex(Request req, ConsoleOutput console, RefreshProgress progress, Projects.Entry proj,
                                      GrepIndexMaintainer grepIndex, Reconciler rec) {
        if (grepIndex == null) return;
        try {
            if (grepIndex.needsBuild()) {
                if (req.scoped() || rec.cancelled) return;
                progress.stage("Building the grep index of '" + req.sourceName() + "'");
                GrepIndexAdmin.BuildResult b = GrepIndexAdmin.build(proj, req.checkpoint(),
                    Database.writeChunkRows(req.cli().getConfig()), null);
                console.printInfo(String.format("Grep index of '%s' built: %d file(s), %d KB, %.1f s", req.sourceName(),
                    b.files(), b.bytes() / 1024, b.millis() / 1000.0));
                GrepIndexWarmup.request(req.cli().getConfig(), GrepIndexMaintainer.dirFor(proj.id()));
                return;
            }
            GrepIndexMaintainer.SyncResult r = grepIndex.sync(!req.verbose());
            if (r.error() != null) console.printWarning("Grep index of '" + req.sourceName() + "' not updated: " + r.error());
            else if (r.docsWritten() > 0 || r.merged()) GrepIndexWarmup.request(req.cli().getConfig(), GrepIndexMaintainer.dirFor(proj.id()));
        } catch (IOException | SQLException e) {
            console.printWarning("Grep index of '" + req.sourceName() + "' not updated: " + e.getMessage());
        }
    }

    /** Sync the reconciled delta to Meilisearch (best-effort) and return the summary note. */
    private static MeiliOutcome syncMeili(Request req, ConsoleOutput console, RefreshProgress progress,
                                          Chunks chunks, Reconciler rec, int diskFileCount) {
        String sourceName = req.sourceName();
        LynxIndexConfiguration config = req.cli().getConfig();
        List<String> changedNodePaths = rec.changedNodePaths;
        List<String> removedNodePaths = rec.removedNodePaths;
        List<Long> orphanChunkIds = rec.orphanChunkIds;

        // One probe (GET /version) answers both "up?" and "authenticated?". It runs even
        // when the walk found nothing to do, because the case this command must be able to
        // repair is precisely "SQLite is current, Meilisearch is not" — a sync that failed
        // or never ran leaves every later refresh reporting 'unchanged' while search stays
        // stale, which used to require a manual 'reindex'.
        MeiliClient meili = MeiliClient.fromConfig(config);
        boolean meiliOk = req.meiliGate().isUp(meili);
        boolean hasMeiliWork = !changedNodePaths.isEmpty() || !removedNodePaths.isEmpty() || !orphanChunkIds.isEmpty();

        // Sync Meilisearch (best-effort) before the summary: the summary line is the last
        // thing a run prints, so "Refresh complete" is never followed by more work.
        String meiliNote = "";
        if (meiliOk) {
            String legacyNotice = LegacyIndexNotice.check(meili, config.meili_index_name);
            if (legacyNotice != null) console.printWarning(legacyNotice);
            try {
                meiliNote = RefreshMeiliSync.syncMeili(console, progress, config, meili, chunks, sourceName,
                                      changedNodePaths, removedNodePaths, orphanChunkIds, req.scoped());
            } catch (CancelledException waitCancelled) {
                // Cancelled while waiting for Meilisearch to confirm the (fully enqueued)
                // delta: nothing is left half-done, report the stop below.
                if (!rec.cancelled) {
                    throw new CancelledException(String.format(
                        "'%s' stopped after all %d file(s) were reconciled (added=%d updated=%d"
                        + " removed=%d); %s", sourceName, diskFileCount, rec.added, rec.updated,
                        rec.removed, waitCancelled.getMessage()));
                }
            }
        } else if (hasMeiliWork) {
            // Only warn when there was something to sync and Meili could not take it;
            // with nothing to sync the index is already consistent, so the old
            // unconditional warning was noise on every no-op refresh.
            meiliNote = "  [Meilisearch unavailable — the next refresh will detect and repair the drift]";
        }
        return new MeiliOutcome(meiliNote, meiliOk);
    }

    /** Print the summary line (SQLite is the source of truth) and build the result. */
    private static RefreshResult reportSummary(ConsoleOutput console, String sourceName, Reconciler rec,
                                               DiskScanner.ScanResult scan, String meiliNote) {
        int skippedBinary = scan.skippedBinary();
        int skippedLarge = scan.skippedLarge();
        int skippedVcsDirs = scan.skippedVcsDirs();
        int added = rec.added, updated = rec.updated, metadataOnly = rec.metadataOnly;
        int removed = rec.removed, unchanged = rec.unchanged;
        int elementFailures = rec.elementFailures, errorStateFailures = rec.errorStateFailures;
        int elementFiles = rec.elementFilesParsed, elementsWritten = rec.elementsWritten;

        int totalSkipped = skippedBinary + skippedLarge;
        int scanned = scan.diskFiles().size() + totalSkipped;
        String skipDetail = (totalSkipped > 0)
            ? String.format("  skipped=%d (binary=%d large=%d vcs_dirs=%d)",
                totalSkipped, skippedBinary, skippedLarge, skippedVcsDirs)
            : (skippedVcsDirs > 0 ? String.format("  vcs_dirs=%d", skippedVcsDirs) : "");
        console.println(String.format(
            "Refresh complete — source=%s  scanned=%d  added=%d  updated=%d  meta_only=%d  removed=%d  unchanged=%d%s%s",
            sourceName, scanned, added, updated, metadataOnly, removed, unchanged,
            skipDetail, meiliNote)
            + (elementFiles > 0 ? "  element_files=" + elementFiles + "  elements=" + elementsWritten : "")
            + (elementFailures > 0 ? "  element_failures=" + elementFailures : "")
            + (errorStateFailures > 0 ? "  error_state_failures=" + errorStateFailures : ""));

        return new RefreshResult(sourceName, true, null, scanned, added, updated, metadataOnly, removed, unchanged, false, elementFailures, elementFiles, elementsWritten, errorStateFailures);
    }
}
