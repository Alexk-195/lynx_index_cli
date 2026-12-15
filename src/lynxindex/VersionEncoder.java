// @file_purpose Pure semver→comparable-integer encoder for the version_num field (DESIGN.md §6). Static, no I/O.
// @keywords semver version_num sortable COMPONENT_CAP prerelease build-metadata encode
package lynxindex;

/**
 * Encodes version strings to comparable sortable integers for Meilisearch numeric
 * filtering and sorting (DESIGN.md §6).
 *
 * <p>Formula: {@code major * 1_000_000 + minor * 1_000 + patch}
 * <br>Examples: 18.2.1 → 18_002_001, 9.0.0 → 9_000_000 (so 18.2.1 &gt; 9.0.0 ✓).
 *
 * <p><b>Component cap:</b> The {@code * 1_000} multipliers assume minor and patch are
 * each &lt; 1000. Projects using components ≥ 1000 would produce overlapping encodings.
 * Widen the multipliers (e.g. {@code major * 1_000_000_000L + minor * 1_000_000L + patch})
 * for those corpora.
 *
 * <p><b>Pre-release / build metadata:</b> stripped to the release triple before encoding.
 * "1.0.0-rc1" and "1.0.0+build.42" both encode as 1.0.0. An optional caller-visible
 * boolean can be kept in a separate {@code prerelease} field; this class does not store it.
 *
 * <p><b>Non-semver / calendar versions:</b> normalized into the same integer space.
 * "2024.1" → major=2024, minor=1, patch=0. Single-integer versions ("18") → 18.0.0.
 */
public final class VersionEncoder {

    /** Maximum value for any single minor or patch component (inclusive). */
    public static final int COMPONENT_CAP = 999;

    private VersionEncoder() {}

    /**
     * Encodes a version string to a comparable long.
     *
     * @param version version string, or null/blank
     * @return encoded integer, or null if version is null or blank
     * @throws IllegalArgumentException with a human-readable message if the string
     *         cannot be parsed (non-numeric components, too many parts, negative values)
     */
    public static Long encode(String version) {
        if (version == null || version.isBlank()) return null;

        String v = version.trim();

        // Strip build metadata first ("1.0.0+build.1" → "1.0.0")
        int plusIdx = v.indexOf('+');
        if (plusIdx >= 0) v = v.substring(0, plusIdx).trim();

        // Strip pre-release label ("1.0.0-rc1" → "1.0.0")
        int dashIdx = v.indexOf('-');
        if (dashIdx >= 0) v = v.substring(0, dashIdx).trim();

        if (v.isEmpty()) {
            throw new IllegalArgumentException(
                "Cannot parse version '" + version + "': only pre-release/build metadata, no numeric parts");
        }

        String[] parts = v.split("\\.", -1);
        if (parts.length > 3) {
            throw new IllegalArgumentException(
                "Cannot parse version '" + version + "': expected 1–3 dot-separated numeric components, got "
                + parts.length + " ('" + v + "')");
        }

        long[] nums = new long[3]; // zero-filled; missing minor/patch default to 0
        for (int i = 0; i < parts.length; i++) {
            String part = parts[i].trim();
            if (part.isEmpty()) {
                throw new IllegalArgumentException(
                    "Cannot parse version '" + version + "': component " + (i + 1) + " is empty");
            }
            try {
                nums[i] = Long.parseLong(part);
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException(
                    "Cannot parse version '" + version + "': component " + (i + 1)
                    + " is not a number: '" + part + "'");
            }
            if (nums[i] < 0) {
                throw new IllegalArgumentException(
                    "Cannot parse version '" + version + "': component " + (i + 1) + " is negative");
            }
            // Enforce COMPONENT_CAP for minor and patch only (i > 0); major can be arbitrarily large.
            if (i > 0 && nums[i] > COMPONENT_CAP) {
                throw new IllegalArgumentException(
                    "Cannot encode version '" + version + "': component " + (i + 1)
                    + " (" + nums[i] + ") exceeds COMPONENT_CAP (" + COMPONENT_CAP + ")."
                    + " Widen the multipliers or use a major-only version.");
            }
        }

        return nums[0] * 1_000_000L + nums[1] * 1_000L + nums[2];
    }
}
