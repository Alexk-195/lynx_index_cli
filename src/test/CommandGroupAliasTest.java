// @file_purpose Tests command groups (commands/groups/*.def, grouped help) and the optional alias(...) mechanism (resolution, collisions, help display, TUI help/completion keys), ticket 2040
// @keywords command group getGroup getGroupTitle registerGroup alias getAliases findCommand collision register generateHelp group headings CommandHelp.allOf Completer.specsOf
import lynxindex.*;
import lynxindex.commands.Command;
import lynxindex.tui.Completer;
import lynxindex.tui.CommandHelp;
import org.junit.jupiter.api.*;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Ticket 2040: every command belongs to one of the groups of {@code commands/groups/*.def}, {@code help}
 * prints them under group headings, and an optional {@code alias(...)} resolves to the canonical command.
 * The real definitions declare no alias yet, so the alias tests register test commands.
 */
public class CommandGroupAliasTest {

    private static final List<String> GROUP_TITLES = List.of(
        "Search", "Read", "Sources", "Index", "Auto-refresh", "Reports", "System");

    /** A command with an alias (and optionally a group) that does nothing. */
    private static class TestCommand extends Command {
        private final List<String> aliases;
        private final String group;

        TestCommand(String hotword, String group, String... aliases) {
            super(hotword, "Test command " + hotword);
            this.group = group;
            this.aliases = List.of(aliases);
        }

        @Override public String getGroup() { return group; }
        @Override public String getGroupTitle() { return group == null ? null : "Group " + group; }
        @Override public List<String> getAliases() { return aliases; }
    }

    private static CommandRegistry realRegistry() {
        CommandRegistry registry = new CommandRegistry(null);
        CommandRegistrar.registerAllCommands(registry, true);
        return registry;
    }

    private static ConsoleOutput plainConsole() {
        ConsoleOutput out = new ConsoleOutput(new PrintStream(new ByteArrayOutputStream(), true), false);
        out.setOutputMode(ConsoleOutput.OutputMode.PLAIN);
        out.setColorsEnabled(false);
        return out;
    }

    // ------------------------------------------------------------------ groups

    @Test
    void everyRegisteredCommandHasAKnownGroup() {
        for (Command cmd : realRegistry().getAllCommands()) {
            assertNotNull(cmd.getGroup(), cmd.getHotword() + " has no group");
            assertTrue(GROUP_TITLES.contains(cmd.getGroupTitle()),
                cmd.getHotword() + " has unknown group title " + cmd.getGroupTitle());
        }
    }

    @Test
    void everyDefCommandIsInsideAGroupFile() throws Exception {
        List<Path> files;
        try (var s = Files.list(Path.of("commands", "groups"))) {
            files = s.filter(p -> p.getFileName().toString().endsWith(".def")).sorted().toList();
        }
        assertEquals(7, files.size(), "seven group files");
        int commands = 0;
        for (Path file : files) {
            String text = Files.readString(file).lines()
                .filter(l -> !l.isBlank() && !l.trim().startsWith("//")).collect(Collectors.joining("\n"));
            assertTrue(text.startsWith("group("), file + " must start with a group(<id>, \"<Title>\") entity");
            // a top-level (unindented) command is outside its group
            assertFalse(text.lines().anyMatch(l -> l.startsWith("command(")), file + ": command outside group");
            commands += (int) text.lines().filter(l -> l.startsWith("    command(")).count();
        }
        assertEquals(realRegistry().size(), commands, "all registered commands come from the group files");
        assertFalse(Files.exists(Path.of("commands", "commands.def")), "commands.def was split into groups");
    }

    @Test
    void helpPrintsGroupHeadingsInGroupFileOrderAndSortsWithinGroup() {
        String help = realRegistry().generateHelp(plainConsole());
        int last = -1;
        for (String title : GROUP_TITLES) {
            int at = help.indexOf("\n" + title + "\n");
            assertTrue(at > last, "heading '" + title + "' missing or out of order in:\n" + help);
            last = at;
        }
        assertTrue(help.indexOf("Other Commands:") > last, "Other Commands stays at the end");
        // alphabetical within the Search group: search < search_by_element < search_by_filename < search_count < search_recent < search_regex
        List<String> search = List.of("search", "search_by_element", "search_by_filename", "search_count", "search_recent", "search_regex");
        int prev = help.indexOf("\nSearch\n");
        for (String name : search) {
            int at = help.indexOf("\n  " + name + " - ", prev);
            assertTrue(at > prev, name + " not in alphabetical order inside Search");
            prev = at;
        }
    }

    @Test
    void reportCommandsAreInTheReportsGroupAndNotInSystem() {
        List<String> reports = List.of("report_add", "report_list", "report_run", "report_delete", "report_examples");
        CommandRegistry registry = realRegistry();
        for (String internal : reports) {
            Command cmd = registry.findCommand(internal);
            assertTrue(cmd != null, internal + " not registered");
            assertEquals("Reports", cmd.getGroupTitle(), internal);
        }
        long inGroup = registry.getAllCommands().stream().filter(c -> "Reports".equals(c.getGroupTitle())).count();
        assertEquals(reports.size(), inGroup, "Reports holds exactly the report commands");
        String help = registry.generateHelp(plainConsole());
        int from = help.indexOf("\nReports\n");
        int to = help.indexOf("\nSystem\n");
        assertTrue(from >= 0 && to > from, help);
        String section = help.substring(from, to);
        String system = help.substring(to);
        for (String internal : reports) {
            String shown = registry.findCommand(internal).getHotword();
            assertTrue(section.contains("\n  " + shown + " - "), shown + " missing under Reports:\n" + section);
            assertFalse(system.contains("\n  " + shown + " - "), shown + " still listed under System");
        }
    }

    @Test
    void helpKeepsUngroupedCommandsInRegistrationOrder() {
        CommandRegistry registry = new CommandRegistry(null);
        registry.register(new TestCommand("zeta", null), CommandLane.READ);
        registry.register(new TestCommand("alpha", null), CommandLane.READ);
        String help = registry.generateHelp(plainConsole());
        assertTrue(help.indexOf("zeta") < help.indexOf("alpha"), help);
    }

    @Test
    void welcomeCompactListUsesGroupHeadingsInGroupOrderWithoutBlankLines() {
        String compact = realRegistry().generateCompactCommandList(plainConsole());
        assertFalse(compact.contains("\n\n"), "no blank lines in the banner list:\n" + compact);
        List<String> lines = List.of(compact.split("\n"));
        List<String> headings = lines.stream().filter(l -> !l.startsWith(" ")).toList();
        assertEquals(GROUP_TITLES, headings, "one heading line per group, in group file order");
        int prev = lines.indexOf("Search");
        for (String name : List.of("search", "search_by_element", "search_by_filename", "search_count", "search_recent", "search_regex")) {
            int at = -1;
            for (int i = prev + 1; i < lines.size(); i++) {
                if (lines.get(i).startsWith("  " + name + " ")) { at = i; break; }
            }
            assertTrue(at > prev, name + " not alphabetical inside Search:\n" + compact);
            prev = at;
        }
    }

    @Test
    void welcomeCompactListKeepsUngroupedWithoutHeading() {
        CommandRegistry registry = new CommandRegistry(null);
        registry.register(new TestCommand("zeta", null), CommandLane.READ);
        registry.register(new TestCommand("alpha", null), CommandLane.READ);
        String compact = registry.generateCompactCommandList(plainConsole());
        assertTrue(compact.startsWith("  zeta"), compact);
        assertTrue(compact.indexOf("zeta") < compact.indexOf("alpha"), compact);
    }

    // ------------------------------------------------------------------ aliases

    @Test
    void aliasResolvesToCanonicalCommandCaseInsensitive() {
        CommandRegistry registry = new CommandRegistry(null);
        Command find = new TestCommand("find_files", "search", "find", "Locate");
        registry.register(find, CommandLane.READ);
        assertSame(find, registry.findCommand("find_files"));
        assertSame(find, registry.findCommand("find"));
        assertSame(find, registry.findCommand("FIND"));
        assertSame(find, registry.findCommand("locate"));
        assertNull(registry.findCommand("finder"));
        assertEquals(CommandLane.READ, registry.laneOf("find"));
        assertEquals("find_files", registry.findCommand("find").getHotword());
    }

    @Test
    void aliasCollisionsAreRejected() {
        CommandRegistry registry = new CommandRegistry(null);
        registry.register(new TestCommand("find_files", "search", "find"), CommandLane.READ);
        registry.register(new TestCommand("grep", "search"), CommandLane.READ);
        assertThrows(IllegalArgumentException.class,
            () -> registry.register(new TestCommand("other", "search", "GREP"), CommandLane.READ), "alias == hotword");
        assertThrows(IllegalArgumentException.class,
            () -> registry.register(new TestCommand("other", "search", "Find"), CommandLane.READ), "alias == alias");
        assertThrows(IllegalArgumentException.class,
            () -> registry.register(new TestCommand("find", "search"), CommandLane.READ), "hotword == alias");
        assertThrows(IllegalArgumentException.class,
            () -> registry.register(new TestCommand("other", "search", "x", "X"), CommandLane.READ), "twice in one command");
        assertEquals(2, registry.size(), "rejected commands are not registered");
    }

    @Test
    void realCommandsHaveNoAliasCollision() {
        // registerAllCommands would already have thrown; also check the mechanism is idle for now
        for (Command cmd : realRegistry().getAllCommands()) {
            assertTrue(cmd.getAliases().isEmpty(), cmd.getHotword() + " declares an alias; add it to this test's expectations");
        }
    }

    @Test
    void helpShowsAliasNextToCanonicalNameAndHelpByAliasWorks() {
        CommandRegistry registry = new CommandRegistry(null);
        registry.register(new TestCommand("find_files", "search", "find"), CommandLane.READ);
        String help = registry.generateHelp(plainConsole());
        assertTrue(help.contains("find_files (alias: find) - Test command find_files"), help);
        String detailed = registry.generateDetailedHelp(plainConsole(), "find");
        assertNotNull(detailed, "help <alias> works");
        assertTrue(detailed.contains("Aliases: find"), detailed);
    }

    @Test
    void tuiHelpAndCompletionKeyAliasesToTheSameEntry() {
        CommandRegistry registry = new CommandRegistry(null);
        registry.register(new TestCommand("find_files", "search", "find"), CommandLane.READ);
        Map<String, CommandHelp> helps = CommandHelp.allOf(registry);
        assertSame(helps.get("find_files"), helps.get("find"));
        assertEquals("find_files", CommandHelp.lookupOf(helps).apply("FIND").name());
        List<String> names = Completer.specsOf(registry).stream().map(Completer.CommandSpec::name).toList();
        assertEquals(List.of("find_files", "find"), names, "completion offers the alias");
    }

    @Test
    void mcpDispatchAcceptsAliasesInGeneratedSwitches() throws Exception {
        // The real defs have no alias, so check the template wiring plus the unchanged canonical mapping.
        assertEquals("find_files", McpToolRegistrar.commandOf("find_files"));
        assertNull(McpToolRegistrar.commandOf("find"), "no alias defined yet");
        String tpl = Files.readString(Path.of("commands", "mcp_tools.jtl"));
        assertTrue(tpl.contains("TemplateUtil.caseLabels(cmd)"), "switches in McpToolRegistrar emit alias case labels");
        String tools = Files.readString(Path.of("commands", "mcp_tools.jtl_header"));
        assertTrue(tools.contains("static String caseLabels"), "helper exists");
        String reg = Files.readString(Path.of("commands", "commands_registrar.jtl"));
        assertTrue(reg.contains("TemplateUtil.allCommands(root)"), "registrar validates groups and alias collisions");
    }
}
