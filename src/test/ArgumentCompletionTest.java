// @file_purpose Tests of argument-aware completion and highlighting (ticket 2004): the help card follows the cursor through the arguments and highlights the active one, the popup lists source names and enumerated values after an option, used options are not offered again, positional arguments, every registered command
// @keywords ArgumentCompletionTest activeAt CommandHelp HelpCard setActive valueList source names enumerated values positional used options registry
import lynxindex.CommandRegistrar;
import lynxindex.CommandRegistry;
import lynxindex.tui.CommandHelp;
import lynxindex.tui.Completer;
import lynxindex.tui.CompletionPopup;
import lynxindex.tui.KeyAction;
import lynxindex.tui.KeyEvent;
import lynxindex.tui.LineEditor;
import lynxindex.tui.PromptWidget;
import org.jline.utils.AttributedString;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(value = 60, unit = TimeUnit.SECONDS)
public class ArgumentCompletionTest {

    private CommandRegistry registry;
    private Map<String, CommandHelp> helps;
    private PromptWidget w;
    private CompletionPopup p;

    @BeforeEach
    void setUp() {
        registry = new CommandRegistry(null);
        CommandRegistrar.registerAllCommands(registry, true);
        helps = CommandHelp.allOf(registry);
        Function<String, CommandHelp> lookup = CommandHelp.lookupOf(helps);
        Completer c = new Completer(Completer.specsOf(registry), () -> List.of(
            new Completer.SourceInfo("linux", "Linux kernel"),
            new Completer.SourceInfo("libfoo", "Foo library"),
            new Completer.SourceInfo("opencv", null)), Path.of("").toAbsolutePath());
        w = PromptWidget.withHistory(new lynxindex.tui.HistoryLineEditor(new LineEditor(),
            new lynxindex.PromptInputHistory())).completion(c, lookup);
        p = w.overlay();
    }

    private void type(String s) {
        s.codePoints().forEach(cp -> w.handle(new KeyEvent(KeyAction.CHAR, new String(Character.toChars(cp)))));
    }

    private void key(KeyAction a) {
        w.handle(KeyEvent.of(a));
    }

    private static List<String> plain(List<AttributedString> lines) {
        List<String> out = new ArrayList<>();
        for (AttributedString l : lines) out.add(l.toString());
        return out;
    }

    private List<String> listed() {
        return p.completion().candidates().stream().map(Completer.Candidate::text).toList();
    }

    @Test
    void sourceOptionListsRealSourceNames_andTheCardHighlightsIt() {
        type("search_by_filename ");
        assertTrue(p.isCardOpen());
        assertEquals("name", p.card().help().arguments().get(0).name());
        type("--source");
        assertTrue(p.isCardOpen(), "the card follows the cursor into the option");
        List<String> box = plain(p.render(100, 30));
        assertEquals("--source", p.card().active().name());
        assertTrue(box.stream().anyMatch(l -> l.contains("source names")), box.toString());

        type(" ");
        assertTrue(p.isOpen(), "the space after --source lists the sources");
        assertEquals(List.of("linux", "libfoo", "opencv"), listed());
        assertEquals("--source", p.card().active().name(), "the card stays behind the list");
        type("lin");
        assertEquals(List.of("linux"), listed());
        key(KeyAction.TAB);
        assertEquals("search_by_filename --source linux ", w.text());
        assertFalse(p.isOpen());
        assertTrue(p.isCardOpen(), "the card returns when the list closes");
        p.render(100, 30);
        assertEquals("name", p.card().active().name(), "next: the positional name");
    }

    @Test
    void tabCompletingAnOptionAlsoListsItsValues() {
        type("search_by_filename --sou");
        key(KeyAction.TAB);
        assertEquals("search_by_filename --source ", w.text());
        assertTrue(p.isOpen());
        assertEquals(List.of("linux", "libfoo", "opencv"), listed());
    }

    @Test
    void booleanOptionListsTrueFalse_freeTextAndPathsDoNot() {
        type("search_by_filename --count ");
        assertEquals(List.of("true", "false"), listed());
        key(KeyAction.ESC);
        w.clear();
        type("search_by_filename --limit ");
        assertFalse(p.isOpen(), "integers have no values");
        assertEquals("--limit", activeOf());
    }

    private String activeOf() {
        p.render(100, 30);
        return p.card() == null || p.card().active() == null ? null : p.card().active().name();
    }

    @Test
    void usedOptionsAreNotOfferedAgain_positionalIsHandled() {
        type("search_by_filename --limit 5 ");
        key(KeyAction.TAB);
        assertTrue(p.isOpen());
        assertFalse(listed().contains("--limit"), listed().toString());
        assertTrue(listed().contains("--source"));
        key(KeyAction.ESC);
        w.clear();

        type("search_by_filename abc ");
        assertNull(activeOf(), "the positional is filled, no argument is active between options");
        type("--source ");
        assertEquals(List.of("linux", "libfoo", "opencv"), listed());
    }

    @Test
    void activeArgumentDependsOnTheCursor_notTheLineEnd() {
        type("search_by_filename --limit 5 --source linux");
        assertEquals("--source", activeOf());
        key(KeyAction.HOME);
        for (int i = 0; i < "search_by_filename --limit".length(); i++) key(KeyAction.RIGHT);
        assertEquals("--limit", activeOf());
        key(KeyAction.RIGHT);
        assertEquals("--limit", activeOf(), "the value of --limit");
        key(KeyAction.HOME);
        assertNull(activeOf(), "in the command word");
        assertTrue(p.isCardOpen());
    }

    @Test
    void activeAtForEveryRegisteredCommand() {
        for (CommandHelp h : helps.values()) {
            assertNull(h.activeAt(h.name(), h.name().length()), h.name() + ": still in the command word");
            for (CommandHelp.Argument a : h.arguments()) {
                if (a.positional()) continue;
                assertEquals(a, h.activeAt(h.name() + " " + a.name(), h.name().length() + 1 + a.name().length()),
                    h.name() + " " + a.name());
                assertEquals(a, h.activeAt(h.name() + " " + a.name() + " ", h.name().length() + a.name().length() + 2),
                    h.name() + " " + a.name() + " (value)");
                assertEquals(a, h.activeAt(h.name() + " " + a.name().replace('_', '-') + " ",
                    h.name().length() + a.name().length() + 2), "dashed spelling of " + a.name());
            }
            CommandHelp.Argument first = h.arguments().stream().filter(CommandHelp.Argument::positional).findFirst().orElse(null);
            assertEquals(first, h.activeAt(h.name() + " ", h.name().length() + 1), h.name() + ": blanks after the command");
        }
    }

    @Test
    void activeArgumentIsRevealedInAScrolledCard() {
        CommandHelp s = helps.get("search");
        CommandHelp.Argument last = s.arguments().get(s.arguments().size() - 1);
        assertFalse(last.positional());
        type("search ");
        plain(p.render(80, 20));
        assertEquals(0, p.card().firstLine(), "opening the card does not scroll it");
        type(last.name());
        List<String> box = plain(p.render(80, 20));
        assertTrue(box.stream().anyMatch(l -> l.contains(last.name())), box.toString());
        assertTrue(p.card().firstLine() > 0);
        assertEquals(8, box.size(), "still 40% of 20");
    }

    @Test
    void enumeratedValuesOfAnOptionAreListedAndShownOnTheCard() {
        // any registered option whose description lists a|b|c
        for (CommandHelp h : helps.values()) {
            for (CommandHelp.Argument a : h.arguments()) {
                if (a.positional() || a.values().isEmpty() || "boolean".equals(a.type())) continue;
                w.clear();
                type(h.name() + " " + a.name() + " ");
                assertTrue(p.isOpen(), h.name() + " " + a.name());
                assertEquals(a.values().size(), p.completion().candidates().size(), a.name());
                key(KeyAction.ESC);
                w.clear();
                type(h.name() + " " + a.name());
                List<String> box = plain(p.render(100, 60));
                assertTrue(box.stream().anyMatch(l -> l.contains("Values: " + a.values().get(0))), box.toString());
                return;
            }
        }
        fail("no command with an enumerated option");
    }
}
