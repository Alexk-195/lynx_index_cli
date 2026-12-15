// @file_purpose Implementation of command for hotword "index_file"
// @keywords index file ingest chunk SQLite Meilisearch push upsert
// Partially generated from commands/groups/*.def and commands/commands.jtl.
// To change hotword/description/parameters: edit commands/groups/*.def and regenerate with: ./run.sh generate
// To change command behavior: edit ONLY the manual sections in this file, which are marked with "//--jtl--"

package lynxindex.commands;
import lynxindex.*;

//--jtl--imports--begin--*
import java.io.IOException;
import java.nio.file.Files;
import lynxindex.refresh.RefreshDb;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.CRC32;
//--jtl--imports--end--*

public class IndexFileCommand extends Command {

    // Argument declarations (generated) 
    private final PathArg path = new PathArg("path", true, null, "Path to the file to index; must be inside the source's root directory");
    private final StringArg source = new StringArg("source", true, null, "Project/source name (becomes the Meilisearch source facet)");
    private final StringArg type = new StringArg("type", false, "code", "Content type: code|book|example|docs (default: code)");
    private final StringArg version = new StringArg("version", false, null, "Semver string for this file (e.g. 18.2.0); stored on the node and propagated to Meili version_num");
    private final BooleanArg push = new BooleanArg("push", false, true, "Push the file's chunks to Meilisearch after the SQLite write (default true; pass false for SQLite-only)");

    public IndexFileCommand() {
        super("index_file", "Ingest a single file into SQLite and push its chunks to Meilisearch");
        args.setTextArgument(path);
        args.addFlag(source);
        args.addFlag(type);
        args.addFlag(version);
        args.addFlag(push);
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
        Job job = resolveJob(console);
        if (job == null) return;

        byte[] rawBytes = readFile(console, job);
        if (rawBytes == null) return;

        // Ticket 2930: same text check as refresh, on the bytes already read (no second read).
        int probeLen = Math.min(rawBytes.length, CorpusFilter.BINARY_PROBE_BYTES);
        TextProbe.Verdict verdict = TextProbe.probe(rawBytes, probeLen, rawBytes.length > CorpusFilter.BINARY_PROBE_BYTES);
        CorpusFilter.SkipReason skipReason = CorpusFilter.skipReasonOf(verdict);
        if (skipReason != null) {
            rejectNotText(cli, job, verdict, skipReason);
            return;
        }

        if (!writeIndexed(console, job, rawBytes)) return;
        // Ticket 3023: the triggers listed the file as pending in that transaction; bring the grep index in step (no-op without one).
        syncGrepIndex(console, job.sourceName());

        // SQLite is written; now mirror this one file into Meilisearch unless opted out.
        if (Boolean.FALSE.equals(this.push.get())) {
            return;
        }
        pushToMeili(cli, job.nodePath());
//--jtl--execute--end--*
    }

//--jtl--helpers--begin--*
    private static final java.util.logging.Logger LOG = Log.get(PN.index_file);
    /** Ticket 3023: flushes the file's grep index entry (pending row) after the write chunk; only warns on failure. */
    private void syncGrepIndex(ConsoleOutput console, String sourceName) {
        try {
            Projects.Entry p = Database.read(() -> new Projects(Database.getConnection()).findByName(sourceName));
            if (p == null) return;
            String err = GrepIndexMaintainer.catchUp(p.id(), Database.writeChunkRows(null));
            if (err != null) console.printWarning("Grep index not updated: " + err);
        } catch (SQLException e) {
            console.printWarning("Grep index not updated: " + e.getMessage());
        }
    }

    /** Everything one index_file run needs: the validated target file, its node path and the data-access objects. */
    private record Job(Path filePath, String sourceName, String contentType, int typeId, String versionStr,
                       Path sourceRoot, String nodePath, String filename, long fileSize, long mtime,
                       Chunks chunks, Projects projects, Nodes nodes, NodesFts nodesFts) {}

    /** Validate the file, type and source root and stat the file; null after the error was reported. */
    private Job resolveJob(ConsoleOutput console) {
        Path filePath = Path.of(this.path.get());
        String sourceName = this.source.get();
        String contentType = this.type.get();

        // Disk first: never touch the database on behalf of a file that is not there.
        if (!Files.exists(filePath)) {
            console.printError("File not found on disk: " + filePath);
            return null;
        }
        if (!Files.isRegularFile(filePath)) {
            console.printError("Not a regular file: " + filePath);
            return null;
        }

        if (!isValidType(contentType)) {
            console.printError("Invalid type '" + contentType + "'. Use: code|book|example|docs");
            return null;
        }

        String nodeType = resolveNodeType(contentType);
        int typeId = resolveTypeId(nodeType);
        String versionStr = this.version.get();

        Chunks chunks = new Chunks(Database.getConnection());
        Projects projects = new Projects(Database.getConnection());
        Nodes nodes = new Nodes(Database.getConnection());
        NodesFts nodesFts = new NodesFts(Database.getConnection());

        Projects.Entry project;
        try {
            project = Database.read(() -> projects.findByName(sourceName));
        } catch (SQLException e) {
            console.printError("Database error: " + e.getMessage());
            return null;
        }

        // Node paths are stored as source + "/" + <path relative to the source root>. Every
        // read path (read_file_lines, grep, reindex) resolves them back as
        // project.path + relative, so storing a bare filename would point at the wrong file —
        // and silently return another file's content when a same-named file sits at the root.
        //
        // For an existing source that root is the source's own root. For a brand-new source it
        // is the file's own directory, which keeps index_file able to bootstrap a corpus (its
        // established use) while still yielding a correct relative path — the bare filename.
        Path absFile = filePath.toAbsolutePath().normalize();
        Path sourceRoot = (project != null)
            ? Path.of(project.path()).toAbsolutePath().normalize()
            : absFile.getParent();
        if (!absFile.startsWith(sourceRoot)) {
            console.printError("File is outside source root: " + absFile
                + " is not under " + sourceRoot + " (source '" + sourceName + "')");
            return null;
        }
        String relPath = sourceRoot.relativize(absFile).toString().replace('\\', '/');
        String filename = absFile.getFileName().toString();
        String nodePath = sourceName + "/" + relPath;

        long fileSize;
        long mtime;
        try {
            fileSize = Files.size(filePath);
            mtime = Files.getLastModifiedTime(filePath).toMillis() / 1000L;
        } catch (IOException e) {
            console.printError("Cannot stat file: " + e.getMessage());
            return null;
        }
        return new Job(filePath, sourceName, contentType, typeId, versionStr, sourceRoot, nodePath, filename,
            fileSize, mtime, chunks, projects, nodes, nodesFts);
    }

    /** Read the file's bytes; on failure report it, record the error state on the node and return null. */
    private byte[] readFile(ConsoleOutput console, Job job) {
        try {
            return TextFileReader.readBytes(job.filePath());
        } catch (IOException e) {
            console.printError("Cannot read file: " + e.getMessage());
            // Record error state so this file is visible in status --details
            try {
                Database.writeChunk(() -> {
                    Projects.Entry proj = job.projects().ensureWithRootNode(
                        job.sourceName(), job.sourceRoot().toString(), job.nodes());
                    long parentId = RefreshDb.ensureDirChain(
                        job.nodes(), proj.id(), proj.rootNodeId(), job.nodePath(), new HashMap<>());
                    Nodes.UpsertResult res = job.nodes().addOrUpdate(
                        proj.id(), parentId, job.typeId(), job.nodePath(), job.fileSize(), job.mtime(), job.versionStr());
                    job.nodes().setState(res.entry().id(), Nodes.STATE_ERROR);
                    job.nodesFts().upsert(res.entry().id(), job.filename(), job.nodePath());
                });
            } catch (Exception ex) {
                LOG.log(java.util.logging.Level.WARNING, "Could not record error state for " + job.filePath() + ": " + ex, ex);
            }
            return null;
        }
    }

    /** Write the file node, its chunks and FTS row in one write chunk and print the result; false after a DB error. */
    private boolean writeIndexed(ConsoleOutput console, Job job, byte[] rawBytes) {
        String content = TextFileReader.decode(rawBytes);
        int[] chunkCount = {0};

        CRC32 crc32 = new CRC32();
        crc32.update(rawBytes);
        long crcValue = crc32.getValue();

        Chunker chunker = new Chunker();
        Projects projects = job.projects();
        Nodes nodes = job.nodes();
        String nodePath = job.nodePath();
        try {
            // One write chunk: the file was read above, so the transaction does no IO.
            Database.writeChunk(() -> {
                // Ensure project + root dir node (backfills root_node_id if absent)
                Projects.Entry proj = projects.ensureWithRootNode(
                    job.sourceName(), job.sourceRoot().toString(), nodes);

                // Create any intermediate directory nodes so the file hangs off the correct
                // parent in the structure graph (same helper refresh uses), then upsert it.
                long parentId = RefreshDb.ensureDirChain(
                    nodes, proj.id(), proj.rootNodeId(), nodePath, new HashMap<>());
                nodes.addOrUpdate(proj.id(), parentId, job.typeId(),
                                  nodePath, job.fileSize(), job.mtime(), job.versionStr());
                Nodes.Entry fileNode = nodes.findByPath(nodePath);
                nodes.setHash(fileNode.id(), crcValue);

                // Maintain nodes_fts: remove stale row first, then re-insert
                job.nodesFts().upsert(fileNode.id(), job.filename(), nodePath);

                // Remove stale chunks first (idempotent re-index)
                job.chunks().removeByPath(nodePath);

                // Chunk and write
                List<Chunker.Chunk> pieces = chunker.chunk(content);
                for (Chunker.Chunk c : pieces) {
                    job.chunks().add(fileNode.id(), c.startByte(), c.endByte(),
                               c.startLine(), c.endLine(), c.partial());
                }
                chunkCount[0] = pieces.size();

                // Mark indexed: boundary is SQLite chunks written (Meili is rebuildable)
                nodes.setState(fileNode.id(), Nodes.STATE_INDEXED);
            });

            String versionStr = job.versionStr();
            String versionSuffix = (versionStr != null && !versionStr.isBlank()) ? "  version=" + versionStr : "";
            console.println(String.format("Indexed: %s  source=%s  type=%s  chunks=%d  bytes=%d%s",
                job.filename(), job.sourceName(), job.contentType(), chunkCount[0], job.fileSize(), versionSuffix));
            return true;
        } catch (SQLException e) {
            console.printError("Database error: " + e.getMessage());
            return false;
        }
    }

    /**
     * Ticket 2930: a file that is not text is not indexed. It is stored as a name-only skipped node
     * (like refresh does), its chunks and elements are removed, and the message names the reason.
     */
    private void rejectNotText(LynxIndexCLI cli, Job job, TextProbe.Verdict verdict,
                               CorpusFilter.SkipReason skipReason) {
        Projects projects = job.projects();
        Nodes nodes = job.nodes();
        NodesFts nodesFts = job.nodesFts();
        Chunks chunks = job.chunks();
        String sourceName = job.sourceName();
        String nodePath = job.nodePath();
        Path filePath = job.filePath();
        ConsoleOutput console = cli.getConsole();
        try {
            Database.writeChunk(() -> {
                Projects.Entry proj = projects.ensureWithRootNode(sourceName, job.sourceRoot().toString(), nodes);
                long parentId = RefreshDb.ensureDirChain(nodes, proj.id(), proj.rootNodeId(), nodePath, new HashMap<>());
                Nodes.UpsertResult res = nodes.addOrUpdate(proj.id(), parentId, job.typeId(), nodePath, job.fileSize(), job.mtime(), job.versionStr());
                long nodeId = res.entry().id();
                nodes.setHash(nodeId, null);
                nodesFts.upsert(nodeId, job.filename(), nodePath);
                chunks.replaceForNode(nodeId, List.of());
                Elements el = new Elements(Database.getConnection());
                el.deleteForFile(nodeId);
                el.deleteParsed(nodeId);
                nodes.setSkipped(nodeId, skipReason.name());
            });
        } catch (SQLException e) {
            console.printError("Database error: " + e.getMessage());
            return;
        }
        console.printError("Not indexed: " + filePath + " is " + verdict.describe()
            + (verdict.total() > 0
                ? String.format(java.util.Locale.ROOT, " [printable %.1f%%, skipped: %s]",
                    100.0 * verdict.printableRatio(), skipReason.name())
                : " [skipped: " + skipReason.name() + "]"));
        // Meilisearch documents of an earlier version of this file must go too (push deletes by path).
        if (!Boolean.FALSE.equals(this.push.get())) {
            pushToMeili(cli, nodePath);
        }
    }

    /** Ticket 1975: one write chunk for the file; the Meilisearch push holds no gate. */
    @Override
    public boolean isChunked() { return true; }

    /**
     * Pushes the chunks of a single freshly indexed file to Meilisearch, mirroring what
     * {@code refresh} does for a whole directory: stale documents for this path are deleted
     * first (re-chunking mints new chunk ids, which are the Meili document ids, so the old
     * documents would otherwise linger as orphans), then the current chunks are submitted.
     *
     * Best-effort: SQLite is the source of truth and has already been written when this runs,
     * so any Meili failure is reported as a warning pointing at {@code reindex}, never as a
     * failure of the ingest itself.
     */
    private static void pushToMeili(LynxIndexCLI cli, String nodePath) {
        ConsoleOutput console = cli.getConsole();
        LynxIndexConfiguration config = cli.getConfig();
        MeiliClient meili = MeiliClient.fromConfig(config);

        if (!meili.isReachable() || !meili.canAuthenticate()) {
            console.printWarning("Meilisearch unavailable at " + config.meili_host
                + " — chunks are in SQLite; run '" + PN.reindex + "' to sync.");
            return;
        }

        String indexName = config.meili_index_name;
        try {
            meili.ensureIndexWithSettings(indexName);

            String filter = "path = " + lynxindex.SearchFilters.quote(nodePath);
            meili.waitForTask(meili.deleteDocumentsByFilter(indexName, filter), 30_000);

            List<Chunks.ReindexRow> rows = Database.read(
                () -> new Chunks(Database.getConnection()).listForReindexByPath(nodePath));
            List<Map<String, Object>> docs = new ArrayList<>(rows.size());
            ReindexCommand.FileCache cache = new ReindexCommand.FileCache();
            for (Chunks.ReindexRow row : rows) {
                try {
                    docs.add(ReindexCommand.buildDocument(row, ReindexCommand.readChunkContent(row, cache)));
                } catch (IOException e) {
                    console.printWarning("cannot read chunk " + row.chunkId()
                        + " of " + nodePath + ": " + e.getMessage());
                }
            }

            if (!docs.isEmpty()) {
                meili.waitForTask(
                    meili.addOrUpdateDocuments(indexName, docs, config.get_meili_batch_size()),
                    60_000);
            }
            console.println("Pushed " + docs.size() + " document(s) to Meilisearch index '"
                + indexName + "'.");

        } catch (IOException e) {
            console.printWarning("Meilisearch push failed: " + e.getMessage()
                + " — run '" + PN.reindex + "' to sync.");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            console.printWarning("Meilisearch push interrupted — run '" + PN.reindex + "' to sync.");
        } catch (SQLException e) {
            console.printWarning("cannot read chunks for Meilisearch push: "
                + e.getMessage() + " — run '" + PN.reindex + "' to sync.");
        }
    }


    private static boolean isValidType(String t) {
        return "code".equals(t) || "book".equals(t) || "example".equals(t) || "docs".equals(t);
    }

    /** Maps --type value to the node_types.name stored in SQLite. */
    private static String resolveNodeType(String contentType) {
        return switch (contentType) {
            case "book"    -> "book";
            case "example" -> "example";
            case "docs"    -> "docs";
            default        -> "file";  // "code" and unknown → generic file
        };
    }

    private static int resolveTypeId(String nodeType) {
        return switch (nodeType) {
            case "book"    -> Nodes.TYPE_BOOK;
            case "example" -> Nodes.TYPE_EXAMPLE;
            case "docs"    -> Nodes.TYPE_DOCS;
            default        -> Nodes.TYPE_FILE;
        };
    }
//--jtl--helpers--end--*

    // Internal name (the entity name; hidden alias, never listed), group and aliases (generated from
    // command(...) / group(...) / alias(...) in commands/groups/*.def)
    @Override
    public String getInternalName() {
        return "index_file";
    }

    @Override
    public String getGroup() {
        return "index";
    }

    @Override
    public String getGroupTitle() {
        return "Index";
    }

}
