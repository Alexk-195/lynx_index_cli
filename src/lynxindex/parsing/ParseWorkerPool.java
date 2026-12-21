// @file_purpose ParseWorkerPool: supervisor of the long-lived child JVM that parses files (spawn, protocol, per-file kill deadline, respawn, crash storm guard).
// @keywords ParseWorkerPool ParseWorkerMain supervisor child JVM spawn respawn destroyForcibly deadline crash storm guard hs_err Xmx WorkerDiedException WorkerUnavailableException defaultCommand classpath lynx.treesitter.dir
package lynxindex.parsing;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.lang.ProcessBuilder.Redirect;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Logger;
import lynxindex.Log;

/**
 * Supervisor of ONE parse worker process (ticket 2452; the refresh task is single-threaded). The worker
 * ({@link ParseWorkerMain}) is spawned lazily on the first {@link #extract}, kept until {@link #close}, and respawned
 * after it died. The supervisor owns the database; the worker only parses.
 *
 * <ul>
 * <li><b>Deadline:</b> if no reply arrives within {@code hardTimeoutMs}, the process is killed
 *     ({@code destroyForcibly}) and {@link WorkerDiedException} reports "timed out".</li>
 * <li><b>Crash:</b> end of stream without a reply (the exit code is 134 with core dumps, 1 with
 *     {@code -XX:-CreateCoredumpOnCrash}, 137 after our kill) is reported as {@link WorkerDiedException} "crashed",
 *     naming the hs_err file when the JVM wrote one. The next call respawns.</li>
 * <li><b>Storm guard:</b> after {@code maxDeaths} deaths in this pool's life (one refresh) {@link #isStopped()}
 *     becomes true and the caller stops element indexing for the rest of the run.</li>
 * <li><b>Unavailable:</b> a worker that cannot be started or never says ready is {@link WorkerUnavailableException};
 *     the caller falls back to the in-process path.</li>
 * </ul>
 * Not thread safe beyond serialising calls ({@link #extract} is synchronized).
 */
public final class ParseWorkerPool implements AutoCloseable {
    private static final Logger LOG = Log.get("parseworker");
    /** Time the worker gets to start and say ready (JVM start plus class load takes about 120 ms). */
    static final long STARTUP_TIMEOUT_MS = 30_000;

    /** The worker died while parsing a file (crash, kill, protocol breakdown); the message is recorded in parsed_files.error. */
    public static final class WorkerDiedException extends RuntimeException {
        private static final long serialVersionUID = 1L;
        private final boolean timedOut;
        WorkerDiedException(String message, boolean timedOut) {
            super(message);
            this.timedOut = timedOut;
        }
        public boolean timedOut() { return timedOut; }
    }

    /** The worker process could not be started or did not become ready. */
    public static final class WorkerUnavailableException extends RuntimeException {
        private static final long serialVersionUID = 1L;
        WorkerUnavailableException(String message, Throwable cause) { super(message, cause); }
    }

    /** The worker reported an exception of the extractor (not a stack overflow or deadline). */
    public static final class RemoteExtractException extends RuntimeException {
        private static final long serialVersionUID = 1L;
        private final String remoteName;
        RemoteExtractException(String remoteName, String message) {
            super(message);
            this.remoteName = remoteName == null ? "Exception" : remoteName;
        }
        /** Simple name of the exception class thrown in the worker. */
        public String remoteName() { return remoteName; }
    }

    private final List<String> command;
    private final long hardTimeoutMs;
    private final int maxDeaths;
    private final Path hsErrDir;
    private final Path stderrFile;
    private final ScheduledExecutorService watchdog = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "parse-worker-watchdog");
        t.setDaemon(true);
        return t;
    });

    private Process process;
    private DataOutputStream toWorker;
    private DataInputStream fromWorker;
    private int deaths;
    /** Death counter shared by all pools of one parallel refresh (nullable: this pool counts alone). */
    private final java.util.concurrent.atomic.AtomicInteger sharedDeaths;
    private boolean stopped;
    private boolean unavailable;
    private boolean closed;
    private int spawns;

    /**
     * @param command       full command line of the worker (see {@link #defaultCommand}; tests pass a fake worker)
     * @param hardTimeoutMs kill the worker when one file takes longer (0 = never)
     * @param maxDeaths     crash storm limit: after this many deaths the pool is stopped (0 = no limit)
     * @param hsErrDir      directory where the worker's JVM writes {@code hs_err_parser_<pid>.log} (nullable: no evidence lookup);
     *                      the worker's stderr goes to {@code parser_worker.log} there
     */
    public ParseWorkerPool(List<String> command, long hardTimeoutMs, int maxDeaths, Path hsErrDir) {
        this(command, hardTimeoutMs, maxDeaths, hsErrDir, null);
    }

    /**
     * As above; {@code sharedDeaths} (nullable) is one counter for all pools of a parallel refresh: the storm limit then
     * applies to the sum of their deaths and a pool stops as soon as the sum reaches the limit (ticket 3500).
     */
    public ParseWorkerPool(List<String> command, long hardTimeoutMs, int maxDeaths, Path hsErrDir,
                           java.util.concurrent.atomic.AtomicInteger sharedDeaths) {
        this.sharedDeaths = sharedDeaths;
        this.command = List.copyOf(command);
        this.hardTimeoutMs = hardTimeoutMs;
        this.maxDeaths = maxDeaths;
        this.hsErrDir = hsErrDir;
        this.stderrFile = hsErrDir == null ? null : hsErrDir.resolve("parser_worker.log");
    }

    /**
     * The command that starts {@link ParseWorkerMain} with the same classpath and Tree-sitter directory as this JVM.
     * Classpath: the location of the lynxindex classes (compiled directory or jar) plus {@code java.class.path}: this
     * works from {@code ./run.sh} (build dir), the packaged jar, and the JUnit console launcher (whose own class path
     * is only the launcher jar while the tests run from a custom class loader).
     *
     * @param xmx       worker heap cap, for example {@code 512m}
     * @param hsErrDir  where hs_err files go (must exist)
     * @param extraJvmArgs additional JVM arguments (tests: the hook property); may be empty
     */
    public static List<String> defaultCommand(String xmx, Path hsErrDir, List<String> extraJvmArgs) {
        List<String> c = new ArrayList<>();
        c.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
        c.add("--enable-native-access=ALL-UNNAMED");
        c.add("-Xmx" + xmx);
        c.add("-XX:-CreateCoredumpOnCrash");
        c.add("-XX:+DisplayVMOutputToStderr");
        c.add("-XX:ErrorFile=" + hsErrDir.resolve("hs_err_parser_%p.log"));
        c.add("-D" + TreeSitter.DIR_PROPERTY + "=" + TreeSitter.libraryDir().toAbsolutePath());
        c.addAll(extraJvmArgs);
        c.add("-cp");
        c.add(workerClassPath());
        c.add(ParseWorkerMain.class.getName());
        return c;
    }

    /** Class path for the child: where the lynxindex classes are loaded from, then the parent's class path. */
    static String workerClassPath() {
        Set<String> parts = new LinkedHashSet<>();
        try {
            parts.add(Path.of(ParseWorkerMain.class.getProtectionDomain().getCodeSource().getLocation().toURI())
                .toAbsolutePath().toString());
        } catch (URISyntaxException | RuntimeException e) {
            // fall back to java.class.path alone
        }
        String cp = System.getProperty("java.class.path", "");
        for (String p : cp.split(File.pathSeparator)) {
            if (!p.isBlank()) parts.add(Path.of(p).toAbsolutePath().toString());
        }
        return String.join(File.pathSeparator, parts);
    }

    /** True once the crash storm limit was reached: the caller must stop element indexing for this run. */
    public synchronized boolean isStopped() {
        return stopped || (sharedDeaths != null && maxDeaths > 0 && sharedDeaths.get() >= maxDeaths);
    }

    /** True when the worker could not be started; the caller uses the in-process path. */
    public synchronized boolean isUnavailable() { return unavailable; }

    /** Number of worker deaths (crashes and kills) so far. */
    public synchronized int deaths() { return deaths; }

    /** Number of processes spawned so far. */
    public synchronized int spawns() { return spawns; }

    /**
     * Parses one file in the worker.
     *
     * @param softTimeoutMs the cooperative deadline passed to the worker's extractor (0 = none)
     * @return the elements
     * @throws ParseDeadline.ParseTimeoutException the worker's own deadline expired
     * @throws StackOverflowError the extraction overflowed the stack in the worker
     * @throws RemoteExtractException the extractor threw
     * @throws WorkerDiedException the worker crashed or was killed on this file
     * @throws WorkerUnavailableException no worker could be started (also for every later call)
     */
    public synchronized List<Element> extract(String language, byte[] data, long softTimeoutMs) {
        if (closed) throw new WorkerUnavailableException("parse worker pool is closed", null);
        if (unavailable) throw new WorkerUnavailableException("parse worker not available", null);
        if (isStopped()) throw new WorkerDiedException("parse worker stopped after " + deaths + " deaths", false);
        ensureProcess();
        Process p = process;
        AtomicBoolean killed = new AtomicBoolean();
        ScheduledFuture<?> timer = armKill(p, killed, hardTimeoutMs);
        try {
            WorkerProtocol.writeRequest(toWorker, language, softTimeoutMs, data);
            WorkerProtocol.Reply r = WorkerProtocol.readReply(fromWorker);
            cancel(timer);
            switch (r.status()) {
                case WorkerProtocol.OK:
                    return r.elements();
                case WorkerProtocol.TIMEOUT:
                    throw new ParseDeadline.ParseTimeoutException(r.budgetMs());
                case WorkerProtocol.DEEP:
                    throw new StackOverflowError();
                default:
                    if ("OutOfMemoryError".equals(r.errorName())) {
                        // the worker halts itself after this reply; the next call respawns it
                        endProcess(false);
                        throw new WorkerDiedException("parser process ran out of memory (heap cap) while parsing this file", false);
                    }
                    throw new RemoteExtractException(r.errorName(), r.errorMessage());
            }
        } catch (IOException e) {
            cancel(timer);
            throw died(p, killed.get(), e);
        } finally {
            cancel(timer);
        }
    }

    private static void cancel(ScheduledFuture<?> f) {
        if (f != null) f.cancel(false);
    }

    private ScheduledFuture<?> armKill(Process p, AtomicBoolean killed, long ms) {
        if (ms <= 0) return null;
        return watchdog.schedule(() -> {
            killed.set(true);
            p.destroyForcibly();
        }, ms, TimeUnit.MILLISECONDS);
    }

    private WorkerDiedException died(Process p, boolean killedByUs, IOException cause) {
        long pid = p.pid();
        if (!killedByUs) {
            // Let a crashing JVM finish writing its hs_err file: drain what it still prints (the fatal error banner
            // can reach stdout) until it exits; the watchdog kills it if that takes more than 10 s.
            AtomicBoolean late = new AtomicBoolean();
            ScheduledFuture<?> t = armKill(p, late, 10_000);
            try {
                byte[] sink = new byte[8192];
                while (fromWorker != null && fromWorker.read(sink) >= 0) {
                    // discard
                }
            } catch (IOException ignored) {
                // pipe closed
            } finally {
                cancel(t);
            }
        }
        endProcess(true);
        Integer exit = null;
        try {
            if (p.waitFor(5, TimeUnit.SECONDS)) exit = p.exitValue();
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        }
        deaths++;
        String msg;
        if (killedByUs) {
            msg = "parser timed out (killed after " + hardTimeoutMs + " ms) while parsing this file";
        } else {
            msg = "parser process crashed (exit " + (exit == null ? "unknown" : exit) + ") while parsing this file";
            Path hs = hsErrDir == null ? null : hsErrDir.resolve("hs_err_parser_" + pid + ".log");
            if (hs != null && Files.isRegularFile(hs)) {
                msg += "; see " + hs;
            }
        }
        LOG.warning(msg + " (worker pid " + pid + ", death " + deaths + (cause.getMessage() == null ? "" : ", " + cause.getMessage()) + ")");
        int totalDeaths = sharedDeaths == null ? deaths : sharedDeaths.incrementAndGet();
        if (maxDeaths > 0 && totalDeaths >= maxDeaths && !stopped) {
            stopped = true;
            LOG.severe("parse worker died " + totalDeaths + " times in this run; element indexing is stopped for the rest of the run");
        }
        return new WorkerDiedException(msg, killedByUs);
    }

    private void ensureProcess() {
        if (process != null && process.isAlive()) return;
        endProcess(true);
        ProcessBuilder pb = new ProcessBuilder(command);
        if (stderrFile != null) {
            pb.redirectError(Redirect.appendTo(stderrFile.toFile()));
        } else {
            pb.redirectError(Redirect.DISCARD);
        }
        Process p;
        try {
            p = pb.start();
        } catch (IOException | RuntimeException e) {
            unavailable = true;
            LOG.warning("cannot start the parse worker (" + e.getMessage() + "); element parsing runs in-process");
            throw new WorkerUnavailableException("cannot start parse worker: " + e.getMessage(), e);
        }
        spawns++;
        process = p;
        toWorker = new DataOutputStream(new BufferedOutputStream(p.getOutputStream(), 1 << 16));
        fromWorker = new DataInputStream(new BufferedInputStream(p.getInputStream(), 1 << 16));
        AtomicBoolean killed = new AtomicBoolean();
        ScheduledFuture<?> timer = armKill(p, killed, STARTUP_TIMEOUT_MS);
        try {
            int magic = fromWorker.readInt();
            if (magic != WorkerProtocol.READY_MAGIC) throw new IOException("bad ready magic 0x" + Integer.toHexString(magic));
        } catch (IOException e) {
            endProcess(true);
            unavailable = true;
            LOG.warning("parse worker did not become ready (" + e.getMessage() + "); element parsing runs in-process");
            throw new WorkerUnavailableException("parse worker did not become ready: " + e.getMessage(), e);
        } finally {
            cancel(timer);
        }
    }

    /** Drops the current process: kills it when {@code kill}, else lets it exit on its own for a moment. */
    private void endProcess(boolean kill) {
        Process p = process;
        process = null;
        if (p == null) return;
        try {
            if (toWorker != null) toWorker.close();
        } catch (IOException ignored) {
            // the pipe is gone
        }
        try {
            if (fromWorker != null) fromWorker.close();
        } catch (IOException ignored) {
            // ditto
        }
        toWorker = null;
        fromWorker = null;
        if (kill) {
            p.destroyForcibly();
        } else {
            try {
                if (!p.waitFor(2, TimeUnit.SECONDS)) p.destroyForcibly();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                p.destroyForcibly();
            }
        }
    }

    /** Ends the worker (stdin EOF, then kill if it does not exit) and the watchdog. Idempotent. */
    @Override
    public synchronized void close() {
        if (closed) return;
        closed = true;
        Process p = process;
        if (p != null) {
            try {
                if (toWorker != null) toWorker.close();
                if (!p.waitFor(2, TimeUnit.SECONDS)) p.destroyForcibly();
            } catch (IOException | RuntimeException e) {
                p.destroyForcibly();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                p.destroyForcibly();
            }
            process = null;
        }
        watchdog.shutdownNow();
    }
}
