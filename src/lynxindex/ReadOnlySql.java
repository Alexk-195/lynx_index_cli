// @file_purpose Read-only SQL for the db_query tool: single-SELECT string guard, hardened dedicated read-only SQLite connection, row limit, timeout, text table
// @keywords ReadOnlySql db_query SELECT guard SQLITE_LIMIT_ATTACHED setReadOnly query_only busy_timeout setMaxRows interrupt cell truncated Rejected
package lynxindex;

import org.sqlite.SQLiteConfig;
import org.sqlite.SQLiteConnection;
import org.sqlite.SQLiteLimits;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Read-only SQL over the index database (ticket 2480), used by the {@code db_query} command.
 *
 * <p>Defence in depth, in the order it is applied:
 * <ol>
 *   <li>{@link #check} (string guard, clear message): exactly one {@code SELECT} or
 *       {@code WITH ... SELECT}; no second statement; none of the write/DDL/ATTACH/PRAGMA/extension
 *       keywords outside string literals and quoted identifiers.</li>
 *   <li>{@link #openReadOnly} (engine): a <b>dedicated second connection</b> opened
 *       {@code SQLITE_OPEN_READONLY} (writes fail even after {@code PRAGMA query_only = OFF}),
 *       {@code SQLITE_LIMIT_ATTACHED = 0} (ATTACH fails; read-only mode alone still allows it, ticket 2370),
 *       {@code PRAGMA query_only = ON} as an extra layer, extension loading left disabled,
 *       a busy timeout, and length limits on SQL text and values.</li>
 *   <li>{@link #run}: row limit (fetches {@code limit + 1} rows to tell whether it cut the result),
 *       a wall-clock timeout that interrupts the statement, and a cell-width cap on the output.</li>
 * </ol>
 * The connection is opened per call and closed afterwards, so it never outlives the read-lane
 * hold of the command and keeps no WAL snapshot between calls.
 */
public final class ReadOnlySql {

    /** Default and maximum number of rows returned. */
    public static final int DEFAULT_LIMIT = 200;
    public static final int MAX_LIMIT = 1000;
    /** Longest cell text shown, in characters; longer values are cut and marked with "...". */
    public static final int CELL_WIDTH = 200;
    /** Wall-clock bound of one query. */
    public static final long TIMEOUT_MS = 5_000;
    /** Key of the config entry that bounds the element lookups (find_element, outline, read_element). */
    public static final String ELEMENT_TIMEOUT_KEY = "database.query_timeout_seconds";
    private static volatile long elementTimeoutMs = TIMEOUT_MS;

    /** Applies config {@code database_query_timeout_seconds} (already validated by the typed accessor); a non-positive value keeps the default. */
    public static void configureElementTimeout(long seconds) {
        elementTimeoutMs = seconds > 0 ? seconds * 1000 : TIMEOUT_MS;
    }

    /** Wall-clock bound of one element lookup, from config. */
    public static long elementTimeoutMs() { return elementTimeoutMs; }

    /** How long the read-only connection waits for a locked database before SQLITE_BUSY. */
    public static final int BUSY_TIMEOUT_MS = 2_000;
    /** Longest accepted SQL text. */
    public static final int MAX_SQL_CHARS = 20_000;
    /** SQLITE_LIMIT_LENGTH: longest string/blob a query may build (blocks {@code zeroblob(1e9)}). */
    private static final int MAX_VALUE_BYTES = 16_000_000;

    private ReadOnlySql() { }

    /** A statement refused by the guard or an engine limit; the message is shown to the caller. */
    public static final class Rejected extends Exception {
        public Rejected(String message) {
            super(message);
        }
    }

    // =====================================================================
    // String guard
    // =====================================================================

    private static final Set<String> FORBIDDEN = Set.of(
        "INSERT", "UPDATE", "DELETE", "DROP", "CREATE", "ALTER", "ATTACH", "DETACH", "PRAGMA",
        "VACUUM", "REINDEX", "ANALYZE", "BEGIN", "COMMIT", "ROLLBACK", "SAVEPOINT", "RELEASE",
        "LOAD_EXTENSION");

    /**
     * Checks that {@code sql} is a single read-only statement and returns it normalised (comments
     * replaced by a space, trailing {@code ;} removed). The engine protections still apply
     * afterwards; this check exists for a clear message and to cut the attack surface.
     *
     * @throws Rejected with a user-facing reason
     */
    public static String check(String sql) throws Rejected {
        if (sql == null || sql.isBlank()) throw new Rejected("empty SQL: give a SELECT statement");
        if (sql.length() > MAX_SQL_CHARS) {
            throw new Rejected("SQL too long (" + sql.length() + " chars, max " + MAX_SQL_CHARS + ")");
        }
        StringBuilder out = new StringBuilder(sql.length());
        List<String> words = new ArrayList<>();
        boolean ended = false;      // a ';' was seen: only blanks and comments may follow
        int n = sql.length();
        int i = 0;
        char prevSignificant = 0;
        while (i < n) {
            char c = sql.charAt(i);
            if (c == '-' && i + 1 < n && sql.charAt(i + 1) == '-') {
                while (i < n && sql.charAt(i) != '\n') i++;
                out.append(' ');
                continue;
            }
            if (c == '/' && i + 1 < n && sql.charAt(i + 1) == '*') {
                int end = sql.indexOf("*/", i + 2);
                i = end < 0 ? n : end + 2;
                out.append(' ');
                continue;
            }
            if (Character.isWhitespace(c)) {
                out.append(c);
                i++;
                continue;
            }
            if (ended) {
                throw new Rejected("only a single statement is allowed (found text after ';')");
            }
            if (c == '\'' || c == '"' || c == '`' || c == '[') {
                char close = c == '[' ? ']' : c;
                int j = i + 1;
                while (j < n) {
                    if (sql.charAt(j) == close) {
                        if (close != ']' && j + 1 < n && sql.charAt(j + 1) == close) { j += 2; continue; }
                        break;
                    }
                    j++;
                }
                if (j >= n) throw new Rejected("unterminated quote (" + c + ")");
                out.append(sql, i, j + 1);
                i = j + 1;
                prevSignificant = close;
                continue;
            }
            if (c == ';') {
                ended = true;
                i++;
                continue;
            }
            if (Character.isLetter(c) || c == '_') {
                int j = i;
                while (j < n && (Character.isLetterOrDigit(sql.charAt(j)) || sql.charAt(j) == '_')) j++;
                String word = sql.substring(i, j);
                if (prevSignificant != '.') words.add(word.toUpperCase(Locale.ROOT));
                if (word.equalsIgnoreCase("replace") && prevSignificant != '.' && !nextIsParen(sql, j)) {
                    words.set(words.size() - 1, "REPLACE_STATEMENT");
                }
                out.append(word);
                i = j;
                prevSignificant = 'a';
                continue;
            }
            out.append(c);
            prevSignificant = c;
            i++;
        }
        if (words.isEmpty()) throw new Rejected("empty SQL: give a SELECT statement");
        String first = words.get(0);
        if (!first.equals("SELECT") && !first.equals("WITH")) {
            throw new Rejected("only a single SELECT (or WITH ... SELECT) is allowed, got " + first);
        }
        for (String w : words) {
            if (FORBIDDEN.contains(w) || w.equals("REPLACE_STATEMENT")) {
                String shown = w.equals("REPLACE_STATEMENT") ? "REPLACE" : w;
                throw new Rejected(shown + " is not allowed: " + PN.db_query + " is read-only (single SELECT only)");
            }
        }
        return out.toString().strip();
    }

    private static boolean nextIsParen(String sql, int from) {
        for (int k = from; k < sql.length(); k++) {
            char c = sql.charAt(k);
            if (!Character.isWhitespace(c)) return c == '(';
        }
        return false;
    }

    // =====================================================================
    // Hardened connection
    // =====================================================================

    /**
     * Opens a second, hardened, read-only connection to {@code dbPath}. See the class comment for
     * the layers. Only a file database can be opened this way.
     */
    public static Connection openReadOnly(String dbPath) throws SQLException {
        if (dbPath == null || dbPath.isBlank() || dbPath.startsWith(":") || dbPath.contains("mode=memory")) {
            throw new SQLException("read-only SQL needs a file database (this one is in memory)");
        }
        SQLiteConfig cfg = new SQLiteConfig();
        cfg.setReadOnly(true);
        cfg.setBusyTimeout(BUSY_TIMEOUT_MS);
        Connection conn = DriverManager.getConnection("jdbc:sqlite:" + dbPath, cfg.toProperties());
        try {
            var db = conn.unwrap(SQLiteConnection.class).getDatabase();
            db.limit(SQLiteLimits.SQLITE_LIMIT_ATTACHED.getId(), 0);
            db.limit(SQLiteLimits.SQLITE_LIMIT_LENGTH.getId(), MAX_VALUE_BYTES);
            db.limit(SQLiteLimits.SQLITE_LIMIT_SQL_LENGTH.getId(), MAX_SQL_CHARS * 4);
            try (Statement st = conn.createStatement()) {
                st.execute("PRAGMA query_only = ON");
            }
        } catch (SQLException | RuntimeException e) {
            try { conn.close(); } catch (SQLException ignored) { }
            throw e;
        }
        return conn;
    }

    // =====================================================================
    // Run + format
    // =====================================================================

    private static final ScheduledExecutorService WATCHDOG = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "db-query-watchdog");
        t.setDaemon(true);
        return t;
    });

    /**
     * Arms the wall-clock watchdog for {@code st}: after {@code timeoutMs} it sets {@code timedOut} and cancels
     * the statement. The caller cancels the returned task when the statement finishes (shared by the element
     * tools, ticket 2441).
     */
    public static java.util.concurrent.ScheduledFuture<?> watch(Statement st, AtomicBoolean timedOut, long timeoutMs) {
        return WATCHDOG.schedule(() -> {
            timedOut.set(true);
            try { st.cancel(); } catch (SQLException ignored) { }
        }, timeoutMs, TimeUnit.MILLISECONDS);
    }

    /** Runs {@code sql} with the default timeout; see {@link #run(String, String, int, long)}. */
    public static String run(String dbPath, String sql, int limit) throws Rejected, SQLException {
        return run(dbPath, sql, limit, TIMEOUT_MS);
    }

    /**
     * Guards, runs and formats one query on a fresh read-only connection.
     *
     * @param limit     requested row limit; values above {@link #MAX_LIMIT} are capped (and reported)
     * @param timeoutMs wall-clock bound; the statement is interrupted when it is exceeded
     * @return header row, separator, rows and a footer line with the row count and whether the limit was hit
     * @throws Rejected for a refused statement or a bad limit
     * @throws SQLException for an SQL error or the timeout (message names the timeout)
     */
    public static String run(String dbPath, String sql, int limit, long timeoutMs) throws Rejected, SQLException {
        if (limit < 1) throw new Rejected("limit must be at least 1 (default " + DEFAULT_LIMIT + ", max " + MAX_LIMIT + ")");
        boolean capped = limit > MAX_LIMIT;
        int effective = Math.min(limit, MAX_LIMIT);
        String statement = check(sql);

        try (Connection conn = openReadOnly(dbPath);
             Statement st = conn.createStatement()) {
            st.setMaxRows(effective + 1);
            AtomicBoolean timedOut = new AtomicBoolean(false);
            var task = WATCHDOG.schedule(() -> {
                timedOut.set(true);
                try { st.cancel(); } catch (SQLException ignored) { }
            }, timeoutMs, TimeUnit.MILLISECONDS);
            try {
                if (!st.execute(statement)) throw new Rejected("statement returned no result set");
                try (ResultSet rs = st.getResultSet()) {
                    return format(rs, effective, capped);
                }
            } catch (SQLException e) {
                if (timedOut.get()) {
                    throw new SQLException("query stopped after " + (timeoutMs / 1000.0) + " s timeout; "
                        + "narrow it (WHERE on an indexed column, join on ids) or add LIMIT");
                }
                throw e;
            } finally {
                task.cancel(false);
            }
        }
    }

    /** Formats {@code rs} as the text table of {@code db_query} (also used by reports). */
    static String format(ResultSet rs, int limit, boolean capped) throws SQLException {
        ResultSetMetaData meta = rs.getMetaData();
        int cols = meta.getColumnCount();
        String[] headers = new String[cols];
        for (int i = 0; i < cols; i++) headers[i] = cell(meta.getColumnLabel(i + 1), new int[1]);
        List<String[]> rows = new ArrayList<>();
        int[] truncated = new int[1];
        boolean more = false;
        while (rs.next()) {
            if (rows.size() == limit) { more = true; break; }
            String[] row = new String[cols];
            for (int i = 0; i < cols; i++) row[i] = cell(rs.getString(i + 1), truncated);
            rows.add(row);
        }
        int[] widths = new int[cols];
        for (int i = 0; i < cols; i++) widths[i] = headers[i].length();
        for (String[] row : rows) {
            for (int i = 0; i < cols; i++) widths[i] = Math.max(widths[i], row[i].length());
        }
        StringBuilder sb = new StringBuilder();
        appendRow(sb, headers, widths);
        for (int i = 0; i < cols; i++) {
            if (i > 0) sb.append("-+-");
            sb.append("-".repeat(widths[i]));
        }
        sb.append('\n');
        for (String[] row : rows) appendRow(sb, row, widths);
        sb.append('(').append(rows.size()).append(rows.size() == 1 ? " row" : " rows");
        if (more) {
            sb.append("; limit ").append(limit).append(" hit, more rows exist: narrow the query")
              .append(limit < MAX_LIMIT ? " or raise limit (max " + MAX_LIMIT + ")" : "");
        } else {
            sb.append("; limit ").append(limit).append(" not hit");
        }
        if (capped) sb.append("; requested limit capped to ").append(MAX_LIMIT);
        sb.append(')');
        if (truncated[0] > 0) {
            sb.append("\nnote: ").append(truncated[0]).append(" cell(s) cut at ").append(CELL_WIDTH)
              .append(" characters (marked ...); read the rest with substr(col, ").append(CELL_WIDTH).append(" + 1, ")
              .append(CELL_WIDTH).append(")");
        }
        return sb.toString();
    }

    private static void appendRow(StringBuilder sb, String[] values, int[] widths) {
        for (int i = 0; i < values.length; i++) {
            if (i > 0) sb.append(" | ");
            sb.append(values[i]);
            if (i < values.length - 1) sb.append(" ".repeat(widths[i] - values[i].length()));
        }
        sb.append('\n');
    }

    /** One cell as a single line: NULL shown as NULL, newlines/tabs escaped, cut at {@link #CELL_WIDTH}. */
    private static String cell(String value, int[] truncatedCount) {
        if (value == null) return "NULL";
        String s = value;
        boolean cut = s.length() > CELL_WIDTH;
        if (cut) {
            truncatedCount[0]++;
            s = s.substring(0, CELL_WIDTH);
        }
        s = s.replace("\r", "\\r").replace("\n", "\\n").replace("\t", "\\t");
        return cut ? s + "..." : s;
    }
}
