// @file_purpose Line-editor actions of the TUI prompt and the mapping from decoded JLine key events (KeyAction) to them
// @keywords EditAction LineEditor INSERT LINE_START LINE_END WORD_LEFT WORD_RIGHT KILL_TO_START KILL_TO_END KILL_WORD_BACK YANK UNDO Ctrl+A Ctrl+E Ctrl+U Ctrl+K Ctrl+W Ctrl+Y Ctrl+_ Alt+B Alt+F
package lynxindex.tui;

/**
 * What a key does to the prompt line (ticket 1991). {@link #of(KeyAction)} maps the JLine key map
 * result ({@link KeyBindings#buildKeyMap}) to an action; keys that are not editing keys (Enter, Tab,
 * Up/Down, global view keys, ...) map to {@code null} and stay with the owner of the editor.
 */
public enum EditAction {
    /** Insert the event's text at the cursor. */
    INSERT,
    LEFT,
    RIGHT,
    /** Home, Ctrl+A. */
    LINE_START,
    /** End, Ctrl+E. */
    LINE_END,
    /** Ctrl+Left, Alt+Left, Alt+B. */
    WORD_LEFT,
    /** Ctrl+Right, Alt+Right, Alt+F. */
    WORD_RIGHT,
    BACKSPACE,
    DELETE,
    /** Ctrl+U. */
    KILL_TO_START,
    /** Ctrl+K. */
    KILL_TO_END,
    /** Ctrl+W: whitespace-delimited word before the cursor. */
    KILL_WORD_BACK,
    /** Ctrl+Y: paste the kill buffer. */
    YANK,
    /** Ctrl+_: undo the last change. */
    UNDO,
    /** Esc: nothing alone; a fast second Esc clears the line. */
    ESC;

    /** The editing action of a decoded key, or {@code null} if the key is not an editing key. */
    public static EditAction of(KeyAction a) {
        if (a == null) return null;
        return switch (a) {
            case CHAR -> INSERT;
            case LEFT -> LEFT;
            case RIGHT -> RIGHT;
            case HOME, CTRL_A -> LINE_START;
            case END, CTRL_E -> LINE_END;
            case WORD_LEFT -> WORD_LEFT;
            case WORD_RIGHT -> WORD_RIGHT;
            case BACKSPACE -> BACKSPACE;
            case DELETE -> DELETE;
            case CTRL_U -> KILL_TO_START;
            case CTRL_K -> KILL_TO_END;
            case CTRL_W -> KILL_WORD_BACK;
            case CTRL_Y -> YANK;
            case UNDO -> UNDO;
            case ESC -> ESC;
            default -> null;
        };
    }
}
