// @file_purpose Tests of the TUI key table and configuration without a running shell: view-key forms (F-key, Alt+n, Esc+digit), KeyBindings overrides, Options.fromConfig fallbacks
// @keywords TuiKeysTest KeyMap KeyBindings VIEW_KEYS getBound F-key Alt+number Esc+digit overrides optionsFromConfig tui_keys tui_mouse
import lynxindex.LynxIndexConfiguration;
import lynxindex.tui.*;
import org.jline.keymap.KeyMap;
import org.jline.terminal.Terminal;
import org.jline.terminal.impl.ExternalTerminal;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(value = 60, unit = TimeUnit.SECONDS)
public class TuiKeysTest {

    /** Every documented form of a view key, per view: F-key variants, Alt+n, Esc then n. */
    static final Object[][] VIEW_KEYS = {
        {ViewId.HELP, new String[] {"\033OP", "\033[11~", "\033[[A", "\0331"}},
        {ViewId.SEARCH, new String[] {"\033OQ", "\033[12~", "\033[[B", "\0332"}},
        {ViewId.SOURCES, new String[] {"\033OR", "\033[13~", "\033[[C", "\0333"}},
        {ViewId.MCP_LOG, new String[] {"\033OS", "\033[14~", "\033[[D", "\0334"}},
        {ViewId.TASKS, new String[] {"\033[15~", "\033[[E", "\0335"}},
    };

    @Test
    void keyMap_fKeyAltAndEscDigitMapToTheSameAction() throws Exception {
        try (Terminal t = new ExternalTerminal("k", "xterm-256color", new ByteArrayInputStream(new byte[0]),
                new ByteArrayOutputStream(), StandardCharsets.UTF_8)) {
            KeyMap<KeyAction> km = KeyBindings.defaults().buildKeyMap(t, 50);
            for (Object[] row : VIEW_KEYS) {
                ViewId id = (ViewId) row[0];
                for (String seq : (String[]) row[1]) {
                    assertEquals(id.action(), km.getBound(seq), id + " via " + new KeyEvent(KeyAction.OTHER, seq).escapedSequence());
                }
            }
            for (String s : new String[] {"\033[20~", "\0339"}) assertEquals(KeyAction.MENU, km.getBound(s));
            for (String s : new String[] {"\033[21~", "\0330"}) assertEquals(KeyAction.EXIT, km.getBound(s));
            // terminfo key_f1 of xterm-256color is ESC O P as well
            assertEquals(KeyAction.HELP, km.getBound(KeyMap.key(t, org.jline.utils.InfoCmp.Capability.key_f1)));
            // Tab and Shift+Tab are not view keys
            assertEquals(KeyAction.TAB, km.getBound("\t"));
            assertNotEquals(KeyAction.SEARCH, km.getBound("\033[Z"));
            assertEquals(KeyAction.ESC, km.getBound("\033"));
            assertEquals(KeyAction.CTRL_C, km.getBound("\003"));
            assertEquals(KeyAction.UP, km.getBound("\033OA"), "keypad-mode arrow");
            assertEquals(KeyAction.UP, km.getBound("\033[A"), "plain arrow");
        }
    }

    @Test
    void keyBindings_overridesAreParsedAndValidated() {
        KeyBindings b = KeyBindings.parse("help=F11,alt+h; exit = Ctrl+Q");
        assertEquals(List.of("F11", "Alt+h"), b.keyNames(KeyAction.HELP));
        assertEquals(List.of("Ctrl+Q"), b.keyNames(KeyAction.EXIT));
        assertEquals(List.of("F3", "Alt+3"), b.keyNames(KeyAction.SOURCES), "others keep defaults");
        KeyMap<KeyAction> km = b.buildKeyMap(null, 50);
        assertEquals(KeyAction.HELP, km.getBound("\033[23~"));
        assertEquals(KeyAction.HELP, km.getBound("\033h"));
        assertNotEquals(KeyAction.HELP, km.getBound("\033OP"), "F1 no longer bound");
        assertEquals(KeyAction.EXIT, km.getBound("\021"));
        assertThrows(IllegalArgumentException.class, () -> KeyBindings.parse("helpp=F1"));
        assertThrows(IllegalArgumentException.class, () -> KeyBindings.parse("help=F13"));
        assertThrows(IllegalArgumentException.class, () -> KeyBindings.parse("help"));
        assertEquals(KeyBindings.defaults().keyNames(KeyAction.MENU), KeyBindings.parse("").keyNames(KeyAction.MENU));
    }

    @Test
    void optionsFromConfig_badKeysFallBackToDefaults() {
        LynxIndexConfiguration c = new LynxIndexConfiguration();
        c.tui_keys = "nonsense";
        c.tui_key_timeout_ms = "120";
        c.tui_mouse = "False";
        TuiApp.Options o = TuiApp.Options.fromConfig(c);
        assertEquals(KeyBindings.defaults().keyNames(KeyAction.HELP), o.keys.keyNames(KeyAction.HELP));
        assertEquals(120, o.keyTimeoutMs);
        assertFalse(o.mouse);
    }
}
