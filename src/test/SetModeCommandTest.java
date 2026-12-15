// @file_purpose Tests for set_mode command: switches ConsoleOutput mode between default and plain
// @keywords set_mode OutputMode PLAIN DEFAULT ANSI-escape-codes getOutputMode setOutputMode
import lynxindex.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

public class SetModeCommandTest {

    @TempDir
    Path tempDir;

    private ByteArrayOutputStream baos;
    private LynxIndexCLI cli;

    @BeforeEach
    void setUp() throws Exception {
        Database.initialize(new LynxIndexConfiguration(), tempDir.resolve("test.db").toString());
        baos = new ByteArrayOutputStream();
        PrintStream ps = new PrintStream(baos);
        ConsoleOutput console = new ConsoleOutput(ps, true);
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
        cli.initializeArgs(args);
        cli.runNonInteractive();
        return baos.toString();
    }

    @Test
    void setModePlainSwitchesConsoleToPLAIN() {
        run("set_mode", "plain");
        assertEquals(ConsoleOutput.OutputMode.PLAIN, cli.getConsole().getOutputMode());
    }

    @Test
    void setModeDefaultSwitchesConsoleToDEFAULT() {
        // first switch to plain, then back
        run("set_mode", "plain");
        run("set_mode", "default");
        assertEquals(ConsoleOutput.OutputMode.DEFAULT, cli.getConsole().getOutputMode());
    }

    @Test
    void setModePlainOutputContainsConfirmation() {
        String output = run("set_mode", "plain");
        assertFalse(output.isEmpty(), "Expected confirmation output from set_mode plain");
    }

    @Test
    void setModeDefaultOutputContainsConfirmation() {
        String output = run("set_mode", "default");
        assertFalse(output.isEmpty(), "Expected confirmation output from set_mode default");
    }

    @Test
    void setModeInvalidPrintsError() {
        String output = run("set_mode", "bogus");
        assertTrue(output.toLowerCase().contains("error") || output.toLowerCase().contains("unknown") || output.toLowerCase().contains("invalid"),
            "Expected error message for unknown mode, got: " + output);
        // mode must not change from DEFAULT
        assertEquals(ConsoleOutput.OutputMode.DEFAULT, cli.getConsole().getOutputMode());
    }

    @Test
    void modePersistsAcrossSubsequentCommands() {
        // After plain mode, version output has no ANSI escape codes
        run("set_mode", "plain");
        String versionOutput = run("version");
        assertFalse(versionOutput.contains("["),
            "Expected no ANSI escape codes in plain-mode output, got: " + versionOutput);
    }
}
