// @file_purpose Implementation of command for hotword "reindex"
// @keywords reindex push chunks Meilisearch sync documents deletions
// Partially generated from commands/groups/*.def and commands/commands.jtl.
// To change hotword/description/parameters: edit commands/groups/*.def and regenerate with: ./run.sh generate
// To change command behavior: edit ONLY the manual sections in this file, which are marked with "//--jtl--"

package lynxindex.commands;
import lynxindex.*;

//--jtl--imports--begin--*
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
//--jtl--imports--end--*

public class ReindexCommand extends Command {

    // Argument declarations (generated) 
    private final StringArg source = new StringArg("source", false, null, "Limit index_push to this source/project name; omit to index_push all sources");

    public ReindexCommand() {
        super("index_push", "Push SQLite chunks to Meilisearch; creates/configures the index and reflects deletions");
        args.addFlag(source);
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
        LynxIndexConfiguration config = cli.getConfig();
        String sourceName = this.source.get(); // null → reindex all sources

        MeiliClient meili = MeiliClient.fromConfig(config);
        if (!meili.isReachable()) {
            console.printError("Meilisearch is not reachable at " + config.meili_host
                + ". Start Meilisearch and retry.");
            return;
        }

        String indexName = config.meili_index_name;
        int batchSize = config.get_meili_batch_size();

        try {
            // Ensure index exists with the docs/search_index.md settings
            meili.ensureIndexWithSettings(indexName);

            Chunks chunks = new Chunks(Database.getConnection());

            // Determine which sources to reindex
            List<String> sources = (sourceName != null)
                ? List.of(sourceName)
                : Database.read(() -> chunks.listDistinctSources());

            if (sources.isEmpty()) {
                console.println("No chunks in SQLite — nothing to reindex.");
                return;
            }

            int totalDocs = 0;
            for (String src : sources) {
                console.println("Reindexing source: " + src);
                totalDocs += resyncSource(meili, indexName, batchSize, chunks, src, console);
            }

            long finalCount = meili.countDocuments(indexName);
            console.println("Reindexed " + totalDocs + " document(s) across "
                + sources.size() + " source(s) into index '" + indexName + "'. "
                + "Index now contains " + finalCount + " total doc(s).");

            // Ticket 2790: a bulk load leaves freed pages behind; compact after a full reindex
            // or when the reindexed sources are more than 10% of the index.
            if (sourceName == null || MeiliCompaction.worthCompacting(totalDocs, finalCount)) {
                MeiliCompaction.run(meili, indexName, console);
            }

        } catch (IOException e) {
            console.printError("Meilisearch error: " + e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            console.printError("Reindex interrupted.");
        } catch (SQLException e) {
            console.printError("Database error: " + e.getMessage());
        }
//--jtl--execute--end--*
    }

//--jtl--helpers--begin--*
    /** Ticket 1975: DB access is in read units; Meilisearch waits hold no gate. */
    @Override
    public boolean isChunked() { return true; }

    /**
     * Rebuilds one source in Meilisearch from SQLite: drops every document under that source,
     * then pushes the current chunk set. Returns the number of documents pushed.
     *
     * <p>Package-visible so {@code refresh} can call it when its drift check finds the source
     * out of sync — recovering in place instead of leaving the user to run {@code reindex}
     * by hand — and so both paths write byte-identical documents.
     */
    public static int resyncSource(MeiliClient meili, String indexName, int batchSize,
                            Chunks chunks, String src, ConsoleOutput console)
            throws IOException, InterruptedException, SQLException {
        // Delete existing Meili docs for this source first (handles file deletions)
        String filter = "source = " + lynxindex.SearchFilters.quote(src);
        long delTask = meili.deleteDocumentsByFilter(indexName, filter);
        meili.waitForTaskNoTimeout(delTask);

        // One read unit (shared with MCP reads); building documents reads files and the push
        // waits on Meilisearch, both outside the gate.
        List<Chunks.ReindexRow> rows = Database.read(() -> chunks.listForReindex(src));
        if (rows.isEmpty()) {
            console.println("  No chunks for source '" + src + "' — skipped.");
            return 0;
        }

        List<Map<String, Object>> docs = buildDocuments(rows, console);
        if (docs.isEmpty()) return 0;

        int numBatches = (docs.size() + batchSize - 1) / batchSize;
        console.println("  Submitting " + docs.size() + " docs in "
            + numBatches + " batch(es) — waiting for Meili to confirm...");
        long lastTask = meili.addOrUpdateDocuments(indexName, docs, batchSize);
        meili.waitForTaskNoTimeout(lastTask);
        console.println("  ✓ Pushed " + docs.size() + " docs for '" + src + "' (Meili confirmed).");
        return docs.size();
    }

    /**
     * Converts SQLite ReindexRows to Meilisearch document maps (docs/search_index.md).
     * Reads chunk content from the file at start_byte..end_byte.
     * Rows that cannot be read are skipped with a warning.
     */
    private static List<Map<String, Object>> buildDocuments(
            List<Chunks.ReindexRow> rows, ConsoleOutput console) {
        List<Map<String, Object>> docs = new ArrayList<>(rows.size());
        FileCache cache = new FileCache();
        for (Chunks.ReindexRow row : rows) {
            try {
                String content = readChunkContent(row, cache);
                docs.add(buildDocument(row, content));
            } catch (IOException e) {
                console.printWarning("cannot read content for chunk "
                    + row.chunkId() + " (" + row.nodePath() + "): " + e.getMessage());
            }
        }
        return docs;
    }

    /** Remembers the UTF-8 view of the last file read, so the chunks of one file cost one read (ticket 2950). */
    public static final class FileCache {
        private Path path;
        private byte[] utf8;

        public byte[] get(Path p) throws IOException {
            if (!p.equals(path)) {
                utf8 = null;
                utf8 = TextFileReader.readUtf8(p);
                path = p;
            }
            return utf8;
        }
    }

    /**
     * Returns the text of bytes [start_byte, end_byte) of the file's UTF-8 view (raw bytes for a UTF-8 file,
     * the re-encoded decode for Latin-1 and UTF-16/32), clamped to the file length.
     * Package-visible: shared with {@code index_file}, which pushes a single file's chunks.
     */
    public static String readChunkContent(Chunks.ReindexRow row, FileCache cache) throws IOException {
        // node.path = "source/relative/path" - resolve against project.path (the fs root dir)
        String nodeRelPath = row.nodePath().substring(row.source().length() + 1);
        byte[] bytes = cache.get(Path.of(row.projectPath()).resolve(nodeRelPath));
        int from = (int) Math.min(row.startByte(), bytes.length);
        int to   = (int) Math.min(row.endByte(), bytes.length);
        return new String(bytes, from, Math.max(to - from, 0), StandardCharsets.UTF_8);
    }

    /**
     * Builds a search document map (docs/search_index.md) from a ReindexRow and its chunk content.
     * Maps node type 'file' → Meili type 'code' (all indexed files are code by default).
     * Package-visible: {@code index_file} builds its documents with the same mapping so a
     * single-file push and a full reindex produce byte-identical documents.
     */
    public static Map<String, Object> buildDocument(Chunks.ReindexRow row, String content) {
        String nodePath = row.nodePath();
        String filename = Path.of(nodePath).getFileName().toString();
        String ext = filename.contains(".") ? filename.substring(filename.lastIndexOf('.')) : "";
        int depth = nodePath.split("/").length;
        String meiliType = mapNodeType(row.nodeTypeName());

        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("id",         row.chunkId());
        doc.put("type",       meiliType);
        doc.put("source",     row.source());
        doc.put("path",       nodePath);
        doc.put("filename",   filename);
        doc.put("ext",        ext);
        doc.put("path_depth", depth);
        doc.put("start_line", row.startLine());
        doc.put("end_line",   row.endLine());
        doc.put("partial",    row.partial());
        doc.put("size_bytes", row.sizeBytes());
        doc.put("content",    content);
        doc.put("mtime",      row.mtime());
        doc.put("line_count", row.lineCount() > 0 ? row.lineCount() : null);
        String ver = row.version();
        doc.put("version",     ver);
        doc.put("version_num", ver != null ? VersionEncoder.encode(ver) : null);
        return doc;
    }

    /** Maps node_types.name to the Meili document type value (docs/search_index.md). */
    private static String mapNodeType(String nodeTypeName) {
        return switch (nodeTypeName) {
            case "book"    -> "book";
            case "example" -> "example";
            case "docs"    -> "docs";
            default        -> "code"; // 'file' and anything else → code
        };
    }
//--jtl--helpers--end--*

    // Internal name (the entity name; hidden alias, never listed), group and aliases (generated from
    // command(...) / group(...) / alias(...) in commands/groups/*.def)
    @Override
    public String getInternalName() {
        return "reindex";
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
