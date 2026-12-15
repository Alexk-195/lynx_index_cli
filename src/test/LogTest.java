// @file_purpose Tests for the Log helper: log file created and written, level filtering, unwritable path fallback (ticket 1841)
// @keywords LogTest Log.init rotationPattern lynx_index.log level filtering bad path fallback OneLineFormatter
import lynxindex.Log;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

public class LogTest {
    @TempDir Path tmp;

    @AfterEach
    void tearDown() { Log.shutdown(); }

    private String readAll() throws Exception {
        Log.flush();
        try (var s = Files.list(tmp)) {
            StringBuilder sb = new StringBuilder();
            for (Path p : (Iterable<Path>) s.filter(f -> f.getFileName().toString().endsWith(".log"))::iterator) {
                sb.append(Files.readString(p));
            }
            return sb.toString();
        }
    }

    @Test
    void fileCreatedAndWritten() throws Exception {
        assertTrue(Log.init(tmp.resolve("t.log").toString(), "INFO", true, 100000, 2));
        Log.get("unit").info("hello world");
        String out = readAll();
        assertTrue(out.contains("INFO lynxindex.unit hello world"), out);
        assertEquals(1, out.trim().split("\n").length);
    }

    @Test
    void levelFiltering() throws Exception {
        assertTrue(Log.init(tmp.resolve("t.log").toString(), "WARNING", true, 100000, 2));
        Logger l = Log.get("unit");
        l.info("quiet-info");
        l.warning("loud-warning");
        String out = readAll();
        assertFalse(out.contains("quiet-info"), out);
        assertTrue(out.contains("loud-warning"), out);
    }

    @Test
    void throwableAppendsStackTrace() throws Exception {
        assertTrue(Log.init(tmp.resolve("t.log").toString(), "FINE", true, 100000, 2));
        Log.get("unit").log(java.util.logging.Level.SEVERE, "boom", new IllegalStateException("bad"));
        String out = readAll();
        assertTrue(out.contains("SEVERE lynxindex.unit boom"), out);
        assertTrue(out.contains("IllegalStateException: bad"), out);
    }

    @Test
    void badPathFallsBackToConsoleWithoutThrowing() throws Exception {
        Path blocker = tmp.resolve("afile");
        Files.writeString(blocker, "x");
        // parent of the log file is a regular file -> cannot be created
        assertFalse(Log.init(blocker.resolve("sub/t.log").toString(), "INFO", true, 100000, 2));
        assertNull(Log.activeLogFile());
        Log.get("unit").info("still works on console");
    }

    @Test
    void disabledWritesNoFile() throws Exception {
        assertFalse(Log.init(tmp.resolve("t.log").toString(), "INFO", false, 100000, 2));
        Log.get("unit").info("x");
        try (var s = Files.list(tmp)) { assertEquals(0, s.count()); }
    }
}
