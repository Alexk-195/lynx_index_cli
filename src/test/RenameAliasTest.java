// @file_purpose Ticket 3056 (step F of 3050): the final public names are shown everywhere, the old (internal) names stay accepted aliases that answer with a one-line hint
// @keywords rename old name alias hint public_name search_regex search_by_filename source_add index_push help tools/list completion ticket 3056 3050
import lynxindex.*;
import lynxindex.commands.Command;
import lynxindex.tui.CommandHelp;
import lynxindex.tui.Completer;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.*;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Ticket 3056: the table below is the owner's final naming (3050, "Owner decisions 2026-12-05"), with LITERAL names on
 * purpose: a rename shows up as a change of this file. Old names are accepted forever in the CLI and over MCP and
 * answered with {@code Note: <old> is now <new> (the old name still works).}; they are never listed.
 */
public class RenameAliasTest extends McpServerTestBase {

    /** old (internal entity) name -> new public name. */
    private static final Map<String, String> RENAMED = new LinkedHashMap<>();
    static {
        String[][] t = {
            {"count", "search_count"}, {"grep", "search_regex"}, {"find_files", "search_by_filename"},
            {"find_element", "search_by_element"}, {"recent", "search_recent"},
            {"outline", "read_outline"}, {"duplicates", "read_duplicates"},
            {"add_source", "source_add"}, {"add_git_repo", "source_add_git"}, {"remove_source", "source_remove"},
            {"change_source", "source_set"}, {"list_sources", "source_list"},
            {"reindex", "index_push"}, {"compact", "index_compact"}, {"verify", "index_verify"},
            {"grep_index", "index_regex"}, {"init", "index_init"},
            {"report_delete", "report_remove"}, {"report_examples", "report_add_examples"}};
        for (String[] p : t) RENAMED.put(p[0], p[1]);
    }

    /** The 8 renamed commands that are MCP tools. */
    private static final Set<String> RENAMED_TOOLS = Set.of("count", "grep", "find_files", "find_element", "recent", "outline", "list_sources", "report_delete");

    private static CommandRegistry realRegistry() {
        CommandRegistry registry = new CommandRegistry(null);
        CommandRegistrar.registerAllCommands(registry, true);
        return registry;
    }

    private static ConsoleOutput plainConsole(ByteArrayOutputStream sink) {
        ConsoleOutput out = new ConsoleOutput(new PrintStream(sink, true), false);
        out.setOutputMode(ConsoleOutput.OutputMode.PLAIN);
        out.setColorsEnabled(false);
        return out;
    }

    private static String hint(String old, String now) {
        return "Note: " + old + " is now " + now + " (the old name still works).";
    }

    @Test
    void theOwnersTableIsApplied_publicNamesAreTheNewNames() {
        assertEquals(19, RENAMED.size());
        CommandRegistry registry = realRegistry();
        for (Map.Entry<String, String> e : RENAMED.entrySet()) {
            Command byOld = registry.findCommand(e.getKey());
            assertNotNull(byOld, e.getKey());
            assertEquals(e.getValue(), byOld.getHotword(), "public name of " + e.getKey());
            assertEquals(e.getKey(), byOld.getInternalName(), "the entity name stays internal");
            assertSame(byOld, registry.findCommand(e.getValue()));
            assertEquals(registry.laneOf(e.getValue()), registry.laneOf(e.getKey()), "lane by old and new name");
            assertEquals(e.getValue(), fieldValue(e.getKey()), "PN." + e.getKey());
        }
        // unchanged names (owner: refresh, list_folder, help, report_add, ... stay)
        for (String same : List.of("search", "read_file_lines", "read_element", "list_folder", "refresh", "refresh_all",
                "index_file", "index_remove", "auto_refresh_add", "auto_refresh_list", "auto_refresh_remove", "auto_refresh_trigger", "auto_refresh_set",
                "version", "help", "status", "set_mode", "write_config", "eval", "db_query", "report_add", "report_list", "report_run")) {
            assertEquals(same, registry.findCommand(same).getHotword(), same);
            assertNull(registry.renameHint(same), same);
        }
    }

    private static String fieldValue(String entity) {
        try {
            return (String) PN.class.getField(entity).get(null);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    @Test
    void everyOldNameIsAcceptedWithTheHint_everyNewNameWithout() {
        CommandRegistry registry = realRegistry();
        for (Map.Entry<String, String> e : RENAMED.entrySet()) {
            assertEquals(hint(e.getKey(), e.getValue()), registry.renameHint(e.getKey()), e.getKey());
            assertEquals(hint(e.getKey().toUpperCase(Locale.ROOT), e.getValue()), registry.renameHint(e.getKey().toUpperCase(Locale.ROOT)), "case-insensitive");
            assertNull(registry.renameHint(e.getValue()), e.getValue());
        }
        assertNull(registry.renameHint("no_such_command"));
    }

    @Test
    void oldNamesAreNotListed_newNamesAre_inHelpCompletionHelpCardsAndToolsList() throws Exception {
        CommandRegistry registry = realRegistry();
        ConsoleOutput console = plainConsole(new ByteArrayOutputStream());
        String help = registry.generateHelp(console);
        String compact = registry.generateCompactCommandList(console);
        List<String> completion = Completer.specsOf(registry).stream().map(Completer.CommandSpec::name).toList();
        Set<String> cards = CommandHelp.allOf(registry).keySet();
        Set<String> tools = new HashSet<>();
        for (JsonNode t : sendMessage("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}").path("result").path("tools")) tools.add(t.path("name").asText());
        for (Map.Entry<String, String> e : RENAMED.entrySet()) {
            String old = e.getKey(), now = e.getValue();
            assertTrue(help.contains("\n  " + now + " - "), "help lists " + now);
            assertFalse(help.contains("\n  " + old + " - "), "help does not list " + old);
            assertTrue(compact.contains("\n  " + now + " ") || compact.contains("  " + now + " "), "compact list shows " + now);
            assertFalse(compact.contains("\n  " + old + " "), "compact list does not show " + old);
            assertTrue(completion.contains(now), "Tab completion offers " + now);
            assertFalse(completion.contains(old), "Tab completion does not offer " + old);
            assertTrue(cards.contains(now), "help card of " + now);
            assertFalse(cards.contains(old), "no help card under " + old);
            assertEquals(RENAMED_TOOLS.contains(old), tools.contains(now), "tools/list shows " + now + " iff it is an MCP tool");
            assertFalse(tools.contains(old), "tools/list does not list " + old);
        }
        assertEquals(18, tools.size());
        assertFalse(tools.contains("db_query"), "db_query is CLI/TUI only since ticket 3260");
        // the detailed help of an old name is the one of the new command, with the title of the new name and the hint
        ByteArrayOutputStream sink = new ByteArrayOutputStream();
        assertTrue(cli.dispatch(plainConsole(sink), "help find_files"));
        String text = sink.toString();
        assertTrue(text.contains("=== Command Help: search_by_filename ==="), text);
        assertTrue(text.trim().endsWith(hint("find_files", "search_by_filename")), text);
    }

    @Test
    void cliDispatch_oldNameWorksAndEndsWithTheHint_newNameHasNoHint() {
        ByteArrayOutputStream a = new ByteArrayOutputStream();
        assertTrue(cli.dispatch(plainConsole(a), "list_sources"));
        assertTrue(a.toString().trim().endsWith(hint("list_sources", "source_list")), a.toString());
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        assertTrue(cli.dispatch(plainConsole(b), "source_list"));
        assertFalse(b.toString().contains("is now"), b.toString());
        // same result apart from the hint line
        assertEquals(b.toString().trim(), a.toString().replace(hint("list_sources", "source_list"), "").trim());
        ByteArrayOutputStream c = new ByteArrayOutputStream();
        assertFalse(cli.dispatch(plainConsole(c), "find_filez x"), "an unknown name is still unknown");
        assertFalse(c.toString().contains("is now"), c.toString());
    }

    @Test
    void mcpCall_oldToolNameWorksAndEndsWithTheHint_newNameHasNoHint() throws Exception {
        for (Map.Entry<String, String> e : RENAMED.entrySet()) {
            if (!RENAMED_TOOLS.contains(e.getKey())) continue;
            String old = e.getKey();
            JsonNode viaOld = toolCallResult(old, "{}");
            String oldText = viaOld.path("content").get(0).path("text").asText();
            assertTrue(oldText.endsWith("\n" + hint(old, e.getValue())) || oldText.equals(hint(old, e.getValue())), old + ": " + oldText);
            String newText = toolCallText(e.getValue(), "{}");
            assertFalse(newText.contains("is now"), e.getValue() + ": " + newText);
            // the error flag is that of the result, not of the hint line
            assertEquals(newText.startsWith("Error:"), viaOld.path("isError").asBoolean(), old);
        }
        // a successful call and its text without the hint are equal
        String a = toolCallText("list_sources", "{}");
        String b = toolCallText("source_list", "{}");
        assertEquals(b.trim(), a.replace(hint("list_sources", "source_list"), "").trim());
    }
}
