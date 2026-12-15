// @file_purpose Tests of the shared TUI format helpers TuiFormat: Search view duration format, first line of a multi-line command, spinner frame
// @keywords TuiFormatTest TuiFormat formatDuration firstLine spinner
import lynxindex.tui.TuiFormat;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class TuiFormatTest {

    @Test
    void durationFormat() {
        assertEquals("0.0s", TuiFormat.formatDuration(-5));
        assertEquals("0.4s", TuiFormat.formatDuration(400));
        assertEquals("9.9s", TuiFormat.formatDuration(9_900));
        assertEquals("12s", TuiFormat.formatDuration(12_300));
        assertEquals("59s", TuiFormat.formatDuration(59_999));
        assertEquals("3m05s", TuiFormat.formatDuration(185_000));
    }

    @Test
    void firstLineMarksFollowingLines() {
        assertEquals("search foo", TuiFormat.firstLine("search foo"));
        assertTrue(TuiFormat.firstLine("a\nb").startsWith("a "));
        assertFalse(TuiFormat.firstLine("a\nb").contains("b"));
    }

    @Test
    void spinnerIsOneFrame() {
        assertEquals(1, TuiFormat.spinner(100).length());
        assertEquals(1, TuiFormat.spinner(250).length());
    }
}
