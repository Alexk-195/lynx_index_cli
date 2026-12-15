// @file_purpose Unit tests for VersionEncoder: ordering, edge cases, non-semver, pre-release, error handling
// @keywords VersionEncoder encode semver calendar pre-release major minor patch COMPONENT_CAP
import lynxindex.VersionEncoder;
import org.junit.jupiter.api.*;

import static org.junit.jupiter.api.Assertions.*;

public class VersionEncoderTest {

    // -------------------------------------------------------------------------
    // Basic semver encoding and ordering
    // -------------------------------------------------------------------------

    @Test
    void encode_standard3Part_correct() {
        assertEquals(18_002_001L, VersionEncoder.encode("18.2.1"));
        assertEquals( 9_000_000L, VersionEncoder.encode("9.0.0"));
        assertEquals( 1_000_000L, VersionEncoder.encode("1.0.0"));
        assertEquals(         1L, VersionEncoder.encode("0.0.1"));
    }

    @Test
    void encode_ordering_largerMajorWins() {
        // 18.2.1 > 9.0.0 — semver string comparison is wrong, int comparison is right
        long v18 = VersionEncoder.encode("18.2.1");
        long v9  = VersionEncoder.encode("9.0.0");
        assertTrue(v18 > v9, "18.2.1 should encode greater than 9.0.0");
    }

    @Test
    void encode_ordering_minorAndPatch() {
        long v1_9_0  = VersionEncoder.encode("1.9.0");
        long v1_10_0 = VersionEncoder.encode("1.10.0");
        long v1_9_9  = VersionEncoder.encode("1.9.9");
        assertTrue(v1_10_0 > v1_9_0,  "1.10.0 > 1.9.0");
        assertTrue(v1_10_0 > v1_9_9,  "1.10.0 > 1.9.9");
        assertTrue(v1_9_9  > v1_9_0,  "1.9.9  > 1.9.0");
    }

    @Test
    void encode_zeroVersion() {
        assertEquals(0L, VersionEncoder.encode("0.0.0"));
    }

    @Test
    void encode_largeRealisticVersions() {
        // React 18.2.0
        assertEquals(18_002_000L, VersionEncoder.encode("18.2.0"));
        // Node 20.11.1
        assertEquals(20_011_001L, VersionEncoder.encode("20.11.1"));
    }

    // -------------------------------------------------------------------------
    // Pre-release and build-metadata stripping
    // -------------------------------------------------------------------------

    @Test
    void encode_preReleaseSuffix_stripped() {
        // "1.0.0-rc1" should encode as 1.0.0
        assertEquals(VersionEncoder.encode("1.0.0"), VersionEncoder.encode("1.0.0-rc1"));
    }

    @Test
    void encode_buildMetadata_stripped() {
        assertEquals(VersionEncoder.encode("1.0.0"), VersionEncoder.encode("1.0.0+build.42"));
    }

    @Test
    void encode_preReleaseAndBuildMetadata_stripped() {
        assertEquals(VersionEncoder.encode("2.0.0"), VersionEncoder.encode("2.0.0-beta.1+sha.abc"));
    }

    // -------------------------------------------------------------------------
    // Non-semver / calendar / abbreviated versions
    // -------------------------------------------------------------------------

    @Test
    void encode_singleInt_treatedAsMajor() {
        // "18" → 18.0.0
        assertEquals(18_000_000L, VersionEncoder.encode("18"));
    }

    @Test
    void encode_twoPartVersion_missingPatch() {
        // "2024.1" → major=2024, minor=1, patch=0
        assertEquals(2024_001_000L, VersionEncoder.encode("2024.1"));
    }

    @Test
    void encode_calendarVersionOrdering() {
        // 2025.1 > 2024.1
        long v2025 = VersionEncoder.encode("2025.1");
        long v2024 = VersionEncoder.encode("2024.1");
        assertTrue(v2025 > v2024);
    }

    // -------------------------------------------------------------------------
    // Null / blank → null
    // -------------------------------------------------------------------------

    @Test
    void encode_null_returnsNull() {
        assertNull(VersionEncoder.encode(null));
    }

    @Test
    void encode_blank_returnsNull() {
        assertNull(VersionEncoder.encode(""));
        assertNull(VersionEncoder.encode("   "));
    }

    // -------------------------------------------------------------------------
    // Error cases — clear IllegalArgumentException, no stack trace required
    // -------------------------------------------------------------------------

    @Test
    void encode_nonNumericComponent_throws() {
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
            () -> VersionEncoder.encode("abc"));
        assertTrue(ex.getMessage().contains("abc"), "Error message should mention the bad input");
    }

    @Test
    void encode_mixedAlphanumericComponent_throws() {
        assertThrows(IllegalArgumentException.class, () -> VersionEncoder.encode("1.2.3a"));
    }

    @Test
    void encode_tooManyParts_throws() {
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
            () -> VersionEncoder.encode("1.2.3.4"));
        assertTrue(ex.getMessage().contains("1.2.3.4"));
    }

    @Test
    void encode_emptyComponent_throws() {
        assertThrows(IllegalArgumentException.class, () -> VersionEncoder.encode("1..3"));
    }

    @Test
    void encode_negativeComponent_throws() {
        assertThrows(IllegalArgumentException.class, () -> VersionEncoder.encode("1.-1.0"));
    }

    // -------------------------------------------------------------------------
    // COMPONENT_CAP documented constant and enforcement
    // -------------------------------------------------------------------------

    @Test
    void componentCap_isDocumented() {
        assertEquals(999, VersionEncoder.COMPONENT_CAP);
    }

    @Test
    void encode_minorAtCap_succeeds() {
        // minor = 999 is exactly at cap — must not throw
        assertDoesNotThrow(() -> VersionEncoder.encode("1.999.0"));
        assertEquals(1_999_000L, VersionEncoder.encode("1.999.0"));
    }

    @Test
    void encode_patchAtCap_succeeds() {
        assertDoesNotThrow(() -> VersionEncoder.encode("1.0.999"));
        assertEquals(1_000_999L, VersionEncoder.encode("1.0.999"));
    }

    @Test
    void encode_minorOverCap_throws() {
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
            () -> VersionEncoder.encode("1.1000.0"));
        assertTrue(ex.getMessage().contains("1000"),
            "Error should mention the offending value; got: " + ex.getMessage());
        assertTrue(ex.getMessage().contains("COMPONENT_CAP") || ex.getMessage().contains("999"),
            "Error should mention the cap; got: " + ex.getMessage());
    }

    @Test
    void encode_patchOverCap_throws() {
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
            () -> VersionEncoder.encode("1.0.1000"));
        assertTrue(ex.getMessage().contains("1000"),
            "Error should mention the offending value; got: " + ex.getMessage());
    }

    @Test
    void encode_majorOverCap_noThrow() {
        // Major is unrestricted (calendar versions like 2024 must work)
        assertDoesNotThrow(() -> VersionEncoder.encode("2024.1.0"));
        assertEquals(2024_001_000L, VersionEncoder.encode("2024.1.0"));
    }
}
