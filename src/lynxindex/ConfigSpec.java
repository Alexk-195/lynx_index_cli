// @file_purpose Typed specification of one configuration key (int, long, bool, string, path, enum with optional range) with parsing, fallback to the default and validation.
// @keywords ConfigSpec Issue validate asLong asBool asString typed configuration config.def range min max enum fallback default bad value warning LynxIndexConfiguration ticket 3330
package lynxindex;

import java.util.ArrayList;
import java.util.List;

/**
 * One key of {@link LynxIndexConfiguration} with its type, default and optional range (ticket 3330). The table of all
 * keys is generated from {@code configs/config.def}; the stored values stay strings (the JSON file format is
 * unchanged), this class turns them into typed values. A value that does not fit its type or range is never an
 * error at the use site: {@code asLong}/{@code asBool}/{@code asString} answer the default instead, and
 * {@link #validate(String)} reports the problem (startup warning, {@code status} section "config").
 */
public final class ConfigSpec {

    /** The value types a config.def entry can declare. */
    public enum Kind { INT, LONG, BOOL, STRING, PATH, ENUM }

    /** One bad value: the key, what was found, what is wrong and what is used instead. */
    public record Issue(String key, String value, String problem, String fallback) {
        /** One line for logs and the text report. */
        public String describe() {
            return key + (value == null ? "" : " = '" + value + "'") + ": " + problem
                + (fallback == null ? "" : "; using '" + fallback + "'");
        }
    }

    public final String key;
    public final Kind kind;
    public final String defaultValue;
    public final String description;
    private final Long min;
    private final Long max;
    private final List<String> choices;

    private ConfigSpec(String key, Kind kind, String defaultValue, String description, Long min, Long max, List<String> choices) {
        this.key = key;
        this.kind = kind;
        this.defaultValue = defaultValue;
        this.description = description;
        this.min = min;
        this.max = max;
        this.choices = choices;
    }

    /**
     * Builds a spec from the type text of config.def: {@code int}, {@code int:MIN}, {@code int:MIN:MAX} (MIN or MAX may be
     * empty), the same for {@code long}, {@code bool}, {@code string}, {@code path} or {@code enum:a|b|c}.
     */
    public static ConfigSpec of(String key, String defaultValue, String description, String typeText) {
        String[] p = typeText.split(":", -1);
        Kind kind;
        switch (p[0]) {
            case "int" -> kind = Kind.INT;
            case "long" -> kind = Kind.LONG;
            case "bool" -> kind = Kind.BOOL;
            case "string" -> kind = Kind.STRING;
            case "path" -> kind = Kind.PATH;
            case "enum" -> kind = Kind.ENUM;
            default -> throw new IllegalArgumentException("config.def: key " + key + ": unknown type '" + typeText + "'");
        }
        Long min = null, max = null;
        List<String> choices = null;
        if (kind == Kind.INT || kind == Kind.LONG) {
            if (p.length > 1 && !p[1].isEmpty()) min = Long.valueOf(p[1]);
            if (p.length > 2 && !p[2].isEmpty()) max = Long.valueOf(p[2]);
        } else if (kind == Kind.ENUM) {
            if (p.length < 2 || p[1].isEmpty()) throw new IllegalArgumentException("config.def: key " + key + ": enum without choices");
            choices = List.of(p[1].split("\\|"));
        }
        ConfigSpec s = new ConfigSpec(key, kind, defaultValue, description, min, max, choices);
        if (s.validate(defaultValue) != null) {
            throw new IllegalArgumentException("config.def: key " + key + ": the default '" + defaultValue + "' is not valid for type " + typeText);
        }
        return s;
    }

    /** The problem text of {@code raw} for this key, or {@code null} when it is valid. */
    public Issue validate(String raw) {
        String problem = problemOf(raw);
        return problem == null ? null : new Issue(key, raw, problem, defaultValue);
    }

    private String problemOf(String raw) {
        if (raw == null) return "missing value";
        switch (kind) {
            case INT, LONG -> {
                long v;
                try {
                    v = Long.parseLong(raw.trim());
                } catch (NumberFormatException e) {
                    return "not a whole number";
                }
                if (kind == Kind.INT && (v > Integer.MAX_VALUE || v < Integer.MIN_VALUE)) return "number too large";
                if (min != null && v < min) return "below the minimum " + min;
                if (max != null && v > max) return "above the maximum " + max;
                return null;
            }
            case BOOL -> {
                return ConfigValues.isTrue(raw) || ConfigValues.isFalse(raw) ? null : "expected True or False";
            }
            case ENUM -> {
                return canonicalChoice(raw) != null ? null : "expected one of " + String.join(", ", choices);
            }
            case PATH -> {
                return raw.indexOf('\0') >= 0 ? "contains a NUL character" : null;
            }
            default -> {
                return null;
            }
        }
    }

    private String canonicalChoice(String raw) {
        String t = raw.trim();
        for (String c : choices) if (c.equalsIgnoreCase(t)) return c;
        return null;
    }

    /** The number of an INT/LONG key; the default when {@code raw} is bad or out of range. */
    public long asLong(String raw) {
        return problemOf(raw) == null ? Long.parseLong(raw.trim()) : Long.parseLong(defaultValue.trim());
    }

    /** The flag of a BOOL key; the default when {@code raw} is neither True nor False. */
    public boolean asBool(String raw) {
        if (problemOf(raw) != null) return ConfigValues.isTrue(defaultValue);
        return ConfigValues.isTrue(raw);
    }

    /** The text of a STRING, PATH or ENUM key (an enum in the spelling of config.def); the default for a bad value. */
    public String asString(String raw) {
        if (problemOf(raw) != null) return defaultValue;
        return kind == Kind.ENUM ? canonicalChoice(raw) : raw;
    }

    /** Collects the issues of {@code pairs} (key/value alternating) for the unknown-key list: not used for typed keys. */
    public static List<Issue> unknownKeyIssues(List<String> keys) {
        List<Issue> out = new ArrayList<>();
        for (String k : keys) out.add(new Issue(k, null, "unknown key, ignored", null));
        return out;
    }
}
