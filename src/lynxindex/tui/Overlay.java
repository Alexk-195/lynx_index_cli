// @file_purpose Floating box drawn over the output pane of the terminal UI, anchored above the prompt (completion popup, help card, dialogs)
// @keywords Overlay KeyResult PASS CONSUMED CLOSE CLOSE_AND_PASS anchorColumn floating box popup dialog modal
package lynxindex.tui;

import org.jline.utils.AttributedString;

import java.util.List;

/**
 * A box drawn on top of the content area (ticket 1964, needed by #1965/#2000). Its last line sits
 * on the last content row, i.e. directly above the separator/prompt; it covers the output pane
 * underneath and is not part of the scrollback.
 */
public interface Overlay {

    /** What a dialog overlay did with a key. */
    enum KeyResult {
        /** Not handled; normal key processing continues. */
        PASS,
        /** Handled; nothing else sees the key. */
        CONSUMED,
        /** Handled and the overlay closes. */
        CLOSE,
        /** The overlay closes and the key is processed normally. */
        CLOSE_AND_PASS
    }

    /** The box lines (borders included), at most {@code maxWidth} columns and {@code maxHeight} lines. */
    List<AttributedString> render(int maxWidth, int maxHeight);

    /** Left column of the box; negative = centred horizontally. */
    default int anchorColumn() {
        return 0;
    }

    /** Key handling while the overlay is shown by the manager (dialogs). */
    default KeyResult onKey(KeyEvent e) {
        return KeyResult.PASS;
    }
}
