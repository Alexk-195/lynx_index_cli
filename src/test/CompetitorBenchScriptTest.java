// @file_purpose Runs the Python unit tests of scripts/competitor_bench (competitor benchmark metrics and parsing, ticket 2640) from the JUnit suite
// @keywords competitor benchmark harness python unittest scripts competitor_bench ticket 2640
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** Deterministic parts of the competitor benchmark (eval parsing, ranks, metrics, term ranking); needs python3 only, no network. */
public class CompetitorBenchScriptTest {
    @Test
    void pythonUnitTestsPass() throws Exception {
        Path script = Path.of("scripts", "test_competitor_bench.py");
        assumeTrue(Files.exists(script), "scripts/test_competitor_bench.py not found (cwd?)");
        Process p;
        try {
            p = new ProcessBuilder("python3", script.toString()).redirectErrorStream(true).start();
        } catch (java.io.IOException e) {
            assumeTrue(false, "python3 not available");
            return;
        }
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertEquals(0, p.waitFor(), out);
    }
}
