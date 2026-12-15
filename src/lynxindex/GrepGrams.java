// @file_purpose Byte trigram helpers of the grep index (ticket 3022): per-thread distinct-gram extractor with window feeding, query grams, ASCII case variants, path order and varint codec.
// @keywords GrepGrams trigram 3-byte gram distinct seen bitset extractor window overlap query grams ASCII case variants UTF-8 byte order path compare delta varint grep index ticket 3022
package lynxindex;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.TreeSet;

/**
 * Gram arithmetic shared by the grep index writer and reader. A gram is the 24-bit value of three consecutive bytes
 * (first byte in the high bits). Nothing is folded, tokenized or skipped: every byte value counts.
 */
public final class GrepGrams {

    private GrepGrams() {}

    static final int GRAMS = 1 << 24;

    /** Number of bytes of overlap between two windows of a streamed file (a gram spans three bytes). */
    public static final int WINDOW_OVERLAP = 2;

    /**
     * Distinct grams of one buffer, or of one file fed window by window, through a 2^24-bit seen set. One instance per thread
     * (2 MB); {@link #finish} clears the seen set again, so the instance is reusable.
     */
    public static final class Extractor {
        private final long[] seen = new long[GRAMS / 64];
        private int[] out = new int[1 << 12];
        private int n;

        /** Adds the grams of {@code d[off, off+len)}; windows of one file must overlap by {@link #WINDOW_OVERLAP} bytes. */
        public void feed(byte[] d, int off, int len) {
            for (int i = off, end = off + len - 2; i < end; i++) {
                int g = ((d[i] & 0xff) << 16) | ((d[i + 1] & 0xff) << 8) | (d[i + 2] & 0xff);
                long bit = 1L << g;
                int w = g >>> 6;
                if ((seen[w] & bit) == 0) {
                    seen[w] |= bit;
                    if (n == out.length) out = Arrays.copyOf(out, out.length * 2);
                    out[n++] = g;
                }
            }
        }

        /** Returns the distinct grams fed since the last finish (unsorted) and resets the extractor. */
        public int[] finish() {
            int[] r = Arrays.copyOf(out, n);
            for (int k = 0; k < n; k++) seen[r[k] >>> 6] = 0;
            n = 0;
            if (out.length > (1 << 20)) out = new int[1 << 12];
            return r;
        }

        /** Distinct grams of a whole buffer. */
        public int[] grams(byte[] d) {
            feed(d, 0, d.length);
            return finish();
        }
    }

    /** Distinct grams of the literal, ascending. With {@code asciiIgnoreCase} the literal is folded to lower case first. */
    public static int[] queryGrams(byte[] lit, boolean asciiIgnoreCase) {
        TreeSet<Integer> s = new TreeSet<>();
        for (int i = 0; i + 2 < lit.length; i++) {
            s.add((fold(lit[i], asciiIgnoreCase) << 16) | (fold(lit[i + 1], asciiIgnoreCase) << 8) | fold(lit[i + 2], asciiIgnoreCase));
        }
        return s.stream().mapToInt(Integer::intValue).toArray();
    }

    private static int fold(byte b, boolean ic) {
        int v = b & 0xff;
        return ic && v >= 'A' && v <= 'Z' ? v + 32 : v;
    }

    /** All ASCII case variants of a gram (at most 8; the scanner folds ASCII only). Non-letters and bytes >= 0x80 are kept. */
    public static int[] variants(int g) {
        int[] bs = {(g >>> 16) & 0xff, (g >>> 8) & 0xff, g & 0xff};
        List<Integer> out = new ArrayList<>();
        out.add(0);
        for (int b : bs) {
            List<Integer> next = new ArrayList<>();
            for (int pre : out) {
                int lower = b >= 'A' && b <= 'Z' ? b + 32 : b;
                next.add((pre << 8) | lower);
                if (lower >= 'a' && lower <= 'z') next.add((pre << 8) | (lower - 32));
            }
            out = next;
        }
        return out.stream().mapToInt(Integer::intValue).toArray();
    }

    /** Orders paths by their UTF-8 bytes (SQLite BINARY collation), which differs from {@link String#compareTo} for supplementary characters. */
    public static int comparePaths(String a, String b) {
        return Arrays.compareUnsigned(a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8));
    }

    /** Appends {@code v} (>= 0) as a little-endian base-128 varint at {@code pos}; returns the new position. */
    static int putVarint(byte[] b, int pos, int v) {
        while ((v & ~0x7f) != 0) { b[pos++] = (byte) ((v & 0x7f) | 0x80); v >>>= 7; }
        b[pos++] = (byte) v;
        return pos;
    }
}
