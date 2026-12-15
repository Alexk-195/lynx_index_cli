// @file_purpose Centred dialog boxes of the terminal UI shell: message box (any key closes) and yes/no confirmation (exit)
// @keywords DialogOverlay message confirm yes no exit confirmation not implemented menu F9 modal Esc closes
package lynxindex.tui;

import org.jline.utils.AttributedString;

import java.util.ArrayList;
import java.util.List;

/**
 * A small modal box shown by the {@link ViewManager} (ticket 1964). A message closes on Esc,
 * Enter or Space (other keys close it and are processed normally); a confirmation runs
 * {@code onYes} on {@code y} and closes on {@code n}/Esc, swallowing every other key.
 */
public final class DialogOverlay implements Overlay {

    private final String title;
    private final List<String> lines;
    private final Runnable onYes;
    private final boolean enterConfirms;

    private DialogOverlay(String title, List<String> lines, Runnable onYes, boolean enterConfirms) {
        this.title = title;
        this.lines = lines;
        this.onYes = onYes;
        this.enterConfirms = enterConfirms;
    }

    /** A message box. */
    public static DialogOverlay message(String title, String... lines) {
        List<String> l = new ArrayList<>(List.of(lines));
        l.add("");
        l.add("[Esc] close");
        return new DialogOverlay(title, l, null, false);
    }

    /** A yes/no question; {@code onYes} runs on the event-loop thread. */
    public static DialogOverlay confirm(String title, Runnable onYes, String... lines) {
        List<String> l = new ArrayList<>(List.of(lines));
        l.add("");
        l.add("[y] yes   [n] no");
        return new DialogOverlay(title, l, onYes, false);
    }

    /** Like {@link #confirm} but Enter also means yes (the exit question, ticket 3060). */
    public static DialogOverlay confirmWithEnter(String title, Runnable onYes, String... lines) {
        List<String> l = new ArrayList<>(List.of(lines));
        l.add("");
        l.add("[Enter/y] yes   [Esc/n] no");
        return new DialogOverlay(title, l, onYes, true);
    }

    /** True for a yes/no question. */
    public boolean isConfirm() {
        return onYes != null;
    }

    public String title() {
        return title;
    }

    @Override
    public int anchorColumn() {
        return -1;
    }

    @Override
    public List<AttributedString> render(int maxWidth, int maxHeight) {
        int inner = Text.width(title) + 2;
        for (String l : lines) inner = Math.max(inner, Text.width(l));
        inner = Math.max(1, Math.min(inner, maxWidth - 4));
        List<AttributedString> body = new ArrayList<>();
        for (String l : lines) body.add(new AttributedString(Text.ellipsize(l, inner), Text.BOX));
        List<AttributedString> box = Text.box(title, body, inner);
        if (box.size() > maxHeight && maxHeight > 0) {
            // tiny terminal: keep the bottom (the key line) visible
            return new ArrayList<>(box.subList(box.size() - maxHeight, box.size()));
        }
        return box;
    }

    @Override
    public KeyResult onKey(KeyEvent e) {
        if (onYes == null) {
            return switch (e.action()) {
                case ESC, ENTER -> KeyResult.CLOSE;
                case CHAR -> " ".equals(e.sequence()) ? KeyResult.CLOSE : KeyResult.CLOSE_AND_PASS;
                default -> KeyResult.CLOSE_AND_PASS;
            };
        }
        if (e.action() == KeyAction.CHAR) {
            String s = e.sequence();
            if (s.equalsIgnoreCase("y")) {
                onYes.run();
                return KeyResult.CLOSE;
            }
            if (s.equalsIgnoreCase("n")) return KeyResult.CLOSE;
        }
        if (e.action() == KeyAction.ESC) return KeyResult.CLOSE;
        if (enterConfirms && e.action() == KeyAction.ENTER) {
            onYes.run();
            return KeyResult.CLOSE;
        }
        return KeyResult.CONSUMED;
    }
}
