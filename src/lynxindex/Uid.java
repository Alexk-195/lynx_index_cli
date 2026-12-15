// @file_purpose UID: readable, typo-detecting ids for files (F-...) and chunks (C-...) on top of CrockfordBase32Luhn32
// @keywords Uid UID F- C- prefix format parse InvalidUidException plain number lookalike check character probable typo shortest big-endian
package lynxindex;

import java.math.BigInteger;
import java.util.Arrays;

/**
 * Ticket 2880: a UID is {@code <prefix>-<payload><check>}, e.g. {@code F-1A2B3}. The payload is the numeric id
 * as shortest big-endian unsigned bytes, encoded by {@link CrockfordBase32Luhn32#encodeWithCheck} (Crockford
 * Base32 plus one Luhn mod 32 check character). Files and folders (table {@code nodes}) use {@code F}, chunks
 * {@code C}. Output is upper case; {@link #parse} accepts lower case, the Crockford lookalikes (I, L, O), '-'
 * and blanks inside the payload and the prefix in any case. Ids are never reused (AUTOINCREMENT, 2881), so a
 * valid UID can only resolve to the row it was printed for or to nothing.
 */
public final class Uid {

    /** The id kinds that have a UID; {@code E-} (elements) is not part of ticket 2880. */
    public enum Kind {
        FILE('F', "file"), CHUNK('C', "chunk");

        public final char prefix;
        public final String label;

        Kind(char prefix, String label) { this.prefix = prefix; this.label = label; }
    }

    /** A decoded UID: its kind, the numeric id and whether the text was a plain number (no prefix). */
    public record Parsed(Kind kind, long id, boolean plain) {}

    /** The text is not a valid UID (probable typo); the message names the reason and the expected shape. */
    public static final class InvalidUidException extends IllegalArgumentException {
        public InvalidUidException(String text, String reason) {
            super("invalid UID (probable typo): '" + text + "' - " + reason + ". Expected shape: F-<id> for a file"
                + " or C-<id> for a chunk, e.g. " + format(Kind.FILE, 1234) + " (a plain number is also accepted).");
        }
    }

    private Uid() {}

    /** Formats {@code id} (not negative) as an upper case UID of the given kind. */
    public static String format(Kind kind, long id) {
        if (id < 0) throw new IllegalArgumentException("id must not be negative: " + id);
        return kind.prefix + "-" + CrockfordBase32Luhn32.encodeWithCheck(bytesOf(id));
    }

    /**
     * Parses a UID or a plain number. A plain number (digits only) is read as the {@code expected} kind;
     * otherwise the prefix decides the kind, whatever {@code expected} is (the caller resolves a wrong kind).
     *
     * @throws InvalidUidException wrong check character, invalid character, empty payload, too large, unknown prefix
     */
    public static Parsed parse(Kind expected, String text) {
        String t = text == null ? "" : text.trim();
        if (t.isEmpty()) throw new InvalidUidException("", "empty value");
        if (t.chars().allMatch(c -> c >= '0' && c <= '9')) {
            try {
                return new Parsed(expected, Long.parseLong(t), true);
            } catch (NumberFormatException e) {
                throw new InvalidUidException(t, "number too large");
            }
        }
        int dash = t.indexOf('-');
        String prefix = dash < 0 ? t : t.substring(0, dash).trim();
        Kind kind = null;
        for (Kind k : Kind.values()) {
            if (prefix.length() == 1 && Character.toUpperCase(prefix.charAt(0)) == k.prefix) kind = k;
        }
        if (kind == null) {
            throw new InvalidUidException(t, dash < 0 ? "no prefix F- or C-" : "unknown prefix '" + prefix + "-'");
        }
        String payload = t.substring(dash + 1);
        if (payload.replace("-", "").replace(" ", "").isEmpty()) throw new InvalidUidException(t, "empty payload");
        byte[] bytes;
        try {
            bytes = CrockfordBase32Luhn32.decodeAndVerify(payload);
        } catch (IllegalArgumentException e) {
            String m = e.getMessage() == null ? "" : e.getMessage();
            throw new InvalidUidException(t, m.startsWith("Luhn") ? "wrong check character"
                : m.startsWith("Invalid character") ? "invalid character (" + m.substring(m.indexOf(':') + 2) + ")"
                : "empty payload");
        }
        BigInteger value = new BigInteger(1, bytes);
        if (value.bitLength() > 63) throw new InvalidUidException(t, "number too large");
        return new Parsed(kind, value.longValueExact(), false);
    }

    /**
     * Ticket 3013: like {@link #parse} but the prefix is required. A digits-only value is rejected with a message
     * that names both UID forms of that number (no database lookup); too-large numbers and every other error are
     * those of {@link #parse}.
     */
    public static Parsed parseAny(String text) {
        String t = text == null ? "" : text.trim();
        if (!t.isEmpty() && t.chars().allMatch(c -> c >= '0' && c <= '9')) {
            try {
                long n = Long.parseLong(t);
                throw new IllegalArgumentException("'" + t + "' is a plain number: give a UID with its prefix, "
                    + format(Kind.FILE, n) + " for file " + n + " or " + format(Kind.CHUNK, n) + " for chunk " + n + ".");
            } catch (NumberFormatException e) {
                throw new InvalidUidException(t, "number too large");
            }
        }
        return parse(Kind.FILE, t);
    }

    /** Shortest big-endian unsigned bytes of a non-negative id (0 is one zero byte). */
    static byte[] bytesOf(long id) {
        byte[] raw = BigInteger.valueOf(id).toByteArray();
        if (raw.length > 1 && raw[0] == 0) return Arrays.copyOfRange(raw, 1, raw.length);
        return raw;
    }

}
