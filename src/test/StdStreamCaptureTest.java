// @file_purpose Unit tests of StdStreamCapture: stray System.out/System.err writes are buffered, replayed to the original stderr on restore, and a truncation marker leads the replay when the bound was exceeded
// @keywords StdStreamCaptureTest StdStreamCapture stray stdout stderr replay restore truncated marker bounded buffer idempotent
import lynxindex.tui.StdStreamCapture;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

public class StdStreamCaptureTest {

    private PrintStream savedOut;
    private PrintStream savedErr;
    private ByteArrayOutputStream out;
    private ByteArrayOutputStream err;
    private PrintStream fakeOut;
    private PrintStream fakeErr;

    @BeforeEach
    void setUp() {
        savedOut = System.out;
        savedErr = System.err;
        out = new ByteArrayOutputStream();
        err = new ByteArrayOutputStream();
        fakeOut = new PrintStream(out, true, StandardCharsets.UTF_8);
        fakeErr = new PrintStream(err, true, StandardCharsets.UTF_8);
        System.setOut(fakeOut);
        System.setErr(fakeErr);
    }

    @AfterEach
    void tearDown() {
        System.setOut(savedOut);
        System.setErr(savedErr);
    }

    @Test
    void replaysBufferedOutputToStderrOnRestore() {
        StdStreamCapture c = new StdStreamCapture();
        c.start();
        System.out.print("hello ");
        System.err.print("world");
        assertEquals("", out.toString(StandardCharsets.UTF_8), "nothing reaches the real stdout while captured");
        assertEquals("", err.toString(StandardCharsets.UTF_8), "nothing reaches the real stderr while captured");
        c.restore();
        assertSame(fakeOut, System.out);
        assertSame(fakeErr, System.err);
        assertEquals("hello world", err.toString(StandardCharsets.UTF_8));
        assertEquals("", out.toString(StandardCharsets.UTF_8), "replay goes to stderr only");
        c.restore(); // idempotent
        assertEquals("hello world", err.toString(StandardCharsets.UTF_8));
    }

    @Test
    void truncatedOutputStartsWithMarkerAndKeepsTheTail() {
        StdStreamCapture c = new StdStreamCapture(100);
        c.start();
        for (int i = 0; i < 50; i++) System.out.print(String.format("%04d", i));
        c.restore();
        String replay = err.toString(StandardCharsets.UTF_8);
        assertTrue(replay.startsWith(StdStreamCapture.TRUNCATED_MARKER), replay);
        String tail = replay.substring(StdStreamCapture.TRUNCATED_MARKER.length());
        assertTrue(tail.length() <= 100, "bounded: " + tail.length());
        assertTrue(tail.endsWith("0049"), "keeps the newest output: " + tail);
        assertFalse(tail.contains("0000"), "drops the oldest output");
    }

    @Test
    void emptyCaptureWritesNothingAndRestoreWithoutStartIsNoOp() {
        new StdStreamCapture().restore();
        assertSame(fakeErr, System.err);
        StdStreamCapture c = new StdStreamCapture();
        c.start();
        c.restore();
        assertEquals("", err.toString(StandardCharsets.UTF_8));
    }
}
