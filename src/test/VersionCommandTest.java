// @file_purpose Test for the version command: verifies it prints LynxIndexCLI.VERSION
// @keywords version LynxIndexCLI VERSION version-string
import lynxindex.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

public class VersionCommandTest {

    @TempDir
    Path tempDir;

    @AfterEach
    void tearDown() {
        if (Database.isInitialized()) Database.close();
    }

    @Test
    void versionCommandPrintsVersionString() throws Exception {
        Database.initialize(new LynxIndexConfiguration(), tempDir.resolve("test.db").toString());

        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        PrintStream ps = new PrintStream(baos);
        ConsoleOutput console = new ConsoleOutput(ps, false);

        LynxIndexCLI cli = new LynxIndexCLI();
        cli.initialize();
        cli.setConsole(console);
        cli.initializeArgs(new String[]{"version"});
        cli.runNonInteractive();

        String output = baos.toString().trim();
        assertTrue(output.contains(LynxIndexCLI.VERSION),
            "Expected output to contain '" + LynxIndexCLI.VERSION + "' but got: " + output);
    }
}
