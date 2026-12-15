// @file_purpose View contract of the terminal UI: title, render(width,height), key/mouse handlers, optional prompt row, status hints, floating overlay, tick
// @keywords View attach render onKey onMouse wantsPrompt PromptLine promptLabel statusHints overlay onTick onActivate onDeactivate helpTopic showHelpTopic
package lynxindex.tui;

import org.jline.terminal.MouseEvent;
import org.jline.utils.AttributedString;

import java.util.List;

/**
 * One screen of the TUI (Help, Search, Sources, MCP log, Tasks), selected by the
 * {@link ViewManager} (ticket 1964). All methods run on the TUI event-loop thread; a view that
 * receives data from other threads posts it with {@link TuiApp#post(Runnable)}.
 *
 * <p>Layout (top to bottom): tab bar, the view's content area, then (only when
 * {@link #wantsPrompt()}) a separator and the prompt row, then the status bar (the tab bar on top carries the F10 Exit hint).
 */
public interface View {

    /** One rendered prompt row; {@code cursorColumn < 0} hides the cursor. */
    record PromptLine(AttributedString line, int cursorColumn) {
        public static final PromptLine EMPTY = new PromptLine(AttributedString.EMPTY, -1);
    }

    /** Tab bar / status bar title. */
    String title();

    /**
     * The content area: at most {@code height} lines; each is cut to {@code width} by the manager.
     * Missing lines are blank.
     */
    List<AttributedString> render(int width, int height);

    /** Handles a key; {@code true} = consumed (the manager does not act on it). */
    default boolean onKey(KeyEvent e) {
        return false;
    }

    /** Handles a mouse event (wheel, click); {@code true} = consumed. */
    default boolean onMouse(MouseEvent e) {
        return false;
    }

    /** True when this view has a prompt row above the status bar. */
    default boolean wantsPrompt() {
        return false;
    }

    /** The prompt row at the given width (only used when {@link #wantsPrompt()}). */
    default PromptLine prompt(int width) {
        return PromptLine.EMPTY;
    }

    /** Label in the separator above the prompt, e.g. {@code "command"}. */
    default String promptLabel() {
        return "";
    }

    /** Short key hints for the status bar, most important first (dropped from the end when narrow). */
    default List<String> statusHints() {
        return List.of();
    }

    /**
     * A floating box the view wants drawn over the bottom of its content area, above the prompt
     * (completion popup / help card, #2000), or {@code null}. Keys reach it through the view.
     */
    default Overlay overlay() {
        return null;
    }

    /**
     * The command the Help view should open on when F1 is pressed in this view (the command under
     * the prompt cursor, #2003/#1967), or {@code null} for the overview.
     */
    default String helpTopic() {
        return null;
    }

    /** Help view only: show the help of {@code command}, or the overview when it is null. */
    default void showHelpTopic(String command) {
    }

    /** Timer tick (about 4 per second); {@code true} = needs a redraw (spinners, live data). */
    default boolean onTick() {
        return false;
    }

    /**
     * Called once by the {@link TuiApp} that shows this view, before its event loop starts: a view
     * fed from other threads keeps the app to {@link TuiApp#post post} events and request redraws.
     */
    default void attach(TuiApp app) {
    }

    /** Called when the view becomes the active view. */
    default void onActivate() {
    }

    /** Called when another view becomes active. */
    default void onDeactivate() {
    }
}
