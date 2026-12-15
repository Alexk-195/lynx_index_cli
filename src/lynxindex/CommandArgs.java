// @file_purpose Utility for parsing common CLI flags shared across search commands
// @keywords extractTypeFlag extractFlag extractBooleanFlag FlagResult TypeFlagResult stripQuotes findFlag
package lynxindex;

/**
 * Shared argument-parsing helpers used by search commands.
 */
public final class CommandArgs {

    private CommandArgs() {}

    /**
     * Extracts a {@code --type <value>} flag from the given input string.
     *
     * <p>The sentinel value {@code "all"} (case-insensitive) disables type filtering;
     * in that case {@link TypeFlagResult#type} is {@code null}. Any other non-blank
     * value is returned verbatim. If no {@code --type} flag is present, {@code defaultType}
     * is used (pass {@code "file"} to enable the standard default).
     *
     * @param input       the raw argument string, potentially containing {@code --type <value>}
     * @param defaultType the type to use when no flag is present; {@code null} means "all types"
     * @return a {@link TypeFlagResult} with the resolved type and the cleaned input
     */
    public static TypeFlagResult extractTypeFlag(String input, String defaultType) {
        int typeIdx = input.indexOf("--type");
        if (typeIdx == -1) {
            String resolvedDefault = ("all".equalsIgnoreCase(defaultType)) ? null : defaultType;
            return new TypeFlagResult(resolvedDefault, input);
        }

        String after = input.substring(typeIdx + 6).trim();
        String[] parts = after.split("\\s+", 2);
        if (parts[0].isEmpty()) {
            // Malformed: --type with no value — return sentinel so caller can report error
            return new TypeFlagResult(TypeFlagResult.MISSING_VALUE, input);
        }

        String typeValue = parts[0];
        String cleaned = input.substring(0, typeIdx).trim();
        if (parts.length > 1) cleaned = (cleaned + " " + parts[1]).trim();

        String resolved = "all".equalsIgnoreCase(typeValue) ? null : typeValue;
        return new TypeFlagResult(resolved, cleaned);
    }

    /**
     * Extracts a single {@code --<flagName> <value>} occurrence from {@code input}.
     *
     * <p>Used by code-generated command stubs (see {@code commands/commands.jtl})
     * to avoid open-coding the same tokenizer in every generated class.
     *
     * @param input    the raw argument string
     * @param flagName the flag name WITHOUT the leading {@code --}
     * @return a {@link FlagResult} describing presence, value, and the input
     *         with the flag+value removed
     */
    public static FlagResult extractFlag(String input, String flagName) {
        String flag = "--" + flagName;
        int idx = findFlag(input, flag);
        if (idx == -1 && flagName.indexOf('_') >= 0) {
            flag = "--" + flagName.replace('_', '-');
            idx = findFlag(input, flag);
        }
        if (idx == -1) return new FlagResult(null, false, input);
        String after = input.substring(idx + flag.length()).trim();
        if (after.isEmpty()) {
            String cleanedNoValue = input.substring(0, idx).trim();
            return new FlagResult(null, true, cleanedNoValue);
        }

        String value;
        String rest;
        if (after.startsWith("\"")) {
            int closing = after.indexOf('"', 1);
            if (closing == -1) {
                value = after.substring(1);
                rest = "";
            } else {
                value = after.substring(1, closing);
                rest = after.substring(closing + 1).trim();
            }
        } else {
            String[] parts = after.split("\\s+", 2);
            if (parts[0].isEmpty()) return new FlagResult(null, true, input);
            value = parts[0];
            rest = parts.length > 1 ? parts[1] : "";
        }

        String cleaned = (input.substring(0, idx).trim()
                          + (rest.isEmpty() ? "" : " " + rest)).trim();
        return new FlagResult(value, true, cleaned);
    }

    /**
     * Extracts a boolean flag from the input string.
     * Consumes an explicit {@code true} or {@code false} value if present,
     * but unlike {@link #extractFlag} it does NOT consume arbitrary tokens as values —
     * so {@code --literal --context 0} correctly removes only {@code --literal}.
     */
    public static FlagResult extractBooleanFlag(String input, String flagName) {
        String flag = "--" + flagName;
        int idx = findFlag(input, flag);
        if (idx == -1 && flagName.indexOf('_') >= 0) {
            flag = "--" + flagName.replace('_', '-');
            idx = findFlag(input, flag);
        }
        if (idx == -1) return new FlagResult(null, false, input);
        String before = input.substring(0, idx).trim();
        String after  = input.substring(idx + flag.length()).trim();
        // Consume an explicit true/false value if present
        String explicitValue = null;
        String afterValue = after;
        if (!after.isEmpty()) {
            String[] parts = after.split("\\s+", 2);
            String tok = parts[0];
            if (tok.equalsIgnoreCase("true") || tok.equalsIgnoreCase("false")) {
                explicitValue = tok;
                afterValue = parts.length > 1 ? parts[1] : "";
            }
        }
        String cleaned = (before.isEmpty() ? afterValue : afterValue.isEmpty() ? before : before + " " + afterValue).trim();
        return new FlagResult(explicitValue, true, cleaned);
    }

    /**
     * Finds {@code flag} in {@code input} as a whole token: the character at the
     * end of the match must be whitespace or end-of-string, so {@code --lines}
     * does not match inside {@code --line-numbers}.
     */
    private static int findFlag(String input, String flag) {
        int from = 0;
        while (true) {
            int idx = input.indexOf(flag, from);
            if (idx == -1) return -1;
            int end = idx + flag.length();
            if (end == input.length() || Character.isWhitespace(input.charAt(end))) return idx;
            from = end;
        }
    }

    /**
     * Removes one matched pair of surrounding double quotes, if present.
     * Returns {@code null} when {@code t} is {@code null}.
     */
    public static String stripQuotes(String t) {
        if (t == null) return null;
        t = t.trim();
        if (t.length() >= 2 && t.charAt(0) == '"' && t.charAt(t.length() - 1) == '"')
            return t.substring(1, t.length() - 1);
        return t;
    }

    /** Result of {@link #extractFlag(String, String)}. */
    public static final class FlagResult {
        /** Parsed value token, or {@code null} when the flag was absent or had no value. */
        public final String value;
        /** True iff the flag was found in the input (regardless of whether a value followed). */
        public final boolean present;
        /** The input with the flag and its value removed. Equals the original input when {@code present} is false. */
        public final String remaining;

        FlagResult(String value, boolean present, String remaining) {
            this.value = value;
            this.present = present;
            this.remaining = remaining;
        }

        /** True when the flag appeared but no value followed it. */
        public boolean missingValue() {
            return present && value == null;
        }
    }

    public static final class TypeFlagResult {
        /** Sentinel returned when {@code --type} is present but has no value. */
        public static final String MISSING_VALUE = "\u0000MISSING";

        /** The resolved type, or {@code null} to disable type filtering ("all"). */
        public final String type;
        /** The input with the {@code --type <value>} tokens removed. */
        public final String input;

        TypeFlagResult(String type, String input) {
            this.type = type;
            this.input = input;
        }

        public boolean isMissingValue() {
            return MISSING_VALUE.equals(type);
        }
    }
}
