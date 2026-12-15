// @file_purpose Tests that configuration files are written with mode rw------- and that secrets are masked (ticket 3250)
// @keywords config file permissions 0600 PosixFilePermissions writeConfigFile maskSecret mcp_http_auth_token
import lynxindex.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

public class ConfigFilePermissionsTest {

    @TempDir
    Path tempDir;

    private static void assumePosix(Path p) {
        assumeTrue(p.getFileSystem().supportedFileAttributeViews().contains("posix"), "POSIX file system required");
    }

    @Test
    void saveToFile_newFileIs0600() throws Exception {
        assumePosix(tempDir);
        Path f = tempDir.resolve("c.json");
        new LynxIndexConfiguration().saveToFile(f.toString());
        assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(f)));
    }

    @Test
    void saveToFile_existingWorldReadableFileIsTightened() throws Exception {
        assumePosix(tempDir);
        Path f = tempDir.resolve("c.json");
        Files.writeString(f, "{}");
        Files.setPosixFilePermissions(f, PosixFilePermissions.fromString("rw-r--r--"));
        LynxIndexConfiguration c = new LynxIndexConfiguration();
        c.mcp_http_auth_token = "secret-token-1234";
        c.saveToFile(f.toString());
        assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(f)));
        assertTrue(Files.readString(f).contains("secret-token-1234"), "file content must still hold the token");
    }

    @Test
    void maskSecret_showsOnlyLastFourOfLongSecrets() {
        assertEquals("***1234", LynxIndexConfiguration.maskSecret("abcdefgh1234"));
        assertEquals("***", LynxIndexConfiguration.maskSecret("short"));
        assertEquals("None", LynxIndexConfiguration.maskSecret("None"));
        assertEquals("", LynxIndexConfiguration.maskSecret(null));
        assertFalse(LynxIndexConfiguration.maskSecret("abcdefgh1234").contains("abcdefgh"));
    }
}
