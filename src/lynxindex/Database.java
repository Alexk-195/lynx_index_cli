// @file_purpose Shared database connection singleton, initialized from LynxIndexConfiguration
// @keywords database singleton SQLite connection inTransaction TxAction commit rollback wal_checkpoint shutdown DbGate acquireRead acquireWrite writeChunk read gate check proxy violations
package lynxindex;

import java.sql.Connection;
import java.sql.SQLException;

public class Database {

    /**
     * Functional interface for actions that run within a database transaction, with automatic commit/rollback.
     */
    @FunctionalInterface
    public interface TxAction<T> {
        T run() throws SQLException;
    }

    /**
     * Functional interface for void actions that run within a database transaction, with automatic commit/rollback.
     */
    @FunctionalInterface
    public interface TxVoid {
        void run() throws SQLException;
    }

    private static final String DEFAULT_DB_PATH = "lynx_index.db";

    private static Connection connection = null;
    private static String currentDbPath = null;
    private static boolean shutdownHookInstalled = false;
    /**
     * True while an {@link AppRuntime} owns the process shutdown: its own hook stops MCP and
     * background work first and closes the database last, so this class's hook must not close
     * the connection underneath still-running requests (JVM hooks run concurrently).
     */
    private static volatile boolean shutdownOwnedByRuntime = false;

    /** See {@link #shutdownOwnedByRuntime}; set by {@link AppRuntime#installShutdownHook()}. */
    static void setShutdownOwnedByRuntime(boolean owned) {
        shutdownOwnedByRuntime = owned;
    }

    /**
     * The reader-priority gate all DB access goes through, foreground and background alike
     * (ticket 1975, DESIGN.md §9b). Read-lane commands hold the read side for the whole
     * command; readers share it and interleave their statements on the one connection.
     * Writes happen in short <b>write chunks</b> (one file's reconcile transaction, one batch
     * of rows), each holding the exclusive write side; when a chunk ends, every reader that
     * queued during it runs before the next chunk starts.
     */
    private static final DbGate GATE = new DbGate();

    /** The process-wide gate (diagnostics, tests). */
    public static DbGate gate() {
        return GATE;
    }

    /** Blocks until this thread holds the read side of the gate. Pair with {@link #releaseRead()}. */
    public static void acquireRead() {
        GATE.acquireRead();
    }

    /** Releases a read hold taken by {@link #acquireRead()}. */
    public static void releaseRead() {
        GATE.releaseRead();
    }

    /** Blocks until this thread holds the exclusive write side. Pair with {@link #releaseWrite()}. */
    public static void acquireWrite() {
        GATE.acquireWrite();
    }

    /** Releases a write hold taken by {@link #acquireWrite()}; waiting readers are admitted first. */
    public static void releaseWrite() {
        GATE.releaseWrite();
    }

    /** Write side of the gate (name kept from ticket 1963). Same as {@link #acquireWrite()}. */
    public static void acquireGate() {
        GATE.acquireWrite();
    }

    /** Same as {@link #releaseWrite()}. */
    public static void releaseGate() {
        GATE.releaseWrite();
    }

    /** Runs {@code action} as one read unit: under the read side of the gate, no transaction. */
    public static <T> T read(TxAction<T> action) throws SQLException {
        GATE.acquireRead();
        try {
            return action.run();
        } finally {
            GATE.releaseRead();
        }
    }

    /** Void form of {@link #read(TxAction)}. */
    public static void read(TxVoid action) throws SQLException {
        read(() -> {
            action.run();
            return null;
        });
    }

    /**
     * Runs {@code action} as one <b>write chunk</b>: under the exclusive write side, inside one
     * transaction ({@link #inTransaction}). Keep it short and free of IO and network waits:
     * every MCP read that arrives meanwhile waits for it.
     */
    public static <T> T writeChunk(TxAction<T> action) throws SQLException {
        GATE.acquireWrite();
        try {
            return inTransaction(action);
        } finally {
            GATE.releaseWrite();
        }
    }

    /** Void form of {@link #writeChunk(TxAction)}. */
    public static void writeChunk(TxVoid action) throws SQLException {
        writeChunk(() -> {
            action.run();
            return null;
        });
    }

    /** Applies the {@code db_gate_*} settings of a configuration to the gate. */
    public static void configureGate(LynxIndexConfiguration config) {
        GATE.setWriterWaitWarnMs(config.get_db_gate_writer_wait_warn_ms());
        GATE.setWriteHoldWarnMs(config.get_db_gate_write_hold_warn_ms());
    }

    /** {@code db_gate_write_chunk_rows} of {@code config}: rows/files per write chunk of batched commands. */
    public static int writeChunkRows(LynxIndexConfiguration config) {
        return config == null ? DEFAULT_WRITE_CHUNK_ROWS : (int) config.get_db_gate_write_chunk_rows();
    }

    /** Default for {@link #writeChunkRows}. */
    public static final int DEFAULT_WRITE_CHUNK_ROWS = 500;


    // =====================================================================
    // Gate check (tests): every connection call must hold the gate
    // =====================================================================

    private static volatile boolean gateCheck = false;
    private static final java.util.List<String> GATE_VIOLATIONS =
        java.util.Collections.synchronizedList(new java.util.ArrayList<>());

    /**
     * Test aid: while on, {@link #getConnection()} hands out a checking wrapper that records
     * (and throws {@link IllegalStateException} for) any connection call made by a thread that
     * holds neither side of the gate, and any write statement prepared under the read side only.
     */
    public static void setGateCheck(boolean on) {
        gateCheck = on;
        GATE_VIOLATIONS.clear();
    }

    /** Violations recorded since the last {@link #setGateCheck}. */
    public static java.util.List<String> gateViolations() {
        synchronized (GATE_VIOLATIONS) {
            return new java.util.ArrayList<>(GATE_VIOLATIONS);
        }
    }

    private static Connection checkedConnection(Connection target) {
        return (Connection) java.lang.reflect.Proxy.newProxyInstance(
            Connection.class.getClassLoader(), new Class<?>[]{Connection.class},
            (proxy, method, args) -> {
                String name = method.getName();
                boolean trivial = method.getDeclaringClass() == Object.class
                    || name.equals("isClosed") || name.equals("unwrap") || name.equals("isWrapperFor");
                if (!trivial) {
                    String violation = null;
                    if (!GATE.isHeldByCurrentThread()) {
                        violation = "connection." + name + " outside the DB gate";
                    } else if (!GATE.isWriteHeldByCurrentThread() && name.equals("prepareStatement")
                            && args != null && args.length > 0 && args[0] instanceof String sql
                            && isWriteSql(sql)) {
                        violation = "write statement under the read side only: " + sql.strip();
                    }
                    if (violation != null) {
                        String where = violation + " (thread " + Thread.currentThread().getName() + ")";
                        GATE_VIOLATIONS.add(where);
                        throw new IllegalStateException(where);
                    }
                }
                try {
                    return method.invoke(target, args);
                } catch (java.lang.reflect.InvocationTargetException e) {
                    throw e.getCause();
                }
            });
    }

    private static boolean isWriteSql(String sql) {
        String head = sql.stripLeading().toUpperCase(java.util.Locale.ROOT);
        return head.startsWith("INSERT") || head.startsWith("UPDATE") || head.startsWith("DELETE")
            || head.startsWith("REPLACE") || head.startsWith("CREATE") || head.startsWith("DROP")
            || head.startsWith("ALTER");
    }

    public static void initialize(LynxIndexConfiguration config) throws SQLException {
        initialize(config, config.database_name);
    }

    public static void initialize(LynxIndexConfiguration config, String dbPath) throws SQLException {
        if (connection != null) {
            throw new IllegalStateException("Database already initialized");
        }
        connection = DatabaseSchema.openConnection(dbPath);
        currentDbPath = dbPath;
        configureGate(config);
        checkpoint();
        registerShutdownCheckpoint();
    }

    /**
     * Folds the write-ahead log back into the database file and truncates it to zero.
     *
     * <p>The schema puts SQLite in WAL mode, so every write lands in a {@code <db>-wal} sidecar
     * until a checkpoint moves it across. Without one at the end of a run that sidecar is left on
     * disk holding the changes (a few hundred changed files is already megabytes), which both
     * wastes space and leaves the database file itself stale for anything that copies or inspects
     * it. Never throws: a checkpoint can legitimately be refused when another connection is
     * reading, and that is not a reason to fail the command that is finishing.
     */
    public static void checkpoint() {
        if (connection == null) return;
        try (var stmt = connection.createStatement()) {
            stmt.execute("PRAGMA wal_checkpoint(TRUNCATE)");
        } catch (SQLException ignored) { }
    }

    /**
     * Installs a one-time JVM shutdown hook that checkpoints and closes the database.
     *
     * <p>Covers the exits that never reach an explicit close: {@code System.exit} on a non-zero
     * exit code (which skips the caller's {@code finally}), Ctrl-C or SIGTERM out of the REPL, and
     * the MCP servers, which are long-running and are stopped by a signal rather than returning.
     */
    private static synchronized void registerShutdownCheckpoint() {
        if (shutdownHookInstalled) return;
        shutdownHookInstalled = true;
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            if (!shutdownOwnedByRuntime) close();
        }, "db-checkpoint-on-exit"));
    }

    public static Connection getConnection() {
        if (connection == null) {
            throw new IllegalStateException("Database not initialized. Call Database.initialize() first.");
        }
        return gateCheck ? checkedConnection(connection) : connection;
    }

    /**
     * True while a transaction opened by {@link #inTransaction} is open (autocommit off). Reads the
     * raw connection flag, so it is safe to call without the gate; used as a guard by callers that
     * must run outside any transaction (ticket 2401).
     */
    public static boolean isTransactionOpen() {
        if (connection == null) return false;
        try {
            return !connection.getAutoCommit();
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    public static synchronized void close() {
        if (connection == null) return;
        checkpoint();
        DatabaseSchema.closeConnection(connection);
        connection = null;
        currentDbPath = null;
    }

    public static boolean isInitialized() {
        return connection != null;
    }

    public static String getPath() {
        return currentDbPath;
    }

    public static String getSqliteVersion(Connection conn) throws SQLException {
        try (var stmt = conn.createStatement();
             var rs = stmt.executeQuery("SELECT sqlite_version()")) {
            return rs.next() ? rs.getString(1) : "unknown";
        }
    }

    public static boolean hasFts5(Connection conn) throws SQLException {
        try (var stmt = conn.createStatement();
             var rs = stmt.executeQuery("PRAGMA compile_options;")) {
            while (rs.next()) {
                if ("ENABLE_FTS5".equalsIgnoreCase(rs.getString(1))) return true;
            }
            return false;
        }
    }

    /**
     * Runs {@code action} in one transaction (commit on success, rollback on failure). Nested
     * calls join the outer transaction.
     *
     * <p>Under the read side of the gate only (a read-lane command) no transaction is opened:
     * readers share the one connection, so a reader's BEGIN/COMMIT would wrap the other readers'
     * statements too. The action runs in autocommit mode instead; it still sees a consistent
     * database, because no write chunk can run while any reader holds the gate.
     */
    public static <T> T inTransaction(TxAction<T> action) throws SQLException {
        if (GATE.isHeldByCurrentThread() && !GATE.isWriteHeldByCurrentThread()) {
            return action.run();
        }
        Connection conn = getConnection();
        boolean wasAutoCommit = conn.getAutoCommit();
        if (!wasAutoCommit) {
            // Already inside an outer transaction; let the outer caller own the boundary
            return action.run();
        }
        conn.setAutoCommit(false);
        try {
            T result = action.run();
            conn.commit();
            return result;
        } catch (SQLException | RuntimeException e) {
            try {
                conn.rollback();
            } catch (SQLException rollbackEx) {
                e.addSuppressed(rollbackEx);
            }
            if (e instanceof SQLException) throw (SQLException) e;
            throw (RuntimeException) e;
        } finally {
            try {
                conn.setAutoCommit(true);
            } catch (SQLException ignored) {
                // best-effort restore; original exception (if any) already propagating
            }
        }
    }

    public static void inTransaction(TxVoid action) throws SQLException {
        inTransaction(() -> {
            action.run();
            return null;
        });
    }
}
