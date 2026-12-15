// @file_purpose Tests public_name(...) vs the internal entity name (hidden alias) in Command, CommandRegistry, help, completion and McpProtocolHandler, ticket 3052
// @keywords public_name internal name hidden alias getInternalName matches register collision laneOf help completion PN Command CommandRegistry zz_pub zz_int
import lynxindex.*;
import lynxindex.commands.Command;
import lynxindex.tui.CommandHelp;
import lynxindex.tui.Completer;
import org.junit.jupiter.api.*;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Ticket 3052: a command has a PUBLIC name (what help, usage, completion and tools/list show) and an INTERNAL name (the
 * entity name of the def, the key of the lane map); the internal name keeps working as a hidden alias and is never
 * listed. All real public names equal the entity names today, so these tests use test commands with a different public
 * name (public {@code zz_pub}, internal {@code zz_int}, alias {@code zz_al}); the generator side is in
 * {@code DocRegistryConsistencyTest}.
 */
public class PublicNameTest extends McpServerTestBase {

    /** Records its calls; public name {@code pub}, internal name {@code internal}, visible aliases {@code aliases}. */
    private static class NamedCommand extends Command {
        final String internal;
        final List<String> aliases;
        final List<String> calls = new ArrayList<>();

        NamedCommand(String pub, String internal, String... aliases) {
            super(pub, "Test command " + pub);
            this.internal = internal;
            this.aliases = List.of(aliases);
        }

        @Override public String getInternalName() { return internal; }
        @Override public List<String> getAliases() { return aliases; }
        @Override public void execute(LynxIndexCLI cli, String arg) { calls.add("cli:" + arg); }
        @Override public void executeStructured(LynxIndexCLI cli, String positional, Map<String, String> flags) {
            calls.add("mcp:" + positional);
        }
    }

    private static ConsoleOutput plainConsole(ByteArrayOutputStream sink) {
        ConsoleOutput out = new ConsoleOutput(new PrintStream(sink, true), false);
        out.setOutputMode(ConsoleOutput.OutputMode.PLAIN);
        out.setColorsEnabled(false);
        return out;
    }

    private static CommandRegistry registryWith(Command... commands) {
        CommandRegistry registry = new CommandRegistry(null);
        for (Command c : commands) registry.register(c, CommandLane.READ);
        return registry;
    }

    // ------------------------------------------------------------------ dispatch by every name

    @Test
    void aCommandIsCalledByPublicNameInternalNameAndAlias_inCliAndMcpDispatch() {
        NamedCommand cmd = new NamedCommand("zz_pub", "zz_int", "zz_al");
        CommandRegistry registry = registryWith(cmd);
        assertTrue(registry.execute(cli, "zz_pub", "1"));
        assertTrue(registry.execute(cli, "ZZ_INT", "2"), "the internal name is a hidden alias, case-insensitive");
        assertTrue(registry.execute(cli, "zz_al", "3"));
        assertTrue(registry.executeStructured(cli, "zz_int", "4", Map.of()), "MCP dispatch by the internal name");
        assertTrue(registry.executeStructured(cli, "zz_pub", "5", Map.of()));
        assertFalse(registry.execute(cli, "zz_other", ""));
        assertEquals(List.of("cli:1", "cli:2", "cli:3", "mcp:4", "mcp:5"), cmd.calls);
        assertSame(cmd, registry.findCommand("zz_int"));
        assertTrue(cmd.matches("Zz_Int") && cmd.matches("zz_pub") && cmd.matches("zz_al") && !cmd.matches("zz_x"));
    }

    @Test
    void laneIsKeyedByTheInternalNameAndFoundByEveryName() {
        CommandRegistry registry = new CommandRegistry(null);
        registry.register(new NamedCommand("zz_pub", "zz_int", "zz_al"), CommandLane.EXCLUSIVE);
        registry.register(new NamedCommand("zz_read", "zz_read_int"), CommandLane.READ);
        for (String name : List.of("zz_pub", "zz_int", "zz_al", "ZZ_INT")) {
            assertEquals(CommandLane.EXCLUSIVE, registry.laneOf(name), name);
            assertEquals(CommandLane.EXCLUSIVE, registry.laneOfLine(name + " arg"), name);
        }
        assertEquals(CommandLane.READ, registry.laneOf("zz_read_int"));
        assertEquals(CommandLane.READ, registry.laneOf("zz_read"));
        assertThrows(IllegalArgumentException.class, () -> registry.laneOf("zz_nope"));
    }

    @Test
    void anExclusiveCommandRunsByItsInternalName() {
        NamedCommand cmd = new NamedCommand("zz_pub", "zz_int");
        CommandRegistry registry = new CommandRegistry(null);
        registry.register(cmd, CommandLane.EXCLUSIVE);
        assertTrue(registry.execute(cli, "zz_int", "x"));
        assertEquals(List.of("cli:x"), cmd.calls);
    }

    // ------------------------------------------------------------------ never listed

    @Test
    void theInternalNameIsNeverListedInHelpCompactListDetailedHelpTuiOrCompletion() {
        CommandRegistry registry = registryWith(new NamedCommand("zz_pub", "zz_int", "zz_al"));
        ByteArrayOutputStream sink = new ByteArrayOutputStream();
        ConsoleOutput out = plainConsole(sink);
        String help = registry.generateHelp(out);
        assertTrue(help.contains("zz_pub (alias: zz_al) - Test command zz_pub"), help);
        assertFalse(help.contains("zz_int"), help);
        String compact = registry.generateCompactCommandList(out);
        assertTrue(compact.contains("zz_pub") && !compact.contains("zz_int"), compact);

        for (String asked : List.of("zz_pub", "zz_int", "zz_al")) {
            String detailed = registry.generateDetailedHelp(out, asked);
            assertNotNull(detailed, "help <" + asked + "> works");
            assertTrue(detailed.startsWith("Usage: zz_pub"), detailed);
            assertTrue(detailed.contains("Aliases: zz_al"), detailed);
            assertFalse(detailed.contains("zz_int"), detailed);
        }

        Map<String, CommandHelp> helps = CommandHelp.allOf(registry);
        assertEquals(Set.of("zz_pub", "zz_al"), helps.keySet(), "TUI help keys: public name and visible aliases");
        List<String> completion = Completer.specsOf(registry).stream().map(Completer.CommandSpec::name).toList();
        assertEquals(List.of("zz_pub", "zz_al"), completion, "Tab completion offers the public name and the alias only");
        assertEquals("zz_pub", helps.get("zz_pub").name());
        assertEquals("Usage: zz_pub", helps.get("zz_pub").usage());
    }

    @Test
    void helpByEveryNameShowsThePublicNameInTheTitle_cliDispatch() {
        cli.getCommandRegistry().register(new NamedCommand("zz_pub", "zz_int", "zz_al"), CommandLane.READ);
        for (String line : List.of("help zz_int", "--help ZZ_INT", "-h zz_al", "help zz_pub")) {
            ByteArrayOutputStream sink = new ByteArrayOutputStream();
            assertTrue(cli.dispatch(plainConsole(sink), line), line);
            String text = sink.toString();
            assertTrue(text.contains("=== Command Help: zz_pub ==="), line + ":\n" + text);
            // the one allowed place of the internal name: the rename hint (ticket 3056)
            String shown = text.replaceAll("(?m)^Note: \\S+ is now zz_pub \\(the old name still works\\)\\.$", "");
            assertFalse(shown.contains("zz_int") || shown.contains("ZZ_INT"), "the internal name is never shown: " + line + "\n" + text);
        }
    }

    @Test
    void theHelpCommandIsRecognisedByItsInternalName_forCompletion() {
        // the help command keeps its positional "command" completion when its public name changes
        CommandRegistry registry = registryWith(new NamedCommand("zz_show_help", "help"));
        Completer.CommandSpec spec = Completer.specsOf(registry).get(0);
        assertEquals("zz_show_help", spec.name());
        assertNotNull(spec.positional(), "positional command argument of help");
        assertEquals("command", spec.positional().name());
    }

    @Test
    void getAliasesNeverContainsTheInternalName_realCommands() {
        CommandRegistry registry = new CommandRegistry(null);
        CommandRegistrar.registerAllCommands(registry, true);
        for (Command cmd : registry.getAllCommands()) {
            assertFalse(cmd.getAliases().stream().anyMatch(a -> a.equalsIgnoreCase(cmd.getInternalName())),
                cmd.getHotword() + ": the internal name must stay out of getAliases()");
            assertSame(cmd, registry.findCommand(cmd.getInternalName()), "internal name resolves: " + cmd.getInternalName());
            try {   // PN: identifier = the internal name (the generated getInternalName()), value = the public name
                assertEquals(cmd.getHotword(), PN.class.getField(cmd.getInternalName()).get(null));
            } catch (ReflectiveOperationException e) {
                fail("no PN constant for " + cmd.getInternalName());
            }
        }
    }

    // ------------------------------------------------------------------ collisions (registry)

    @Test
    void collisionsAcrossPublicInternalAndAliasNamesAreRejected() {
        CommandRegistry registry = registryWith(
            new NamedCommand("a_pub", "a_int", "a_al"),
            new NamedCommand("b", "b"));
        assertEquals(2, registry.size());
        String[][] bad = {
            {"a_int", "x1"},              // public == other's internal
            {"a_pub", "x2"},              // public == other's public
            {"a_al", "x3"},               // public == other's alias
            {"x4", "A_PUB"},              // internal == other's public (case-insensitive)
            {"x5", "a_int"},              // internal == other's internal
            {"x6", "a_al"},               // internal == other's alias
        };
        for (String[] pi : bad) {
            assertThrows(IllegalArgumentException.class,
                () -> registry.register(new NamedCommand(pi[0], pi[1]), CommandLane.READ), pi[0] + " / " + pi[1]);
        }
        assertThrows(IllegalArgumentException.class,
            () -> registry.register(new NamedCommand("x7", "x7_int", "a_int"), CommandLane.READ), "alias == other's internal");
        assertThrows(IllegalArgumentException.class,
            () -> registry.register(new NamedCommand("x8", "x8_int", "B"), CommandLane.READ), "alias == other's public");
        assertThrows(IllegalArgumentException.class,
            () -> registry.register(new NamedCommand("x9", "x9_int", "x9_int"), CommandLane.READ), "alias == own internal name");
        assertThrows(IllegalArgumentException.class,
            () -> registry.register(new NamedCommand("x10", "x10_int", "X10"), CommandLane.READ), "alias == own public name");
        assertEquals(2, registry.size(), "rejected commands are not registered");
        // own internal == own public is the normal case (b above) and fine; a clean new command still registers
        registry.register(new NamedCommand("c_pub", "c_int"), CommandLane.READ);
        assertEquals(3, registry.size());
    }

    // ------------------------------------------------------------------ MCP

    @Test
    void mcpToolsMapToTheirInternalKey_andTheArgumentNoteStillAppears() throws Exception {
        CommandRegistry registry = new CommandRegistry(null);
        CommandRegistrar.registerAllCommands(registry, true);
        var tools = sendMessage("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}").path("result").path("tools");
        assertTrue(tools.size() > 0);
        for (var t : tools) {
            String tool = t.path("name").asText();
            Command cmd = registry.findCommand(tool);
            assertNotNull(cmd, tool);
            assertEquals(cmd.getInternalName(), McpToolRegistrar.commandOf(tool), "commandOf returns the INTERNAL key of " + tool);
            assertEquals(cmd.getHotword(), tool, "tools/list shows the public name");
            assertNotNull(McpToolRegistrar.commandOf(cmd.getInternalName()), "the internal name is a hidden alias of the tool");
        }
        // the note lookup goes through commandOf (key = internal name), so a call keeps its note
        String text = toolCallText("list_sources", "{\"max_results\":5}");
        assertTrue(text.startsWith("Note: ignored unknown argument 'max_results' (valid: "), text);
    }
}
