// @file_purpose Text/binary verdict for a file head (ticket 2930, rule R7): signature, NUL, printable ratio on decoded characters
// @keywords TextProbe probe verdict binary text signature PDF NUL printable ratio TEXT_PRINTABLE_MIN_RATIO BOM UTF-16 CorpusFilter
package lynxindex;

import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CoderResult;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;

/**
 * Decides whether the head of a file is text (ticket 2930, rule R7). Pure and static, shared by
 * {@code refresh} ({@link CorpusFilter}) and {@code index_file}.
 *
 * <ol>
 *   <li>Empty input is text.</li>
 *   <li>A known binary signature (PDF within the first 1024 bytes, others at offset 0) is binary.</li>
 *   <li>The sample is decoded like {@link TextFileReader#decode}: BOM selects the charset, else
 *       strict UTF-8, else ISO-8859-1. When the sample is a head of a longer file, an incomplete
 *       trailing character is ignored.</li>
 *   <li>A decoded U+0000 is binary. Otherwise text when printable/total is at least
 *       {@link #TEXT_PRINTABLE_MIN_RATIO}. Control characters other than TAB, LF, CR, FF and ESC,
 *       C1 controls, unassigned, private-use, surrogates and U+FFFD do not count as printable.</li>
 * </ol>
 */
public final class TextProbe {

    private TextProbe() {}

    /** Minimum share of printable characters in the sample (compared with {@code >=}). Not a config key. */
    public static final double TEXT_PRINTABLE_MIN_RATIO = 0.90;

    /** Bytes of the head in which {@code %PDF-} followed by a digit marks a PDF. */
    public static final int PDF_SIGNATURE_WINDOW = 1024;

    /**
     * Result of a probe. {@code charset} is null when the verdict came from a signature.
     * {@code reason} is null for a text verdict.
     */
    public record Verdict(boolean text, String reason, Charset charset, int total, int nonPrintable) {

        /** Printable share of the sample, 1.0 when it has no characters. */
        public double printableRatio() {
            return total == 0 ? 1.0 : (double) (total - nonPrintable) / total;
        }

        /** One-line description for messages, e.g. {@code not text (printable 76.2% < 90%)}. */
        public String describe() {
            return text ? "text" : "not text (" + reason + ")";
        }
    }

    private record Signature(String name, byte[] prefix) {}

    private static byte[] b(int... v) {
        byte[] r = new byte[v.length];
        for (int i = 0; i < v.length; i++) r[i] = (byte) v[i];
        return r;
    }

    private static byte[] a(String s) { return s.getBytes(StandardCharsets.ISO_8859_1); }

    private static final List<Signature> SIGNATURES = List.of(
        new Signature("PNG", b(0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n')),
        new Signature("GIF", a("GIF87a")),
        new Signature("GIF", a("GIF89a")),
        new Signature("JPEG", b(0xFF, 0xD8, 0xFF)),
        new Signature("ZIP", b('P', 'K', 3, 4)),
        new Signature("ZIP", b('P', 'K', 5, 6)),
        new Signature("gzip", b(0x1F, 0x8B)),
        new Signature("ELF", b(0x7F, 'E', 'L', 'F')),
        new Signature("Java class", b(0xCA, 0xFE, 0xBA, 0xBE)),
        new Signature("ar archive", a("!<arch>\n")),
        new Signature("SQLite", concat(a("SQLite format 3"), b(0))),
        new Signature("OLE", b(0xD0, 0xCF, 0x11, 0xE0, 0xA1, 0xB1, 0x1A, 0xE1)),
        new Signature("xz", b(0xFD, '7', 'z', 'X', 'Z', 0)),
        new Signature("7z", b('7', 'z', 0xBC, 0xAF, 0x27, 0x1C)),
        new Signature("zstd", b(0x28, 0xB5, 0x2F, 0xFD)),
        new Signature("WOFF", a("wOFF")),
        new Signature("WOFF2", a("wOF2")));

    private static byte[] concat(byte[] x, byte[] y) {
        byte[] r = new byte[x.length + y.length];
        System.arraycopy(x, 0, r, 0, x.length);
        System.arraycopy(y, 0, r, x.length, y.length);
        return r;
    }

    private static final byte[] PDF_MAGIC = a("%PDF-");

    /** Name of the binary format whose signature the sample carries, or null. */
    static String signatureOf(byte[] s, int len) {
        int window = Math.min(len, PDF_SIGNATURE_WINDOW);
        for (int i = 0; i + PDF_MAGIC.length <= window; i++) {
            // A digit after "%PDF-" (the version) keeps text that merely quotes the marker, such as tickets, indexable.
            int v = i + PDF_MAGIC.length;
            if (startsWith(s, i, len, PDF_MAGIC) && v < len && s[v] >= '0' && s[v] <= '9') return "PDF";
        }
        for (Signature sig : SIGNATURES) {
            if (startsWith(s, 0, len, sig.prefix())) return sig.name();
        }
        return null;
    }

    private static boolean startsWith(byte[] s, int off, int len, byte[] p) {
        if (off + p.length > len) return false;
        for (int i = 0; i < p.length; i++) if (s[off + i] != p[i]) return false;
        return true;
    }

    /**
     * Probes the first {@code len} bytes of {@code sample}.
     *
     * @param truncated true when the file is longer than the sample: an incomplete character at the
     *                  end of the sample is then ignored instead of being an error
     */
    public static Verdict probe(byte[] sample, int len, boolean truncated) {
        if (len <= 0) return new Verdict(true, null, StandardCharsets.UTF_8, 0, 0);
        String sig = signatureOf(sample, len);
        if (sig != null) return new Verdict(false, sig + " signature", null, 0, 0);

        TextFileReader.Detected det = TextFileReader.detect(sample, len, truncated);
        CharBuffer chars = decodeSample(sample, len, truncated, det);
        int total = 0;
        int bad = 0;
        for (int i = 0, n = chars.length(); i < n; ) {
            int cp = Character.codePointAt(chars, i);
            i += Character.charCount(cp);
            total++;
            if (cp == 0) return new Verdict(false, "NUL character", det.charset(), total, bad + 1);
            if (nonPrintable(cp)) bad++;
        }
        if (total == 0) return new Verdict(true, null, det.charset(), 0, 0);
        long printable = total - bad;
        long minPermille = Math.round(TEXT_PRINTABLE_MIN_RATIO * 1000);
        if (printable * 1000 >= minPermille * total) return new Verdict(true, null, det.charset(), total, bad);
        String reason = String.format(Locale.ROOT, "printable %.1f%% < %d%%",
            100.0 * printable / total, Math.round(TEXT_PRINTABLE_MIN_RATIO * 100));
        return new Verdict(false, reason, det.charset(), total, bad);
    }

    private static CharBuffer decodeSample(byte[] sample, int len, boolean truncated, TextFileReader.Detected det) {
        int off = det.bomLength();
        ByteBuffer in = ByteBuffer.wrap(sample, off, len - off);
        CharBuffer out = CharBuffer.allocate(len + 8);
        CharsetDecoder dec = det.charset().newDecoder();
        if (det.lenient()) {
            dec.onMalformedInput(CodingErrorAction.REPLACE).onUnmappableCharacter(CodingErrorAction.REPLACE);
        } else {
            dec.onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT);
        }
        CoderResult r = dec.decode(in, out, !truncated);
        if (!truncated && !r.isError() && !r.isOverflow()) dec.flush(out);
        out.flip();
        return out;
    }

    /** True for a code point that does not count as printable text. */
    static boolean nonPrintable(int cp) {
        if (cp == 0xFFFD) return true;
        switch (Character.getType(cp)) {
            case Character.CONTROL:
                return !(cp == '\t' || cp == '\n' || cp == '\f' || cp == '\r' || cp == 0x1B);
            case Character.UNASSIGNED:
            case Character.PRIVATE_USE:
            case Character.SURROGATE:
                return true;
            default:
                return false;
        }
    }
}
