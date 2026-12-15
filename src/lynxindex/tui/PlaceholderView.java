// @file_purpose Stand-in view of the terminal UI shell until the real views land (tickets 1965-1967); doubles as a key probe showing the last key received and hosts a live PromptWidget (command prompt with history, or type-to-filter prompt)
// @keywords PlaceholderView showHelpTopic helpTopic defaultHelp placeholder key probe last key escaped sequence not implemented yet ticket wantsPrompt PromptWidget command prompt filter prompt submitted not run
package lynxindex.tui;

import lynxindex.CommandRegistrar;
import lynxindex.CommandRegistry;
import lynxindex.PromptInputHistory;
import org.jline.terminal.MouseEvent;
import org.jline.utils.AttributedString;
import org.jline.utils.AttributedStringBuilder;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * Placeholder for a view that is not implemented yet (ticket 1964). It shows which ticket brings
 * the real view and, as a key probe, the last key or mouse event it was handed (Tab, Esc, Ctrl+C
 * unconsumed ... reach the view this way).
 *
 * <p>A placeholder can carry a real {@link PromptWidget} (ticket 1993): the Search placeholder has
 * the command prompt with history, where Enter only lists the line as {@code submitted (not run)}
 * (running commands is #1965); the Sources and MCP log placeholders have a type-to-filter prompt
 * that filters the key probe list, the same widget their real views (#1966) will use.
 *
 * <p>The Help placeholder takes the F1 topic ({@link #showHelpTopic}, ticket 2003): it shows that
 * command's full help (the {@link HelpCard} lines, PgUp/PgDn scroll) until the real Help view
 * (#1967) replaces it.
 */
public class PlaceholderView implements View {

    private final String title;
    private final String ticket;
    private final PromptWidget widget;
    private final String promptLabel;
    private final List<String> received = new ArrayList<>();
    private final List<String> submitted = new ArrayList<>();
    private String filter = "";
    private String topic;
    private int topicTop;

    /**
     * @param title  tab title
     * @param ticket ticket that implements the real view, e.g. {@code "#1965"}
     * @param prompt whether the view has a prompt row: a command prompt with in-memory history
     */
    public PlaceholderView(String title, String ticket, boolean prompt) {
        this(title, ticket, prompt ? commandPrompt() : null, prompt ? "command" : "");
    }

    /**
     * @param widget      the prompt row, or {@code null} for a view without prompt
     * @param promptLabel separator label above the prompt
     */
    public PlaceholderView(String title, String ticket, PromptWidget widget, String promptLabel) {
        this.title = title;
        this.ticket = ticket;
        this.widget = widget;
        this.promptLabel = promptLabel == null ? "" : promptLabel;
        if (widget != null && widget.history() != null) {
            widget.onSubmit(line -> {
                submitted.add(line.replace("\n", PromptWidget.NEWLINE_GLYPH));
                if (submitted.size() > 20) submitted.remove(0);
            });
        } else if (widget != null) {
            widget.onChange(t -> filter = t);
        }
    }

    /**
     * A command prompt with an in-memory history and Tab completion of every registered command
     * (sources from the database when it is open, paths from the cwd): the Search placeholder.
     */
    public static PromptWidget commandPrompt() {
        return PromptWidget.withHistory(new HistoryLineEditor(new LineEditor(), new PromptInputHistory()))
            .placeholder("type a command (Tab completes, Up/Down history, Ctrl+R search)")
            .completion(defaultCompleter(), defaultHelp());
    }

    private static List<Completer.CommandSpec> specs;
    private static Function<String, CommandHelp> helps;
    private static List<CommandHelp> helpList;

    private static synchronized void loadSpecs() {
        if (specs == null) {
            CommandRegistry registry = new CommandRegistry(null);
            CommandRegistrar.registerAllCommands(registry, false);
            specs = Completer.specsOf(registry);
            Map<String, CommandHelp> all = CommandHelp.allOf(registry);
            helps = CommandHelp.lookupOf(all);
            helpList = CommandHelp.inHelpOrder(registry);
        }
    }

    /** Completer over a fresh registry of the non-debug commands (specs built once). */
    static synchronized Completer defaultCompleter() {
        loadSpecs();
        return new Completer(specs, Completer::sourcesFromDatabase, Path.of("").toAbsolutePath());
    }

    /** Help content of the non-debug commands, by name (built once). */
    public static synchronized Function<String, CommandHelp> defaultHelp() {
        loadSpecs();
        return helps;
    }

    /** Help content of the non-debug commands in `help` order (group-file order, alphabetical inside a group; the Help view's list, #1967, #3080). */
    public static synchronized List<CommandHelp> defaultHelpList() {
        loadSpecs();
        return helpList;
    }

    /** A type-to-filter prompt (the Sources and MCP log placeholders). */
    public static PromptWidget filterPrompt() {
        return PromptWidget.filter(new LineEditor()).placeholder("type to filter");
    }

    @Override
    public String title() {
        return title;
    }

    /** The prompt row, or {@code null}. */
    public PromptWidget widget() {
        return widget;
    }

    /** Descriptions of the keys received so far, oldest first (tests, key probe). */
    public List<String> received() {
        return List.copyOf(received);
    }

    /** Lines submitted with Enter, oldest first (line breaks shown as {@code ↵}). */
    public List<String> submitted() {
        return List.copyOf(submitted);
    }

    /** The command whose help is shown (Help placeholder), or null. */
    public String helpTopicShown() {
        return topic;
    }

    @Override
    public String helpTopic() {
        return widget == null ? null : widget.helpTopic();
    }

    @Override
    public void showHelpTopic(String command) {
        topic = command == null || defaultHelp().apply(command) == null ? null : command;
        topicTop = 0;
    }

    @Override
    public boolean onKey(KeyEvent e) {
        if (topic != null && (e.action() == KeyAction.PAGE_DOWN || e.action() == KeyAction.PAGE_UP)) {
            topicTop = Math.max(0, topicTop + (e.action() == KeyAction.PAGE_DOWN ? 10 : -10));
            return true;
        }
        received.add(e.action() == KeyAction.PASTE
            ? "PASTE " + e.sequence().length() + " chars" : e.toString());
        if (received.size() > 50) received.remove(0);
        if (widget != null && widget.handle(e) != LineEditor.Result.NOT_HANDLED) return true;
        // Ctrl+C / Ctrl+D stay unconsumed so the shell can quit with them.
        return e.action() == KeyAction.TAB || e.action() == KeyAction.CHAR;
    }

    @Override
    public boolean onMouse(MouseEvent e) {
        received.add("MOUSE " + e.getType() + " " + e.getButton() + " @" + e.getX() + "," + e.getY());
        if (received.size() > 50) received.remove(0);
        return true;
    }

    @Override
    public List<AttributedString> render(int width, int height) {
        List<AttributedString> out = new ArrayList<>();
        out.add(AttributedString.EMPTY);
        out.add(new AttributedStringBuilder().style(Text.ACCENT.bold()).append(" " + title)
            .style(Text.DIM).append("  - placeholder, the real view arrives with ticket " + ticket).toAttributedString());
        out.add(AttributedString.EMPTY);
        if (topic != null) {
            CommandHelp h = defaultHelp().apply(topic);
            out.add(new AttributedString(" Help: " + h.name() + "  (F1 from the prompt; PgUp/PgDn scroll)", Text.ACCENT));
            List<AttributedString> body = HelpCard.lines(h, Math.max(8, width - 2));
            int room = Math.max(0, height - out.size());
            topicTop = Math.max(0, Math.min(topicTop, body.size() - room));
            for (int i = topicTop; i < body.size() && out.size() < height; i++) {
                out.add(new AttributedString(" " + body.get(i))); // the box colours belong to the card
            }
            return out;
        }
        for (String s : submitted) out.add(new AttributedString(" submitted (not run): " + s));
        if (!submitted.isEmpty()) out.add(AttributedString.EMPTY);
        out.add(new AttributedString(" Key probe: keys handed to this view"
            + (filter.isEmpty() ? "" : " (filter: " + filter + ")"), Text.DIM));
        List<String> shown = new ArrayList<>();
        for (String r : received) if (filter.isEmpty() || r.contains(filter)) shown.add(r);
        int room = Math.max(0, height - out.size());
        int from = Math.max(0, shown.size() - room);
        for (int i = from; i < shown.size(); i++) {
            out.add(new AttributedString("   " + shown.get(i)));
        }
        return out;
    }

    @Override
    public Overlay overlay() {
        return widget == null ? null : widget.overlay();
    }

    @Override
    public void onDeactivate() {
        if (widget != null) widget.closePopup();
    }

    @Override
    public boolean wantsPrompt() {
        return widget != null;
    }

    @Override
    public PromptLine prompt(int width) {
        return widget == null ? PromptLine.EMPTY : widget.render(width);
    }

    @Override
    public String promptLabel() {
        return promptLabel;
    }

    @Override
    public List<String> statusHints() {
        return List.of("Ctrl+C exit", "PgUp/PgDn scroll", "Tab complete");
    }
}
