// @file_purpose Smoke test proving the vendored JLine 3 jar works headless: external terminal on in-memory streams renders a Display frame
// @keywords JLine terminal Display headless ExternalTerminal no-TTY smoke test TUI dependency AttributedString
import org.jline.terminal.Size;
import org.jline.terminal.Terminal;
import org.jline.terminal.impl.ExternalTerminal;
import org.jline.utils.AttributedString;
import org.jline.utils.AttributedStyle;
import org.jline.utils.Display;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Ticket 1961: JLine is on the build/test classpath and usable without a TTY.
 * Builds an external terminal over in-memory streams (no system terminal, no pty,
 * no native provider) and renders one {@link Display} frame into a buffer.
 */
public class JLineSmokeTest {

    @Test
    void streamTerminalRendersDisplayFrameToBuffer() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        // ExternalTerminal = JLine's terminal over arbitrary streams: no system TTY, no pty,
        // no native provider. xterm-256color gives Display real cursor capabilities.
        try (Terminal terminal = new ExternalTerminal("smoke", "xterm-256color",
                new ByteArrayInputStream(new byte[0]), out, StandardCharsets.UTF_8)) {
            terminal.setSize(new Size(40, 5));
            assertEquals(40, terminal.getWidth());
            assertEquals(5, terminal.getHeight());

            Display display = new Display(terminal, true);
            display.resize(terminal.getHeight(), terminal.getWidth());
            display.update(List.of(
                    new AttributedString("lynx_index TUI smoke"),
                    new AttributedString("F1 Help  F2 Search",
                            AttributedStyle.DEFAULT.bold())),
                    -1);
            terminal.flush();
        }
        String raw = out.toString(StandardCharsets.UTF_8);
        // Display emits SGR/cursor escapes between styled cells; compare on plain text.
        String plain = raw.replaceAll("\u001B\\[[0-9;?]*[A-Za-z]", "");
        assertTrue(plain.contains("lynx_index TUI smoke"), "frame line 1 missing: " + raw);
        assertTrue(plain.contains("F1 Help  F2 Search"), "frame line 2 missing: " + raw);
        assertTrue(raw.contains("\u001B[1m"), "bold style not rendered as SGR: " + raw);
    }

    @Test
    void attributedStringMeasuresColumnsHeadless() {
        AttributedString s = new AttributedString("abc", AttributedStyle.DEFAULT.foreground(AttributedStyle.GREEN));
        assertEquals(3, s.columnLength());
        assertEquals("abc", s.toString());
    }
}
