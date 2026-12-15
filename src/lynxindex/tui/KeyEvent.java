// @file_purpose One decoded key press of the terminal UI: logical action plus the raw terminal sequence
// @keywords KeyEvent action sequence printable escaped describe key probe
package lynxindex.tui;

/**
 * A key press as delivered to views (ticket 1964).
 *
 * @param action   what the key means
 * @param sequence the raw characters read from the terminal (for {@link KeyAction#CHAR} the character)
 */
public record KeyEvent(KeyAction action, String sequence) {

    public KeyEvent {
        if (action == null) throw new IllegalArgumentException("action");
        if (sequence == null) sequence = "";
    }

    /** Shortcut for a key without a meaningful sequence (tests, synthetic events). */
    public static KeyEvent of(KeyAction action) {
        return new KeyEvent(action, "");
    }

    /** The sequence with control characters made visible, e.g. {@code ^[OP} for F1 (key probe). */
    public String escapedSequence() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < sequence.length(); i++) {
            char c = sequence.charAt(i);
            if (c == 27) sb.append("^[");
            else if (c < 32) sb.append('^').append((char) (c + 64));
            else if (c == 127) sb.append("^?");
            else sb.append(c);
        }
        return sb.toString();
    }

    @Override
    public String toString() {
        return action + (sequence.isEmpty() ? "" : " " + escapedSequence());
    }
}
