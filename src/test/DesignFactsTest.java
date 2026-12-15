// @file_purpose Ticket 3280: facts typed into DESIGN.md (schema version, MCP tool count, lane statement, table list, disabled summary commands) are checked against the code and the command defs; each check is proven to fail on a wrongly edited copy
// @keywords DesignFactsTest DESIGN.md schema version SchemaMigrations LATEST_VERSION MCP tool count lane exclusive report_add report_remove tables schema.sql drift ticket 3280 summary disabled
import static org.junit.jupiter.api.Assertions.*;

import lynxindex.migrations.SchemaMigrations;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.regex.*;
import java.util.stream.*;
import org.junit.jupiter.api.*;

/**
 * DESIGN.md (generated from docs/src/DESIGN.md.tmpl) states numbers and rules by hand. This pure file test compares them with
 * {@link SchemaMigrations#LATEST_VERSION}, {@code commands/groups/*.def} and {@code src/sql/schema.sql}; the "fails when edited"
 * tests run the same extraction on a modified copy of the text.
 */
class DesignFactsTest {

    private static final Pattern COMMAND = Pattern.compile("^\\s*command\\((\\w+)\\)");
    private static final Pattern PUBLIC = Pattern.compile("^\\s*public_name\\((\\w+)\\)");
    private static final Pattern LANE = Pattern.compile("^\\s*lane\\((\\w+)\\)");
    private static final Pattern TOOL = Pattern.compile("^\\s*mcp_tool\\(true\\)");   // a commented-out //mcp_tool(true) does not match

    private String design;
    private final Set<String> tools = new TreeSet<>();            // public names of the active MCP tools
    private final Set<String> exclusiveTools = new TreeSet<>();   // ... of those, the ones with lane(exclusive)
    private final Set<String> allInternal = new TreeSet<>();

    @BeforeEach
    void load() throws IOException {
        design = Files.readString(Path.of("DESIGN.md"));
        List<Path> defs;
        try (Stream<Path> s = Files.list(Path.of("commands/groups"))) {
            defs = s.filter(p -> p.toString().endsWith(".def")).sorted().toList();
        }
        for (Path def : defs) {
            String cur = null, pub = null, lane = null;
            boolean tool = false;
            List<String> lines = new ArrayList<>(Files.readAllLines(def));
            lines.add("    command(__end__)");
            for (String line : lines) {
                Matcher c = COMMAND.matcher(line);
                if (c.find()) {
                    if (cur != null && tool) { tools.add(pub); if ("exclusive".equals(lane)) exclusiveTools.add(pub); }
                    cur = c.group(1); pub = cur; lane = null; tool = false;
                    allInternal.add(cur);
                    continue;
                }
                Matcher p = PUBLIC.matcher(line);
                if (cur != null && p.find()) pub = p.group(1);
                Matcher l = LANE.matcher(line);
                if (cur != null && l.find()) lane = l.group(1);
                if (cur != null && TOOL.matcher(line).find()) tool = true;
            }
        }
        allInternal.remove("__end__");
    }

    // ---- extraction helpers (pure functions of the text, so they can be applied to an edited copy) ----

    static int statedSchemaVersion(String text) {
        Matcher m = Pattern.compile("\\(schema v(\\d+)\\b").matcher(text);
        assertTrue(m.find(), "DESIGN.md must state '(schema v<N>' in section 6d");
        return Integer.parseInt(m.group(1));
    }

    static int statedToolCount(String text) {
        Matcher m = Pattern.compile("served as (\\d+) MCP tools").matcher(text);
        assertTrue(m.find(), "DESIGN.md must state 'served as <N> MCP tools'");
        return Integer.parseInt(m.group(1));
    }

    /** The backticked names after "<lead> except" in every statement that begins with the lead; one set per statement. */
    static List<Set<String>> exceptionLists(String text, String lead) {
        Matcher m = Pattern.compile(Pattern.quote(lead) + "\\s+except\\s+((?:`\\w+`(?:,\\s*|\\s+and\\s+)?)+)").matcher(text);
        List<Set<String>> out = new ArrayList<>();
        while (m.find()) {
            Set<String> names = new TreeSet<>();
            Matcher n = Pattern.compile("`(\\w+)`").matcher(m.group(1));
            while (n.find()) names.add(n.group(1));
            out.add(names);
        }
        return out;
    }

    static Set<String> statedTables(String text) {
        int a = text.indexOf("\nTables: ");
        assertTrue(a >= 0, "DESIGN.md section 6d must list the tables ('Tables: ...')");
        int b = text.indexOf("Decisions:", a);
        Set<String> out = new TreeSet<>();
        Matcher n = Pattern.compile("`(\\w+)`").matcher(text.substring(a, b));
        while (n.find()) out.add(n.group(1));
        return out;
    }

    private static Set<String> schemaTables() throws IOException {
        Set<String> out = new TreeSet<>();
        Matcher m = Pattern.compile("(?m)^CREATE (?:VIRTUAL )?TABLE (\\w+)").matcher(Files.readString(Path.of("src/sql/schema.sql")));
        while (m.find()) out.add(m.group(1));
        return out;
    }

    // ---- schema version ----

    @Test
    void schemaVersion_inDesign_equalsTheLatestMigration() {
        assertEquals(SchemaMigrations.LATEST_VERSION, statedSchemaVersion(design), "DESIGN.md section 6d vs SchemaMigrations.LATEST_VERSION (edit docs/src/DESIGN.md.tmpl, ./run.sh generate)");
    }

    @Test
    void schemaVersionCheck_failsWhenTheVersionIsEditedWrongly() {
        String wrong = design.replace("(schema v" + SchemaMigrations.LATEST_VERSION, "(schema v" + (SchemaMigrations.LATEST_VERSION - 10));
        assertNotEquals(design, wrong);
        assertNotEquals(SchemaMigrations.LATEST_VERSION, statedSchemaVersion(wrong), "an old version number must be detected");
    }

    // ---- MCP tool count ----

    @Test
    void toolCount_inDesign_equalsTheActiveMcpToolsOfTheDefs() {
        assertEquals(tools.size(), statedToolCount(design), "DESIGN.md section 0 vs the number of mcp_tool(true) commands in commands/groups/*.def");
    }

    @Test
    void toolCountCheck_failsWhenTheCountIsEditedWrongly() {
        String wrong = design.replace("served as " + tools.size() + " MCP tools", "served as " + (tools.size() + 1) + " MCP tools");
        assertNotEquals(design, wrong);
        assertNotEquals(tools.size(), statedToolCount(wrong), "a wrong tool count must be detected");
    }

    // ---- lane statement ----

    @Test
    void laneStatements_nameExactlyTheExclusiveMcpTools() {
        assertFalse(exclusiveTools.isEmpty(), "test premise: at least one exclusive MCP tool (report_add) exists; if none is left, replace this check by 'no exception stated'");
        for (String lead : List.of("Every MCP tool is read lane", "Every MCP tool is a `lane(read)` command")) {
            List<Set<String>> stated = exceptionLists(design, lead);
            assertEquals(1, stated.size(), "DESIGN.md must state '" + lead + " except ...' exactly once");
            assertEquals(exclusiveTools, stated.get(0), "DESIGN.md '" + lead + " except ...' vs the lane(exclusive) mcp_tool(true) commands in commands/groups/*.def");
        }
    }

    @Test
    void laneCheck_failsWhenTheStatementIsEditedWrongly() {
        String first = exclusiveTools.iterator().next();
        String dropped = design.replace("`" + first + "`", "`not_a_tool`");
        assertNotEquals(design, dropped);
        for (String lead : List.of("Every MCP tool is read lane", "Every MCP tool is a `lane(read)` command")) {
            assertNotEquals(exclusiveTools, exceptionLists(dropped, lead).get(0), "a wrong exception list must be detected (" + lead + ")");
        }
        // the old false claim: no exception at all
        String noException = design.replace("Every MCP tool is read lane except", "Every MCP tool is read lane, none of them exclusive, except");
        assertTrue(exceptionLists(noException, "Every MCP tool is read lane").isEmpty(), "a rewritten statement must no longer match (the check then fails on size)");
    }

    // ---- tables and disabled commands ----

    @Test
    void tableList_inDesign_equalsTheTablesOfSchemaSql() throws IOException {
        Set<String> stated = statedTables(design);
        Set<String> real = schemaTables();
        real.remove("nodes_fts");   // named in the text as the FTS5 table of nodes
        stated.remove("nodes_fts");
        assertEquals(real, stated, "DESIGN.md section 6d table list vs CREATE TABLE in src/sql/schema.sql");
    }

    @Test
    void tableListCheck_failsWhenATableIsMissingOrInvented() throws IOException {
        Set<String> real = schemaTables();
        real.remove("nodes_fts");
        String missing = design.replace("`reports`, `grep_index_pending`", "`grep_index_pending`");
        assertNotEquals(design, missing);
        Set<String> s1 = statedTables(missing); s1.remove("nodes_fts");
        assertNotEquals(real, s1);
        String invented = design.replace("Tables: ", "Tables: `bogus_table`, ");
        Set<String> s2 = statedTables(invented); s2.remove("nodes_fts");
        assertNotEquals(real, s2);
    }

    /** The disabled summary commands must stay out of the defs (no commented-out blocks) while DESIGN.md says so. */
    @Test
    void disabledSummaryCommands_areNotInTheDefs_andDesignSaysSo() throws IOException {
        assertFalse(allInternal.contains("summary") || allInternal.contains("set_summary"), "summary/set_summary are disabled (ticket 3100): no command(...) block");
        try (Stream<Path> s = Files.list(Path.of("commands/groups"))) {
            for (Path def : s.filter(p -> p.toString().endsWith(".def")).toList()) {
                String text = Files.readString(def);
                assertFalse(text.contains("//command("), def + ": no commented-out command block (delete it; history is in git)");
            }
        }
        assertTrue(design.contains("disabled and no longer in `commands/groups/*.def`"), "DESIGN.md section 10 must say the summary commands are disabled");
    }
}
