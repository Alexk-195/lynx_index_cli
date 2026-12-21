// @file_purpose Reconciles scanned disk files against the SQLite index (add/update/metadata-only) and prunes gone files
// @keywords reconcile grepIndex backfillElements elementBackfillReads elementBackfillDeleted elementIndexCalls elementFailures elementFilesParsed elementsWritten elementCounts orphanChunkIds CRC32

package lynxindex.refresh;

import java.io.IOException;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.CRC32;

import lynxindex.CancelToken;
import lynxindex.Chunker;
import lynxindex.OrderedParallelScan;
import lynxindex.Chunks;
import lynxindex.ConsoleOutput;
import lynxindex.Nodes;
import lynxindex.NodesFts;
import lynxindex.Projects;
import lynxindex.TextFileReader;
import lynxindex.Database;
import lynxindex.GrepIndexMaintainer;
import lynxindex.Log;
import lynxindex.parsing.ElementIndexer;
import lynxindex.parsing.ParserRegistry;
import lynxindex.Elements;
import lynxindex.Parsers;
import lynxindex.SourceConfig;
import java.util.logging.Logger;

/**
 * One refresh run's reconcile + prune pass. Holds the per-run counters and the lists of
 * changed/removed node paths and orphaned chunk ids that the Meilisearch sync consumes afterwards.
 */
public final class Reconciler {
    private static final Logger LOG = Log.get("refresh");
    public int added, updated, metadataOnly, removed, unchanged;
    public final List<String> changedNodePaths = new ArrayList<>();
    public final List<String> removedNodePaths = new ArrayList<>();
    /**
     * Chunk rows dropped because a file now needs fewer chunks. Their ids are the only
     * Meili documents a content update orphans — the rest are overwritten in place.
     */
    public final List<Long> orphanChunkIds = new ArrayList<>();
    /**
     * True when {@link #reconcile} or {@link #prune} stopped early because the request was
     * cancelled (ticket 1973). It stops only between two files, so every file is fully old or
     * fully new, and the lists above hold exactly the work that was committed.
     */
    public boolean cancelled;
    /** Files {@link #reconcile} looked at (all of them unless {@link #cancelled}). */
    public int processedFiles;
    /**
     * Element indexing (ticket 2401): number of {@link ElementIndexer#indexFile} calls made by this
     * run (test seam: a metadata-only change must not raise it) and the number that failed.
     */
    public int elementIndexCalls, elementFailures;
    /** Ticket 3230: files whose error state could not be recorded (the transaction failed); logged and counted, never swallowed. */
    public int errorStateFailures;
    /** Files not parsed because the parse worker crash storm guard stopped element indexing (#2452); retried by the next refresh. */
    public int elementSkipped;
    /** Ticket 2403: files whose elements were written successfully, and the element rows written. */
    public int elementFilesParsed, elementsWritten;
    /**
     * Element backfill (ticket 2402): files read from disk by {@link #backfillElements} (test seam:
     * a refresh with nothing to do must leave it 0) and stale element rows deleted without a read.
     */
    public int elementBackfillReads, elementBackfillDeleted;
    /** Node ids whose elements the per-file hook already brought up to date in this run. */
    private final java.util.Set<Long> elementHandled = new java.util.HashSet<>();

    private final Nodes nodes;
    private final Chunks chunks;
    private final NodesFts nodesFts;
    private final Chunker chunker = new Chunker();
    private final Projects.Entry proj;
    private final ConsoleOutput console;
    private final RefreshProgress progress;
    private final Runnable checkpoint;
    private final CancelToken cancel = CancelToken.current();
    /** Null when element indexing is off for this run (no Tree-sitter libraries). */
    private final ElementIndexer elementIndexer;
    /** Null when the grep index is not maintained in this run (ticket 3023); fed with the bytes of every added or changed file. */
    private GrepIndexMaintainer grepIndex;

    public Reconciler(Nodes nodes, Chunks chunks, NodesFts nodesFts, Projects.Entry proj,
                      ConsoleOutput console, RefreshProgress progress, Runnable checkpoint) {
        this(nodes, chunks, nodesFts, proj, console, progress, checkpoint, null);
    }

    /** {@code elementIndexer} null switches element indexing off for the whole run. */
    public Reconciler(Nodes nodes, Chunks chunks, NodesFts nodesFts, Projects.Entry proj,
                      ConsoleOutput console, RefreshProgress progress, Runnable checkpoint,
                      ElementIndexer elementIndexer) {
        this.elementIndexer = elementIndexer;
        this.nodes = nodes;
        this.chunks = chunks;
        this.nodesFts = nodesFts;
        this.proj = proj;
        this.console = console;
        this.progress = progress;
        this.checkpoint = checkpoint;
    }

    /** Hands every added or changed file's raw bytes to the grep index writer of this run (ticket 3023); null switches it off. */
    public void setGrepIndex(GrepIndexMaintainer grepIndex) {
        this.grepIndex = grepIndex;
    }

    /**
     * Crash marker conversion (ticket 2451). Call it once at the start of a refresh, before
     * {@link #reconcile} and {@link #backfillElements}. Every file of this source whose
     * {@code parsed_files.error} is still {@link ElementIndexer#IN_PROGRESS} was being parsed when a
     * process died (a native crash kills the JVM, so nothing else could clear it): its error becomes
     * {@link ElementIndexer#CRASHED} and its stale elements are dropped. The marker's parser id is kept,
     * which is the current one unless the parser version moved on since, in which case the backfill
     * parses the file again (a version bump is the legitimate fix). With the same id the 2402 rule
     * (equal id means no retry, even with error set) skips the file; a changed file takes the normal
     * changed path. Files this process is parsing right now ({@link ElementIndexer#isInFlight}) are
     * skipped. Returns the number converted. One short gated transaction; no-op when element indexing is off.
     */
    public int convertCrashMarkers() throws SQLException {
        if (elementIndexer == null) return 0;
        final long projectId = proj.id();
        List<Long> marked = RefreshDb.gatedRead(checkpoint,
            () -> new Elements(Database.getConnection()).findMarked(projectId, ElementIndexer.IN_PROGRESS));
        if (marked.isEmpty()) return 0;
        int[] converted = {0};
        RefreshDb.gatedTransaction(checkpoint, () -> {
            Elements el = new Elements(Database.getConnection());
            for (long id : marked) {
                if (ElementIndexer.isInFlight(id)) continue;
                Elements.ParsedFile pf = el.findParsed(id);
                if (pf == null || !ElementIndexer.IN_PROGRESS.equals(pf.error())) continue;
                el.deleteForFile(id);
                el.upsertParsed(id, pf.parserId(), ElementIndexer.CRASHED);
                converted[0]++;
            }
        });
        if (converted[0] > 0) {
            LOG.warning("Element parsing: " + converted[0] + " file(s) of '" + proj.name()
                + "' were being parsed when an earlier run died; recorded as failed, not retried until changed");
        }
        return converted[0];
    }

    /** Marks an unreadable file as error in the index; a failing transaction is logged and counted in {@link #errorStateFailures}. */
    public void recordErrorState(Path filePath, String nodePath, long fileSize, long mtime, Map<String, Long> dirCache) {
        final String fileName = filePath.getFileName().toString();
        try {
            RefreshDb.gatedTransaction(checkpoint, () -> {
                long parentId = RefreshDb.ensureDirChain(nodes, proj.id(), proj.rootNodeId(), nodePath, dirCache);
                Nodes.UpsertResult res = nodes.addOrUpdate(
                    proj.id(), parentId, Nodes.TYPE_FILE, nodePath, fileSize, mtime);
                nodes.setState(res.entry().id(), Nodes.STATE_ERROR);
                nodesFts.upsert(res.entry().id(), fileName, nodePath);
            });
        } catch (Exception e) {
            errorStateFailures++;
            LOG.log(java.util.logging.Level.WARNING, "Could not record error state for " + filePath + ": " + e, e);
        }
    }

    /**
     * Number of worker threads that read, hash, chunk and pre-extract the next files while the
     * calling thread commits the previous ones in disk order. 0 or 1 = the original serial loop.
     * The setting is the config key {@code refresh_parallel} (see {@link #effectiveParallel}); this system property
     * overrides it as is (developer override, also for tests).
     */
    public static final String PARALLEL_PROPERTY = "lynx.refresh.parallel";

    /** Fewer cores than this: the refresh stays serial whatever {@code refresh_parallel} says (the Meilisearch indexing needs them). */
    public static final int MIN_CORES_FOR_PARALLEL = 4;

    private int parallel;

    /** Sets the thread count from the configuration ({@link #effectiveParallel}); the system property still wins. */
    public void setParallel(int threads) { this.parallel = threads; }

    /** The configured {@code refresh_parallel}, or 0 (serial) on a machine with fewer than {@link #MIN_CORES_FOR_PARALLEL} cores. */
    public static int effectiveParallel(lynxindex.LynxIndexConfiguration config, int cores) {
        return cores < MIN_CORES_FOR_PARALLEL ? 0 : config.get_refresh_parallel();
    }

    /** Everything about one file that needs no database: filled by a worker thread (ahead) or inline (serial). */
    private record Prefetch(boolean unchanged, IOException readError, byte[] rawBytes, String content, long crc,
                            List<Chunker.Chunk> pieces, ElementIndexer.Pre pre) {}

    /** Steps 2-5 of the per-file flow plus (ahead only) chunking and the element parse; never touches the database. */
    private Prefetch prefetch(String nodePath, DiskScanner.DiskFile df, Map<String, Nodes.Entry> indexedFiles,
                              boolean ahead, String hLanguage) {
        long fileSize = df.size();
        long mtime = df.mtime();
        // mtime pre-filter: skip if size AND mtime match the stored node (no file read)
        Nodes.Entry existing = indexedFiles.get(nodePath);
        if (existing != null && existing.stateId() != Nodes.STATE_SKIPPED // a skipped node is re-examined (#2720)
                && Long.valueOf(fileSize).equals(existing.sizeBytes())
                && Long.valueOf(mtime).equals(existing.mtime())) {
            return new Prefetch(true, null, null, null, 0, null, null);
        }
        byte[] rawBytes;
        String content;
        try {
            rawBytes = TextFileReader.readBytes(df.path());
            content  = TextFileReader.decode(rawBytes);
        } catch (IOException ex) {
            return new Prefetch(false, ex, null, null, 0, null, null);
        }
        CRC32 crc32 = new CRC32();
        crc32.update(rawBytes);
        long crcValue = crc32.getValue();
        List<Chunker.Chunk> pieces = null;
        ElementIndexer.Pre pre = null;
        if (ahead) {
            boolean contentChanged = existing == null
                || existing.hash() == null
                || !Long.valueOf(fileSize).equals(existing.sizeBytes())
                || existing.hash() != crcValue;
            if (contentChanged) {
                pieces = chunker.chunk(content);
                if (elementIndexer != null) {
                    pre = elementIndexer.preExtract(nodePath, TextFileReader.toUtf8(rawBytes), hLanguage);
                }
            }
        }
        return new Prefetch(false, null, rawBytes, content, crcValue, pieces, pre);
    }

    /** Carries a SQLException out of the consumer of {@link OrderedParallelScan}. */
    private static final class SqlWrap extends RuntimeException {
        private static final long serialVersionUID = 1L;
        SqlWrap(SQLException e) { super(e); }
    }

    /** Reconcile disk files against the index. */
    public void reconcile(Map<String, DiskScanner.DiskFile> diskFiles,
                          Map<String, Nodes.Entry> indexedFiles) throws SQLException {
        progress.stage(String.format("Reconciling %d file(s) against %d indexed file(s)",
            diskFiles.size(), indexedFiles.size()));
        final Map<String, Long> dirCache = new HashMap<>(); // path → node id, reused across files
        final int threads = Integer.getInteger(PARALLEL_PROPERTY, parallel);
        final int total = diskFiles.size();
        if (threads <= 1) {
            int processed = 0;
            for (Map.Entry<String, DiskScanner.DiskFile> e : diskFiles.entrySet()) {
                // Cancellation point (#1973): between two files, i.e. after the previous file's
                // write chunk committed.
                if (cancel.isCancelled()) {
                    cancelled = true;
                    break;
                }
                progress.report("reconciling", processed, total, "files");
                processed++;
                processedFiles = processed;
                processFile(e.getKey(), e.getValue(), indexedFiles,
                    prefetch(e.getKey(), e.getValue(), indexedFiles, false, null), dirCache, processed, total);
            }
            return;
        }
        // Parallel: workers prefetch in a sliding window, this thread commits strictly in disk order (one writer, same gate rules).
        final String hLanguage = elementIndexer == null ? null
            : RefreshDb.gatedRead(checkpoint, () -> new SourceConfig(Database.getConnection()).getHLanguage(proj.id()));
        if (elementIndexer != null) elementIndexer.enableParallel(threads);
        final int[] processed = {0};
        try {
            OrderedParallelScan.run(diskFiles.entrySet().iterator(), threads, "reconcile-prefetch",
                (Map.Entry<String, DiskScanner.DiskFile> e) -> {
                    try {
                        return Map.entry(e.getKey(), new Object[] {e.getValue(),
                            prefetch(e.getKey(), e.getValue(), indexedFiles, true, hLanguage)});
                    } catch (RuntimeException | Error ex) {
                        // a worker failure must not drop the file: redo it inline on the committing thread
                        return Map.entry(e.getKey(), new Object[] {e.getValue(), null});
                    }
                },
                r -> {
                    if (cancel.isCancelled()) { cancelled = true; return false; }
                    String nodePath = r.getKey();
                    DiskScanner.DiskFile df = (DiskScanner.DiskFile) r.getValue()[0];
                    Prefetch pf = (Prefetch) r.getValue()[1];
                    if (pf == null) pf = prefetch(nodePath, df, indexedFiles, false, null);
                    try {
                        progress.report("reconciling", processed[0], total, "files");
                        processed[0]++;
                        processedFiles = processed[0];
                        processFile(nodePath, df, indexedFiles, pf, dirCache, processed[0], total);
                    } catch (SQLException ex) {
                        throw new SqlWrap(ex);
                    }
                    return true;
                });
        } catch (SqlWrap w) {
            throw (SQLException) w.getCause();
        } catch (lynxindex.CancelledException ce) {
            if (!cancel.isCancelled()) throw ce;
            cancelled = true;
        }
    }

    /** The database half of one file: commit node, hash and chunks, then grep index and elements. Calling thread only. */
    private void processFile(String nodePath, DiskScanner.DiskFile df, Map<String, Nodes.Entry> indexedFiles,
                             Prefetch pf, Map<String, Long> dirCache, int processed, int total) throws SQLException {
        Path filePath = df.path();
        long fileSize = df.size();
        long mtime = df.mtime();
        Nodes.Entry existing = indexedFiles.get(nodePath);
        if (pf.unchanged()) {
            unchanged++;
            return;
        }
        if (pf.readError() != null) {
            console.printError("Cannot read " + filePath + ": " + pf.readError().getMessage());
            // Record error state so this file is visible in status --details counts
            recordErrorState(filePath, nodePath, fileSize, mtime, dirCache);
            return;
        }
        final byte[] rawBytes = pf.rawBytes();
        final String content = pf.content();
        final long crcValue = pf.crc();

        // Content-change decision — (size, crc) as identity
        // NULL stored hash → treat as unknown → re-chunk (safe default)
        boolean isNew = (existing == null);
        boolean contentChanged = isNew
            || existing.hash() == null
            || !Long.valueOf(fileSize).equals(existing.sizeBytes())
            || existing.hash() != crcValue;

        String filename = filePath.getFileName().toString();

        // statusHolder: 0=unchanged, 1=added, 2=content-updated, 3=metadata-only
        final int[] statusHolder = {0};
        final long[] nodeIdHolder = {-1};
        RefreshDb.gatedTransaction(checkpoint, () -> {
            long parentId = RefreshDb.ensureDirChain(nodes, proj.id(), proj.rootNodeId(), nodePath, dirCache);

            if (!contentChanged) {
                // Metadata-only: cheap UPDATE parent_id + mtime, no re-chunk
                nodes.updateMetadataOnly(existing.id(), parentId, mtime);
                statusHolder[0] = 3;
                return;
            }

            // New file or content changed: upsert node, store hash, re-chunk
            Nodes.UpsertResult result = nodes.addOrUpdate(
                proj.id(), parentId, Nodes.TYPE_FILE, nodePath, fileSize, mtime);
            long nodeId = result.entry().id();
            nodeIdHolder[0] = nodeId;
            nodes.setHash(nodeId, crcValue);

            statusHolder[0] = (result.status() == Nodes.UpsertStatus.INSERTED) ? 1 : 2;

            // Maintain nodes_fts
            nodesFts.upsert(nodeId, filename, nodePath);

            // Re-chunk in place: existing chunk rows keep their ids, so the matching
            // Meili documents are overwritten by the push below rather than having to
            // be deleted first. Only rows the new chunking no longer needs are dropped.
            List<Chunker.Chunk> pieces = pf.pieces();
            if (pieces == null) {
                pieces = chunker.chunk(content);
            }
            Chunks.ReplaceResult replaced = chunks.replaceForNode(nodeId, pieces);
            orphanChunkIds.addAll(replaced.droppedIds());

            // Mark indexed: boundary is SQLite chunks written (Meili is rebuildable)
            nodes.setState(nodeId, Nodes.STATE_INDEXED);
        });

        switch (statusHolder[0]) {
            case 1 -> { added++; changedNodePaths.add(nodePath); }
            case 2 -> { updated++; changedNodePaths.add(nodePath); }
            case 3 -> metadataOnly++;
        }
        // Grep index (#3023): the raw bytes are in memory already (no second read); after the commit, never for metadata-only.
        // The triggers on nodes listed the file in grep_index_pending in that transaction; the flush after the run clears it.
        if (grepIndex != null && (statusHolder[0] == 1 || statusHolder[0] == 2)) {
            grepIndex.add(nodeIdHolder[0], crcValue, fileSize, nodePath, rawBytes);
        }
        // Elements (#2401): only after the chunk transaction committed, never for metadata-only.
        if (statusHolder[0] == 1 || statusHolder[0] == 2) {
            elementHandled.add(nodeIdHolder[0]);
            indexElements(nodeIdHolder[0], nodePath, TextFileReader.toUtf8(rawBytes), pf.pre());
        }
        progress.tick(String.format("%d/%d files — added=%d updated=%d meta_only=%d unchanged=%d%s",
            processed, total, added, updated, metadataOnly, unchanged, elementCounts()));
    }

    /** Skipped files whose node was written or changed in this run (ticket 2720). */
    public int skippedRecorded;

    /**
     * Records the files the walk skipped (BINARY, TOO_LARGE) as name-only nodes (ticket 2720): path,
     * size, mtime and state {@code skipped} with {@code skip_reason}, a {@code nodes_fts} row so
     * {@code find_files} finds them, no hash, no chunks. A node that was indexed before loses its
     * chunks (their ids go to {@link #orphanChunkIds}, so Meilisearch drops them) and its elements.
     * A skipped node whose size, mtime and reason are unchanged is left alone.
     */
    public void reconcileSkipped(Map<String, DiskScanner.SkippedFile> skipped,
                                 Map<String, Nodes.Entry> indexedFiles) throws SQLException {
        if (skipped.isEmpty()) return;
        final Map<Long, String> reasons = RefreshDb.gatedRead(checkpoint,
            () -> nodes.skipReasonsByProject(proj.id()));
        final Map<String, Long> dirCache = new HashMap<>();
        for (Map.Entry<String, DiskScanner.SkippedFile> e : skipped.entrySet()) {
            if (cancel.isCancelled()) { cancelled = true; return; }
            final String nodePath = e.getKey();
            final DiskScanner.SkippedFile sf = e.getValue();
            final String reason = sf.reason().name();
            Nodes.Entry existing = indexedFiles.get(nodePath);
            if (existing != null && existing.stateId() == Nodes.STATE_SKIPPED
                    && Long.valueOf(sf.size()).equals(existing.sizeBytes())
                    && Long.valueOf(sf.mtime()).equals(existing.mtime())
                    && reason.equals(reasons.get(existing.id()))) {
                continue;
            }
            final String filename = sf.path().getFileName().toString();
            RefreshDb.gatedTransaction(checkpoint, () -> {
                long parentId = RefreshDb.ensureDirChain(nodes, proj.id(), proj.rootNodeId(), nodePath, dirCache);
                Nodes.UpsertResult res = nodes.addOrUpdate(
                    proj.id(), parentId, Nodes.TYPE_FILE, nodePath, sf.size(), sf.mtime());
                long nodeId = res.entry().id();
                nodes.setHash(nodeId, null);
                nodesFts.upsert(nodeId, filename, nodePath);
                orphanChunkIds.addAll(chunks.replaceForNode(nodeId, List.of()).droppedIds());
                Elements el = new Elements(Database.getConnection());
                el.deleteForFile(nodeId);
                el.deleteParsed(nodeId);
                nodes.setSkipped(nodeId, reason);
            });
            skippedRecorded++;
        }
    }

    /** "  elements: files=N written=M failed=K" once element indexing did anything, else empty (ticket 2403). */
    private String elementCounts() {
        if (elementIndexCalls == 0) return "";
        return String.format("  elements: files=%d written=%d failed=%d", elementFilesParsed, elementsWritten, elementFailures)
            + (elementSkipped > 0 ? String.format(" skipped=%d (parse worker stopped after repeated crashes)", elementSkipped) : "");
    }

    /**
     * Runs the element indexer for one added or changed file. A failure is logged once and counted;
     * it never fails the refresh and never touches the chunks (already committed).
     */
    private void indexElements(long nodeId, String nodePath, byte[] rawBytes, ElementIndexer.Pre pre) throws SQLException {
        if (elementIndexer == null) return;
        // Guard: the indexer opens its own transactions and must never run inside one.
        if (Database.isTransactionOpen()) {
            throw new IllegalStateException("ElementIndexer.indexFile called inside an open transaction: " + nodePath);
        }
        elementIndexCalls++;
        try {
            ElementIndexer.Result r = elementIndexer.indexFile(nodeId, nodePath, rawBytes, pre);
            if (r instanceof ElementIndexer.Indexed ok) {
                elementFilesParsed++;
                elementsWritten += ok.count();
            } else if (r instanceof ElementIndexer.Failed f) {
                elementFailures++;
                LOG.warning("Element indexing failed for " + nodePath + ": " + f.message());
            } else if (r instanceof ElementIndexer.Skipped) {
                elementSkipped++;
            }
        } catch (SQLException e) {
            elementFailures++;
            LOG.warning("Element indexing failed for " + nodePath + ": " + e.getMessage());
        }
    }

    /**
     * Brings the element tables in step for files the per-file hook did not see (ticket 2402). Call it
     * after {@link #prune}: pruned files are already gone (cascade), so they cost nothing here, and a
     * cancelled run skips it. Rules, per file still on disk and not handled in this run:
     * <ul>
     * <li>registry chooses a parser with an extractor ({@link ParserRegistry#hasExtractor}): parse when
     *     there is no {@code parsed_files} row or its parser id differs from the current one; an equal
     *     id means nothing, even with {@code error} set;</li>
     * <li>no parser, or a parser without an extractor yet: delete leftover rows, never
     *     read the file and never write a row. This is what keeps a second refresh from reading every
     *     .c/.h file.</li>
     * </ul>
     * The file-to-parser-id map is one query, the h_language one lookup and each current parser id one
     * lookup per language, so the comparison runs in memory. Reads and parsing happen outside
     * transactions; writes go through {@link ElementIndexer#indexFile} or one short delete transaction.
     */
    public void backfillElements(Map<String, DiskScanner.DiskFile> diskFiles,
                                 Map<String, Nodes.Entry> indexedFiles) throws SQLException {
        if (elementIndexer == null || cancelled) return;
        final long projectId = proj.id();
        final String hLanguage = RefreshDb.gatedRead(checkpoint,
            () -> new SourceConfig(Database.getConnection()).getHLanguage(projectId));
        final Map<Long, Long> rows = RefreshDb.gatedRead(checkpoint,
            () -> new Elements(Database.getConnection()).parserIdsByProject(projectId));
        final Map<String, Long> currentIds = new HashMap<>(); // parser name -> id, -1 = never used
        List<Nodes.Entry> toParse = new ArrayList<>();
        List<Nodes.Entry> toDelete = new ArrayList<>();
        for (Nodes.Entry node : indexedFiles.values()) {
            if (!diskFiles.containsKey(node.path()) || elementHandled.contains(node.id())) continue;
            ParserRegistry.Entry parser = elementIndexer.parserFor(node.path(), hLanguage);
            Long have = rows.get(node.id());
            if (!ParserRegistry.hasExtractor(parser)) {
                if (have != null) toDelete.add(node);
                continue;
            }
            Long want = currentIds.get(parser.name());
            if (want == null) {
                final String name = parser.name();
                Long found = RefreshDb.gatedRead(checkpoint, () -> new Parsers(Database.getConnection()).findId(name));
                want = found == null ? -1L : found;
                currentIds.put(name, want);
            }
            if (have == null || !have.equals(want)) toParse.add(node);
        }
        if (toParse.isEmpty() && toDelete.isEmpty()) return;
        progress.stage(String.format("Elements backfill: %d file(s) to parse, %d stale", toParse.size(), toDelete.size()));
        for (Nodes.Entry node : toDelete) {
            if (cancel.isCancelled()) { cancelled = true; return; }
            RefreshDb.gatedTransaction(checkpoint, () -> {
                Elements el = new Elements(Database.getConnection());
                el.deleteForFile(node.id());
                el.deleteParsed(node.id());
            });
            elementBackfillDeleted++;
        }
        int done = 0;
        for (Nodes.Entry node : toParse) {
            if (cancel.isCancelled()) { cancelled = true; return; }
            progress.report("elements backfill", done, toParse.size(), "files");
            if (done > 0) {
                progress.tick(RefreshProgress.describeProgress("elements backfill", done, toParse.size(), "files")
                    + elementCounts());
            }
            done++;
            byte[] raw;
            try {
                elementBackfillReads++;
                raw = TextFileReader.readUtf8(diskFiles.get(node.path()).path());
            } catch (IOException ex) {
                elementFailures++;
                LOG.warning("Element backfill cannot read " + node.path() + ": " + ex.getMessage());
                continue;
            }
            indexElements(node.id(), node.path(), raw, null);
        }
        progress.step(String.format("Elements backfill done: %d file(s)%s", toParse.size(), elementCounts()));
    }

    /** Prune nodes that no longer exist on disk (or are now filtered out). */
    public void prune(Map<String, DiskScanner.DiskFile> diskFiles,
                      Map<String, Nodes.Entry> indexedFiles) throws SQLException {
        prune(diskFiles, Map.of(), indexedFiles);
    }

    /** As {@link #prune(Map, Map)}; a file in {@code skipped} is still on disk, so its node stays (#2720). */
    public void prune(Map<String, DiskScanner.DiskFile> diskFiles,
                      Map<String, DiskScanner.SkippedFile> skipped,
                      Map<String, Nodes.Entry> indexedFiles) throws SQLException {
        List<Nodes.Entry> goneFromDisk = new ArrayList<>();
        for (Nodes.Entry node : indexedFiles.values()) {
            if (!diskFiles.containsKey(node.path()) && !skipped.containsKey(node.path())) goneFromDisk.add(node);
        }
        if (!goneFromDisk.isEmpty()) {
            progress.stage("Pruning " + goneFromDisk.size() + " file(s) no longer on disk");
        }
        for (Nodes.Entry node : goneFromDisk) {
            if (cancel.isCancelled()) { // cancellation point (#1973): between two pruned files
                cancelled = true;
                break;
            }
            progress.report("pruning", removed, goneFromDisk.size(), "files");
            removedNodePaths.add(node.path());
            RefreshDb.gatedTransaction(checkpoint, () -> {
                chunks.removeByPath(node.path());
                nodesFts.delete(node.id());
                nodes.delete(node.id());
            });
            removed++;
            progress.tick("pruned " + removed + "/" + goneFromDisk.size());
        }
    }
}
