// @file_purpose Logical key actions of the terminal UI: configurable view/global keys (F1-F5, F9, F10) and fixed keys passed to the active view
// @keywords KeyAction CTRL_X CTRL_F follow QUEUE_PREV QUEUE_NEXT HELP SEARCH SOURCES MCP_LOG TASKS MENU EXIT CTRL_C CTRL_D CTRL_R PASTE bracketed paste TAB ESC REPAINT MOUSE configName fromConfigName
package lynxindex.tui;

/**
 * What a key sequence means to the TUI (ticket 1964). The first group are the global keys whose
 * bindings are configurable ({@link #configName()} non-null, config {@code tui_keys}); the rest are
 * fixed keys that the {@link ViewManager} hands to the active view (editing keys are refined by the
 * prompt editor, epic #1990).
 */
public enum KeyAction {
    // ---- configurable global keys (parent ticket 1960, decision 5) ----
    HELP("help"),
    SEARCH("search"),
    SOURCES("sources"),
    MCP_LOG("mcp_log"),
    TASKS("tasks"),
    /** F9 / Alt+9: reserved for an extra menu (placeholder). */
    MENU("menu"),
    /** F10 / Alt+0: exit, always confirmed (a different text while requests are running). */
    EXIT("exit"),

    // ---- fixed keys, passed to the active view ----
    /** A printable character; the sequence is the character itself. */
    CHAR(null),
    ENTER(null),
    /** Tab is not a view key: it is passed to the view (completion, #2000). */
    TAB(null),
    BACKSPACE(null),
    DELETE(null),
    LEFT(null),
    RIGHT(null),
    UP(null),
    DOWN(null),
    HOME(null),
    END(null),
    PAGE_UP(null),
    PAGE_DOWN(null),
    /** A single Esc (after the key timeout); closes an open dialog. */
    ESC(null),
    CTRL_C(null),
    CTRL_D(null),
    /** Ctrl+L: full repaint. */
    REPAINT(null),
    /** Ctrl+X: remove the selected queued request (Search view, ticket 1965). */
    CTRL_X(null),
    /** Ctrl+F: follow the newest entry on/off (MCP log view, ticket 1966). */
    CTRL_F(null),
    /** Alt+Up / Ctrl+Up: select the previous queued request (Search view). */
    QUEUE_PREV(null),
    /** Alt+Down / Ctrl+Down: select the next queued request (Search view). */
    QUEUE_NEXT(null),

    // ---- line-editing keys (ticket 1991), refined by the prompt LineEditor ----
    /** Ctrl+Left, Alt+Left, Alt+B (word back). */
    WORD_LEFT(null),
    /** Ctrl+Right, Alt+Right, Alt+F (word forward). */
    WORD_RIGHT(null),
    /** Ctrl+A (line start in the editor). */
    CTRL_A(null),
    /** Ctrl+E (line end in the editor). */
    CTRL_E(null),
    /** Ctrl+K (kill to end of line). */
    CTRL_K(null),
    /** Ctrl+U (kill to start of line). */
    CTRL_U(null),
    /** Ctrl+W (kill word before the cursor). */
    CTRL_W(null),
    /** Ctrl+Y (paste the kill buffer). */
    CTRL_Y(null),
    /** Ctrl+_ (also sent by Ctrl+/ and Ctrl+7 on many terminals): undo. */
    UNDO(null),
    /** Ctrl+R: incremental reverse history search (ticket 1992, {@link HistoryLineEditor}). */
    CTRL_R(null),
    /**
     * Bracketed paste (ticket 1993): bound to the paste-start marker {@code ESC [ 200 ~}; the event
     * {@link TuiApp} delivers carries the pasted text (up to {@code ESC [ 201 ~}) as its sequence.
     */
    PASTE(null),
    /** A mouse report; the event is decoded by {@link TuiApp}. */
    MOUSE(null),
    /** Any sequence without a binding; the raw sequence is kept. */
    OTHER(null);

    private final String configName;

    KeyAction(String configName) {
        this.configName = configName;
    }

    /** Name used in the {@code tui_keys} config, or {@code null} for fixed keys. */
    public String configName() {
        return configName;
    }

    /** True for the global keys handled by the {@link ViewManager} itself. */
    public boolean isGlobal() {
        return configName != null;
    }

    /** The configurable action with this config name, or {@code null}. */
    public static KeyAction fromConfigName(String name) {
        for (KeyAction a : values()) {
            if (a.configName != null && a.configName.equalsIgnoreCase(name.trim())) return a;
        }
        return null;
    }
}
