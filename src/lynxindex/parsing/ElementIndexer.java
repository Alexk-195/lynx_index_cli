// @file_purpose ElementIndexer: writes one file's structural elements and parsed_files state (parse outside the transaction, failure contract).
// @keywords ElementIndexer indexFile parsed_files IN_PROGRESS CRASHED DEEP_NESTING StackOverflowError KeyCollisionException ElementLimits JavaElementExtractor CElementExtractor CppElementExtractor
package lynxindex.parsing;

import java.sql.SQLException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;
import java.util.function.Function;
import lynxindex.Database;
import lynxindex.Elements;
import lynxindex.Log;
import lynxindex.Nodes;
import lynxindex.Parsers;
import lynxindex.SourceConfig;
import lynxindex.refresh.RefreshDb;

/**
 * Fills {@code elements} and {@code parsed_files} for one file (ticket 2392).
 *
 * <p>Parsing and extraction run outside any transaction and outside the DB gate. The DB work is one
 * short gated write transaction ({@link RefreshDb#gatedTransaction}). On a natural-key collision the
 * transaction rolls back and the failure state is written in a second short transaction.
 * Parse, extract and collision failures are returned as {@link Failed}, never thrown. Call this only
 * when no transaction is open (#2401 calls it after the chunk transaction committed).
 */
public final class ElementIndexer implements AutoCloseable {

    /** Outcome of {@link #indexFile}. */
    public sealed interface Result permits NotApplicable, Indexed, Failed, Skipped {}
    /** No parser (or no extractor) for the file; its old rows, if any, were removed. */
    public record NotApplicable() implements Result {}
    /** Elements written; {@code count} is the number of element rows. */
    public record Indexed(int count) implements Result {}
    /** Parse or extract failed; failure state was recorded in {@code parsed_files}. */
    public record Failed(String message) implements Result {}
    /** Nothing was done and nothing recorded (the parse worker crash storm guard stopped element indexing, #2452); the file is retried by the next refresh. */
    public record Skipped(String reason) implements Result {}

    /** parsed_files.error of a file whose native parse has started and not finished (ticket 2451). */
    public static final String IN_PROGRESS = "parsing in progress";
    /** What a marker left by an earlier process becomes at the next refresh (never retried for the same parser id). */
    public static final String CRASHED =
        "parser process crashed or was killed while parsing this file (marker left by an earlier run)";

    /** parsed_files.error of a file whose syntax tree is nested so deeply that extraction overflows the stack. */
    public static final String DEEP_NESTING = "nesting too deep for element extraction";

    /**
     * File ids whose marker was written by a parse running in THIS process right now. The refresh-start
     * conversion skips them, so a marker legitimately in progress in another thread is never turned
     * into a crash. After a real crash the new process starts with an empty set.
     */
    private static final java.util.Set<Long> IN_FLIGHT = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** True while this process is parsing the file (marker written, result not yet recorded). */
    public static boolean isInFlight(long fileId) {
        return IN_FLIGHT.contains(fileId);
    }

    /** An element extractor that honours a per-file {@link ParseDeadline} (ticket 2453). */
    @FunctionalInterface
    public interface Extractor {
        List<Element> extract(byte[] source, ParseDeadline deadline);
    }

    private final Map<String, Extractor> extractors;
    private final ElementLimits limits;
    private final Runnable checkpoint;
    private final BiFunction<String, String, ParserRegistry.Entry> registry;
    /** The child-JVM parse worker (#2452), or null for in-process parsing (the test seam and the fallback). */
    private final ParseWorkerPool pool;
    private boolean fallbackLogged;
    /** makes more worker pools of the same kind; null when there is no worker (in-process mode, tests). */
    private java.util.function.Supplier<ParseWorkerPool> poolFactory;
    /** idle extra pools for {@link #preExtract}; null until {@link #enableParallel}. */
    private java.util.concurrent.BlockingQueue<ParseWorkerPool> extraPools;
    private final java.util.List<ParseWorkerPool> allExtra = new java.util.concurrent.CopyOnWriteArrayList<>();

    /** Result of {@link #preExtract}: the parse done ahead on a worker thread (elements, or the exception the parse threw). */
    public record Pre(ParserRegistry.Entry parser, List<Element> elements, Throwable error, boolean skipped) {}

    /** creates {@code n} extra parse worker processes (lazily spawned) so {@link #preExtract} can run on n threads. */
    public void enableParallel(int n) {
        if (poolFactory == null || n <= 1 || extraPools != null) return;
        extraPools = new java.util.concurrent.ArrayBlockingQueue<>(n);
        for (int i = 0; i < n; i++) {
            ParseWorkerPool p = poolFactory.get();
            allExtra.add(p);
            extraPools.add(p);
        }
    }

    /**
     * Thread-safe, no database access: parses the file in an idle extra worker. Null = not applicable here (the caller's
     * {@link #indexFile} does everything the old way): no parallel pools, no extractor, input limit violated, worker unavailable.
     */
    public Pre preExtract(String path, byte[] utf8, String hLanguage) {
        if (extraPools == null) return null;
        ParserRegistry.Entry parser = registry.apply(path, hLanguage);
        if (!ParserRegistry.hasExtractor(parser) || limits.violation(utf8) != null) return null;
        ParseWorkerPool p;
        try {
            p = extraPools.take();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        }
        try {
            if (p.isStopped()) return new Pre(parser, null, null, true);
            if (p.isUnavailable()) return null;
            try {
                return new Pre(parser, p.extract(parser.language(), utf8, limits.timeoutMs()), null, false);
            } catch (ParseWorkerPool.WorkerUnavailableException e) {
                return null;
            } catch (RuntimeException | StackOverflowError e) {
                return new Pre(parser, null, e, false);
            }
        } finally {
            extraPools.add(p);
        }
    }

    /** Test seam: the factory {@link #enableParallel} uses for its extra worker pools (a fake worker in tests). */
    public void setPoolFactoryForTest(java.util.function.Supplier<ParseWorkerPool> factory) { this.poolFactory = factory; }

    public ElementIndexer() {
        this(ElementLimits.DEFAULTS, () -> {});
    }

    /** The real extractors with the given limits, parsed in-process (no worker; tests and {@code element_parse_mode=inprocess}). */
    public ElementIndexer(ElementLimits limits, Runnable checkpoint) {
        this(ParserRegistry.extractors(), checkpoint, ParserRegistry::forPath, limits);
    }

    /**
     * Production constructor (#2452): the real extractors; files are parsed by {@code pool} when it is not null
     * and in-process otherwise. The indexer owns the pool and closes it in {@link #close}.
     */
    public ElementIndexer(ElementLimits limits, Runnable checkpoint, ParseWorkerPool pool) {
        this(ParserRegistry.extractors(), checkpoint, ParserRegistry::forPath, limits, pool);
    }

    /**
     * The indexer a refresh uses, chosen by {@code element_parse_mode}: {@code process} (default, anything but
     * {@code inprocess}) parses in a child JVM worker, {@code inprocess} in this JVM (a native crash then ends the
     * server; the crash marker of #2451 still applies).
     */
    public static ElementIndexer fromConfig(lynxindex.LynxIndexConfiguration c, Runnable checkpoint) {
        ElementLimits limits = ElementLimits.fromConfig(c);
        if ("inprocess".equals(c.get_element_parse_mode())) {
            return new ElementIndexer(limits, checkpoint);
        }
        java.nio.file.Path dir = workerLogDir();
        List<String> cmd = ParseWorkerPool.defaultCommand(c.get_element_worker_xmx_mb() + "m", dir, List.of());
        // one crash counter for the main pool and every extra pool: the storm limit counts all workers together
        java.util.concurrent.atomic.AtomicInteger deaths = new java.util.concurrent.atomic.AtomicInteger();
        ElementIndexer ix = new ElementIndexer(limits, checkpoint, new ParseWorkerPool(cmd,
            c.get_element_worker_timeout_ms(), c.get_element_worker_max_crashes(), dir, deaths));
        ix.poolFactory = () -> new ParseWorkerPool(cmd,
            c.get_element_worker_timeout_ms(), c.get_element_worker_max_crashes(), dir, deaths);
        return ix;
    }

    /** Directory for hs_err files and the worker's stderr log: the log file's directory, else the temp directory. */
    private static java.nio.file.Path workerLogDir() {
        String f = Log.activeLogFile();
        java.nio.file.Path d = f == null ? null : java.nio.file.Path.of(f).toAbsolutePath().getParent();
        if (d == null || !java.nio.file.Files.isDirectory(d)) d = java.nio.file.Path.of(System.getProperty("java.io.tmpdir"));
        return d;
    }

    /** Ends the parse worker process, if any. */
    @Override
    public void close() {
        if (pool != null) pool.close();
        for (ParseWorkerPool p : allExtra) p.close();
    }

    /** Test seam: inject the Java extractor (for example one that throws or returns a duplicate key). */
    public ElementIndexer(Function<byte[], List<Element>> javaExtractor) {
        this(javaExtractor, () -> {});
    }

    /** {@code checkpoint} runs after each gated unit (background callers: pause/interrupt point). */
    public ElementIndexer(Function<byte[], List<Element>> javaExtractor, Runnable checkpoint) {
        this(javaExtractor, checkpoint, ParserRegistry::forPath);
    }

    /**
     * Test seam (#2402): {@code registry} maps (path, h_language) to a parser entry, so a test can
     * present {@code java@2} without editing the version constant. The backfill uses the same function.
     */
    public ElementIndexer(Function<byte[], List<Element>> javaExtractor, Runnable checkpoint,
                          BiFunction<String, String, ParserRegistry.Entry> registry) {
        this(javaExtractor, (Function<byte[], List<Element>>) CElementExtractor::extract, checkpoint, registry);
    }

    /** Test seam (#2490): inject both the Java and the C extractor. */
    public ElementIndexer(Function<byte[], List<Element>> javaExtractor, Function<byte[], List<Element>> cExtractor,
                          Runnable checkpoint, BiFunction<String, String, ParserRegistry.Entry> registry) {
        this((src, d) -> javaExtractor.apply(src), (src, d) -> cExtractor.apply(src), checkpoint, registry,
             ElementLimits.DEFAULTS);
    }

    /**
     * Test seam (#2453): deadline-aware Java and C extractors and explicit limits; every other language (C++) keeps
     * its registered extractor.
     */
    public ElementIndexer(Extractor javaExtractor, Extractor cExtractor, Runnable checkpoint,
                          BiFunction<String, String, ParserRegistry.Entry> registry, ElementLimits limits) {
        this(withOverrides(javaExtractor, cExtractor), checkpoint, registry, limits);
    }

    private static Map<String, Extractor> withOverrides(Extractor java, Extractor c) {
        Map<String, Extractor> m = new HashMap<>(ParserRegistry.extractors());
        m.put("java", java);
        m.put("c", c);
        return m;
    }

    /** Extractor per parser language (see {@link ParserRegistry#extractors()}), checkpoint, registry function and limits. */
    public ElementIndexer(Map<String, Extractor> extractors, Runnable checkpoint,
                          BiFunction<String, String, ParserRegistry.Entry> registry, ElementLimits limits) {
        this(extractors, checkpoint, registry, limits, null);
    }

    private ElementIndexer(Map<String, Extractor> extractors, Runnable checkpoint,
                          BiFunction<String, String, ParserRegistry.Entry> registry, ElementLimits limits,
                          ParseWorkerPool pool) {
        this.pool = pool;
        this.extractors = extractors;
        this.checkpoint = checkpoint;
        this.registry = registry;
        this.limits = limits;
    }

    /** The parser the registry chooses for a path, or null (no parser). */
    public ParserRegistry.Entry parserFor(String path, String hLanguage) {
        return registry.apply(path, hLanguage);
    }

    private record Target(long fileId, ParserRegistry.Entry parser) {}

    /**
     * @param fileNodeId a {@code nodes} row of type file
     * @param path       the file's path, used to choose the parser and in messages
     * @param rawBytes   the raw file bytes (UTF-8 for Tree-sitter)
     * @throws IllegalArgumentException if {@code fileNodeId} is missing or not a file node
     */
    public Result indexFile(long fileNodeId, String path, byte[] rawBytes) throws SQLException {
        return indexFile(fileNodeId, path, rawBytes, null);
    }

    /** As {@link #indexFile(long, String, byte[])}; {@code pre} (nullable) is the parse already done by {@link #preExtract}. */
    public Result indexFile(long fileNodeId, String path, byte[] rawBytes, Pre pre) throws SQLException {
        // Steps 1+2: lookups under the read side.
        ParserRegistry.Entry parser = Database.read(() -> {
            Nodes.Entry node = new Nodes(Database.getConnection()).findById(fileNodeId);
            if (node == null) throw new IllegalArgumentException("No node with id " + fileNodeId);
            if (node.typeId() != Nodes.TYPE_FILE) {
                throw new IllegalArgumentException("Node " + fileNodeId + " (" + node.path() + ") is not a file");
            }
            return registry.apply(path, new SourceConfig(Database.getConnection()).getHLanguage(node.projectId()));
        });
        boolean hasExtractor = ParserRegistry.hasExtractor(parser);
        if (!hasExtractor) {
            // No parser (removed/overridden) or no extractor yet: drop stale rows, nothing else.
            if (Database.read(() -> { return hasRows(fileNodeId); })) {
                RefreshDb.gatedTransaction(checkpoint, () -> {
                    Elements el = new Elements(Database.getConnection());
                    el.deleteForFile(fileNodeId);
                    el.deleteParsed(fileNodeId);
                });
            }
            return new NotApplicable();
        }

        // Input limits (#2453) are checked before anything native runs: no marker needed, the failure is recorded.
        String violation = limits.violation(rawBytes);
        if (violation != null) {
            return recordFailure(fileNodeId, parser, violation);
        }

        // Step 3: crash marker (#2451), committed before the native parse, then parse + extract
        // outside any transaction. A native crash leaves the marker behind; the next refresh
        // converts it. Success and failure below overwrite the row.
        if (pre != null && !parser.equals(pre.parser())) pre = null;
        if (pre != null && pre.skipped()) {
            return new Skipped("parse worker stopped after repeated crashes");
        }
        if (pre == null && pool != null && pool.isStopped()) { // a parse already done ahead is used even if the shared limit was reached since
            return new Skipped("parse worker stopped after repeated crashes");
        }
        IN_FLIGHT.add(fileNodeId);
        try {
            return parseAndStore(fileNodeId, path, rawBytes, parser, pre);
        } finally {
            IN_FLIGHT.remove(fileNodeId);
        }
    }

    private Result parseAndStore(long fileNodeId, String path, byte[] rawBytes, ParserRegistry.Entry parser, Pre pre)
            throws SQLException {
        try {
            RefreshDb.gatedTransaction(checkpoint, () -> {
                long parserId = ParserRegistry.parserId(new Parsers(Database.getConnection()), parser);
                new Elements(Database.getConnection()).upsertParsed(fileNodeId, parserId, IN_PROGRESS);
            });
        } catch (SQLException | RuntimeException e) {
            Parsers.clearCache();
            throw e;
        }
        List<Element> elements;
        try {
            if (pre != null) {
                if (pre.error() instanceof RuntimeException re) throw re;
                if (pre.error() instanceof Error er) throw er;
                elements = pre.elements();
            } else {
                elements = extract(parser, rawBytes);
            }
        } catch (ParseWorkerPool.WorkerDiedException e) {
            // crash or kill of the worker (#2452): the supervisor survived, record the cause for this file
            return recordFailure(fileNodeId, parser, e.getMessage());
        } catch (ParseDeadline.ParseTimeoutException e) {
            return recordFailure(fileNodeId, parser, e.getMessage());
        } catch (StackOverflowError e) {
            return recordFailure(fileNodeId, parser, DEEP_NESTING);
        } catch (RuntimeException | LinkageError e) {
            // a native-wrapper exception can hide a deadline expiry or a stack overflow in its cause chain
            for (Throwable c = e.getCause(); c != null; c = c.getCause()) {
                if (c instanceof StackOverflowError) return recordFailure(fileNodeId, parser, DEEP_NESTING);
                if (c instanceof ParseDeadline.ParseTimeoutException t) return recordFailure(fileNodeId, parser, t.getMessage());
            }
            return recordFailure(fileNodeId, parser, failureMessage(path, e));
        }

        // Step 4: success transaction.
        try {
            RefreshDb.gatedTransaction(checkpoint, () -> {
                Elements el = new Elements(Database.getConnection());
                long parserId = ParserRegistry.parserId(new Parsers(Database.getConnection()), parser);
                el.deleteForFile(fileNodeId);
                el.insertAll(fileNodeId, elements);
                el.upsertParsed(fileNodeId, parserId, null);
            });
            return new Indexed(elements.size());
        } catch (Elements.KeyCollisionException e) {
            Parsers.clearCache(); // rolled back: a parser row first inserted here is gone
            return recordFailure(fileNodeId, parser,
                "Duplicate element key in " + path + ": " + e.key());
        } catch (SQLException | RuntimeException e) {
            Parsers.clearCache();
            throw e;
        }
    }

    /** Parses in the worker when there is a usable one, else in this JVM (fallback with one warning). */
    private List<Element> extract(ParserRegistry.Entry parser, byte[] rawBytes) {
        if (pool != null && !pool.isUnavailable()) {
            try {
                return pool.extract(parser.language(), rawBytes, limits.timeoutMs());
            } catch (ParseWorkerPool.WorkerUnavailableException e) {
                if (!fallbackLogged) {
                    fallbackLogged = true;
                    Log.get("parseworker").warning("parse worker unavailable (" + e.getMessage()
                        + "); parsing in-process for the rest of this run, a native crash would end the server");
                }
            }
        }
        return extractors.get(parser.language()).extract(rawBytes, limits.newDeadline());
    }

    private boolean hasRows(long fileId) throws SQLException {
        Elements el = new Elements(Database.getConnection());
        return el.findParsed(fileId) != null || el.countForFile(fileId) > 0;
    }

    private Result recordFailure(long fileId, ParserRegistry.Entry parser, String message) throws SQLException {
        try {
            RefreshDb.gatedTransaction(checkpoint, () -> {
                Elements el = new Elements(Database.getConnection());
                long parserId = ParserRegistry.parserId(new Parsers(Database.getConnection()), parser);
                el.deleteForFile(fileId);
                el.upsertParsed(fileId, parserId, message);
            });
        } catch (SQLException | RuntimeException e) {
            Parsers.clearCache();
            throw e;
        }
        return new Failed(message);
    }

    private static String failureMessage(String path, Throwable e) {
        String m = e.getMessage();
        String name = e instanceof ParseWorkerPool.RemoteExtractException r ? r.remoteName() : e.getClass().getSimpleName();
        return "Cannot extract elements of " + path + ": " + name
            + (m == null || m.isBlank() ? "" : ": " + m);
    }
}
