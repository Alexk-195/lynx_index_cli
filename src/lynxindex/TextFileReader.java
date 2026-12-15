// @file_purpose Charset-robust file reader: UTF-8 with Latin-1 fallback for text source files
// @keywords UTF-8 Latin-1 ISO-8859-1 charset readBytes decode fallback hasWideBom FileChannel grepView grep view ticket 3021 3022
package lynxindex;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CoderResult;
import java.nio.CharBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Reads text files robustly (ticket 2950: {@link #readUtf8} gives every reader the same UTF-8 view). The charset is chosen by {@link #detect}: a BOM selects UTF-8/16/32,
 * otherwise strict UTF-8, otherwise ISO-8859-1. {@link TextProbe} uses the same function on the
 * head of a file, so the text check and the decode agree. Non-text files are excluded before
 * calling here ({@code CorpusFilter.filterFile}: signature, NUL, printable ratio).
 */
public final class TextFileReader {

    private TextFileReader() {}

    /** Charset decision: the charset, the BOM length to skip and whether malformed input is replaced (BOM-declared). */
    public record Detected(Charset charset, int bomLength, boolean lenient) {}

    private static final Charset UTF_32LE = Charset.forName("UTF-32LE");
    private static final Charset UTF_32BE = Charset.forName("UTF-32BE");

    /** True for UTF-16/32 charsets. */
    public static boolean isWideCharset(Charset cs) {
        return cs.equals(StandardCharsets.UTF_16LE) || cs.equals(StandardCharsets.UTF_16BE)
            || cs.equals(UTF_32LE) || cs.equals(UTF_32BE);
    }

    /** True when the first bytes of {@code head[0..len)} are a UTF-16 or UTF-32 BOM. */
    public static boolean hasWideBom(byte[] head, int len) {
        return isWideCharset(detect(head, Math.min(len, 4), true).charset());
    }

    /** True when the file starts with a UTF-16 or UTF-32 BOM (reads at most 4 bytes). */
    public static boolean hasWideBom(Path path) throws IOException {
        try (java.io.InputStream in = Files.newInputStream(path)) {
            byte[] head = in.readNBytes(4);
            return hasWideBom(head, head.length);
        }
    }

    /** True when the open file starts with a UTF-16 or UTF-32 BOM; a positional read, so the channel position is unchanged. */
    public static boolean hasWideBom(java.nio.channels.FileChannel ch) throws IOException {
        ByteBuffer bb = ByteBuffer.allocate(4);
        int n = 0;
        while (n < 4) {
            int r = ch.read(bb, n);
            if (r < 0) break;
            n += r;
        }
        return hasWideBom(bb.array(), n);
    }

    /**
     * Picks the charset of {@code bytes[0..len)}: BOM EF BB BF is UTF-8, FF FE 00 00 UTF-32LE,
     * 00 00 FE FF UTF-32BE, FF FE UTF-16LE, FE FF UTF-16BE; otherwise strict UTF-8 if the bytes
     * decode, else ISO-8859-1. {@code truncated} means the bytes are only the head of a longer
     * file, so an incomplete character at the end is not an error.
     */
    public static Detected detect(byte[] b, int len, boolean truncated) {
        if (len >= 3 && (b[0] & 0xFF) == 0xEF && (b[1] & 0xFF) == 0xBB && (b[2] & 0xFF) == 0xBF) {
            // The BOM stays in the text (U+FEFF) so chunk offsets still equal the raw byte offsets.
            return new Detected(StandardCharsets.UTF_8, 0, true);
        }
        if (len >= 4 && (b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xFE && b[2] == 0 && b[3] == 0) {
            return new Detected(UTF_32LE, 4, true);
        }
        if (len >= 4 && b[0] == 0 && b[1] == 0 && (b[2] & 0xFF) == 0xFE && (b[3] & 0xFF) == 0xFF) {
            return new Detected(UTF_32BE, 4, true);
        }
        if (len >= 2 && (b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xFE) {
            return new Detected(StandardCharsets.UTF_16LE, 2, true);
        }
        if (len >= 2 && (b[0] & 0xFF) == 0xFE && (b[1] & 0xFF) == 0xFF) {
            return new Detected(StandardCharsets.UTF_16BE, 2, true);
        }
        CharsetDecoder dec = StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT);
        CoderResult r = dec.decode(ByteBuffer.wrap(b, 0, len), CharBuffer.allocate(len + 8), !truncated);
        boolean utf8 = !r.isError();
        return new Detected(utf8 ? StandardCharsets.UTF_8 : StandardCharsets.ISO_8859_1, 0, false);
    }

    /**
     * Reads raw bytes from a file. Callers that need the decoded string should
     * call {@link #decode(byte[])} on the result.
     */
    public static byte[] readBytes(Path path) throws IOException {
        return Files.readAllBytes(path);
    }

    /**
     * Decodes bytes to a String using {@link #detect}: UTF-8 if valid, ISO-8859-1 otherwise, the
     * BOM's charset when there is one (a UTF-16/32 BOM is removed, a UTF-8 BOM is kept).
     */
    public static String decode(byte[] bytes) {
        Detected d = detect(bytes, bytes.length, false);
        if (d.charset().equals(StandardCharsets.UTF_8) && !d.lenient()) {
            try {
                return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes))
                    .toString();
            } catch (CharacterCodingException e) {
                return new String(bytes, StandardCharsets.ISO_8859_1);
            }
        }
        if (d.charset().equals(StandardCharsets.ISO_8859_1)) return new String(bytes, StandardCharsets.ISO_8859_1);
        return new String(bytes, d.bomLength(), bytes.length - d.bomLength(), d.charset());
    }

    /**
     * The canonical UTF-8 view of a file's raw bytes: the bytes themselves when they are valid UTF-8
     * without a BOM (the normal case, no copy), otherwise the UTF-8 encoding of {@link #decode}. Chunk
     * offsets are UTF-8 offsets of the decoded text, so every content reader that slices by byte offset
     * or parses the bytes must use this view. The change-detection CRC stays on the raw bytes.
     */
    public static byte[] toUtf8(byte[] raw) {
        Detected d = detect(raw, raw.length, false);
        if (d.charset().equals(StandardCharsets.UTF_8) && !d.lenient()) return raw;
        return decode(raw).getBytes(StandardCharsets.UTF_8);
    }

    /**
     * The bytes grep searches (ticket 3022): the UTF-8 view ({@link #toUtf8}) of a file with a UTF-16/32 BOM, otherwise the
     * raw bytes themselves (no copy, no re-encoding of Latin-1 or invalid UTF-8). {@code BufferSearch}, {@code GrepLineScanner}
     * and the grep index writer all take their bytes from this one function, so the scanner and the index cannot diverge.
     */
    public static byte[] grepView(byte[] raw) {
        return hasWideBom(raw, raw.length) ? toUtf8(raw) : raw;
    }

    /** Reads a file and returns {@link #toUtf8} of its bytes. */
    public static byte[] readUtf8(Path path) throws IOException {
        return toUtf8(Files.readAllBytes(path));
    }

    /** Reads a file as lines of its UTF-8 view; same line splitting as {@link Files#readAllLines(Path)} (LF, CR, CRLF). */
    public static java.util.List<String> readAllLinesUtf8(Path path) throws IOException {
        String text = new String(readUtf8(path), StandardCharsets.UTF_8);
        try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.StringReader(text))) {
            return r.lines().collect(java.util.stream.Collectors.toList());
        }
    }
}
