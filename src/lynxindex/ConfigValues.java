// @file_purpose Shared parsing of string config values: case-insensitive True/False flags and the "None" (unset) marker.
// @keywords ConfigValues isTrue isFalse isNone isUnset boolean config flag case-insensitive true True TRUE mcp_http_enabled auto_refresh_enabled
package lynxindex;

/**
 * Helpers for the string-typed fields of {@link LynxIndexConfiguration}. All checks are
 * case-insensitive and ignore surrounding whitespace, so {@code true}, {@code True} and
 * {@code TRUE} mean the same everywhere.
 */
public final class ConfigValues {
    private ConfigValues() {}

    /** True when the value is "true" (any case); null, blank and anything else is false. Use for flags that default to off. */
    public static boolean isTrue(String v) {
        return v != null && "true".equalsIgnoreCase(v.trim());
    }

    /** True when the value is "false" (any case). Use as {@code !isFalse(v)} for flags that default to on. */
    public static boolean isFalse(String v) {
        return v != null && "false".equalsIgnoreCase(v.trim());
    }

    /** True when the value is the "None" marker (any case, trimmed). */
    public static boolean isNone(String v) {
        return v != null && "none".equalsIgnoreCase(v.trim());
    }

    /** True when the value is null, blank or "None": the setting is not configured. */
    public static boolean isUnset(String v) {
        return v == null || v.isBlank() || isNone(v);
    }
}
