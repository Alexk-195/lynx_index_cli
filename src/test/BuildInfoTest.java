// @file_purpose Test for BuildInfo: reads version, revision and date from a jar manifest; absent and unknown values
// @keywords BuildInfo manifest Implementation-Version Build-Revision Build-Date unknown absent describe
import lynxindex.BuildInfo;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

public class BuildInfoTest {

    private static BuildInfo parse(String manifest) {
        return BuildInfo.parse(new ByteArrayInputStream(manifest.getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void presentManifestGivesVersionRevisionAndDate() {
        BuildInfo b = parse("Manifest-Version: 1.0\nImplementation-Version: 8.2.0\nBuild-Revision: 1a2b3c4-dirty\n"
            + "Build-Date: 2026-11-26T10:00:00Z\n\n");
        assertTrue(b.present());
        assertEquals("8.2.0", b.version());
        assertEquals("1a2b3c4-dirty", b.revision());
        assertEquals("2026-11-26T10:00:00Z", b.date());
        assertEquals("build 1a2b3c4-dirty 2026-11-26T10:00:00Z", b.describe());
    }

    @Test
    void absentManifestGivesNone() {
        assertFalse(BuildInfo.parse(null).present());
        assertNull(BuildInfo.parse(null).describe());
        BuildInfo plain = parse("Manifest-Version: 1.0\nMain-Class: x.Y\n\n");
        assertFalse(plain.present());
        assertNull(plain.describe());
    }

    @Test
    void unknownValuesAreKept() {
        BuildInfo b = parse("Manifest-Version: 1.0\nImplementation-Version: 8.2.0\nBuild-Revision: unknown\nBuild-Date: unknown\n\n");
        assertEquals("build unknown unknown", b.describe());
    }

    @Test
    void currentIsNoneWhenRunningFromClassDirectory() {
        // The unit tests run from build/ (a directory), not from the packaged jar.
        assertFalse(BuildInfo.current().present());
    }
}
