// @file_purpose Key table of the terminal UI: default and configured key names per global action, mapped to terminfo and xterm/vt/rxvt/linux/tmux escape sequences in a JLine KeyMap
// @keywords KeyBindings KeyMap tui_keys key_f1 F1 F10 Alt+1 Alt+0 Esc+digit ambiguous timeout xterm vt220 rxvt linux console tmux escape sequence keypad arrow parse override PASTE_BEGIN PASTE_END bracketed paste
package lynxindex.tui;

import org.jline.keymap.KeyMap;
import org.jline.terminal.Terminal;
import org.jline.utils.InfoCmp.Capability;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Which keys trigger the global actions (ticket 1964, parent #1960 decision 5).
 *
 * <p>Defaults: F1/Alt+1 Help, F2/Alt+2 Search, F3/Alt+3 Sources, F4/Alt+4 MCP log, F5/Alt+5 Tasks,
 * F9/Alt+9 menu (reserved), F10/Alt+0 exit. Alt+n is the same as F(n) because terminals grab one or
 * the other. {@code Esc} followed by the digit within the key timeout is exactly what Alt+digit
 * sends, so it works as the third fallback with no extra binding. Tab and Shift+Tab are not view keys.
 *
 * <p>Key names: {@code F1}..{@code F12}, {@code Alt+<char>} (also {@code Meta+}), {@code Ctrl+<letter>},
 * {@code Esc}. Overrides use the {@code tui_keys} config syntax
 * {@code action=Key[,Key...];action=...}, e.g. {@code help=F1,Alt+h;exit=F10,Alt+0}; an overridden
 * action keeps only the listed keys, the other actions keep their defaults.
 *
 * <p>Each F-key is bound to the terminal's terminfo sequence plus the common variants (xterm
 * {@code ESC O P}, vt220/rxvt {@code ESC [ 11 ~}, linux console {@code ESC [ [ A}, ...), so the
 * keys work whatever {@code TERM} claims, including inside tmux/screen.
 */
public final class KeyBindings {

    /** Default key timeout in ms: how long a lone Esc waits for the rest of a sequence. */
    public static final long DEFAULT_KEY_TIMEOUT_MS = 50;
    /** Bracketed paste (xterm mode 2004): switch on/off, and the markers around pasted text. */
    public static final String PASTE_ON = "\033[?2004h";
    public static final String PASTE_OFF = "\033[?2004l";
    public static final String PASTE_BEGIN = "\033[200~";
    public static final String PASTE_END = "\033[201~";

    private static final KeyAction[] GLOBAL = {
        KeyAction.HELP, KeyAction.SEARCH, KeyAction.SOURCES, KeyAction.MCP_LOG,
        KeyAction.TASKS, KeyAction.MENU, KeyAction.EXIT};

    private final Map<KeyAction, List<String>> names;

    private KeyBindings(Map<KeyAction, List<String>> names) {
        this.names = names;
    }

    /** The default table. */
    public static KeyBindings defaults() {
        Map<KeyAction, List<String>> m = new EnumMap<>(KeyAction.class);
        m.put(KeyAction.HELP, List.of("F1", "Alt+1"));
        m.put(KeyAction.SEARCH, List.of("F2", "Alt+2"));
        m.put(KeyAction.SOURCES, List.of("F3", "Alt+3"));
        m.put(KeyAction.MCP_LOG, List.of("F4", "Alt+4"));
        m.put(KeyAction.TASKS, List.of("F5", "Alt+5"));
        m.put(KeyAction.MENU, List.of("F9", "Alt+9"));
        m.put(KeyAction.EXIT, List.of("F10", "Alt+0"));
        return new KeyBindings(m);
    }

    /**
     * Defaults with the overrides of a {@code tui_keys} spec applied ({@code null}/blank = defaults).
     *
     * @throws IllegalArgumentException on an unknown action or key name, or a malformed entry
     */
    public static KeyBindings parse(String spec) {
        KeyBindings b = defaults();
        if (spec == null || spec.isBlank()) return b;
        Map<KeyAction, List<String>> m = new EnumMap<>(b.names);
        for (String entry : spec.split(";")) {
            if (entry.isBlank()) continue;
            int eq = entry.indexOf('=');
            if (eq <= 0) throw new IllegalArgumentException("tui_keys: expected action=Key[,Key...], got '" + entry.trim() + "'");
            KeyAction action = KeyAction.fromConfigName(entry.substring(0, eq));
            if (action == null) {
                throw new IllegalArgumentException("tui_keys: unknown action '" + entry.substring(0, eq).trim()
                    + "' (valid: help search sources mcp_log tasks menu exit)");
            }
            List<String> keys = new ArrayList<>();
            for (String k : entry.substring(eq + 1).split(",")) {
                if (k.isBlank()) continue;
                keys.add(normalize(k));
            }
            if (keys.isEmpty()) throw new IllegalArgumentException("tui_keys: no key for '" + action.configName() + "'");
            m.put(action, List.copyOf(keys));
        }
        return new KeyBindings(m);
    }

    /** Key names bound to a global action (empty for fixed keys). */
    public List<String> keyNames(KeyAction action) {
        return names.getOrDefault(action, List.of());
    }

    /** The first key name of an action, shown in the tab bar ({@code ""} if none). */
    public String primaryName(KeyAction action) {
        List<String> k = keyNames(action);
        return k.isEmpty() ? "" : k.get(0);
    }

    /** The global actions in display order. */
    public static List<KeyAction> globalActions() {
        return List.of(GLOBAL);
    }

    // ------------------------------------------------------------------ key names

    /**
     * Canonical spelling of a key name ({@code f1} -> {@code F1}, {@code meta+x} -> {@code Alt+x}).
     *
     * @throws IllegalArgumentException if the name is not a supported key
     */
    public static String normalize(String name) {
        String n = name.trim();
        String lower = n.toLowerCase(Locale.ROOT);
        if (lower.equals("esc") || lower.equals("escape")) return "Esc";
        if (lower.matches("f([1-9]|1[0-2])")) return "F" + lower.substring(1);
        for (String p : new String[] {"alt+", "meta+", "m-"}) {
            if (lower.startsWith(p) && n.length() == p.length() + 1) {
                char c = n.charAt(p.length());
                if (c > 32 && c < 127) return "Alt+" + c;
            }
        }
        for (String p : new String[] {"ctrl+", "c-", "^"}) {
            if (lower.startsWith(p) && n.length() == p.length() + 1) {
                char c = Character.toUpperCase(n.charAt(p.length()));
                if (c >= 'A' && c <= 'Z') return "Ctrl+" + c;
            }
        }
        throw new IllegalArgumentException("unknown key name '" + n + "' (use F1-F12, Alt+<char>, Ctrl+<letter>, Esc)");
    }

    /**
     * All terminal sequences of a key name: the terminfo entry of {@code terminal} (may be
     * {@code null}) first, then the fixed variants of the common terminal families.
     */
    public static List<String> sequences(String keyName, Terminal terminal) {
        String n = normalize(keyName);
        Set<String> out = new LinkedHashSet<>();
        if (n.equals("Esc")) {
            out.add("\033");
        } else if (n.startsWith("Alt+")) {
            out.add("\033" + n.charAt(4));
        } else if (n.startsWith("Ctrl+")) {
            out.add(KeyMap.ctrl(n.charAt(5)));
        } else {
            int f = Integer.parseInt(n.substring(1));
            if (terminal != null) {
                String ti = KeyMap.key(terminal, fkeyCapability(f));
                if (ti != null && !ti.isEmpty()) out.add(ti);
            }
            Collections.addAll(out, fkeyVariants(f));
        }
        return List.copyOf(out);
    }

    private static Capability fkeyCapability(int f) {
        return Capability.valueOf("key_f" + f);
    }

    /** Fixed F-key sequences: xterm/tmux (SS3), vt220/rxvt (CSI n ~), linux console (CSI [ x). */
    static String[] fkeyVariants(int f) {
        return switch (f) {
            case 1 -> new String[] {"\033OP", "\033[11~", "\033[[A", "\033[1P"};
            case 2 -> new String[] {"\033OQ", "\033[12~", "\033[[B", "\033[1Q"};
            case 3 -> new String[] {"\033OR", "\033[13~", "\033[[C", "\033[1R"};
            case 4 -> new String[] {"\033OS", "\033[14~", "\033[[D", "\033[1S"};
            case 5 -> new String[] {"\033[15~", "\033[[E"};
            case 6 -> new String[] {"\033[17~"};
            case 7 -> new String[] {"\033[18~"};
            case 8 -> new String[] {"\033[19~"};
            case 9 -> new String[] {"\033[20~"};
            case 10 -> new String[] {"\033[21~"};
            case 11 -> new String[] {"\033[23~"};
            case 12 -> new String[] {"\033[24~"};
            default -> new String[0];
        };
    }

    // ------------------------------------------------------------------ JLine key map

    /**
     * Builds the JLine key map: printable characters, the fixed editing/navigation keys (terminfo
     * plus the plain and keypad-mode arrow sequences), mouse reports, and last the global actions
     * (so a configured key wins over a fixed one, e.g. {@code exit=Ctrl+Q}).
     *
     * @param terminal     terminal whose terminfo supplies sequences ({@code null} = variants only)
     * @param keyTimeoutMs how long an ambiguous prefix (a lone Esc) waits for more input
     */
    public KeyMap<KeyAction> buildKeyMap(Terminal terminal, long keyTimeoutMs) {
        KeyMap<KeyAction> km = new KeyMap<>();
        km.setUnicode(KeyAction.CHAR);
        km.setNomatch(KeyAction.OTHER);
        km.setAmbiguousTimeout(Math.max(1, keyTimeoutMs));
        for (char c = 32; c < 127; c++) km.bind(KeyAction.CHAR, Character.toString(c));
        km.bind(KeyAction.ENTER, "\r", "\n");
        km.bind(KeyAction.TAB, "\t");
        km.bind(KeyAction.BACKSPACE, "\177", "\b");
        bind(km, KeyAction.DELETE, terminal, Capability.key_dc, "\033[3~");
        bind(km, KeyAction.LEFT, terminal, Capability.key_left, "\033[D", "\033OD");
        bind(km, KeyAction.RIGHT, terminal, Capability.key_right, "\033[C", "\033OC");
        bind(km, KeyAction.UP, terminal, Capability.key_up, "\033[A", "\033OA");
        bind(km, KeyAction.DOWN, terminal, Capability.key_down, "\033[B", "\033OB");
        bind(km, KeyAction.HOME, terminal, Capability.key_home, "\033[H", "\033OH", "\033[1~", "\033[7~");
        bind(km, KeyAction.END, terminal, Capability.key_end, "\033[F", "\033OF", "\033[4~", "\033[8~");
        bind(km, KeyAction.PAGE_UP, terminal, Capability.key_ppage, "\033[5~");
        bind(km, KeyAction.PAGE_DOWN, terminal, Capability.key_npage, "\033[6~");
        km.bind(KeyAction.ESC, "\033");
        km.bind(KeyAction.CTRL_C, KeyMap.ctrl('C'));
        km.bind(KeyAction.CTRL_D, KeyMap.ctrl('D'));
        km.bind(KeyAction.REPAINT, KeyMap.ctrl('L'));
        km.bind(KeyAction.CTRL_X, KeyMap.ctrl('X'));
        km.bind(KeyAction.CTRL_F, KeyMap.ctrl('F'));
        km.bind(KeyAction.QUEUE_PREV, "\033[1;3A", "\033[1;5A");
        km.bind(KeyAction.QUEUE_NEXT, "\033[1;3B", "\033[1;5B");
        bindEditingKeys(km);
        bind(km, KeyAction.MOUSE, terminal, Capability.key_mouse, "\033[M", "\033[<");
        km.bind(KeyAction.PASTE, PASTE_BEGIN);
        for (KeyAction a : GLOBAL) {
            for (String name : keyNames(a)) {
                for (String seq : sequences(name, terminal)) km.bind(a, seq);
            }
        }
        return km;
    }

    /**
     * Line-editor keys (ticket 1991): Ctrl+A/E/K/U/W/Y, Ctrl+_ undo, Ctrl+R history search
     * (ticket 1992), and the word moves on
     * Alt+B/F plus Ctrl/Alt+Left/Right in xterm (CSI 1;5D, CSI 1;3D), keypad-mode (SS3 5D),
     * old-xterm (CSI 5D) and rxvt (SS3 d) forms. Bound explicitly so these Esc-prefixed sequences
     * never split into Esc plus typed characters. rxvt's Alt+arrow ({@code Esc Esc [ D}) is left
     * out on purpose: an {@code Esc Esc} prefix would make a fast double Esc wait for a third key.
     */
    static void bindEditingKeys(KeyMap<KeyAction> km) {
        km.bind(KeyAction.CTRL_A, KeyMap.ctrl('A'));
        km.bind(KeyAction.CTRL_E, KeyMap.ctrl('E'));
        km.bind(KeyAction.CTRL_K, KeyMap.ctrl('K'));
        km.bind(KeyAction.CTRL_U, KeyMap.ctrl('U'));
        km.bind(KeyAction.CTRL_W, KeyMap.ctrl('W'));
        km.bind(KeyAction.CTRL_Y, KeyMap.ctrl('Y'));
        km.bind(KeyAction.UNDO, KeyMap.ctrl('_'));
        km.bind(KeyAction.CTRL_R, KeyMap.ctrl('R'));
        km.bind(KeyAction.WORD_LEFT,
            "\033b", "\033B", "\033[1;5D", "\033[1;3D", "\033[5D", "\033O5D", "\033[1;9D", "\033Od");
        km.bind(KeyAction.WORD_RIGHT,
            "\033f", "\033F", "\033[1;5C", "\033[1;3C", "\033[5C", "\033O5C", "\033[1;9C", "\033Oc");
    }

    private static void bind(KeyMap<KeyAction> km, KeyAction a, Terminal t, Capability cap, String... fixed) {
        if (t != null) {
            String s = KeyMap.key(t, cap);
            if (s != null && !s.isEmpty()) km.bind(a, s);
        }
        for (String s : fixed) km.bind(a, s);
    }
}
