// @file_purpose Identifiers of the terminal UI views in tab order (Help, Search, Sources, MCP log, Tasks) and their selecting key actions
// @keywords ViewId HELP SEARCH SOURCES MCP_LOG TASKS tab order forAction label
package lynxindex.tui;

/** The views of the TUI, in tab-bar order (ticket 1964, parent #1960 decision 5). */
public enum ViewId {
    HELP(KeyAction.HELP, "Help"),
    SEARCH(KeyAction.SEARCH, "Search"),
    SOURCES(KeyAction.SOURCES, "Sources"),
    MCP_LOG(KeyAction.MCP_LOG, "MCP log"),
    TASKS(KeyAction.TASKS, "Tasks");

    private final KeyAction action;
    private final String label;

    ViewId(KeyAction action, String label) {
        this.action = action;
        this.label = label;
    }

    /** The global key action that selects this view. */
    public KeyAction action() {
        return action;
    }

    /** Default tab label. */
    public String label() {
        return label;
    }

    /** The view selected by an action, or {@code null}. */
    public static ViewId forAction(KeyAction a) {
        for (ViewId v : values()) if (v.action == a) return v;
        return null;
    }
}
