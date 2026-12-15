// @file_purpose Tests of the TUI OutputPane (ticket 1965): scrollback, follow-bottom, "more lines below" marker, bounded blocks, soft wrap and table re-flow; no CLI or DB needed
// @keywords OutputPaneTest OutputPane CapturedOutput CapturedConsole pageUp pageDown scrollBy follow bottom marker bound wrap table re-flow plainLines
import lynxindex.tui.*;
import lynxindex.*;
import org.jline.utils.AttributedString;
import org.junit.jupiter.api.*;

import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(value = 60, unit = TimeUnit.SECONDS)
public class OutputPaneTest {

    private static CapturedOutput lines(String prefix, int n) {
        CapturedOutput o = new CapturedOutput();
        for (int i = 0; i < n; i++) o.stream().println(prefix + i);
        return o;
    }

    @Test
    void pane_followsBottom_pageUpKeepsViewStillAndShowsMarker() {
        OutputPane p = new OutputPane();
        CapturedOutput o = lines("l", 50);
        p.add(null, o, () -> false);
        List<AttributedString> r = p.render(40, 10);
        assertEquals(10, r.size());
        assertEquals("l49", r.get(9).toString(), "follows the bottom");

        p.pageUp();
        r = p.render(40, 10);
        assertEquals(9, p.scrollOffset());
        assertTrue(r.get(9).toString().contains("9 more lines below"), r.get(9).toString());
        assertEquals("l40", r.get(8).toString());

        // new output while scrolled up: the view stays where it is, the marker counts it
        for (int i = 50; i < 55; i++) o.stream().println("l" + i);
        r = p.render(40, 10);
        assertEquals("l40", r.get(8).toString());
        assertTrue(r.get(9).toString().contains("14 more lines below"), r.get(9).toString());

        p.pageDown();
        p.pageDown();
        r = p.render(40, 10);
        assertTrue(p.isFollowing());
        assertEquals("l54", r.get(9).toString());

        p.scrollBy(3); // wheel
        assertEquals(3, p.scrollOffset());
        p.scrollToBottom();
        assertTrue(p.isFollowing());
        p.clear();
        assertTrue(p.render(40, 10).isEmpty());
    }

    @Test
    void pane_isBoundedAndWrapsAndReflowsTables() {
        OutputPane p = new OutputPane(100);
        for (int b = 0; b < 30; b++) p.add(null, lines("b" + b + "-", 10), () -> true);
        List<String> all = p.plainLines(40);
        assertEquals(100, all.size());
        assertEquals("b29-9", all.get(99));
        assertTrue(p.blockCount() <= 11, "old blocks dropped: " + p.blockCount());

        OutputPane q = new OutputPane();
        q.addLine("x".repeat(25));
        assertEquals(List.of("x".repeat(10), "x".repeat(10), "x".repeat(5)), q.plainLines(10), "soft wrap");

        // a table re-flows to the new width
        CapturedOutput t = new CapturedOutput();
        new CapturedConsole(t, false, () -> 100).printTable(
            List.of(new ConsoleOutput.TableColumn("NAME", 60), new ConsoleOutput.TableColumn("DESCRIPTION", 80)),
            List.of(new ConsoleOutput.TableRow(List.of("alpha", "a long description of the first entry in the table")),
                new ConsoleOutput.TableRow(List.of("beta", "another long description for the second row"))));
        OutputPane tp = new OutputPane();
        tp.add(null, t, () -> true);
        for (String l : tp.plainLines(100)) assertTrue(l.length() <= 100);
        List<String> narrow = tp.plainLines(40);
        for (String l : narrow) assertTrue(l.length() <= 40, "re-flowed at 40: " + l);
        assertEquals(t.render(40), narrow, "table laid out again at the new width, not wrapped");
    }
}
