// @file_purpose Schema migration v17 to v18 (SQLite user_version 17 -> 18): report views v_files and v_elements, the stable report contract (ticket 2810); idempotent (drop and recreate)
// @keywords MigrationV17toV18 migration v17 v18 views v_files v_elements reports stable contract DROP VIEW
package lynxindex.migrations;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;

final class MigrationV17toV18 implements SchemaMigration {

    @Override
    public int fromVersion() { return 17; }

    /**
     * v17 → v18: views {@code v_files} and {@code v_elements} (documented in docs/schema.md as the only
     * tables reports may read). Dropped and recreated so a re-run is harmless. The DDL must stay
     * identical to {@code src/sql/schema.sql} (a test compares the stored view definitions).
     */
    @Override
    public void migrate(Connection conn) throws SQLException {
        try (Statement stmt = conn.createStatement()) {
            stmt.execute("DROP VIEW IF EXISTS v_files");
            stmt.execute("DROP VIEW IF EXISTS v_elements");
            stmt.execute(V_FILES);
            stmt.execute(V_ELEMENTS);
        }
    }

    static final String V_FILES = """
CREATE VIEW v_files AS
SELECT x.id, x.source, x.path, x.name,
       CASE WHEN x.type = 'dir' OR instr(x.name, '.') <= 1 THEN NULL
            ELSE lower(substr(x.name, length(rtrim(x.name, replace(x.name, '.', ''))) + 1)) END AS ext,
       CASE WHEN instr(x.rel, '/') > 0 THEN substr(x.rel, 1, instr(x.rel, '/') - 1) END AS top_dir,
       CASE WHEN x.rel = '' THEN 0 ELSE length(x.rel) - length(replace(x.rel, '/', '')) + 1 END AS depth,
       x.parent_path, x.type, x.state, x.skip_reason, x.size_bytes,
       CASE WHEN x.hash IS NULL THEN NULL ELSE printf('%08x', x.hash) END AS hash,
       x.mtime, x.summary, x.version,
       (SELECT count(*) FROM chunks c WHERE c.file_id = x.id) AS chunk_count,
       (SELECT count(*) FROM elements e WHERE e.file_id = x.id) AS element_count,
       pr.name AS parser, pf.error AS parse_error
FROM (SELECT n.id, p.name AS source, n.path, n.hash, n.size_bytes, n.mtime, n.summary, n.version,
             n.skip_reason, t.name AS type, s.name AS state, pn.path AS parent_path,
             CASE WHEN n.path = p.name THEN '' ELSE substr(n.path, length(p.name) + 2) END AS rel,
             replace(n.path, rtrim(n.path, replace(n.path, '/', '')), '') AS name
      FROM nodes n
      JOIN projects     p ON p.id = n.project_id
      JOIN node_types   t ON t.id = n.type_id
      JOIN index_states s ON s.id = n.state_id
      LEFT JOIN nodes  pn ON pn.id = n.parent_id) x
LEFT JOIN parsed_files pf ON pf.file_id = x.id
LEFT JOIN parsers      pr ON pr.id = pf.parser_id""";

    static final String V_ELEMENTS = """
CREATE VIEW v_elements AS
SELECT x.id, x.source, x.path, x.kind,
       CASE x.kind WHEN 'cls' THEN 'class' WHEN 'ifc' THEN 'interface' WHEN 'st' THEN 'struct'
                   WHEN 'enm' THEN 'enum' WHEN 'ev' THEN 'enum_value' WHEN 'mth' THEN 'method'
                   WHEN 'fn' THEN 'function' WHEN 'ctor' THEN 'constructor' WHEN 'fld' THEN 'field'
                   WHEN 'prp' THEN 'property' WHEN 'ns' THEN 'namespace' WHEN 'hdg' THEN 'heading'
                   WHEN 'cb' THEN 'code_block' ELSE x.kind END AS kind_name,
       CASE WHEN x.kind IN ('hdg', 'cb') THEN x.qualified_name
            ELSE substr(x.norm, length(rtrim(x.norm, replace(x.norm, '.', ''))) + 1) END AS name,
       x.qualified_name, x.parent_id, x.parent_name,
       CASE WHEN x.parent_id IS NULL THEN 1 ELSE 0 END AS top_level,
       x.start_line, x.end_line, x.end_line - x.start_line + 1 AS line_count,
       x.return_type,
       CASE WHEN x.doc_text IS NULL THEN 0 ELSE 1 END AS has_doc,
       x.doc_text,
       CASE WHEN instr(x.fname, '.') <= 1 THEN NULL
            ELSE lower(substr(x.fname, length(rtrim(x.fname, replace(x.fname, '.', ''))) + 1)) END AS ext,
       x.language
FROM (SELECT e.id, p.name AS source, n.path, e.kind, e.qualified_name, e.parent_id, pe.qualified_name AS parent_name,
             e.start_line, e.end_line, e.return_type, e.doc_text,
             replace(CASE WHEN instr(e.qualified_name, '(') > 0
                          THEN substr(e.qualified_name, 1, instr(e.qualified_name, '(') - 1)
                          ELSE e.qualified_name END, '::', '.') AS norm,
             replace(n.path, rtrim(n.path, replace(n.path, '/', '')), '') AS fname,
             substr(pr.name, 1, instr(pr.name, '@') - 1) AS language
      FROM elements e
      JOIN nodes n ON n.id = e.file_id
      JOIN projects p ON p.id = n.project_id
      LEFT JOIN elements pe ON pe.id = e.parent_id
      LEFT JOIN parsed_files pf ON pf.file_id = e.file_id
      LEFT JOIN parsers pr ON pr.id = pf.parser_id) x""";
}
