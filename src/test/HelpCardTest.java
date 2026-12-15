// @file_purpose Tests of the TUI help card (ticket 2003): content equals `help <cmd>` for every registered command, opens after Tab / typed space / accepted candidate, closes on Esc, submit, history and leaving the command word, PgUp/PgDn scroll, 40% height cap, one-line collapse below 80x24, F1 opens the Help view on the command, no leftovers, headless terminal
// @keywords HelpCardTest HelpCard CommandHelp getDetailedHelp showHelpTopic helpTopic F1 PgUp PgDn HEIGHT_FRACTION collapsed registry
import lynxindex.CommandRegistrar;
import lynxindex.CommandRegistry;
import lynxindex.commands.Command;
import lynxindex.tui.CommandHelp;
import lynxindex.tui.CompletionPopup;
import lynxindex.tui.HelpCard;
import lynxindex.tui.KeyAction;
import lynxindex.tui.KeyEvent;
import lynxindex.tui.LineEditor;
import lynxindex.tui.HelpView;
import lynxindex.tui.PlaceholderView;
import lynxindex.tui.PromptWidget;
import lynxindex.tui.TuiApp;
import lynxindex.tui.ViewId;
import lynxindex.tui.ViewManager;
import org.jline.terminal.Size;
import org.jline.utils.AttributedString;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(value = 60, unit = TimeUnit.SECONDS)
public class HelpCardTest {

    private TuiHarness h;

    @AfterEach
    void tearDown() throws Exception {
        if (h != null) h.close();
    }

    // ================================================================== helpers

    private static CommandRegistry registry(boolean debug) {
        CommandRegistry r = new CommandRegistry(null);
        CommandRegistrar.registerAllCommands(r, debug);
        return r;
    }

    private static void type(PromptWidget w, String s) {
        s.codePoints().forEach(cp -> w.handle(new KeyEvent(KeyAction.CHAR, new String(Character.toChars(cp)))));
    }

    private static LineEditor.Result key(PromptWidget w, KeyAction a) {
        return w.handle(KeyEvent.of(a));
    }

    private static List<String> plain(List<AttributedString> lines) {
        List<String> out = new ArrayList<>();
        for (AttributedString l : lines) out.add(l.toString());
        return out;
    }

    private static String norm(String s) {
        return s.replaceAll("\\s+", " ").trim();
    }

    private static PromptWidget prompt(List<String> submitted) {
        PromptWidget w = PlaceholderView.commandPrompt();
        if (submitted != null) w.onSubmit(submitted::add);
        return w;
    }

    // ================================================================== content

    @Test
    void contentMatchesHelpCmd_forEveryRegisteredCommand_andRendersAtEverySize() {
        CommandRegistry r = registry(true);
        assertTrue(r.size() > 30, "registry has the commands: " + r.size());
        for (Command cmd : r.getAllCommands()) {
            String name = cmd.getHotword();
            CommandHelp h = CommandHelp.of(cmd);
            String detailed = r.generateDetailedHelp(null, name); // what `help <cmd>` prints
            assertNotNull(detailed, name);
            assertTrue(detailed.startsWith(h.usage() + "\n"), name + ": usage line " + h.usage());
            assertTrue(h.usage().startsWith("Usage: " + name), h.usage());
            assertTrue(detailed.contains(h.description()), name + ": description");
            String nd = norm(detailed);
            for (CommandHelp.Argument a : h.arguments()) {
                String head = a.name() + " (" + a.type() + ")";
                assertTrue(detailed.contains(head + (a.required() ? "\n" : " [optional]")), name + ": " + head);
                if (!a.description().isEmpty()) assertTrue(nd.contains(norm(a.description())), name + ": " + a.name());
                if (a.defaultValue() != null) {
                    assertTrue(nd.contains("(default: " + a.defaultValue() + ")"), name + ": default of " + a.name());
                }
            }
            int declared = (cmd.getArgs().getTextArgument() == null ? 0 : 1) + cmd.getArgs().getFlags().size();
            if (declared > 0) assertEquals(declared, h.arguments().size(), name + ": every argument");
            String ext = cmd.getExtendedHelp();
            assertEquals(ext == null ? "" : ext, h.details(), name + ": extended help");
            if (!h.details().isEmpty()) assertTrue(detailed.contains(h.details()), name);

            assertFalse(h.examples().isEmpty(), name + ": examples");
            assertTrue(h.examples().size() <= CommandHelp.MAX_EXAMPLES, name);
            for (String ex : h.examples()) assertTrue(ex.startsWith(name), name + ": " + ex);
            if (h.arguments().stream().anyMatch(a -> !a.required())) {
                assertEquals(2, h.examples().size(), name + ": two examples " + h.examples());
            }

            // every size: within the width, within 40% of the pane, scrolling reaches every line
            for (int[] size : new int[][] {{80, 19}, {120, 30}, {200, 60}, {79, 19}, {80, 18}, {40, 5}}) {
                HelpCard card = new HelpCard(h);
                List<AttributedString> box = card.render(size[0], size[1]);
                for (AttributedString l : box) assertTrue(l.columnLength() <= size[0], name + " " + l);
                if (HelpCard.collapses(size[0], size[1])) {
                    assertEquals(1, box.size(), name + " collapsed at " + size[0] + "x" + size[1]);
                    assertTrue(box.get(0).toString().startsWith(" " + name), box.get(0).toString());
                    continue;
                }
                assertTrue(box.size() <= Math.ceil(size[1] * HelpCard.HEIGHT_FRACTION), name + ": " + box.size());
                int inner = Math.min(size[0], HelpCard.MAX_WIDTH) - 4;
                List<String> all = plain(HelpCard.lines(h, inner));
                List<String> seen = new ArrayList<>();
                while (true) {
                    List<AttributedString> b = card.render(size[0], size[1]);
                    for (int i = 1; i < b.size() - 1; i++) {
                        String l = b.get(i).toString();
                        seen.add(l.substring(2, l.length() - 2).replaceAll("\\s+$", ""));
                    }
                    if (!card.pageDown()) break;
                }
                for (String l : all) {
                    assertTrue(seen.contains(l.replaceAll("\\s+$", "")), name + ": line reachable by PgDn: " + l);
                }
            }
        }
    }

    @Test
    void cardLinesShowUsageArgumentsWithTypeDefaultRequiredAndExamples() {
        CommandHelp h = PlaceholderView.defaultHelp().apply("search_by_filename");
        List<String> l = plain(HelpCard.lines(h, 96));
        String all = String.join("\n", l);
        assertTrue(l.get(0).trim().startsWith("Usage: search_by_filename <name> [--source <source>] [--limit <limit>] [--count <count>]"), all);
        assertTrue(all.contains("[--detailed"), all);
        assertTrue(all.contains("Arguments"), all);
        assertTrue(all.matches("(?s).*\\n  name +string, required\\n.*"), all);
        assertTrue(all.matches("(?s).*\\n  --limit +integer, default: 20\\n.*"), all);
        assertTrue(all.matches("(?s).*\\n  --source +string, optional\\n.*"), all);
        assertTrue(all.contains("Examples\n  search_by_filename <name>\n  search_by_filename <name> --source <source> --limit 20"), all);
        assertTrue(all.contains("Details"), all);

        // explicit `Example:` sentences of the extended help are used first
        CommandHelp cs = PlaceholderView.defaultHelp().apply("source_set");
        assertEquals("source_set myrepo --description \"Main application code\"", cs.examples().get(0));
        // enumerated values and booleans give real sample values
        CommandHelp s = PlaceholderView.defaultHelp().apply("search");
        assertTrue(s.examples().get(1).startsWith("search <query> "), s.examples().toString());
        CommandHelp.Argument type = s.arguments().stream().filter(a -> a.name().equals("--type")).findFirst().orElseThrow();
        assertEquals("code", CommandHelp.sampleValue(type), "first listed value");
        CommandHelp.Argument collapse = s.arguments().stream().filter(a -> a.name().equals("--collapse")).findFirst().orElseThrow();
        assertEquals(collapse.defaultValue().equals("true") ? "false" : "true", CommandHelp.sampleValue(collapse));
        // lookup is case-insensitive, unknown names give null
        assertEquals("search", PlaceholderView.defaultHelp().apply("SEARCH").name());
        assertNull(PlaceholderView.defaultHelp().apply("no_such_command"));
    }

    @Test
    void wrapBreaksAtWordsAndCutsLongWords() {
        assertEquals(List.of("aa bb", "cc"), HelpCard.wrap("aa  bb\ncc", 5));
        assertEquals(List.of("abcde", "fg"), HelpCard.wrap("abcdefg", 5));
        assertEquals(List.of(""), HelpCard.wrap("", 5));
    }

    // ================================================================== lifetime

    @Test
    void tabCompletingACommandOpensTheCard_theCardFollowsTheCursorIntoTheArguments() {
        PromptWidget w = prompt(null);
        CompletionPopup p = w.overlay();
        type(w, "search_by_f");
        key(w, KeyAction.TAB);
        assertEquals("search_by_filename ", w.text());
        assertFalse(p.isOpen(), "no candidate list");
        assertTrue(p.isCardOpen(), "the popup turned into the help card");
        assertEquals("search_by_filename", p.card().help().name());
        List<String> box = plain(p.render(100, 25));
        assertTrue(box.get(0).contains("search_by_filename"), box.get(0));
        assertTrue(box.get(1).contains("Usage: search_by_filename <name>"), box.toString());

        // Left back into the word keeps it, typing an argument closes it
        key(w, KeyAction.LEFT);
        assertTrue(p.isCardOpen(), "cursor still on the command word");
        key(w, KeyAction.END);
        type(w, "x");
        assertTrue(p.isCardOpen(), "the card follows the cursor into the arguments (#2004)");
        key(w, KeyAction.BACKSPACE);
        assertTrue(p.isCardOpen());
        key(w, KeyAction.TAB);
        assertFalse(p.isCardOpen(), "Tab after the command lists its options instead");
        assertTrue(p.isOpen());
    }

    @Test
    void typedSpaceAfterAFullCommandNameOpensTheCard_editingTheWordClosesIt() {
        PromptWidget w = prompt(null);
        CompletionPopup p = w.overlay();
        type(w, "search");
        assertFalse(p.isCardOpen(), "no card while the word may still grow (search_...)");
        type(w, " ");
        assertTrue(p.isCardOpen());
        assertEquals("search", p.helpTopic());
        key(w, KeyAction.BACKSPACE);
        assertTrue(p.isCardOpen(), "cursor back at the end of the command word");
        key(w, KeyAction.BACKSPACE);
        assertFalse(p.isCardOpen(), "the word is no longer the command");

        w.clear();
        type(w, "nosuchcmd ");
        assertFalse(p.isCardOpen(), "unknown commands get no card");
    }

    @Test
    void escSubmitAndHistoryCloseTheCard() {
        List<String> submitted = new ArrayList<>();
        PromptWidget w = prompt(submitted);
        CompletionPopup p = w.overlay();
        type(w, "version ");
        assertTrue(p.isCardOpen());
        assertEquals(LineEditor.Result.CHANGED, key(w, KeyAction.ESC), "closing is a visible change");
        assertFalse(p.isCardOpen());
        assertEquals("version ", w.text(), "a single Esc keeps the line");

        key(w, KeyAction.BACKSPACE);
        type(w, " ");
        assertTrue(p.isCardOpen());
        key(w, KeyAction.ENTER);
        assertEquals(List.of("version "), submitted, "Enter submits as usual");
        assertFalse(p.isCardOpen(), "closed on submit");

        type(w, "version ");
        assertTrue(p.isCardOpen());
        key(w, KeyAction.UP);
        assertFalse(p.isCardOpen(), "history closes the card");
    }

    @Test
    void enterAcceptingACommandCandidateOpensTheCard_aListReplacesIt() {
        PromptWidget w = prompt(null);
        CompletionPopup p = w.overlay();
        type(w, "auto_refresh_");
        key(w, KeyAction.TAB);
        assertTrue(p.isOpen());
        assertFalse(p.isCardOpen(), "no card while cycling");
        key(w, KeyAction.DOWN);
        String chosen = w.text().trim();
        key(w, KeyAction.ENTER);
        assertFalse(p.isOpen());
        assertTrue(p.isCardOpen());
        assertEquals(chosen, p.card().help().name());

        type(w, "--");
        assertTrue(p.isCardOpen(), "an option is an argument the card follows");
        w.clear();
        assertFalse(p.isCardOpen(), "clearing the line closes it");
        type(w, "search ");
        assertTrue(p.isCardOpen());
        key(w, KeyAction.TAB);
        assertTrue(p.isOpen(), "Tab lists the options");
        assertFalse(p.isCardOpen(), "the list replaces the card");
    }

    @Test
    void pgUpPgDnScrollTheCard_collapsedCardLeavesThemToTheView() {
        PromptWidget w = prompt(null);
        CompletionPopup p = w.overlay();
        type(w, "search ");
        assertEquals(1, p.render(80, 19).size(), "collapsed below 24 rows (19 content rows = 23-row terminal)");
        List<AttributedString> box = p.render(80, 20);
        HelpCard card = p.card();
        assertEquals(8, box.size(), "ceil(40% of 20) rows");
        assertTrue(card.isScrollable());
        assertTrue(box.get(0).toString().contains("1-6/"), box.get(0).toString());
        assertTrue(box.get(0).toString().contains("PgDn"), box.get(0).toString());
        assertEquals(LineEditor.Result.CHANGED, key(w, KeyAction.PAGE_DOWN));
        assertEquals(5, card.firstLine(), "one page = body rows - 1");
        assertTrue(p.render(80, 20).get(0).toString().contains("6-11/"));
        key(w, KeyAction.PAGE_UP);
        assertEquals(0, card.firstLine());
        assertEquals("search ", w.text(), "the line is untouched");

        // collapsed: one usage line; PgUp/PgDn are left to the view (scroll the output)
        List<AttributedString> one = p.render(79, 30);
        assertEquals(1, one.size());
        assertTrue(one.get(0).toString().startsWith(" search <query> [--source <source>]"), one.get(0).toString());
        assertEquals(1, p.render(120, 18).size(), "below 24 rows");
        assertEquals(LineEditor.Result.NOT_HANDLED, key(w, KeyAction.PAGE_DOWN));
        assertTrue(p.isCardOpen());
        assertTrue(p.render(80, 20).size() > 1, "full again at 80x24");
    }

    // ================================================================== frames and F1

    @Test
    void cardIsDrawnAboveThePromptAt80x24_andLeavesNothingBehind() {
        ViewManager vm = new ViewManager(Map.of(), null, null);
        List<String> before = vm.render(80, 24).plainLines();
        "search_by_filename ".codePoints().forEach(cp -> vm.handleKey(new KeyEvent(KeyAction.CHAR, new String(Character.toChars(cp)))));
        List<String> typed = vm.render(80, 24).plainLines();
        int promptRow = 24 - 2;
        assertEquals("> search_by_filename", typed.get(promptRow).trim());
        // the card's bottom border is the last content row, right above the separator
        assertTrue(typed.get(promptRow - 2).startsWith("┗"), typed.get(promptRow - 2));
        assertTrue(typed.get(promptRow - 9).startsWith("┏━ search_by_filename"), String.join("\n", typed));
        assertTrue(typed.get(promptRow - 8).contains("Usage: search_by_filename <name>"), String.join("\n", typed));
        assertEquals(80, typed.get(promptRow - 8).length());

        vm.handleKey(KeyEvent.of(KeyAction.ESC));
        vm.handleKey(new KeyEvent(KeyAction.CHAR, "x"));
        vm.handleKey(KeyEvent.of(KeyAction.BACKSPACE));
        List<String> after = vm.render(80, 24).plainLines();
        for (int i = 1; i < promptRow - 1; i++) {
            if (!before.get(i).startsWith("   ") && !after.get(i).startsWith("   ")) assertEquals(before.get(i), after.get(i), "row " + i);
            assertFalse(after.get(i).contains("Usage:"), "no card text left in row " + i);
        }
    }

    @Test
    void f1OpensTheHelpViewOnTheCommandUnderTheCursor() {
        ViewManager vm = new ViewManager(Map.of(), null, null);
        HelpView helpView = (HelpView) vm.view(ViewId.HELP);
        "search ".codePoints().forEach(cp -> vm.handleKey(new KeyEvent(KeyAction.CHAR, new String(Character.toChars(cp)))));
        vm.handleKey(KeyEvent.of(KeyAction.HELP));
        assertEquals(ViewId.HELP, vm.activeId());
        assertEquals("search", helpView.topic());
        String frame = String.join("\n", vm.render(100, 30).plainLines());
        assertTrue(frame.contains("Help: search"), frame);
        assertTrue(frame.contains("Usage: search <query>"), frame);
        PlaceholderView search = (PlaceholderView) vm.view(ViewId.SEARCH);
        assertNull(search.widget().overlay().card(), "leaving the view closed the card");

        // without a card: the line's command, wherever the cursor is
        vm.handleKey(KeyEvent.of(KeyAction.SEARCH));
        search.widget().setText("read_file_lines linux/mm/slab.c");
        vm.handleKey(KeyEvent.of(KeyAction.HELP));
        assertEquals("read_file_lines", helpView.topic());

        // no command: the overview
        vm.handleKey(KeyEvent.of(KeyAction.SEARCH));
        search.widget().clear();
        vm.handleKey(KeyEvent.of(KeyAction.HELP));
        assertNull(helpView.topic());
        assertFalse(String.join("\n", vm.render(100, 30).plainLines()).contains("Help: "));
    }

    // ================================================================== headless terminal

    @Test
    void headless_tabShowsTheCard_pgDnScrolls_resizeCollapses_escCloses_f1OpensHelp() throws Exception {
        TuiApp.Options o = new TuiApp.Options();
        o.captureStdStreams = false;
        h = new TuiHarness(100, 30, o);
        h.awaitFrame(s -> s.contains("> type a command"), "prompt");

        h.send("search_by_f\t");
        String f = h.awaitFrame(s -> s.contains("Usage: search_by_filename <name>"), "help card after Tab");
        assertTrue(f.contains("> search_by_filename"), f);
        assertTrue(f.contains("┏━ search_by_filename"), f);

        h.send("\033[6~"); // PgDn
        h.awaitFrame(s -> s.matches("(?s).*search_by_filename  (\\[[^\\]]*\\]  )?\\d+-\\d+/\\d+.*") && !s.contains("Usage: search_by_filename"), "scrolled");

        h.terminal.setSize(new Size(79, 30));
        f = h.awaitFrame(s -> !s.contains("┏━ search_by_filename") && s.contains(" search_by_filename <name> [--source <source>]"), "collapsed");
        h.terminal.setSize(new Size(100, 30));
        h.awaitFrame(s -> s.contains("┏━ search_by_filename"), "full card again");

        h.send("\033");
        f = h.awaitFrame(s -> !s.contains("┏━ search_by_filename"), "closed by Esc");
        assertTrue(f.contains("> search_by_filename"), f);

        h.send(" ");
        h.awaitFrame(s -> s.contains("┏━ search_by_filename"), "typed space reopens it");
        h.send("\033OP"); // F1
        f = h.awaitFrame(s -> s.contains("Help: search_by_filename"), "Help view on search_by_filename");
        assertEquals(ViewId.HELP, h.onLoop(() -> h.app.viewManager().activeId()));

        h.send("\033[21~");
        h.confirmExit();
        h.awaitEnd();
    }
}
