// @file_purpose Tests for the auto_refresh_trigger and auto_refresh_remove CLI commands (run-now request, row deletion, readable errors)
// @keywords auto_refresh_trigger auto_refresh_remove requestRun isDue disabled running progress remove unknown id
import lynxindex.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/** {@code auto_refresh_trigger} and {@code auto_refresh_remove} command tests (split from {@code AutoRefreshCommandsTest}). */
public class AutoRefreshTriggerRemoveCommandsTest {

    @TempDir
    Path tempDir;

    private Path srcDir;
    private ByteArrayOutputStream baos;
    private LynxIndexCLI cli;

    @BeforeEach
    void setUp() throws Exception {
        srcDir = tempDir.resolve("src");
        Files.createDirectory(srcDir);
        Database.initialize(new LynxIndexConfiguration(), tempDir.resolve("test.db").toString());

        baos = new ByteArrayOutputStream();
        ConsoleOutput console = new ConsoleOutput(new PrintStream(baos), false);
        cli = new LynxIndexCLI();
        cli.initialize();
        cli.setConsole(console);
    }

    @AfterEach
    void tearDown() {
        if (Database.isInitialized()) Database.close();
    }

    private String run(String... args) {
        baos.reset();
        cli.setExitCode(0);
        cli.initializeArgs(args);
        cli.runNonInteractive();
        return baos.toString();
    }

    private void addSource(String name) {
        String out = run("add_source", srcDir.toString(), "--source", name);
        assertEquals(0, cli.getExitCode(), "Test fixture setup must succeed. Got: " + out);
    }

    private static long extractId(String out) {
        // "Added auto_refresh row <id> for source ..."
        String[] parts = out.trim().split("\\s+");
        for (int i = 0; i < parts.length - 1; i++) {
            if (parts[i].equals("row")) return Long.parseLong(parts[i + 1]);
        }
        fail("Could not find row id in output: " + out);
        return -1;
    }

    // -------------------------------------------------------------------------
    // auto_refresh_trigger
    // -------------------------------------------------------------------------

    @Test
    void trigger_makesRowDueOnNextTick_keepingStatus() throws Exception {
        addSource("alpha");
        long id = extractId(run("auto_refresh_add", "--source", "alpha", "--interval", "3600"));
        AutoRefresh dal = new AutoRefresh(Database.getConnection());
        long now = System.currentTimeMillis() / 1000L;
        dal.markRun(id, now, "ok");
        assertFalse(AutoRefreshScheduler.isDue(dal.findById(id), now), "Precondition: not due yet");

        String out = run("auto_refresh_trigger", "--id", String.valueOf(id));

        assertEquals(0, cli.getExitCode(), "Got: " + out);
        AutoRefresh.Entry row = dal.findById(id);
        assertTrue(AutoRefreshScheduler.isDue(row, System.currentTimeMillis() / 1000L), "Row must be due now");
        assertEquals("ok", row.lastStatus(), "last_status must be kept");
        assertNotNull(row.lastRunAt(), "last_run_at is shifted, not cleared");
    }

    @Test
    void trigger_unknownId_isRejected() {
        String out = run("auto_refresh_trigger", "--id", "999999");
        assertEquals(1, cli.getExitCode(), "Got: " + out);
        assertTrue(out.contains("999999"), "Got: " + out);
    }

    @Test
    void trigger_disabledRow_isRejected() throws Exception {
        addSource("alpha");
        long id = extractId(run("auto_refresh_add", "--source", "alpha", "--interval", "3600"));
        run("auto_refresh_set", "--id", String.valueOf(id), "--enabled", "false");
        String out = run("auto_refresh_trigger", "--id", String.valueOf(id));
        assertEquals(1, cli.getExitCode(), "Got: " + out);
        assertTrue(out.contains("disabled"), "Got: " + out);
    }

    @Test
    void trigger_runningRow_isRejected() throws Exception {
        addSource("alpha");
        long id = extractId(run("auto_refresh_add", "--source", "alpha", "--interval", "3600"));
        new AutoRefresh(Database.getConnection()).setProgress(id, "reconciling 10%", System.currentTimeMillis() / 1000L);
        String out = run("auto_refresh_trigger", "--id", String.valueOf(id));
        assertEquals(1, cli.getExitCode(), "Got: " + out);
        assertTrue(out.contains("running"), "Got: " + out);
    }

    // -------------------------------------------------------------------------
    // auto_refresh_remove
    // -------------------------------------------------------------------------

    @Test
    void remove_existingRow_deletesIt() throws Exception {
        addSource("alpha");
        String addOut = run("auto_refresh_add", "--source", "alpha", "--interval", "60");
        long id = extractId(addOut);

        String out = run("auto_refresh_remove", "--id", String.valueOf(id));

        assertEquals(0, cli.getExitCode(), "Got: " + out);
        AutoRefresh dal = new AutoRefresh(Database.getConnection());
        assertNull(dal.findById(id), "The row must be gone after remove");
    }

    @Test
    void remove_unknownId_isRejectedWithReadableError() {
        String out = run("auto_refresh_remove", "--id", "999999");

        assertEquals(1, cli.getExitCode(), "Got: " + out);
        assertTrue(out.contains("999999"), "Got: " + out);
    }
}
