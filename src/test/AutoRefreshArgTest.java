// @file_purpose Tests for the --auto-refresh program arg pre-parse (ticket 1595)
// @keywords resolveConfigPath ConfigResolution autoRefresh --auto-refresh strip config default
import lynxindex.LynxIndexConfiguration;
import lynxindex.LynxIndexConfiguration.ConfigResolution;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The {@code --auto-refresh} arg is pre-parsed and stripped exactly like {@code --config}
 * (ticket #1595) so it never reaches the CLI command parser, and is honoured identically by both
 * entry points ({@code LynxIndexCLI}, {@code AppRuntime}) because both call the same
 * {@code LynxIndexConfiguration.resolveConfigPath}.
 */
public class AutoRefreshArgTest {

    @Test
    void absent_autoRefreshFalse_argsUnchanged() {
        String[] args = {"search", "foo"};
        ConfigResolution res = LynxIndexConfiguration.resolveConfigPath(args);
        assertFalse(res.autoRefresh);
        assertArrayEquals(new String[] {"search", "foo"}, res.remainingArgs);
    }

    @Test
    void present_isStripped_andFlagged() {
        String[] args = {"--auto-refresh", "search", "foo"};
        ConfigResolution res = LynxIndexConfiguration.resolveConfigPath(args);
        assertTrue(res.autoRefresh);
        assertArrayEquals(new String[] {"search", "foo"}, res.remainingArgs);
    }

    @Test
    void present_atEnd_isStripped() {
        String[] args = {"search", "foo", "--auto-refresh"};
        ConfigResolution res = LynxIndexConfiguration.resolveConfigPath(args);
        assertTrue(res.autoRefresh);
        assertArrayEquals(new String[] {"search", "foo"}, res.remainingArgs);
    }

    @Test
    void combinedWithConfigFlag_bothStripped_orderIndependent() {
        String[] args = {"--auto-refresh", "--config", "/tmp/x.json", "status"};
        ConfigResolution res = LynxIndexConfiguration.resolveConfigPath(args);
        assertTrue(res.autoRefresh);
        assertTrue(res.explicit);
        assertEquals("/tmp/x.json", res.path);
        assertArrayEquals(new String[] {"status"}, res.remainingArgs);
    }

    @Test
    void combinedWithConfigEqualsFlag_bothStripped() {
        String[] args = {"--config=/tmp/y.json", "--auto-refresh", "status"};
        ConfigResolution res = LynxIndexConfiguration.resolveConfigPath(args);
        assertTrue(res.autoRefresh);
        assertEquals("/tmp/y.json", res.path);
        assertArrayEquals(new String[] {"status"}, res.remainingArgs);
    }

    @Test
    void neverLeaksIntoRemainingArgs_evenWithNoOtherArgs() {
        String[] args = {"--auto-refresh"};
        ConfigResolution res = LynxIndexConfiguration.resolveConfigPath(args);
        assertTrue(res.autoRefresh);
        assertEquals(0, res.remainingArgs.length);
    }
}
