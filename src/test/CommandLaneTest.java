// @file_purpose Tests the command lane classification (read|exclusive) of every command and MCP tool, ticket 1971
// @keywords lane read exclusive laneOf classification registry commands/groups group files mcp tools scheduler
import lynxindex.*;
import lynxindex.commands.Command;
import org.junit.jupiter.api.*;

import com.fasterxml.jackson.databind.JsonNode;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Ticket 1971: every command declares {@code lane(read|exclusive)} in the group files (commands/groups/*.def), the registry
 * exposes it via {@link CommandRegistry#laneOf(String)}, and MCP tools map to their command.
 */
public class CommandLaneTest extends McpServerTestBase {

    private static final Path GROUPS_DIR = Path.of("commands", "groups");
    private static final Path FORMAT_README = Path.of("commands", "README.md");

    /**
     * Expected exclusive set. Rule: writes the DB or Meilisearch (or other persistent state), or
     * holds the DB for long. Every command not listed here must be READ.
     */
    private static final Set<String> EXCLUSIVE = Set.of(
        "index_file", "reindex", "compact", "grep_index", "index_remove",
        "add_source", "add_git_repo", "refresh", "refresh_all", "eval",
        "verify", "write_config",
        "remove_source", "change_source", "auto_refresh_add", "auto_refresh_remove",
        "auto_refresh_trigger", "auto_refresh_set", "init", "report_add", "report_delete", "report_examples");

    /** Read commands named in the ticket; guards against an accidental reclassification. */
    private static final Set<String> READ_SAMPLE = Set.of(
        "search", "find_files", "grep", "read_file_lines",
        "list_sources", "list_folder", "status", "help", "version", "recent", "count",
        "auto_refresh_list", "set_mode");

    /** hotword -> lane value, parsed straight from all commands/groups/*.def. */
    private static Map<String, String> lanesFromDef() throws Exception {
        Map<String, String> lanes = new LinkedHashMap<>();
        List<Path> files;
        try (var s = Files.list(GROUPS_DIR)) {
            files = s.filter(p -> p.getFileName().toString().endsWith(".def")).sorted().toList();
        }
        for (Path file : files) {
            String def = Files.readString(file);
            Matcher m = Pattern.compile("(?m)^ {4}command\\((\\w+)\\)\\s*\\{(.*?)^ {4}\\}", Pattern.DOTALL)
                .matcher(def);
            while (m.find()) {
                Matcher lane = Pattern.compile("(?m)^\\s*lane\\((\\w+)\\)").matcher(m.group(2));
                lanes.put(m.group(1), lane.find() ? lane.group(1) : null);
            }
        }
        return lanes;
    }

    @Test
    void everyDefCommandDeclaresAValidLane() throws Exception {
        Map<String, String> lanes = lanesFromDef();
        assertFalse(lanes.isEmpty(), "no commands parsed from the group files");
        for (Map.Entry<String, String> e : lanes.entrySet()) {
            assertNotNull(e.getValue(), "command(" + e.getKey() + ") has no lane()");
            assertTrue(e.getValue().equals("read") || e.getValue().equals("exclusive"),
                "command(" + e.getKey() + ") has invalid lane '" + e.getValue() + "'");
        }
    }

    @Test
    void ruleIsDocumentedInDefAndGeneratorRejectsMissingLane() throws Exception {
        String def = Files.readString(FORMAT_README);
        assertTrue(def.contains("lane(read | exclusive)"), "lane() format is documented in commands/README.md");
        assertTrue(def.contains("writes the SQLite DB or"), "classification rule is documented");
        String tpl = Files.readString(Path.of("commands", "commands_registrar.jtl"));
        assertTrue(tpl.contains("missing lane(read|exclusive)"), "generator errors on a missing lane");
        assertTrue(tpl.contains("lane must be read or exclusive"), "generator errors on an invalid lane");
    }

    @Test
    void everyRegisteredCommandIsClassifiedAsInDef() throws Exception {
        CommandRegistry registry = cli.getCommandRegistry();
        Map<String, String> defLanes = lanesFromDef();
        List<Command> all = registry.getAllCommands();
        assertEquals(defLanes.size(), all.size(), "registry holds every the group files command");
        for (Command cmd : all) {
            String name = cmd.getInternalName();   // the def key (entity); the public name differs since 3056
            CommandLane lane = registry.laneOf(name);
            assertNotNull(lane, name + " is unclassified");
            assertEquals(defLanes.get(name), lane.name().toLowerCase(Locale.ROOT),
                name + " lane differs from the group files");
            CommandLane expected = EXCLUSIVE.contains(name) ? CommandLane.EXCLUSIVE : CommandLane.READ;
            assertEquals(expected, lane, "lane of " + name);
        }
        for (String name : EXCLUSIVE) {
            assertNotNull(registry.findCommand(name), "expected exclusive command exists: " + name);
        }
        for (String name : READ_SAMPLE) {
            assertEquals(CommandLane.READ, registry.laneOf(name), name + " is read lane");
        }
    }

    @Test
    void mcpToolsMapToTheirCommandAndAreReadLane() throws Exception {
        CommandRegistry registry = cli.getCommandRegistry();
        JsonNode tools = sendMessage("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}")
            .path("result").path("tools");
        assertTrue(tools.size() > 0, "tools/list is not empty");
        for (JsonNode t : tools) {
            String tool = t.path("name").asText();
            String command = McpToolRegistrar.commandOf(tool);
            assertEquals(tool, registry.findCommand(command).getHotword(), "MCP tool maps to the command whose public name it is");
            assertNotNull(registry.findCommand(command), "tool " + tool + " has a registered command");
            // MCP is read-only (ticket 1984) with one owner-approved exception (ticket 2820): agents may add and delete
            // stored reports (exclusive lane). The report SQL is validated by ReportSql, so the tools cannot touch other data.
            CommandLane expected = tool.equals("report_add") || tool.equals("report_remove") ? CommandLane.EXCLUSIVE : CommandLane.READ;
            assertEquals(expected, registry.laneOf(command), "lane of MCP tool " + tool);
        }
        assertNull(McpToolRegistrar.commandOf("db_query"), "db_query left the MCP surface in ticket 3260 (CLI/TUI only)");
        assertNull(McpToolRegistrar.commandOf("index_file"), "index_file is CLI/prompt only (ticket 1984)");
        assertNull(McpToolRegistrar.commandOf("no_such_tool"));
    }

    @Test
    void laneOf_isCaseInsensitiveAndRejectsUnknown() {
        CommandRegistry registry = cli.getCommandRegistry();
        assertEquals(CommandLane.EXCLUSIVE, registry.laneOf("REFRESH"));
        assertThrows(IllegalArgumentException.class, () -> registry.laneOf("no_such_command"));
    }

    @Test
    void register_requiresALane() {
        CommandRegistry registry = cli.getCommandRegistry();
        Command cmd = new Command("lane_test_cmd", "test") {};
        assertThrows(IllegalArgumentException.class, () -> registry.register(cmd, null));
        registry.register(cmd, CommandLane.EXCLUSIVE);
        assertEquals(CommandLane.EXCLUSIVE, registry.laneOf("lane_test_cmd"));
    }
}
