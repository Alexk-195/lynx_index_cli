// @file_purpose Help view of the TUI (F1/Alt+1): context-sensitive full help of the command under the prompt cursor, else an overview with views and their keys from the active KeyBindings, prompt and list keys, the MCP HTTP endpoint (bind address, port, auth on/off, never the token), version and the command list
// @keywords HelpView F1 Alt+1 showHelpTopic helpTopic overview McpInfo bind address port auth bearer token never shown version command list CommandHelp HelpCard KeyBindings keyNames scroll Esc back to overview
package lynxindex.tui;

import lynxindex.AppRuntime;
import lynxindex.LynxIndexCLI;
import lynxindex.LynxIndexConfiguration;
import lynxindex.LynxIndexHttpMcpServer;
import org.jline.terminal.MouseEvent;
import org.jline.utils.AttributedString;
import org.jline.utils.AttributedStringBuilder;
import org.jline.utils.AttributedStyle;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * The Help view (ticket 1967, parent #1960). F1 / Alt+1 opens it on the command under the prompt
 * cursor of the active view ({@link View#helpTopic()}, #2003): that command's full help (the
 * {@link HelpCard} content). Without a command, and after Esc, it shows the overview: the views
 * with the keys this build binds to them ({@link KeyBindings}, so a {@code tui_keys} override shows),
 * the prompt and list keys, the MCP endpoint (bind address, port, whether a bearer token is
 * required; the token itself is never shown), the version and the list of commands
 * (name and one-line description, grouped and ordered like {@code help}, followed by its "Other Commands"). Enter on a command line of
 * the overview opens that command's help. Up/Down/PgUp/PgDn/Home/End and the wheel scroll.
 */
public final class HelpView implements View {

    /**
     * What the Help view says about the HTTP MCP endpoint.
     *
     * @param running     whether the server runs in this process
     * @param bindAddress configured bind address
     * @param port        listening (or configured) port, {@code null} if unknown
     * @param auth        whether a bearer token is required (its value is never kept here)
     */
    public record McpInfo(boolean running, String bindAddress, Integer port, boolean auth) {
        /** No runtime: nothing known. */
        public static final McpInfo NONE = new McpInfo(false, null, null, false);

        /** From a config (not running) - the token is reduced to on/off here. */
        public static McpInfo of(LynxIndexConfiguration c, LynxIndexHttpMcpServer server) {
            Integer port = server != null ? Integer.valueOf(server.getPort()) : Integer.valueOf(c.get_mcp_http_port());
            String t = c.mcp_http_auth_token;
            boolean auth = !lynxindex.ConfigValues.isUnset(t);
            return new McpInfo(server != null, c.mcp_http_bind_address, port, auth);
        }

        /** Live from a started runtime. */
        public static Supplier<McpInfo> fromRuntime(AppRuntime runtime) {
            return () -> of(runtime.getConfig(), runtime.getMcpServer());
        }
    }

    private final KeyBindings keys;
    private final Function<String, CommandHelp> help;
    private final List<CommandHelp> commands;
    private final Supplier<McpInfo> mcp;
    private String topic;
    private int top;
    private int pageRows = 10;
    /** Overview line index -> command name (for Enter), rebuilt with each render. */
    private final List<String> lineCommand = new ArrayList<>();
    private int cursor = -1;

    /**
     * @param keys     the active key bindings (shown as they are)
     * @param help     help content by command name
     * @param commands the commands of the overview list, in order
     * @param mcp      MCP endpoint info, read per frame
     */
    public HelpView(KeyBindings keys, Function<String, CommandHelp> help, List<CommandHelp> commands, Supplier<McpInfo> mcp) {
        this.keys = keys == null ? KeyBindings.defaults() : keys;
        this.help = help;
        this.commands = List.copyOf(commands);
        this.mcp = mcp == null ? () -> McpInfo.NONE : mcp;
    }

    /** A Help view over the non-debug commands, without MCP info. */
    public static HelpView standalone(KeyBindings keys) {
        return new HelpView(keys, PlaceholderView.defaultHelp(), PlaceholderView.defaultHelpList(), null);
    }

    /** The command whose help is shown, or {@code null} for the overview. */
    public String topic() {
        return topic;
    }

    @Override
    public String title() {
        return "Help";
    }

    @Override
    public String helpTopic() {
        return topic;
    }

    @Override
    public void showHelpTopic(String command) {
        CommandHelp h = command == null ? null : help.apply(command);
        topic = h == null ? null : h.name();
        top = 0;
        cursor = -1;
    }

    @Override
    public List<String> statusHints() {
        return topic != null ? List.of("Esc overview", "PgUp/PgDn scroll")
            : List.of("↑/↓ select command", "Enter its help", "PgUp/PgDn scroll");
    }

    @Override
    public boolean onKey(KeyEvent e) {
        switch (e.action()) {
            case UP -> move(-1);
            case DOWN -> move(1);
            case PAGE_UP -> scroll(-Math.max(1, pageRows - 1));
            case PAGE_DOWN -> scroll(Math.max(1, pageRows - 1));
            case HOME -> {
                top = 0;
                cursor = -1;
            }
            case END -> top = Integer.MAX_VALUE / 2;
            case ENTER -> {
                if (topic == null && cursor >= 0 && cursor < lineCommand.size() && lineCommand.get(cursor) != null) {
                    showHelpTopic(lineCommand.get(cursor));
                }
            }
            case ESC -> {
                if (topic == null) return false;
                showHelpTopic(null);
            }
            default -> {
                return false;
            }
        }
        return true;
    }

    @Override
    public boolean onMouse(MouseEvent e) {
        if (e.getType() != MouseEvent.Type.Wheel) return false;
        scroll(e.getButton() == MouseEvent.Button.WheelUp ? -3 : 3);
        return true;
    }

    private void scroll(int d) {
        top = Math.max(0, top + d);
    }

    /** Overview: moves the selection between command lines; help page: scrolls by a line. */
    private void move(int d) {
        if (topic != null || lineCommand.isEmpty()) {
            scroll(d);
            return;
        }
        int i = cursor;
        do {
            i += d;
        } while (i >= 0 && i < lineCommand.size() && lineCommand.get(i) == null);
        if (i < 0 || i >= lineCommand.size()) {
            if (cursor < 0 && d > 0) scroll(d);
            return;
        }
        cursor = i;
        if (cursor < top) top = cursor;
        if (cursor >= top + pageRows) top = cursor - pageRows + 1;
    }

    // ------------------------------------------------------------------ rendering

    @Override
    public List<AttributedString> render(int width, int height) {
        List<AttributedString> body = topic != null ? topicLines(width) : overviewLines(width);
        pageRows = Math.max(1, height);
        top = Math.max(0, Math.min(top, body.size() - height));
        List<AttributedString> out = new ArrayList<>(height);
        for (int i = top; i < body.size() && out.size() < height; i++) {
            AttributedString l = body.get(i);
            if (topic == null && i == cursor) l = new AttributedString(Text.ellipsize(l.toString(), width), Text.SELECTED);
            out.add(Text.ellipsize(l, width));
        }
        if (top + height < body.size() && !out.isEmpty()) {
            String m = " ↓ " + (body.size() - top - height) + " more (PgDn) ";
            out.set(out.size() - 1, Text.overlayAt(out.get(out.size() - 1), new AttributedString(m, Text.SELECTED),
                Math.max(0, width - Text.width(m) - 1), width));
        }
        return out;
    }

    private List<AttributedString> topicLines(int width) {
        lineCommand.clear();
        CommandHelp h = help.apply(topic);
        List<AttributedString> out = new ArrayList<>();
        out.add(new AttributedStringBuilder().style(Text.ACCENT.bold()).append(" Help: " + h.name())
            .style(Text.DIM).append("   (Esc overview · PgUp/PgDn scroll · F2 back to the prompt)").toAttributedString());
        out.add(AttributedString.EMPTY);
        for (AttributedString l : HelpCard.lines(h, Math.max(8, Math.min(width - 2, HelpCard.MAX_WIDTH)))) {
            out.add(new AttributedStringBuilder().append(" ").append(l).toAttributedString());
        }
        return out;
    }

    private void add(List<AttributedString> out, AttributedString l, String command) {
        out.add(l);
        lineCommand.add(command);
    }

    private void heading(List<AttributedString> out, String title) {
        add(out, AttributedString.EMPTY, null);
        add(out, new AttributedString(" " + title, Text.CYAN.bold()), null);
    }

    private void keyLine(List<AttributedString> out, String key, String what, int keyW) {
        add(out, new AttributedStringBuilder().style(Text.ACCENT.bold())
            .append(String.format("   %-" + keyW + "s", key)).style(AttributedStyle.DEFAULT).append(what)
            .toAttributedString(), null);
    }

    private String keysOf(KeyAction a) {
        List<String> k = keys.keyNames(a);
        return k.isEmpty() ? "-" : String.join(" / ", k);
    }

    private static AttributedString commandLine(String name, String description, int nameW) {
        return new AttributedStringBuilder().style(Text.ACCENT)
            .append(String.format("   %-" + nameW + "s  ", name)).style(AttributedStyle.DEFAULT)
            .append(description == null ? "" : description).toAttributedString();
    }

    List<AttributedString> overviewLines(int width) {
        lineCommand.clear();
        List<AttributedString> out = new ArrayList<>();
        add(out, new AttributedStringBuilder().style(Text.ACCENT.bold()).append(" lynx_index " + LynxIndexCLI.VERSION)
            .style(Text.DIM).append("  - search service for code, books and examples; one process serves this UI, HTTP MCP and auto-refresh")
            .toAttributedString(), null);
        add(out, new AttributedString(" F1 on a command at the prompt opens its help here; ↑/↓ + Enter below does the same.", Text.DIM), null);

        heading(out, "MCP endpoint");
        McpInfo m = mcp.get();
        String addr = m.bindAddress() == null ? "?" : m.bindAddress();
        String url = "http://" + addr + ":" + (m.port() == null ? "?" : m.port()) + "/mcp";
        if (m.running()) {
            add(out, new AttributedStringBuilder().style(Text.OK).append("   ● running  ").style(AttributedStyle.DEFAULT)
                .append("POST " + url).toAttributedString(), null);
        } else {
            add(out, new AttributedStringBuilder().style(Text.DIM).append("   ○ not running in this process")
                .append(m.port() == null ? "" : "  (configured: " + url + ")").toAttributedString(), null);
        }
        add(out, new AttributedString("   bind " + addr + " · port " + (m.port() == null ? "?" : m.port())
            + " · auth " + (m.auth() ? "on (bearer token required; not shown)" : "off"), Text.DIM), null);

        heading(out, "Views");
        int kw = 23;
        keyLine(out, keysOf(KeyAction.HELP), "Help - this page", kw);
        keyLine(out, keysOf(KeyAction.SEARCH), "Search - output pane and the command prompt (default)", kw);
        keyLine(out, keysOf(KeyAction.SOURCES), "Sources - indexed sources, counts, verify state, actions", kw);
        keyLine(out, keysOf(KeyAction.MCP_LOG), "MCP log - live HTTP MCP tool calls", kw);
        keyLine(out, keysOf(KeyAction.TASKS), "Tasks - running, queued and finished requests, auto-refresh schedule", kw);
        keyLine(out, keysOf(KeyAction.MENU), "Menu (reserved)", kw);
        keyLine(out, keysOf(KeyAction.EXIT), "Exit (always asks first: Enter or y confirms, Esc or n cancels)", kw);
        keyLine(out, "Esc then digit", "same as Alt+digit (for terminals that grab F-keys and Alt)", kw);

        heading(out, "Search prompt");
        keyLine(out, "Enter", "run the line (queued behind running exclusive work: queued #N)", kw);
        keyLine(out, "Tab", "complete the command / argument; shows the help card", kw);
        keyLine(out, "Up / Down", "history;  Ctrl+R search the history", kw);
        keyLine(out, "PgUp / PgDn", "scroll the output pane (mouse wheel too)", kw);
        keyLine(out, "Alt+Up / Alt+Down", "select a queued request;  Ctrl+X removes it", kw);
        keyLine(out, "Ctrl+C", "cancel the running request; again (or idle) asks to exit", kw);
        keyLine(out, "Esc  /  Esc Esc", "close the popup or card  /  clear the line", kw);
        keyLine(out, "Ctrl+D", "asks to exit on an empty line", kw);
        keyLine(out, "clear, exit, mouse off", "view commands: empty the pane, quit (asks first), mouse capture off (text selection)", kw);

        heading(out, "Lists (Sources, MCP log, Tasks)");
        keyLine(out, "↑/↓ PgUp/PgDn", "select;  Enter details;  Esc close", kw);
        keyLine(out, "typing", "filters (Sources, MCP log);  Ctrl+R reload (Sources, Tasks)", kw);
        keyLine(out, "Ctrl+F", "MCP log: follow the newest call on/off", kw);
        keyLine(out, "Tab", "Tasks: switch between requests and the auto-refresh schedule", kw);
        keyLine(out, "c / Del", "Tasks: cancel or remove the selected request", kw);
        keyLine(out, "r / p", "Tasks: refresh the source now / pause or resume its auto-refresh row", kw);

        heading(out, "Commands (" + commands.size() + ")  - Enter shows the full help");
        // one name width over all groups and the "Other Commands" block
        int nameW = 4;
        for (CommandHelp c : commands) nameW = Math.max(nameW, Text.width(c.name()));
        List<String[]> other = lynxindex.CommandRegistry.otherCommands();
        for (String[] o : other) nameW = Math.max(nameW, Text.width(o[0]));
        nameW = Math.min(nameW, Math.max(8, width / 3));
        boolean anyGroup = commands.stream().anyMatch(c -> !c.group().isEmpty());
        String prev = null;
        for (CommandHelp c : commands) {
            String g = c.group().isEmpty() ? (anyGroup ? "Ungrouped" : null) : c.group();
            if (g != null && !g.equals(prev)) {
                add(out, new AttributedString(" " + g, Text.CYAN), null);
            }
            prev = g;
            add(out, Text.ellipsize(commandLine(c.name(), c.description(), nameW), width), c.name());
        }
        add(out, new AttributedString(" Other Commands", Text.CYAN), null);
        for (String[] o : other) add(out, Text.ellipsize(commandLine(o[0], o[1], nameW), width), null);
        add(out, AttributedString.EMPTY, null);
        return out;
    }
}
