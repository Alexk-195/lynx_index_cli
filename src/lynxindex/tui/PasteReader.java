// @file_purpose Reads the body of a bracketed paste (mode 2004) from a code-point source up to the end marker, capping the kept text at PromptWidget.MAX_PASTE_CHARS
// @keywords PasteReader bracketed paste 2004 PASTE_BEGIN PASTE_END MAX_PASTE_CHARS IntSupplier code point end marker
package lynxindex.tui;

import java.util.function.IntSupplier;

/** Bracketed-paste body reader used by the {@link TuiApp} input thread. */
public final class PasteReader {

    private PasteReader() {
    }

    /**
     * Reads the body of a bracketed paste, after the {@link KeyBindings#PASTE_BEGIN} marker, up to
     * and without {@link KeyBindings#PASTE_END} (or end of input). Text beyond
     * {@link PromptWidget#MAX_PASTE_CHARS} is read and dropped.
     *
     * @param next returns the next code point, negative at end of input
     */
    public static String read(IntSupplier next) {
        String end = KeyBindings.PASTE_END;
        int max = PromptWidget.MAX_PASTE_CHARS;
        StringBuilder sb = new StringBuilder();
        StringBuilder window = null; // after the cap: only the last few characters, to find the end marker
        for (int c = next.getAsInt(); c >= 0; c = next.getAsInt()) {
            if (window == null) {
                sb.appendCodePoint(c);
                if (endsWith(sb, end)) {
                    sb.setLength(sb.length() - end.length());
                    return sb.toString();
                }
                if (sb.length() > max + end.length()) {
                    window = new StringBuilder(sb.substring(sb.length() - end.length()));
                    sb.setLength(max);
                }
            } else {
                window.appendCodePoint(c);
                if (window.length() > end.length()) window.delete(0, window.length() - end.length());
                if (endsWith(window, end)) break;
            }
        }
        if (sb.length() > max) sb.setLength(max);
        return sb.toString();
    }

    private static boolean endsWith(StringBuilder sb, String s) {
        int n = s.length();
        return sb.length() >= n && sb.indexOf(s, sb.length() - n) == sb.length() - n;
    }
}
