// @file_purpose Doc/registry consistency (ticket 2985, D3): mcp_tool(true) commands vs docs/mcp_tools.md, README tables, "Not exposed over MCP", the stated tool count, class(...)/public_name(...) fields, TemplateUtil copies and PN constants
// @keywords class(...) ClassName class field public_name PN constants ticket 3051 3052 DocRegistryConsistencyTest mcp_tool commands/groups def docs/mcp_tools.md README tool table Not exposed over MCP tool count 19 drift hand maintained TemplateUtil copies
import static org.junit.jupiter.api.Assertions.*;

import lynxindex.PN;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.regex.*;
import java.util.stream.*;
import org.junit.jupiter.api.*;

/**
 * The tool tables and the tool count in the docs are maintained by hand; this test reads the command definitions
 * ({@code commands/groups/*.def}, the source of truth) and fails when the docs drift from them.
 * Pure file test: no database, no Meilisearch.
 */
class DocRegistryConsistencyTest {

    private final Set<String> all = new TreeSet<>();      // every PUBLIC command name (public_name(...), ticket 3052; the docs list public names)
    private final Set<String> internal = new TreeSet<>(); // every internal name = the command(...) entity name
    private final Map<String, String> publicOf = new TreeMap<>(); // internal name -> public name
    private final Set<String> exposed = new TreeSet<>();  // public names of the commands with an active mcp_tool(true)
    private String mcpTools, overview, readme, mcpChapter, design;

    @BeforeEach
    void load() throws IOException {
        Pattern command = Pattern.compile("^\\s*command\\((\\w+)\\)");
        Pattern pub = Pattern.compile("^\\s*public_name\\((\\w+)\\)");
        Pattern tool = Pattern.compile("^\\s*mcp_tool\\(true\\)");   // a commented-out //mcp_tool(true) does not match
        List<Path> defs;
        try (Stream<Path> s = Files.list(Path.of("commands/groups"))) {
            defs = s.filter(p -> p.toString().endsWith(".def")).sorted().toList();
        }
        assertFalse(defs.isEmpty(), "no commands/groups/*.def found (run from the project root)");
        Set<String> exposedInternal = new TreeSet<>();
        for (Path def : defs) {
            String cur = null;
            for (String line : Files.readAllLines(def)) {
                Matcher m = command.matcher(line);
                if (m.find()) { cur = m.group(1); internal.add(cur); }
                Matcher pm = pub.matcher(line);
                if (cur != null && pm.find()) { publicOf.put(cur, pm.group(1)); all.add(pm.group(1)); }
                if (cur != null && tool.matcher(line).find()) exposedInternal.add(cur);
            }
        }
        assertEquals(internal, publicOf.keySet(), "every command needs a public_name(...)");
        for (String i : exposedInternal) exposed.add(publicOf.get(i));
        mcpTools = Files.readString(Path.of("docs/mcp_tools.md"));
        overview = Files.readString(Path.of("docs/mcp_tools_overview.md"));
        readme = Files.readString(Path.of("README.md"));
        mcpChapter = Files.readString(Path.of("docs/manual/04-mcp-server.md"));
        design = Files.readString(Path.of("DESIGN.md"));
    }

    private static String between(String text, String from, String to) {
        int a = text.indexOf(from);
        assertTrue(a >= 0, "missing heading: " + from);
        int b = to == null ? -1 : text.indexOf(to, a + from.length());
        return b < 0 ? text.substring(a + from.length()) : text.substring(a + from.length(), b);
    }

    /** Names of the table rows that start with "| `name(". */
    private static Set<String> tableTools(String section) {
        Set<String> out = new TreeSet<>();
        Matcher m = Pattern.compile("^\\| `(\\w+)\\(", Pattern.MULTILINE).matcher(section);
        while (m.find()) out.add(m.group(1));
        return out;
    }

    /** Names of the tool headings (### `name`) of the generated overview. */
    private static Set<String> overviewTools(String md) {
        Set<String> out = new TreeSet<>();
        Matcher m = Pattern.compile("^### `(\\w+)`$", Pattern.MULTILINE).matcher(md);
        while (m.find()) out.add(m.group(1));
        return out;
    }

    @Test
    void mcpToolsOverviewMd_listsExactlyTheMcpTools() {
        assertEquals(exposed, overviewTools(overview), "docs/mcp_tools_overview.md tool headings vs mcp_tool(true) in commands/groups/*.def");
    }

    /** docs/mcp_tools.md explains the concept only: it points to the generated overview and lists no tool table. */
    @Test
    void mcpToolsMd_isConceptOnly_andPointsToTheOverview() {
        assertTrue(mcpTools.contains("mcp_tools_overview.md"), "docs/mcp_tools.md must point to docs/mcp_tools_overview.md");
        assertTrue(tableTools(mcpTools).isEmpty(), "docs/mcp_tools.md must not list tools in tables (they are generated into the overview): " + tableTools(mcpTools));
    }

    private static Set<String> chapterTools(String chapter) {
        return tableTools(between(chapter, "## Tools", "## Manual verification checklist"));
    }

    /** Ticket 3174: the tool tables moved from README.md into the manual chapter 04. */
    @Test
    void manualChapter04_toolTables_listExactlyTheMcpTools() {
        assertEquals(exposed, chapterTools(mcpChapter), "docs/manual/04-mcp-server.md MCP tool tables vs mcp_tool(true) in commands/groups/*.def");
    }

    /** The check must really fail when the table in the chapter is edited (a row removed, a row added). */
    @Test
    void manualChapter04_toolTableCheck_failsWhenTheTableIsEdited() {
        String first = exposed.iterator().next();
        String removed = mcpChapter.replaceAll("(?m)^\\| `" + first + "\\(.*$", "");
        assertNotEquals(exposed, chapterTools(removed), "removing the row of '" + first + "' must be detected");
        String added = mcpChapter.replace("## Manual verification checklist", "| `bogus_tool(x)` | invented |\n\n## Manual verification checklist");
        assertNotEquals(exposed, chapterTools(added), "an invented row must be detected");
    }

    @Test
    void readme_hasNoToolTableAnymore() {
        assertTrue(tableTools(readme).isEmpty(), "README.md must not list MCP tools in tables (they live in docs/manual/04-mcp-server.md): " + tableTools(readme));
    }

    @Test
    void overviewCliOnlyLines_nameEveryOtherCommand() {
        Set<String> mentioned = new TreeSet<>();
        Matcher line = Pattern.compile("^CLI only: (.*)$", Pattern.MULTILINE).matcher(overview);
        while (line.find()) {
            Matcher span = Pattern.compile("`([^`]+)`").matcher(line.group(1));
            while (span.find()) mentioned.add(span.group(1));
        }
        Set<String> others = new TreeSet<>(all);
        others.removeAll(exposed);
        assertEquals(others, mentioned, "commands without mcp_tool(true) vs the 'CLI only:' lines of docs/mcp_tools_overview.md");
    }

    @Test
    void statedToolCount_matchesTheNumberOfMcpTools() {
        String n = String.valueOf(exposed.size());
        assertTrue(overview.startsWith("# MCP tools overview: all " + n + " tools "), "docs/mcp_tools_overview.md title must say 'all " + n + " tools'");
        assertTrue(mcpChapter.contains("The " + n + " MCP tools below"), "docs/manual/04-mcp-server.md must say 'The " + n + " MCP tools below'");
        assertTrue(mcpChapter.contains("returns all " + n + " tools"), "docs/manual/04-mcp-server.md checklist must say 'returns all " + n + " tools'");
        assertTrue(design.contains("served as " + n + " MCP tools"), "DESIGN.md must say 'served as " + n + " MCP tools'");
    }

    /**
     * Ticket 3051: every command has exactly one class(<Name>) in the defs (mandatory, no derivation from the hotword),
     * a valid Java identifier ending in "Command", unique case-insensitively, and the class exists in
     * src/lynxindex/commands. Pure file test (the generator itself repeats the checks, see DocRegistryGeneratorTest.generator_rejectsMissingDuplicateAndInvalidClass).
     */
    @Test
    void everyCommand_hasAUniqueValidClassField_andTheClassExists() throws IOException {
        Pattern command = Pattern.compile("^\\s*command\\((\\w+)\\)");
        Pattern cls = Pattern.compile("^\\s*class\\(([^)]*)\\)");
        Map<String, String> byClass = new HashMap<>();   // lower-case class -> hotword
        Map<String, Integer> count = new TreeMap<>();    // hotword -> number of class(...) lines
        try (Stream<Path> s = Files.list(Path.of("commands/groups"))) {
            for (Path def : s.filter(p -> p.toString().endsWith(".def")).sorted().toList()) {
                String cur = null;
                for (String line : Files.readAllLines(def)) {
                    Matcher m = command.matcher(line);
                    if (m.find()) { cur = m.group(1); count.put(cur, 0); continue; }
                    Matcher c = cls.matcher(line);
                    if (cur != null && c.find()) {
                        count.merge(cur, 1, Integer::sum);
                        String name = c.group(1).trim();
                        assertTrue(name.matches("[A-Z][A-Za-z0-9]*") && name.endsWith("Command") && !name.equals("Command"),
                            "command(" + cur + "): invalid class(" + name + ")");
                        String prev = byClass.put(name.toLowerCase(Locale.ROOT), cur);
                        assertNull(prev, "class(" + name + ") of command(" + cur + ") clashes with command(" + prev + ")");
                        assertTrue(Files.isRegularFile(Path.of("src/lynxindex/commands/" + name + ".java")),
                            "command(" + cur + "): src/lynxindex/commands/" + name + ".java does not exist (./run.sh generate)");
                    }
                }
            }
        }
        assertEquals(internal, count.keySet());
        count.forEach((k, v) -> assertEquals(1, v, "command(" + k + ") needs exactly one class(<ClassName>)"));
    }

    /**
     * Ticket 3052: every command has exactly one public_name(<name>) in the defs ([a-z][a-z0-9_]*), the public names are
     * unique and do not collide with another command's internal name or an alias (pure file test; the generator repeats
     * the checks, see DocRegistryGeneratorTest.generator_rejectsBadPublicNamesAndCollisions).
     */
    @Test
    void everyCommand_hasOneValidPublicName_withoutCollisions() throws IOException {
        Pattern command = Pattern.compile("^\\s*command\\((\\w+)\\)");
        Pattern pub = Pattern.compile("^\\s*public_name\\(([^)]*)\\)");
        Pattern alias = Pattern.compile("^\\s*alias\\(([^)]*)\\)");
        Map<String, Integer> count = new TreeMap<>();
        Map<String, String> owner = new HashMap<>();   // lower-case name -> description
        List<String> names = new ArrayList<>();
        try (Stream<Path> s = Files.list(Path.of("commands/groups"))) {
            for (Path def : s.filter(p -> p.toString().endsWith(".def")).sorted().toList()) {
                String cur = null;
                for (String line : Files.readAllLines(def)) {
                    Matcher m = command.matcher(line);
                    if (m.find()) { cur = m.group(1); count.put(cur, 0); names.add(cur); continue; }
                    Matcher p = pub.matcher(line);
                    if (cur != null && p.find()) {
                        count.merge(cur, 1, Integer::sum);
                        assertTrue(p.group(1).trim().matches("[a-z][a-z0-9_]*"), "command(" + cur + "): invalid public_name(" + p.group(1) + ")");
                        if (!p.group(1).trim().equalsIgnoreCase(cur)) names.add(p.group(1).trim());
                    }
                    Matcher a = alias.matcher(line);
                    if (cur != null && a.find()) for (String n : a.group(1).split(",")) names.add(n.trim());
                }
            }
        }
        assertEquals(internal, count.keySet());
        count.forEach((k, v) -> assertEquals(1, v, "command(" + k + ") needs exactly one public_name(<name>)"));
        Set<String> seen = new HashSet<>();
        for (String n : names) assertTrue(seen.add(n.toLowerCase(Locale.ROOT)), "name '" + n + "' is used twice (public names, internal names and aliases share one namespace)");
    }

    /**
     * Ticket 3052: the two TemplateUtil copies (commands.jtl_header for commands.jtl and commands_registrar.jtl,
     * mcp_tools.jtl_header for mcp_tools.jtl and public_names.jtl) must not drift: escJava and everything from CmdRef to
     * the end of the class (allCommands, classNameOf, publicNameOf, checkEntityName, aliasesOf, aliasList, caseLabels)
     * are identical. The commands copy may have extra methods before CmdRef.
     */
    @Test
    void templateUtilCopies_shareIdenticalCode() throws IOException {
        String cmds = Files.readString(Path.of("commands/commands.jtl_header"));
        String tools = Files.readString(Path.of("commands/mcp_tools.jtl_header"));
        String marker = "    /** A command of the merged def together with its group";
        assertTrue(cmds.contains(marker) && tools.contains(marker), "marker comment of CmdRef missing");
        assertEquals(tools.substring(tools.indexOf(marker)), cmds.substring(cmds.indexOf(marker)),
            "TemplateUtil copies drifted: keep commands/commands.jtl_header and commands/mcp_tools.jtl_header identical from CmdRef on");
        String esc = tools.substring(tools.indexOf("    static String escJava"), tools.indexOf(marker)).strip();
        assertTrue(cmds.contains(esc), "escJava differs between the TemplateUtil copies");
    }

    /** Ticket 3052: PN has exactly one String constant per command: identifier = internal entity name, value = public name. */
    @Test
    void pn_hasOneConstantPerCommand_valueIsThePublicName() throws Exception {
        Set<String> fields = new TreeSet<>();
        for (java.lang.reflect.Field f : PN.class.getDeclaredFields()) {
            assertTrue(java.lang.reflect.Modifier.isPublic(f.getModifiers()) && java.lang.reflect.Modifier.isStatic(f.getModifiers())
                && java.lang.reflect.Modifier.isFinal(f.getModifiers()) && f.getType() == String.class, "PN." + f.getName() + " must be public static final String");
            fields.add(f.getName());
            assertEquals(publicOf.get(f.getName()), f.get(null), "PN." + f.getName() + " vs public_name(...) in the defs");
        }
        assertEquals(internal, fields, "PN needs one constant per command (./run.sh generate)");
    }
}
