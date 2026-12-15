// @file_purpose Central logging helper on java.util.logging: logger hierarchy lynxindex.<component>, rotating FileHandler, stderr console handler, one-line formatter.
// @keywords Log.get Log.init java.util.logging FileHandler rotation lynx_index.log log_file log_level log_enabled log_max_bytes log_max_files OneLineFormatter unwritable log path fallback
package lynxindex;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.logging.ConsoleHandler;
import java.util.logging.FileHandler;
import java.util.logging.Formatter;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

/**
 * Thin helper around {@code java.util.logging} (JDK only).
 *
 * <p>All loggers live under {@code lynxindex}; obtain one with {@link #get(String)}, e.g.
 * {@code Log.get("meili")} yields {@code lynxindex.meili}.
 * {@link #init} attaches a rotating {@link FileHandler} (config {@code log_*}) and a console
 * handler on stderr. It is idempotent (re-init replaces the handlers) and never throws: a log
 * file that cannot be opened produces a warning on stderr and console-only logging.
 *
 * <p>Rotation: the file name gets a {@code .%g} generation before its extension
 * ({@code lynx_index.log} becomes {@code lynx_index.0.log}, {@code lynx_index.1.log}, ...).
 * Never log secrets (API keys, Authorization headers) or full chunk contents.
 */
public final class Log {
    /** Root logger name of the application. */
    public static final String ROOT = "lynxindex";

    private static Handler fileHandler;
    private static Handler consoleHandler;
    private static String activeLogFile;
    /** True while a full-screen UI owns the terminal: the stderr handler is detached (ticket 1964). */
    private static boolean consoleSuspended;

    private Log() {}

    /** Returns the logger {@code lynxindex.<component>}. */
    public static Logger get(String component) {
        return Logger.getLogger(ROOT + "." + component);
    }

    /** Initialises logging from the configuration; see {@link #init(String, String, boolean, int, int)}. */
    public static synchronized boolean init(LynxIndexConfiguration config) {
        String file = config.log_file;
        if (file != null && !file.isBlank()) {
            Path p = Paths.get(file);
            if (!p.isAbsolute()) {
                Path dbDir = Paths.get(config.database_name).toAbsolutePath().getParent();
                p = dbDir == null ? p : dbDir.resolve(p);
            }
            file = p.toString();
        }
        return init(file, config.get_log_level(), config.get_log_enabled(),
                config.get_log_max_bytes(), config.get_log_max_files());
    }

    /**
     * Initialises (or re-initialises) logging.
     *
     * @param file     log file path (may be null/blank: console only)
     * @param level    level name (invalid -> INFO)
     * @param fileEnabled whether to write the log file
     * @return true if the log file is active, false if console-only (disabled or could not be opened)
     */
    public static synchronized boolean init(String file, String level, boolean fileEnabled,
                                            int maxBytes, int maxFiles) {
        Logger root = Logger.getLogger(ROOT);
        shutdown();
        Level lvl;
        try {
            lvl = Level.parse(level == null ? "INFO" : level.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            lvl = Level.INFO;
        }
        root.setLevel(lvl);
        root.setUseParentHandlers(false);

        consoleHandler = new ConsoleHandler(); // writes to System.err
        consoleHandler.setLevel(Level.ALL);
        consoleHandler.setFormatter(new OneLineFormatter());
        if (!consoleSuspended) root.addHandler(consoleHandler);

        boolean ok = false;
        if (fileEnabled && file != null && !file.isBlank()) {
            try {
                Path p = Paths.get(file).toAbsolutePath();
                if (p.getParent() != null) Files.createDirectories(p.getParent());
                FileHandler fh = new FileHandler(rotationPattern(p.toString()),
                        Math.max(1000, maxBytes), Math.max(1, maxFiles), true);
                fh.setLevel(Level.ALL);
                fh.setFormatter(new OneLineFormatter());
                fh.setEncoding("UTF-8");
                root.addHandler(fh);
                fileHandler = fh;
                activeLogFile = p.toString();
                ok = true;
            } catch (IOException | RuntimeException e) {
                System.err.println("[Log] WARNING: cannot open log file '" + file
                        + "', logging to console only: " + e.getMessage());
            }
        }
        return ok;
    }

    /** Closes the handlers installed by {@link #init}. */
    public static synchronized void shutdown() {
        Logger root = Logger.getLogger(ROOT);
        for (Handler h : new Handler[] {fileHandler, consoleHandler}) {
            if (h != null) {
                root.removeHandler(h);
                if (h == fileHandler) h.close(); else h.flush();
            }
        }
        fileHandler = null;
        consoleHandler = null;
        activeLogFile = null;
    }

    /**
     * Detaches ({@code true}) or re-attaches ({@code false}) the stderr console handler, leaving
     * the log file untouched. The TUI (ticket 1964) suspends it while the full-screen UI is up,
     * because records written to stderr would corrupt the screen. The state survives a re-{@link #init}.
     */
    public static synchronized void setConsoleSuspended(boolean suspended) {
        if (consoleSuspended == suspended) return;
        consoleSuspended = suspended;
        if (consoleHandler == null) return;
        Logger root = Logger.getLogger(ROOT);
        if (suspended) {
            consoleHandler.flush();
            root.removeHandler(consoleHandler);
        } else {
            root.addHandler(consoleHandler);
        }
    }

    /** True while the stderr console handler is suspended, see {@link #setConsoleSuspended}. */
    public static synchronized boolean isConsoleSuspended() { return consoleSuspended; }

    /** Flushes the file handler (useful in tests). */
    public static synchronized void flush() {
        if (fileHandler != null) fileHandler.flush();
    }

    /** Returns the absolute log file path in use, or null if console-only. */
    public static synchronized String activeLogFile() { return activeLogFile; }

    /** Builds the FileHandler pattern: escapes '%' and inserts the generation before the extension. */
    static String rotationPattern(String path) {
        String s = path.replace("%", "%%");
        int slash = Math.max(s.lastIndexOf('/'), s.lastIndexOf('\\'));
        int dot = s.lastIndexOf('.');
        return dot > slash + 1 ? s.substring(0, dot) + ".%g" + s.substring(dot) : s + ".%g";
    }

    /** One line per record: timestamp level logger message (+ stack trace for throwables). */
    static final class OneLineFormatter extends Formatter {
        private static final DateTimeFormatter TS =
                DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS").withZone(ZoneId.systemDefault());

        @Override
        public String format(LogRecord r) {
            StringBuilder sb = new StringBuilder();
            sb.append(TS.format(Instant.ofEpochMilli(r.getMillis()))).append(' ')
              .append(r.getLevel().getName()).append(' ')
              .append(r.getLoggerName()).append(' ')
              .append(formatMessage(r)).append('\n');
            if (r.getThrown() != null) {
                StringWriter sw = new StringWriter();
                r.getThrown().printStackTrace(new PrintWriter(sw));
                sb.append(sw);
            }
            return sb.toString();
        }
    }
}
