// @file_purpose Schema migration v19 to v20 (SQLite user_version 19 -> 20): generated column elements.simple_name plus index idx_elements_simple for the find_element name lookup (ticket 2860); idempotent
// @keywords MigrationV19toV20 migration v19 v20 elements simple_name generated column VIRTUAL idx_elements_simple find_element last segment idempotent
package lynxindex.migrations;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;

/**
 * v19 → v20: {@code elements.simple_name}, the last segment of the qualified name without its signature (the
 * name rule of {@code ElementQueries}: {@code ::} read as {@code .}, cut at the first {@code (} with the tokens
 * {@code (anonymous)} and {@code operator()} protected), as a VIRTUAL generated column, and an index on it.
 * A generated column needs no backfill and no writer change: every insert path (indexer, tests, raw SQL) gets it.
 * Building the index computes the expression once per row (about 12 s for 3 million elements).
 * The DDL must stay identical to {@code src/sql/schema.sql}.
 */
final class MigrationV19toV20 implements SchemaMigration {

    /** Protected form: {@code ::} to {@code .}, the parenthesised name tokens hidden (ElementQueries.protect). */
    private static final String PN =
        "replace(replace(replace(qualified_name, '(anonymous)', '~anon~'), 'operator()', 'operator~'), '::', '.')";
    /** Name without signature: up to the first '('. */
    private static final String BASE = "substr(" + PN + ", 1, instr(" + PN + " || '(', '(') - 1)";
    /** After the last '.' (rtrim drops every non-dot character from the end). */
    private static final String SEG = "substr(" + BASE + ", length(rtrim(" + BASE + ", replace(" + BASE + ", '.', ''))) + 1)";
    /** The generated-column expression (tokens restored). */
    static final String SIMPLE_NAME_EXPR = "replace(replace(" + SEG + ", '~anon~', '(anonymous)'), 'operator~', 'operator()')";

    @Override
    public int fromVersion() { return 19; }

    @Override
    public void migrate(Connection conn) throws SQLException {
        try (Statement stmt = conn.createStatement()) {
            if (!SchemaSql.columnExists(conn, "elements", "simple_name")) {
                stmt.execute("ALTER TABLE elements ADD COLUMN simple_name TEXT GENERATED ALWAYS AS (" + SIMPLE_NAME_EXPR + ") VIRTUAL");
            }
            stmt.execute("CREATE INDEX IF NOT EXISTS idx_elements_simple ON elements(simple_name)");
        }
    }
}
