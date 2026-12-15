// @file_purpose Tests of the TUI layout without a terminal: top bar with F10 Exit, exit question, status bar truncation, frame immutability, 120x35 bars and prompt, overlay drawn above the prompt
// @keywords TuiLayoutTest ViewManager Frame render status bar truncation 80 columns overlay OverlayView layout 120x35 unmodifiable lines
import lynxindex.LynxIndexCLI;
import lynxindex.tui.*;
import org.jline.utils.AttributedString;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(value = 60, unit = TimeUnit.SECONDS)
public class TuiLayoutTest {

    @Test
    void statusBar_truncatesAt80Columns() {
        TuiApp.Options o = TuiHarness.options();
        ViewManager vm = new ViewManager(Map.of(), KeyBindings.defaults(),
            () -> new ShellStatus(8765, "/very/long/path/to/some/deeply/nested/directory/kernel_index_with_a_long_name.db", 12, 0));
        ViewManager.Frame f = vm.render(80, 24);
        assertEquals(24, f.lines().size());
        AttributedString status = f.lines().get(23);
        assertEquals(80, status.columnLength(), "status bar exactly fills 80 columns: " + status);
        String s = status.toString();
        assertTrue(s.startsWith(" Search"), s);
        assertTrue(s.contains("12 sources"), "source count kept: " + s);
        assertEquals(80, f.lines().get(23).columnLength(), "the status bar is the last row");
        assertEquals(80, f.lines().get(23).columnLength());
        String hints = f.lines().get(0).toString();
        for (String k : new String[] {"F1 Help", "F2 Search", "F3 Sources", "F4 MCP", "F10 Exit"}) {
            assertTrue(hints.contains(k), k + " in " + hints);
        }
        assertFalse(hints.contains("F9"), "no F9 Menu hint: " + hints);
        assertTrue(hints.stripTrailing().endsWith("F10 Exit"), "80 columns: version and last tab dropped, F10 Exit stays: " + hints);
        for (AttributedString l : f.lines()) assertTrue(l.columnLength() <= 80, "line fits: " + l);

        ViewManager.Frame narrow = vm.render(40, 10);
        assertEquals(10, narrow.lines().size());
        for (AttributedString l : narrow.lines()) assertTrue(l.columnLength() <= 40, "line fits 40: " + l);
        String nh = narrow.lines().get(0).toString();
        assertTrue(nh.stripTrailing().endsWith("F10 Exit"), "F10 Exit visible at 40 columns: " + nh);
        assertEquals(o.keys.keyNames(KeyAction.EXIT), List.of("F10", "Alt+0"));
    }

    private static ViewManager plainVm() {
        return new ViewManager(Map.of(), KeyBindings.defaults(), () -> new ShellStatus(null, "a.db", 1, 0));
    }

    @Test
    void topBar_exitHintIsRightAligned_versionLeftOfIt() {
        ViewManager vm = plainVm();
        AttributedString bar = vm.render(120, 35).lines().get(0);
        String s = bar.toString();
        assertEquals(120, bar.columnLength());
        assertTrue(s.endsWith("F10 Exit "), s);
        int v = s.indexOf("v" + LynxIndexCLI.VERSION);
        assertTrue(v > 0 && v < s.indexOf("F10 Exit"), "version left of the exit hint: " + s);
        int k = s.indexOf("F10");
        assertEquals(Text.HINT_KEY, bar.styleAt(k), "key styled like the old hints");
        assertEquals(Text.HINT_LABEL, bar.styleAt(s.indexOf("Exit", k)), "label styled like the old hints");
    }

    @Test
    void topBar_keyComesFromTheBindings() {
        KeyBindings kb = KeyBindings.parse("exit=Alt+0");
        ViewManager vm = new ViewManager(Map.of(), kb, () -> new ShellStatus(null, "a.db", 1, 0));
        assertTrue(vm.render(120, 35).lines().get(0).toString().endsWith("M-0 Exit "));
    }

    @Test
    void topBar_narrowWidths_dropVersionThenTabsFromTheRightThenLabel() {
        ViewManager vm = plainVm();
        for (int w = 1; w <= 130; w++) {
            AttributedString bar = vm.render(w, 24).lines().get(0);
            assertEquals(w, bar.columnLength(), "bar fills width " + w + ": " + bar);
        }
        String full = vm.render(120, 24).lines().get(0).toString();
        assertTrue(full.contains("v" + LynxIndexCLI.VERSION) && full.contains("F5 Tasks"));
        String noVersion = vm.render(90, 24).lines().get(0).toString();
        assertFalse(noVersion.contains("v" + LynxIndexCLI.VERSION), noVersion);
        assertTrue(noVersion.contains("F5 Tasks") && noVersion.stripTrailing().endsWith("F10 Exit"), noVersion);
        String w80 = vm.render(80, 24).lines().get(0).toString();
        assertFalse(w80.contains("v" + LynxIndexCLI.VERSION), w80);
        assertTrue(w80.contains("F1 Help") && w80.stripTrailing().endsWith("F10 Exit"), w80);
        assertFalse(w80.contains("F5 Tasks"), "last tab dropped before the Exit label: " + w80);
        String w50 = vm.render(50, 24).lines().get(0).toString();
        assertTrue(w50.stripTrailing().endsWith("F10 Exit") || w50.stripTrailing().endsWith("F10"), w50);
        assertTrue(vm.render(14, 24).lines().get(0).toString().contains("F10"));
    }

    @Test
    void topBar_widthSweep_f10Visible_exitFrom80_activeTabKept_noWrap() {
        ViewManager vm = plainVm();
        for (int w : new int[] {40, 60, 80, 100, 120}) {
            ViewManager.Frame f = vm.render(w, 24);
            String bar = f.lines().get(0).toString();
            assertEquals(24, f.lines().size());
            assertEquals(w, f.lines().get(0).columnLength(), "no wrapping at " + w);
            assertTrue(bar.contains("F10"), "F10 at " + w + ": " + bar);
            if (w >= 80) assertTrue(bar.stripTrailing().endsWith("F10 Exit"), "Exit at " + w + ": " + bar);
            ViewId act = vm.activeId();
            String key = KeyBindings.defaults().primaryName(act.action());
            assertTrue(bar.contains(key + " "), "active tab kept at " + w + ": " + bar);
        }
    }

    @Test
    void tinyTerminal_keepsStatusBarAndRendersWithoutException() {
        ViewManager vm = plainVm();
        for (int h = 1; h <= 6; h++) {
            for (int w : new int[] {1, 5, 20, 40}) {
                ViewManager.Frame f = vm.render(w, h);
                assertEquals(h, f.lines().size());
                for (AttributedString l : f.lines()) assertTrue(l.columnLength() <= w);
                assertTrue(f.plainLines().get(h - 1).contains("a.db") || w < 40, "status bar last at " + w + "x" + h);
            }
        }
    }

    @Test
    void exitQuestion_isAlwaysShown_idleAndBusy_andDoesNotStack() {
        ViewManager idle = plainVm();
        idle.requestExit();
        assertFalse(idle.exitRequested());
        String s = String.join("\n", idle.render(100, 30).plainLines());
        assertTrue(s.contains("Exit lynx_index?") && s.contains("Really exit?"), s);
        idle.requestExit();
        idle.requestExit();
        idle.handleKey(new KeyEvent(KeyAction.ESC, ""));
        assertFalse(String.join("\n", idle.render(100, 30).plainLines()).contains("Exit lynx_index?"), "one dialog only");
        assertFalse(idle.exitRequested());
        idle.requestExit();
        idle.handleKey(new KeyEvent(KeyAction.ENTER, "\r"));
        assertTrue(idle.exitRequested());

        ViewManager busy = new ViewManager(Map.of(), KeyBindings.defaults(), () -> new ShellStatus(null, "a.db", 1, 2));
        busy.requestExit();
        String b = String.join("\n", busy.render(100, 30).plainLines());
        assertTrue(b.contains("2 requests are running or queued.") && b.contains("Exit anyway?"), b);
        busy.forceExit();
        assertTrue(busy.exitRequested(), "forceExit never asks");
    }

    @Test
    void frameLines_areUnmodifiable() {
        ViewManager vm = new ViewManager(Map.of(), KeyBindings.defaults(), () -> new ShellStatus(null, "a.db", 1, 0));
        ViewManager.Frame f = vm.render(80, 24);
        assertThrows(UnsupportedOperationException.class, () -> f.lines().remove(0));
        assertThrows(UnsupportedOperationException.class, () -> f.lines().add(new AttributedString("x")));
        List<AttributedString> src = new java.util.ArrayList<>(f.lines());
        ViewManager.Frame g = new ViewManager.Frame(src, -1, 0);
        src.clear();
        assertEquals(24, g.lines().size(), "the frame copies its input");
    }

    @Test
    void layoutAt120x35_hasAllBarsAndThePrompt() {
        ViewManager vm = new ViewManager(Map.of(), KeyBindings.defaults(), () -> new ShellStatus(null, "a.db", 1, 0));
        ViewManager.Frame f = vm.render(120, 35);
        List<String> p = f.plainLines();
        assertEquals(35, p.size());
        assertTrue(p.get(0).contains("lynx_index") && p.get(0).contains("F1 Help") && p.get(0).contains(LynxIndexCLI.VERSION));
        assertTrue(p.get(33).startsWith("> "), p.get(33));
        assertTrue(p.get(32).contains("command"), "separator above the prompt");
        assertTrue(p.get(34).contains("mcp off") && p.get(34).contains("db: a.db") && p.get(34).contains("1 source"));
        // a view without prompt uses those rows for content
        vm.select(ViewId.TASKS);
        ViewManager.Frame g = vm.render(120, 35);
        assertEquals(-1, g.cursorRow(), "no cursor without prompt");
        assertEquals(33, vm.contentHeight(35));
    }

    /** A view with an overlay box (the completion popup of #2000 will look like this). */
    static final class OverlayView extends PlaceholderView {
        OverlayView() {
            super("Search", "#1965", true);
        }

        @Override
        public List<AttributedString> render(int width, int height) {
            List<AttributedString> out = new ArrayList<>();
            for (int i = 0; i < height; i++) out.add(new AttributedString("output line " + i));
            return out;
        }

        @Override
        public Overlay overlay() {
            return new Overlay() {
                @Override
                public List<AttributedString> render(int maxWidth, int maxHeight) {
                    return Text.box("candidates", List.of(new AttributedString("search"), new AttributedString("status")), 12);
                }

                @Override
                public int anchorColumn() {
                    return 2;
                }
            };
        }
    }

    @Test
    void overlay_isDrawnAbovePromptOverTheOutputPane() {
        Map<ViewId, View> views = new EnumMap<>(ViewId.class);
        views.put(ViewId.SEARCH, new OverlayView());
        ViewManager vm = new ViewManager(views, KeyBindings.defaults(), () -> ShellStatus.NONE);
        List<String> p = vm.render(60, 20).plainLines();
        int sep = 17; // tab bar + 16 content rows, then separator, prompt, status
        assertTrue(p.get(sep).contains("command"), p.get(sep));
        assertTrue(p.get(sep - 1).startsWith("ou┗"), "box bottom on the last content row: " + p.get(sep - 1));
        assertTrue(p.get(sep - 2).contains("┃ status"), p.get(sep - 2));
        assertTrue(p.get(sep - 4).contains("┏━ candidates"), p.get(sep - 4));
        assertTrue(p.get(sep - 4).startsWith("ou"), "output pane visible left of the box");
        assertTrue(p.get(sep - 5).startsWith("output line 11"), "rows above the box untouched");
        assertTrue(p.get(sep + 1).startsWith("> "), "prompt untouched");
    }
}
