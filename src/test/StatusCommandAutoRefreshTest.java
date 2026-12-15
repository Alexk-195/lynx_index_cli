// @file_purpose Tests for the auto-refresh section of the status command (ticket 1595)
// @keywords status auto-refresh enabled disabled schedule due setNowSecondsSupplier
import lynxindex.*;
import lynxindex.commands.StatusCommand;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

public class StatusCommandAutoRefreshTest {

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
        if (cli != null) cli.close();
        if (Database.isInitialized()) Database.close();
    }

    private String run(String... args) {
        baos.reset();
        cli.setExitCode(0);
        cli.initializeArgs(args);
        cli.runNonInteractive();
        return baos.toString();
    }

    @Test
    void reportsDisabled_whenAutoRefreshNotEnabled() {
        String out = run("status");
        assertTrue(out.contains("Auto-refresh"), "must mention auto-refresh state. Got: " + out);
        assertTrue(out.contains("disabled"), "must report disabled when not started in this process. Got: " + out);
    }

    @Test
    void reportsEnabled_withNoRows() throws Exception {
        LynxIndexCLI enabledCli = new LynxIndexCLI();
        enabledCli.setAutoRefreshArg(true);
        enabledCli.setAutoRefreshTickIntervalMs(60_000); // never actually ticks during this test
        enabledCli.initialize();
        try {
            ByteArrayOutputStream localBaos = new ByteArrayOutputStream();
            ConsoleOutput console = new ConsoleOutput(new PrintStream(localBaos), false);
            enabledCli.setConsole(console);
            enabledCli.initializeArgs(new String[] {"status"});
            enabledCli.runNonInteractive();
            String out = localBaos.toString();
            assertTrue(out.contains("enabled"), "Got: " + out);
            assertTrue(out.contains("No auto_refresh schedule rows"), "Got: " + out);
        } finally {
            enabledCli.close();
        }
    }

    @Test
    void reportsEnabled_withRows_statusAndDueIn() throws Exception {
        run("add_source", srcDir.toString(), "--source", "proj");
        run("auto_refresh_add", "--source", "proj", "--interval", "100");

        LynxIndexCLI enabledCli = new LynxIndexCLI();
        enabledCli.setAutoRefreshArg(true);
        enabledCli.setAutoRefreshTickIntervalMs(60_000);
        enabledCli.initialize();
        try {
            StatusCommand statusCmd = (StatusCommand) enabledCli.getCommandRegistry().findCommand("status");
            long fixedNow = System.currentTimeMillis() / 1000 + 10_000L; // next_run_at of the new interval row is ~real now
            statusCmd.setNowSecondsSupplier(() -> fixedNow);

            ByteArrayOutputStream localBaos = new ByteArrayOutputStream();
            ConsoleOutput console = new ConsoleOutput(new PrintStream(localBaos), false);
            enabledCli.setConsole(console);
            enabledCli.initializeArgs(new String[] {"status"});
            enabledCli.runNonInteractive();
            String out = localBaos.toString();

            assertTrue(out.contains("enabled"), "Got: " + out);
            assertTrue(out.contains("proj"), "must name the source. Got: " + out);
            assertTrue(out.contains("due in: now"), "never-run row must be due now. Got: " + out);
        } finally {
            enabledCli.close();
        }
    }
}
