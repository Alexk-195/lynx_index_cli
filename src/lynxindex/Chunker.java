// @file_purpose Byte-based document chunker: splits text into overlapping chunks by UTF-8 byte size
// @keywords chunk Chunk overlapping UTF-8 targetBytes maxBytes overlapMinLines partial startByte endByte
package lynxindex;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

public class Chunker {

    public static final int DEFAULT_TARGET_BYTES  = 1024;
    public static final int DEFAULT_MAX_BYTES     = 2048;
    public static final int DEFAULT_OVERLAP_MIN_BYTES = 100;
    public static final int DEFAULT_OVERLAP_MIN_LINES = 1;

    private final int targetBytes;
    private final int maxBytes;
    private final int overlapMinBytes;
    private final int overlapMinLines;

    public record Chunk(
        int     startLine,   // 1-based, inclusive
        int     endLine,     // 1-based, inclusive
        long    startByte,   // byte offset in document, inclusive
        long    endByte,     // byte offset in document, exclusive
        String  text,
        boolean partial      // true when produced by a mid-line split
    ) {}

    public Chunker() {
        this(DEFAULT_TARGET_BYTES, DEFAULT_MAX_BYTES,
             DEFAULT_OVERLAP_MIN_BYTES, DEFAULT_OVERLAP_MIN_LINES);
    }

    public Chunker(int targetBytes, int maxBytes, int overlapMinBytes, int overlapMinLines) {
        this.targetBytes     = targetBytes;
        this.maxBytes        = maxBytes;
        this.overlapMinBytes = overlapMinBytes;
        this.overlapMinLines = overlapMinLines;
    }

    // -------------------------------------------------------------------------
    // Public API
    // -------------------------------------------------------------------------

    public List<Chunk> chunk(String document) {
        if (document == null || document.isEmpty()) return List.of();

        List<String> lines = splitLines(document);
        int n = lines.size();

        // Precompute UTF-8 byte sizes and document-relative start offsets per line.
        int[]  lineSizes      = new int[n];
        long[] lineStartBytes = new long[n];
        long   offset         = 0;
        for (int i = 0; i < n; i++) {
            lineStartBytes[i] = offset;
            lineSizes[i]      = utf8Len(lines.get(i));
            offset           += lineSizes[i];
        }
        long docEndByte = offset;

        List<Chunk> result      = new ArrayList<>();
        int         chunkStart  = 0;   // line index where next chunk begins

        while (chunkStart < n) {
            // --- Accumulation pass ---
            int accumulated = 0;
            int i           = chunkStart;

            while (i < n) {
                int sz = lineSizes[i];

                if (sz > maxBytes) {
                    break;  // oversized line: emit what we have first, handle it next
                }
                if (accumulated > 0 && accumulated + sz > maxBytes) {
                    break;  // adding this line would exceed MAX
                }

                accumulated += sz;
                i++;

                if (accumulated >= targetBytes) {
                    break;  // reached TARGET: emit
                }
            }

            if (accumulated == 0) {
                // chunkStart points to an oversized line (> MAX)
                List<Chunk> pieces = splitOversizedLine(
                    lines.get(chunkStart), chunkStart + 1, lineStartBytes[chunkStart]);
                result.addAll(pieces);
                chunkStart++;
                continue;
            }

            // Chunk covers lines [chunkStart .. i-1]
            int  chunkEnd = i - 1;
            long startB   = lineStartBytes[chunkStart];
            long endB     = (i < n) ? lineStartBytes[i] : docEndByte;

            result.add(new Chunk(
                chunkStart + 1, chunkEnd + 1,
                startB, endB,
                buildText(lines, chunkStart, chunkEnd),
                false));

            if (i >= n) break;  // end of document

            // --- Overlap: walk back from chunkEnd until >= overlapMinLines AND >= overlapMinBytes ---
            int overlapLn = 0, overlapBt = 0, overlapStart = chunkEnd;
            for (int j = chunkEnd; j >= chunkStart; j--) {
                overlapLn++;
                overlapBt   += lineSizes[j];
                overlapStart = j;
                if (overlapLn >= overlapMinLines && overlapBt >= overlapMinBytes) break;
            }

            // Always advance by at least one line to prevent infinite loop.
            chunkStart = Math.max(overlapStart, chunkStart + 1);
        }

        return result;
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private static List<String> splitLines(String text) {
        List<String> lines = new ArrayList<>();
        int start = 0;
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) == '\n') {
                lines.add(text.substring(start, i + 1));
                start = i + 1;
            }
        }
        if (start < text.length()) lines.add(text.substring(start));
        return lines;
    }

    private static String buildText(List<String> lines, int from, int to) {
        StringBuilder sb = new StringBuilder();
        for (int j = from; j <= to; j++) sb.append(lines.get(j));
        return sb.toString();
    }

    private static int utf8Len(String s) {
        return s.getBytes(StandardCharsets.UTF_8).length;
    }

    // Split a line whose UTF-8 byte length exceeds maxBytes into partial chunks.
    private List<Chunk> splitOversizedLine(String line, int lineNumber, long lineStartByte) {
        List<Chunk> pieces = new ArrayList<>();
        byte[]      bytes  = line.getBytes(StandardCharsets.UTF_8);
        int         pos    = 0;

        while (pos < bytes.length) {
            int remaining = bytes.length - pos;
            if (remaining <= maxBytes) {
                pieces.add(new Chunk(
                    lineNumber, lineNumber,
                    lineStartByte + pos, lineStartByte + pos + remaining,
                    new String(bytes, pos, remaining, StandardCharsets.UTF_8),
                    true));
                break;
            }

            int splitPt = findSplitPoint(bytes, pos, pos + maxBytes);
            int pieceLen = splitPt - pos;
            pieces.add(new Chunk(
                lineNumber, lineNumber,
                lineStartByte + pos, lineStartByte + splitPt,
                new String(bytes, pos, pieceLen, StandardCharsets.UTF_8),
                true));
            pos = splitPt;
        }

        return pieces;
    }

    // Returns the byte index at which to split, so the piece is bytes[start..result).
    // Searches backward from limit (exclusive) for the priority ladder.
    // Guarantees result > start so progress is always made.
    private int findSplitPoint(byte[] bytes, int start, int limit) {
        int maxPos = alignToCharBoundary(bytes, start, limit);

        // Priority 1: sentence/statement punctuation  . ; }
        for (int i = maxPos - 1; i > start; i--) {
            byte b = bytes[i];
            if (b == '.' || b == ';' || b == '}') return i + 1;
        }

        // Priority 2: comma
        for (int i = maxPos - 1; i > start; i--) {
            if (bytes[i] == ',') return i + 1;
        }

        // Priority 3: whitespace
        for (int i = maxPos - 1; i > start; i--) {
            byte b = bytes[i];
            if (b == ' ' || b == '\t') return i + 1;
        }

        // Priority 4: hard cut
        return maxPos > start ? maxPos : start + 1;
    }

    // Adjusts `limit` downward so it lands on a UTF-8 character boundary.
    // bytes[result] (the first byte of the next piece) will not be a continuation byte.
    private static int alignToCharBoundary(byte[] bytes, int start, int limit) {
        int pos = Math.min(limit, bytes.length);
        // A UTF-8 continuation byte: 10xxxxxx (0x80–0xBF).
        // Walk back while the byte at `pos` would begin the next piece mid-character.
        while (pos > start && pos < bytes.length && (bytes[pos] & 0xC0) == 0x80) pos--;
        return pos;
    }
}
