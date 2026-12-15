// @file_purpose Security core of stored reports (ticket 2820): validates and runs agent-written SQL that may read only v_files and v_elements, with bound named parameters, timeout and row cap
// @keywords ReportSql report validate EXPLAIN opcode rootpage allowlist VOpen OpenWrite Function allowlist blocked identifier sqlite_master pragma ATTACH named parameter bind runaway timeout read-only views
package lynxindex;

import org.sqlite.SQLiteLimits;
import org.sqlite.SQLiteConnection;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Validation and execution of report SQL. Agents can add reports (MCP {@code report_add}), so the SQL is
 * untrusted. A report is one {@code SELECT} over the views {@code v_files} and {@code v_elements} and nothing else.
 *
 * <p><b>Why no SQLite authorizer.</b> sqlite-jdbc does not expose {@code sqlite3_set_authorizer} and its bundled native
 * library hides the C symbols (checked: no export, so not reachable through the Foreign Function API either). The
 * authorizer is replaced by a stricter, layered check that works on the compiled program of the statement itself:
 * <ol>
 *   <li><b>Text guard</b> ({@link ReadOnlySql#check}): exactly one SELECT/WITH, no write/DDL/ATTACH/PRAGMA/extension
 *       keyword, no second statement; comments are removed.</li>
 *   <li><b>Name guard</b> ({@link #scan}): no identifier (bare, quoted, or a string used as a name after FROM/JOIN/comma/dot)
 *       that names any other table, view, index or trigger of the database, any {@code sqlite_*} or {@code pragma_*} name,
 *       a schema qualifier ({@code main}, {@code temp}), {@code RECURSIVE} or {@code INDEXED}. Only {@code :name}
 *       parameters are accepted; they are rewritten to {@code ?} and bound, never concatenated.</li>
 *   <li><b>Program guard</b> ({@link #checkProgram}), the authoritative layer: {@code EXPLAIN} of the statement on the hardened
 *       connection. Rejected: every virtual-table opcode (so {@code pragma_*}, {@code json_each}, FTS), every write or schema
 *       opcode, a write transaction, trigger programs, any function not in {@link #FUNCTIONS} (this is what stops
 *       {@code load_extension}, {@code readfile}, {@code fts3_tokenizer}, {@code randomblob}, {@code zeroblob}, ...), and any
 *       table or index read whose root page is not one of the tables underneath the two views (so {@code sqlite_master},
 *       {@code reports} and every unrelated table are unreachable even if the name guard had a gap).</li>
 *   <li><b>Engine</b>: dedicated connection opened read-only with ATTACH disabled and {@code query_only}
 *       ({@link ReadOnlySql#openReadOnly}), plus tighter SQLite limits (value length, expression depth, compound selects,
 *       columns, LIKE pattern length, variables), a wall-clock timeout that interrupts the statement, and a row cap.</li>
 * </ol>
 * Validation runs at {@code report_add} and again at every {@code report_run} on the then-current schema.
 */
public final class ReportSql {

    /** The only objects a report may name. */
    public static final Set<String> VIEWS = Set.of("v_files", "v_elements");
    /** Tables underneath the two views: their btree pages (and their indexes) are the only ones a report program may read. */
    public static final Set<String> BASE_TABLES = Set.of("nodes", "projects", "node_types", "index_states", "chunks",
        "elements", "parsed_files", "parsers");

    public static final int MAX_SQL_CHARS = 8_000;
    public static final int MAX_DESCRIPTION_CHARS = 300;
    public static final int MAX_NAME_CHARS = 64;
    public static final int MAX_PARAMS = 10;
    public static final int MAX_PARAM_VALUE_CHARS = 500;
    public static final int DEFAULT_LIMIT = ReadOnlySql.DEFAULT_LIMIT;
    public static final int MAX_LIMIT = ReadOnlySql.MAX_LIMIT;
    /** Wall-clock bound of one report run. */
    public static final long TIMEOUT_MS = ReadOnlySql.TIMEOUT_MS;

    /** Scalar, aggregate and window functions a report may call (lower case). */
    public static final Set<String> FUNCTIONS = Set.of(
        "abs", "avg", "coalesce", "count", "date", "datetime", "glob", "group_concat", "hex", "ifnull", "iif", "instr",
        "julianday", "length", "like", "lower", "ltrim", "max", "min", "nullif", "printf", "format", "quote", "replace",
        "round", "rtrim", "sign", "strftime", "substr", "substring", "sum", "time", "total", "trim", "typeof",
        "unixepoch", "upper", "unicode", "char", "ceil", "ceiling", "floor", "string_agg",
        "row_number", "rank", "dense_rank", "percent_rank", "cume_dist", "ntile", "lag", "lead", "first_value",
        "last_value", "nth_value");

    /** Names that are never allowed even if the schema cannot be read (the live list comes from sqlite_master as well). */
    private static final Set<String> ALWAYS_BLOCKED = Set.of(
        "nodes", "projects", "chunks", "elements", "parsers", "parsed_files", "node_types", "index_states", "reports",
        "auto_refresh", "source_config", "v_nodes", "v_chunks", "nodes_fts", "dbstat",
        "main", "temp", "temporary");

    private static final Set<String> BLOCKED_KEYWORDS = Set.of("RECURSIVE", "INDEXED", "EXPLAIN", "RETURNING");

    /** Opcodes refused outright (virtual tables, writes, schema, triggers, admin). */
    private static final Set<String> FORBIDDEN_OPCODES = Set.of(
        "VOpen", "VFilter", "VColumn", "VNext", "VBegin", "VCreate", "VDestroy", "VRename", "VUpdate", "VCheck", "VInitIn",
        "OpenWrite", "Destroy", "Clear", "CreateBtree", "ParseSchema", "DropTable", "DropIndex",
        "DropTrigger", "SetCookie", "IntegrityCk", "Checkpoint", "JournalMode", "Vacuum", "AutoCommit", "Savepoint",
        "Program", "Param", "SqlExec", "LoadAnalysis", "IncrVacuum");

    /** Row-writing opcodes; allowed only on ephemeral cursors (sorter, DISTINCT, window frames), never on an opened table or index. */
    private static final Set<String> CURSOR_WRITE_OPCODES = Set.of("Insert", "Delete", "IdxInsert", "IdxDelete", "NewRowid");

    /** Opcodes carrying a function name in P4 as {@code name(argc)}. */
    private static final Set<String> FUNCTION_OPCODES = Set.of(
        "Function", "PureFunc", "AggStep", "AggStep0", "AggStep1", "AggValue", "AggInverse", "AggFinal");

    private static final Pattern FUNC_P4 = Pattern.compile("^\\s*([A-Za-z_][A-Za-z0-9_]*)\\s*\\(");
    private static final Pattern NAME = Pattern.compile("[a-z][a-z0-9_-]{0,63}");
    private static final Pattern PARAM_NAME = Pattern.compile("[a-z_][a-z0-9_]{0,31}");

    private ReportSql() { }

    /** A refused report or run; the message is shown to the caller. */
    public static final class Rejected extends Exception {
        public Rejected(String message) {
            super(message);
        }
    }

    /** Declared parameter: name and type ({@code text}, {@code int}, {@code real}). */
    public record Param(String name, String type) { }

    /** SQL ready to prepare: comments removed, {@code :name} rewritten to {@code ?}, with the parameter order. */
    public record Prepared(String sql, List<String> order) { }

    // =====================================================================
    // Names and parameters (add-time field validation)
    // =====================================================================

    /** Validates a report name: {@code [a-z][a-z0-9_-]*}, at most 64 characters, so it can never be mistaken for an id. */
    public static String checkName(String name) throws Rejected {
        String n = name == null ? "" : name.strip();
        if (!NAME.matcher(n).matches()) {
            throw new Rejected("name must match [a-z][a-z0-9_-]{0,63} (lower case, starts with a letter, not a number)");
        }
        return n;
    }

    /** Validates the description: not blank, at most {@value #MAX_DESCRIPTION_CHARS} characters, one line of plain text. */
    public static String checkDescription(String description) throws Rejected {
        String d = description == null ? "" : description.strip();
        if (d.isEmpty()) throw new Rejected("description is required: say what the report answers");
        if (d.length() > MAX_DESCRIPTION_CHARS) {
            throw new Rejected("description too long (" + d.length() + " chars, max " + MAX_DESCRIPTION_CHARS + ")");
        }
        return d.replaceAll("[\\p{Cntrl}]+", " ");
    }

    /**
     * Parses the declared parameter list {@code "source, min_size:int, ratio:real"} (comma or space separated,
     * type defaults to {@code text}). At most {@value #MAX_PARAMS}, names {@code [a-z_][a-z0-9_]*}, no duplicates.
     */
    public static List<Param> parseParams(String declared) throws Rejected {
        List<Param> out = new ArrayList<>();
        if (declared == null || declared.isBlank()) return out;
        Set<String> seen = new HashSet<>();
        for (String part : declared.strip().split("[,\\s]+")) {
            if (part.isEmpty()) continue;
            String name = part;
            String type = "text";
            int colon = part.indexOf(':');
            if (colon >= 0) {
                name = part.substring(0, colon);
                type = part.substring(colon + 1).toLowerCase(Locale.ROOT);
            }
            name = name.toLowerCase(Locale.ROOT);
            if (!PARAM_NAME.matcher(name).matches()) {
                throw new Rejected("bad parameter name '" + name + "': use [a-z_][a-z0-9_]* (written :" + name + " in the SQL)");
            }
            if (!type.equals("text") && !type.equals("int") && !type.equals("real")) {
                throw new Rejected("bad parameter type '" + type + "' for " + name + ": use text, int or real");
            }
            if (!seen.add(name)) throw new Rejected("parameter " + name + " is declared twice");
            out.add(new Param(name, type));
        }
        if (out.size() > MAX_PARAMS) throw new Rejected("too many parameters (" + out.size() + ", max " + MAX_PARAMS + ")");
        return out;
    }

    /** Canonical text form of a parameter list as stored ({@code "source,min_size:int"}). */
    public static String formatParams(List<Param> params) {
        StringBuilder sb = new StringBuilder();
        for (Param p : params) {
            if (sb.length() > 0) sb.append(',');
            sb.append(p.name());
            if (!p.type().equals("text")) sb.append(':').append(p.type());
        }
        return sb.toString();
    }

    // =====================================================================
    // Layer 1+2: text and name guard
    // =====================================================================

    /**
     * Text and name guard. Returns the statement with comments removed and every {@code :name} replaced by {@code ?}
     * (in order of appearance, listed in {@link Prepared#order()}).
     *
     * @param blocked lower-case names that must not appear (all other tables, views, indexes, triggers of the database)
     * @throws Rejected with the reason
     */
    public static Prepared scan(String sql, List<Param> declared, Set<String> blocked) throws Rejected {
        if (sql != null && sql.length() > MAX_SQL_CHARS) {
            throw new Rejected("SQL too long (" + sql.length() + " chars, max " + MAX_SQL_CHARS + ")");
        }
        String text;
        try {
            text = ReadOnlySql.check(sql);
        } catch (ReadOnlySql.Rejected e) {
            throw new Rejected(e.getMessage());
        }
        Set<String> declaredNames = new HashSet<>();
        for (Param p : declared) declaredNames.add(p.name());
        Set<String> used = new HashSet<>();
        List<String> order = new ArrayList<>();
        StringBuilder out = new StringBuilder(text.length());
        String prev = "";                 // previous significant token, upper case for words, the char for punctuation
        int n = text.length();
        int i = 0;
        while (i < n) {
            char c = text.charAt(i);
            if (c == '-' && i + 1 < n && text.charAt(i + 1) == '-' || c == '/' && i + 1 < n && text.charAt(i + 1) == '*') {
                throw new Rejected("comment found after normalisation (refused)");
            }
            if (Character.isWhitespace(c)) {
                out.append(' ');
                i++;
                continue;
            }
            if (c == '\'' || c == '"' || c == '`' || c == '[') {
                char close = c == '[' ? ']' : c;
                int j = i + 1;
                StringBuilder body = new StringBuilder();
                while (j < n) {
                    char d = text.charAt(j);
                    if (d == close) {
                        if (close != ']' && j + 1 < n && text.charAt(j + 1) == close) { body.append(close); j += 2; continue; }
                        break;
                    }
                    body.append(d);
                    j++;
                }
                if (j >= n) throw new Rejected("unterminated quote (" + c + ")");
                String name = body.toString().toLowerCase(Locale.ROOT);
                boolean asName = c != '\'' || prev.equals("FROM") || prev.equals("JOIN") || prev.equals(",") || prev.equals(".");
                if (asName) checkName(name, blocked);
                out.append(text, i, j + 1);
                i = j + 1;
                prev = c == '\'' ? "'" : "Q";
                continue;
            }
            if (c == ':') {
                int j = i + 1;
                while (j < n && (text.charAt(j) < 128 && (Character.isLetterOrDigit(text.charAt(j)) || text.charAt(j) == '_'))) j++;
                String name = text.substring(i + 1, j).toLowerCase(Locale.ROOT);
                if (name.isEmpty() || j < n && (text.charAt(j) == ':' || text.charAt(j) == '(' || text.charAt(j) == '$')) {
                    throw new Rejected("bad parameter syntax near ':': write :name");
                }
                if (!declaredNames.contains(name)) {
                    throw new Rejected("parameter :" + name + " is not declared (declare it in params, e.g. params=\"" + name + "\")");
                }
                used.add(name);
                order.add(name);
                out.append('?');
                i = j;
                prev = "P";
                continue;
            }
            if (c == '?' || c == '@' || c == '$' || c == '#') {
                throw new Rejected("'" + c + "' is not allowed: bind values with named parameters (:name)");
            }
            if (Character.isLetter(c) || c == '_' || c > 127) {
                int j = i;
                while (j < n && (Character.isLetterOrDigit(text.charAt(j)) || text.charAt(j) == '_' || text.charAt(j) > 127
                        || text.charAt(j) == '$')) j++;
                String word = text.substring(i, j);
                String lower = word.toLowerCase(Locale.ROOT);
                String upper = word.toUpperCase(Locale.ROOT);
                if (BLOCKED_KEYWORDS.contains(upper)) throw new Rejected(upper + " is not allowed in a report");
                checkName(lower, blocked);
                out.append(word);
                i = j;
                prev = upper;
                continue;
            }
            if (Character.isDigit(c)) {
                int j = i;
                while (j < n && (Character.isLetterOrDigit(text.charAt(j)) || text.charAt(j) == '.' || text.charAt(j) == '_')) j++;
                out.append(text, i, j);
                i = j;
                prev = "N";
                continue;
            }
            out.append(c);
            prev = String.valueOf(c);
            i++;
        }
        for (String d : declaredNames) {
            if (!used.contains(d)) throw new Rejected("parameter " + d + " is declared but not used as :" + d + " in the SQL");
        }
        if (order.size() > MAX_PARAMS * 3) throw new Rejected("too many parameter uses");
        return new Prepared(out.toString().strip(), order);
    }

    private static void checkName(String lower, Set<String> blocked) throws Rejected {
        if (VIEWS.contains(lower)) return;
        if (ALWAYS_BLOCKED.contains(lower) || blocked.contains(lower)
                || lower.startsWith("sqlite_") || lower.startsWith("pragma_") || lower.startsWith("nodes_fts")) {
            throw new Rejected("'" + lower + "' is not allowed: a report may read only v_files and v_elements");
        }
    }

    /** Lower-case names of every table, view, index and trigger except the two report views (schema read on {@code conn}). */
    static Set<String> blockedNames(Connection conn) throws SQLException {
        Set<String> out = new HashSet<>();
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT name FROM sqlite_master")) {
            while (rs.next()) {
                String name = rs.getString(1).toLowerCase(Locale.ROOT);
                if (!VIEWS.contains(name)) out.add(name);
            }
        }
        return out;
    }

    // =====================================================================
    // Layer 3: program guard
    // =====================================================================

    /** Root pages of the base tables and their indexes: the only btrees a report program may open. */
    static Set<Long> allowedRootPages(Connection conn) throws SQLException {
        Set<Long> roots = new HashSet<>();
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT tbl_name, rootpage FROM sqlite_master WHERE rootpage > 0")) {
            while (rs.next()) {
                if (BASE_TABLES.contains(rs.getString(1).toLowerCase(Locale.ROOT))) roots.add(rs.getLong(2));
            }
        }
        return roots;
    }

    /**
     * Compiles {@code EXPLAIN} of the statement and inspects every opcode: no virtual table, write, schema, trigger or admin
     * opcode; only {@link #FUNCTIONS}; table/index reads only on the main database and only on allowed root pages; no
     * write transaction. Also proves the statement compiles (unknown column and so on) and fails closed on anything unparsable.
     */
    static void checkProgram(Connection conn, String sql, Set<Long> allowedRoots) throws Rejected, SQLException {
        Set<Long> readCursors = new HashSet<>();
        Set<Long> writeCursors = new HashSet<>();
        try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery("EXPLAIN " + sql)) {
            while (rs.next()) {
                String op = rs.getString("opcode");
                long p2 = rs.getLong("p2");
                long p3 = rs.getLong("p3");
                String p4 = rs.getString("p4");
                long p5 = rs.getLong("p5");
                if (FORBIDDEN_OPCODES.contains(op)) {
                    throw new Rejected("not allowed in a report (statement uses " + op + "): only a plain SELECT over v_files / v_elements");
                }
                if (op.equals("Transaction") && p2 != 0) throw new Rejected("a report must not write");
                if (FUNCTION_OPCODES.contains(op)) {
                    Matcher m = p4 == null ? null : FUNC_P4.matcher(p4);
                    String fn = m != null && m.find() ? m.group(1).toLowerCase(Locale.ROOT) : null;
                    if (fn == null || !FUNCTIONS.contains(fn)) {
                        throw new Rejected("function " + (fn == null ? "(unknown)" : fn) + " is not allowed in a report");
                    }
                }
                if (CURSOR_WRITE_OPCODES.contains(op)) writeCursors.add(rs.getLong("p1"));
                if (op.equals("OpenRead") || op.equals("ReopenIdx")) {
                    readCursors.add(rs.getLong("p1"));
                    if (p3 != 0 || (p5 & 0x10) != 0 || !allowedRoots.contains(p2)) {
                        throw new Rejected("statement reads a table other than v_files / v_elements");
                    }
                }
            }
        } catch (SQLException e) {
            throw new Rejected("SQL error: " + e.getMessage());
        }
        for (Long cursor : writeCursors) {
            if (readCursors.contains(cursor)) throw new Rejected("a report must not write");
        }
    }

    // =====================================================================
    // Validate and run
    // =====================================================================

    /** Opens the hardened read-only connection with the tighter report limits. */
    static Connection open(String dbPath) throws SQLException {
        Connection conn = ReadOnlySql.openReadOnly(dbPath);
        try {
            var db = conn.unwrap(SQLiteConnection.class).getDatabase();
            db.limit(SQLiteLimits.SQLITE_LIMIT_LENGTH.getId(), 1_000_000);
            db.limit(SQLiteLimits.SQLITE_LIMIT_SQL_LENGTH.getId(), MAX_SQL_CHARS * 4);
            db.limit(SQLiteLimits.SQLITE_LIMIT_EXPR_DEPTH.getId(), 100);
            db.limit(SQLiteLimits.SQLITE_LIMIT_COMPOUND_SELECT.getId(), 5);
            db.limit(SQLiteLimits.SQLITE_LIMIT_COLUMN.getId(), 40);
            db.limit(SQLiteLimits.SQLITE_LIMIT_FUNCTION_ARG.getId(), 8);
            db.limit(SQLiteLimits.SQLITE_LIMIT_LIKE_PATTERN_LENGTH.getId(), 200);
            db.limit(SQLiteLimits.SQLITE_LIMIT_VARIABLE_NUMBER.getId(), 32);
            db.limit(SQLiteLimits.SQLITE_LIMIT_VDBE_OP.getId(), 20_000);
            db.limit(SQLiteLimits.SQLITE_LIMIT_TRIGGER_DEPTH.getId(), 0);
        } catch (SQLException | RuntimeException e) {
            try { conn.close(); } catch (SQLException ignored) { }
            throw e;
        }
        return conn;
    }

    /** All three static layers on an open hardened connection. */
    static Prepared validate(Connection conn, String sql, List<Param> declared) throws Rejected, SQLException {
        Prepared prepared = scan(sql, declared, blockedNames(conn));
        checkProgram(conn, prepared.sql(), allowedRootPages(conn));
        return prepared;
    }

    /**
     * Validates a report for {@code report_add}: field checks done by the caller, then name guard and program guard on the
     * current schema. Throws {@link Rejected} with the reason; returns normally when the report is acceptable.
     */
    public static void validate(String dbPath, String sql, List<Param> declared) throws Rejected, SQLException {
        try (Connection conn = open(dbPath)) {
            validate(conn, sql, declared);
        }
    }

    /**
     * Runs only the program guard (EXPLAIN opcode check) on {@code sql} as given, without the text and name guards. Exists so
     * tests can prove that layer on its own is enough to keep every other table, pragma, write and function out.
     */
    public static void validateProgramOnly(String dbPath, String sql) throws Rejected, SQLException {
        try (Connection conn = open(dbPath)) {
            checkProgram(conn, sql, allowedRootPages(conn));
        }
    }

    /**
     * Validates again and runs a stored report: every parameter of {@code declared} needs a value in {@code values}
     * (bound as SQLite parameters, typed by the declaration), unknown names are refused.
     *
     * @return the text table of {@link ReadOnlySql}
     */
    public static String run(String dbPath, String sql, List<Param> declared, Map<String, String> values, int limit,
                             long timeoutMs) throws Rejected, SQLException {
        if (limit < 1) throw new Rejected("limit must be at least 1 (default " + DEFAULT_LIMIT + ", max " + MAX_LIMIT + ")");
        boolean capped = limit > MAX_LIMIT;
        int effective = Math.min(limit, MAX_LIMIT);
        Map<String, String> given = values == null ? Map.of() : values;
        for (String k : given.keySet()) {
            if (declared.stream().noneMatch(p -> p.name().equals(k))) {
                throw new Rejected("unknown parameter '" + k + "' (declared: " + (declared.isEmpty() ? "none" : formatParams(declared)) + ")");
            }
        }
        Map<String, Object> bound = new LinkedHashMap<>();
        for (Param p : declared) {
            String v = given.get(p.name());
            if (v == null) throw new Rejected("missing parameter '" + p.name() + "' (declared: " + formatParams(declared) + ")");
            if (v.length() > MAX_PARAM_VALUE_CHARS) throw new Rejected("parameter '" + p.name() + "' too long (max " + MAX_PARAM_VALUE_CHARS + ")");
            try {
                bound.put(p.name(), switch (p.type()) {
                    case "int" -> (Object) Long.parseLong(v.strip());
                    case "real" -> (Object) Double.parseDouble(v.strip());
                    default -> v;
                });
            } catch (NumberFormatException e) {
                throw new Rejected("parameter '" + p.name() + "' must be " + (p.type().equals("int") ? "an integer" : "a number") + ", got '" + v + "'");
            }
        }
        try (Connection conn = open(dbPath)) {
            Prepared prepared = validate(conn, sql, declared);
            try (PreparedStatement ps = conn.prepareStatement(prepared.sql())) {
                for (int k = 0; k < prepared.order().size(); k++) {
                    ps.setObject(k + 1, bound.get(prepared.order().get(k)));
                }
                ps.setMaxRows(effective + 1);
                AtomicBoolean timedOut = new AtomicBoolean(false);
                var task = ReadOnlySql.watch(ps, timedOut, timeoutMs);
                try (ResultSet rs = ps.executeQuery()) {
                    return ReadOnlySql.format(rs, effective, capped);
                } catch (SQLException e) {
                    if (timedOut.get()) {
                        throw new SQLException("report stopped after " + (timeoutMs / 1000.0) + " s timeout; "
                            + "filter on source or path (indexed) before joining or aggregating");
                    }
                    throw e;
                } finally {
                    task.cancel(false);
                }
            }
        }
    }
}
