// @file_purpose Tests that the TUI shows the command group (ticket 2042): Completer candidates and CommandSpec carry the group title and follow the help order (group-file order, alphabetical within a group), the completion popup draws a dim group column that is dropped on narrow boxes, the help card title shows the group
// @keywords CommandGroupTuiTest group Completer CompletionPopup HelpCard CommandHelp getCommandsInHelpOrder group column title
import lynxindex.CommandRegistrar;
import lynxindex.CommandRegistry;
import lynxindex.commands.Command;
import lynxindex.tui.CommandHelp;
import lynxindex.tui.Completer;
import lynxindex.tui.CompletionPopup;
import lynxindex.tui.HelpCard;
import lynxindex.tui.HelpView;
import lynxindex.ConsoleOutput;
import lynxindex.tui.KeyAction;
import lynxindex.tui.KeyEvent;
import lynxindex.tui.LineEditor;
import org.jline.utils.AttributedString;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

public class CommandGroupTuiTest {

    private static CommandRegistry registry() {
        CommandRegistry r = new CommandRegistry(null);
        CommandRegistrar.registerAllCommands(r, true);
        return r;
    }

    private static Completer completer(CommandRegistry r) {
        return new Completer(Completer.specsOf(r), List::of, Path.of(""));
    }

    private static CompletionPopup popup(CommandRegistry r) {
        Map<String, CommandHelp> helps = new LinkedHashMap<>();
        for (Command c : r.getAllCommands()) helps.put(c.getHotword(), CommandHelp.of(c));
        return new CompletionPopup(completer(r), new LineEditor(400, 50, () -> 1000L), CommandHelp.lookupOf(helps));
    }

    @Test
    void candidatesFollowHelpOrderAndCarryTheGroupTitle() {
        CommandRegistry r = registry();
        List<Command> expected = r.getCommandsInHelpOrder();
        Completer.Completion c = completer(r).complete("", 0);
        List<String> names = new ArrayList<>();
        for (Completer.Candidate cand : c.candidates()) {
            if (!cand.group().isEmpty()) names.add(cand.text());
        }
        List<String> help = new ArrayList<>();
        for (Command cmd : expected) {
            help.add(cmd.getHotword());
            help.addAll(cmd.getAliases());
        }
        assertEquals(help, names);
        for (Completer.Candidate cand : c.candidates()) {
            Command cmd = r.findCommand(cand.text());
            assertEquals(cmd.getGroupTitle(), cand.group(), cand.text());
        }
    }

    @Test
    void groupsComeInFileOrderAndAreAlphabeticalInside() {
        CommandRegistry r = registry();
        List<String> seen = new ArrayList<>();
        String prev = null;
        String last = null;
        for (Command c : r.getCommandsInHelpOrder()) {
            String g = c.getGroupTitle();
            if (!g.equals(prev)) {
                assertFalse(seen.contains(g), "group split: " + g);
                seen.add(g);
                last = null;
            }
            if (last != null) assertTrue(last.compareToIgnoreCase(c.getHotword()) < 0, last + " < " + c.getHotword());
            last = c.getHotword();
            prev = g;
        }
        assertEquals("Search", seen.get(0)); // 10_search.def is the first group file
    }

    @Test
    void popupShowsGroupColumn() {
        CommandRegistry r = registry();
        CompletionPopup p = popup(r);
        p.handle(KeyEvent.of(KeyAction.TAB));
        List<AttributedString> box = p.render(100, 20);
        assertFalse(box.isEmpty());
        String text = box.get(1).toString();
        Command first = r.getCommandsInHelpOrder().get(0);
        assertTrue(text.contains(first.getHotword()), text);
        assertTrue(text.contains(first.getGroupTitle()), text);
    }

    @Test
    void popupDropsGroupOnNarrowTerminal() {
        CommandRegistry r = registry();
        CompletionPopup p = popup(r);
        p.handle(KeyEvent.of(KeyAction.TAB));
        for (AttributedString l : p.render(40, 20)) {
            assertTrue(l.columnLength() <= 40, l.toString());
            assertFalse(l.toString().contains("Auto-refresh"), l.toString());
        }
    }

    @Test
    void helpCardTitleShowsGroup() {
        CommandRegistry r = registry();
        Command cmd = r.getCommandsInHelpOrder().get(0);
        CommandHelp h = CommandHelp.of(cmd);
        assertEquals(cmd.getGroupTitle(), h.group());
        List<AttributedString> card = new HelpCard(h).render(100, 30);
        assertTrue(card.get(0).toString().contains("[" + cmd.getGroupTitle() + "]"), card.get(0).toString());
        // hand-built help without a group keeps the plain title
        CommandHelp plain = new CommandHelp("x", "Usage: x", "d", List.of(), List.of(), "");
        assertFalse(new HelpCard(plain).render(100, 30).get(0).toString().contains("["));
    }

    // ------------------------------------------------------------------ Help view (ticket 3080)

    private static ConsoleOutput plainConsole() {
        ConsoleOutput out = new ConsoleOutput(new java.io.PrintStream(new java.io.ByteArrayOutputStream(), true), false);
        out.setOutputMode(ConsoleOutput.OutputMode.PLAIN);
        out.setColorsEnabled(false);
        return out;
    }

    private static List<String> plainLines(List<AttributedString> l) {
        List<String> out = new ArrayList<>();
        for (AttributedString a : l) out.add(a.toString());
        return out;
    }

    /** Group titles and command names as {@code help} prints them (name = first word of an indented line). */
    private static List<String> helpSequence(CommandRegistry r) {
        List<String> out = new ArrayList<>();
        boolean inOther = false;
        for (String line : r.generateHelp(plainConsole()).split("\n")) {
            if (line.isBlank() || line.startsWith("    ") || line.startsWith("Available")) continue;
            if (line.startsWith("Other Commands")) inOther = true;
            if (inOther) continue;
            out.add(line.startsWith("  ") ? line.trim().split("\\s+")[0] : line.trim());
        }
        return out;
    }

    @Test
    void helpViewGroupsLikeHelpCommand() {
        CommandRegistry r = registry();
        HelpView v = new HelpView(null, n -> null, CommandHelp.inHelpOrder(r), null);
        List<String> lines = plainLines(v.render(120, 1000));
        int from = 0;
        while (!lines.get(from).contains("Commands (")) from++;
        int to = from;
        while (!lines.get(to).equals(" Other Commands")) to++;
        List<String> seq = new ArrayList<>();
        for (String l : lines.subList(from + 1, to)) {
            if (l.isBlank()) continue;
            seq.add(l.startsWith("   ") ? l.trim().split("\\s+")[0] : l.trim());
        }
        assertEquals(helpSequence(r), seq);
        assertTrue(lines.subList(to, lines.size()).stream().anyMatch(l -> l.contains("exit") && l.contains("Exit the application")));
    }

    @Test
    void helpViewHeadingsNotSelectableAndColumnsAligned() {
        CommandRegistry r = registry();
        List<CommandHelp> list = CommandHelp.inHelpOrder(r);
        HelpView v = new HelpView(null, n -> null, list, null);
        List<String> lines = plainLines(v.render(200, 1000));
        // Down selects the first command (not a heading); Enter opens it
        HelpView v2 = new HelpView(null, lynxindex.tui.PlaceholderView.defaultHelp(), list, null);
        v2.render(200, 500);
        v2.onKey(KeyEvent.of(KeyAction.DOWN));
        v2.onKey(KeyEvent.of(KeyAction.ENTER));
        assertEquals(list.get(0).name(), v2.topic());
        // description column: same start for every command and Other Commands line
        int col = -1;
        for (CommandHelp c : list) {
            String l = lines.stream().filter(x -> x.startsWith("   " + c.name() + " ")).findFirst().orElseThrow();
            if (c.description().isEmpty()) continue;
            String rest = l.substring(3 + c.name().length());
            int d = 3 + c.name().length() + (rest.length() - rest.stripLeading().length());
            if (col < 0) col = d;
            assertEquals(col, d, c.name());
        }
        String ex = lines.stream().filter(x -> x.contains("Exit the application")).findFirst().orElseThrow();
        assertEquals(col, ex.indexOf("Exit the application"));
    }

    @Test
    void helpViewNarrowWidthEllipsizes() {
        List<CommandHelp> list = CommandHelp.inHelpOrder(registry());
        HelpView v = new HelpView(null, n -> null, list, null);
        for (AttributedString l : v.render(40, 500)) assertTrue(l.columnLength() <= 40, l.toString());
    }
}
