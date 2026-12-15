// @file_purpose Test that refresh completes and logs once that element indexing is disabled when the Tree-sitter library directory is missing.
// @keywords TreeSitterMissingLibraryTest checkAvailableOnce element indexing disabled lynx.treesitter.dir missing directory refresh log once
import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import lynxindex.parsing.TreeSitter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class TreeSitterMissingLibraryTest extends RefreshTestBase {
    private String oldDir;
    private final List<String> messages = new ArrayList<>();
    private final Handler handler = new Handler() {
        @Override public void publish(LogRecord r) { messages.add(r.getLevel() + " " + r.getMessage()); }
        @Override public void flush() { }
        @Override public void close() { }
    };
    private final Logger logger = Logger.getLogger("lynxindex.treesitter");

    @BeforeEach
    void missingDir() throws Exception {
        oldDir = System.getProperty(TreeSitter.DIR_PROPERTY);
        System.setProperty(TreeSitter.DIR_PROPERTY, tempDir.resolve("no-such-dir").toString());
        TreeSitter.resetAvailabilityLogForTests();
        logger.addHandler(handler);
    }

    @AfterEach
    void restore() {
        logger.removeHandler(handler);
        if (oldDir == null) {
            System.clearProperty(TreeSitter.DIR_PROPERTY);
        } else {
            System.setProperty(TreeSitter.DIR_PROPERTY, oldDir);
        }
        TreeSitter.resetAvailabilityLogForTests();
    }

    @Test
    void refreshCompletesAndLogsOnceWhenLibraryDirIsMissing() throws Exception {
        writeFile("a.c", makeLargeContent(2048));
        writeFile("b.c", makeLargeContent(2048));
        String out = run("refresh", "--dir", srcDir.toString(), "--source", "nolib");
        assertTrue(out.contains("added=2"), out);
        run("refresh", "--dir", srcDir.toString(), "--source", "nolib");
        long lines = messages.stream().filter(m -> m.contains("element indexing is disabled")).count();
        assertEquals(1, lines, messages.toString());
        assertTrue(messages.get(0).startsWith(Level.WARNING.toString()), messages.toString());
        assertTrue(messages.get(0).contains("no-such-dir"), messages.toString());
        assertFalse(TreeSitter.isAvailable());
    }
}
