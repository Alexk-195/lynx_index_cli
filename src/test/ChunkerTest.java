// @file_purpose Unit tests for Chunker: verifies byte-based chunking, overlap, MAX ceiling, oversized-line ladder, UTF-8 counting
// @keywords Chunker chunk overlap TARGET MAX byte partial oversized-line punctuation DEFAULT_TARGET_BYTES
import lynxindex.Chunker;
import lynxindex.Chunker.Chunk;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

public class ChunkerTest {

    // Convenience: chunker with small thresholds so tests don't need huge strings.
    // target=20, max=40, overlapMinBytes=10, overlapMinLines=1
    private static Chunker small() {
        return new Chunker(20, 40, 10, 1);
    }

    // Build a string of n ASCII chars (each exactly 1 byte).
    private static String repeat(char c, int n) {
        return String.valueOf(c).repeat(n);
    }

    // -------------------------------------------------------------------------
    // 1. Empty / whitespace-only input
    // -------------------------------------------------------------------------

    @Test
    void emptyInput_returnsEmpty() {
        assertTrue(new Chunker().chunk("").isEmpty());
        assertTrue(new Chunker().chunk(null).isEmpty());
    }

    @Test
    void whitespaceOnlyInput_returnsSingleChunk() {
        // "   \n   \n" is well under TARGET with default settings; all in one chunk.
        Chunker c = new Chunker();
        List<Chunk> chunks = c.chunk("   \n   \n");
        assertEquals(1, chunks.size());
        assertFalse(chunks.get(0).partial());
        assertEquals(1, chunks.get(0).startLine());
        assertEquals(2, chunks.get(0).endLine());
    }

    // -------------------------------------------------------------------------
    // 2. Small document → single chunk
    // -------------------------------------------------------------------------

    @Test
    void smallDoc_singleChunk() {
        // 3 lines, total < 20 bytes → 1 chunk
        String doc = "abc\ndef\nghi\n";
        List<Chunk> chunks = small().chunk(doc);
        assertEquals(1, chunks.size());
        Chunk ch = chunks.get(0);
        assertEquals(1, ch.startLine());
        assertEquals(3, ch.endLine());
        assertEquals(0L, ch.startByte());
        assertEquals(doc.length(), ch.endByte());
        assertEquals(doc, ch.text());
        assertFalse(ch.partial());
    }

    // -------------------------------------------------------------------------
    // 3. Document exactly at TARGET → single chunk
    // -------------------------------------------------------------------------

    @Test
    void exactlyAtTarget_singleChunk() {
        // target=20: one line of exactly 20 bytes → single chunk
        String line = repeat('x', 20) + "\n";   // 21 bytes (with \n) — triggers emit after adding
        // Actually the accumulation includes the \n so 21 bytes >= 20 → emit after line 1.
        // The doc has only 1 line so result is 1 chunk.
        List<Chunk> chunks = small().chunk(line);
        assertEquals(1, chunks.size());
        assertFalse(chunks.get(0).partial());
    }

    // -------------------------------------------------------------------------
    // 4. Multi-chunk with overlap
    // -------------------------------------------------------------------------

    @Test
    void multiChunk_overlapLinesSharedBetweenChunks() {
        // target=20, max=40, overlapMinBytes=10, overlapMinLines=1
        // Line A: 15 bytes "aaaaaaaaaaaaaaa\n"
        // Line B: 15 bytes "bbbbbbbbbbbbbbb\n"  → after A+B = 30 >= 20 → emit chunk1 [A,B]
        // Overlap: walk back from B: 1 line / 15 bytes → both thresholds met → overlapStart=B
        // Chunk2 starts at B.
        // Line C: 15 bytes "ccccccccccccccc\n"  → B+C = 30 >= 20 → emit chunk2 [B,C]
        String lineA = repeat('a', 15) + "\n";
        String lineB = repeat('b', 15) + "\n";
        String lineC = repeat('c', 15) + "\n";
        String doc = lineA + lineB + lineC;

        List<Chunk> chunks = small().chunk(doc);

        // Must have at least 2 chunks
        assertTrue(chunks.size() >= 2, "expected multiple chunks, got " + chunks.size());

        // Line B (line index 2) must appear in both chunk 1 and chunk 2
        Chunk c1 = chunks.get(0);
        Chunk c2 = chunks.get(1);
        assertEquals(2, c1.endLine(),   "chunk1 should end at line 2 (B)");
        assertEquals(2, c2.startLine(), "chunk2 should start at line 2 (B) due to overlap");
        assertTrue(c1.text().contains(lineB));
        assertTrue(c2.text().contains(lineB));
    }

    // -------------------------------------------------------------------------
    // 5. MAX ceiling: chunk stops before exceeding MAX even if TARGET not reached
    // -------------------------------------------------------------------------

    @Test
    void maxCeiling_chunkStopsBeforeExceedingMax() {
        // target=20, max=40
        // Lines of 15 bytes each. After 2 lines = 30 bytes → emits (>= target).
        // Now use target=30, max=40 with lines of 15 bytes: 2 lines = 30 >= target=30 → emit.
        // Use target=35, max=40: 2 lines = 30 < 35, 3 lines = 45 > 40 → emit at 2 lines.
        Chunker c = new Chunker(35, 40, 10, 1);
        String line = repeat('x', 15) + "\n";   // 16 bytes
        // 2 lines = 32 bytes < 35, 3 lines = 48 > 40 (MAX) → emit after 2 lines
        String doc = line + line + line + line;
        List<Chunk> chunks = c.chunk(doc);

        for (Chunk ch : chunks) {
            long size = ch.endByte() - ch.startByte();
            assertTrue(size <= 40, "chunk size " + size + " exceeds MAX=40");
        }
    }

    // -------------------------------------------------------------------------
    // 6. Byte offsets are correct
    // -------------------------------------------------------------------------

    @Test
    void byteOffsets_matchDocumentContent() {
        String lineA = "hello\n";      // 6 bytes
        String lineB = "world\n";      // 6 bytes
        String lineC = "foo\n";        // 4 bytes
        String doc = lineA + lineB + lineC;
        // total = 16 bytes, under target=20 → 1 chunk
        List<Chunk> chunks = small().chunk(doc);
        assertEquals(1, chunks.size());
        Chunk ch = chunks.get(0);
        assertEquals(0L, ch.startByte());
        assertEquals(doc.getBytes(StandardCharsets.UTF_8).length, ch.endByte());
    }

    @Test
    void byteOffsets_secondChunkStartsWhereFirstOverlapBegins() {
        // Verifiable via startByte of second chunk matching document position.
        String lineA = repeat('a', 15) + "\n";   // 16 bytes
        String lineB = repeat('b', 15) + "\n";   // 16 bytes
        String lineC = repeat('c', 15) + "\n";   // 16 bytes
        String doc   = lineA + lineB + lineC;
        List<Chunk> chunks = small().chunk(doc);
        assertTrue(chunks.size() >= 2);

        Chunk c2 = chunks.get(1);
        // startByte must equal the actual offset in the document
        String docSlice = doc.substring(0, (int) c2.startByte());
        // count newlines to verify line number
        long newlines = docSlice.chars().filter(ch -> ch == '\n').count();
        assertEquals(c2.startLine() - 1, newlines);
    }

    // -------------------------------------------------------------------------
    // 7. Oversized line — split on . ; }
    // -------------------------------------------------------------------------

    @Test
    void oversizedLine_splitsAtLatestDotSemicolonBrace() {
        // max=40; build a 50-byte line ending in "foo.bar;baz}qux"
        // The latest of . ; } within the first 40 bytes should be the split point.
        // Layout: 30 x-chars then "}rest" ... we'll place } at byte 30 (0-indexed).
        // Line: "xxxxxxxxxxxxxxxxxxxxxxxxxxxxxx}xxxxxxxxxxxxxxxxxx\n"
        //        |---------30 x's------------|}-18 x's-|\n|
        // total = 30 + 1 + 18 + 1 = 50 bytes.  The } is at position 30.
        // Split after } (i.e., at byte 31) → first piece = bytes[0..31) = 31 bytes.
        String line = repeat('x', 30) + "}" + repeat('x', 18) + "\n";
        assertEquals(50, line.getBytes(StandardCharsets.UTF_8).length);

        List<Chunk> chunks = small().chunk(line);
        // Must produce at least 2 partial chunks
        assertTrue(chunks.size() >= 2);
        assertTrue(chunks.get(0).partial());
        assertTrue(chunks.get(1).partial());
        // First piece ends right after the }
        String firstText = chunks.get(0).text();
        assertTrue(firstText.endsWith("}"), "expected first piece to end with '}'");
    }

    // -------------------------------------------------------------------------
    // 8. Oversized line — falls back to comma
    // -------------------------------------------------------------------------

    @Test
    void oversizedLine_splitsAtCommaWhenNoDotSemicolon() {
        // 50-byte line with only a comma as punctuation, at byte 25.
        // "xxxxxxxxxxxxxxxxxxxxxxxxx,xxxxxxxxxxxxxxxxxxxxxxxx\n"
        String line = repeat('x', 25) + "," + repeat('x', 23) + "\n";
        assertEquals(50, line.getBytes(StandardCharsets.UTF_8).length);

        List<Chunk> chunks = small().chunk(line);
        assertTrue(chunks.size() >= 2);
        assertTrue(chunks.get(0).partial());
        assertTrue(chunks.get(0).text().endsWith(","));
    }

    // -------------------------------------------------------------------------
    // 9. Oversized line — falls back to whitespace
    // -------------------------------------------------------------------------

    @Test
    void oversizedLine_splitsAtWhitespaceWhenNoPunctuation() {
        // 50-byte line with only a space as separator, at byte 20.
        String line = repeat('x', 20) + " " + repeat('x', 28) + "\n";
        assertEquals(50, line.getBytes(StandardCharsets.UTF_8).length);

        List<Chunk> chunks = small().chunk(line);
        assertTrue(chunks.size() >= 2);
        assertTrue(chunks.get(0).partial());
        assertTrue(chunks.get(0).text().endsWith(" "));
    }

    // -------------------------------------------------------------------------
    // 10. Oversized line — hard cut when no separator
    // -------------------------------------------------------------------------

    @Test
    void oversizedLine_hardCutWhenNoSeparator() {
        // 50-byte line of pure x's, no separators.
        String line = repeat('x', 49) + "\n";
        assertEquals(50, line.getBytes(StandardCharsets.UTF_8).length);

        List<Chunk> chunks = small().chunk(line);
        assertTrue(chunks.size() >= 2, "should split into multiple pieces");
        for (Chunk ch : chunks) {
            assertTrue(ch.partial());
            long size = ch.endByte() - ch.startByte();
            assertTrue(size <= 40, "hard-cut piece size " + size + " exceeds MAX=40");
        }
    }

    // -------------------------------------------------------------------------
    // 11. UTF-8 byte counting (not char count)
    // -------------------------------------------------------------------------

    @Test
    void utf8ByteCounting_triggersOnBytesNotChars() {
        // Each '€' is 3 UTF-8 bytes but 1 Java char.
        // 7 euros + '\n' = 22 bytes but only 8 chars.
        // With target=20: 22 bytes >= 20 → emits after the first line.
        String euroLine = "€€€€€€€\n";   // 7*3 + 1 = 22 bytes
        assertEquals(22, euroLine.getBytes(StandardCharsets.UTF_8).length);

        List<Chunk> chunks = small().chunk(euroLine + "extra\n");
        // First chunk should end after the euro line (it alone satisfies target)
        assertEquals(1, chunks.get(0).endLine());
    }

    // -------------------------------------------------------------------------
    // 12. Chunk line numbers are 1-based and contiguous (with overlap)
    // -------------------------------------------------------------------------

    @Test
    void lineNumbers_oneBased_andChunksSpanWholeDocument() {
        String line = repeat('a', 15) + "\n";  // 16 bytes
        int numLines = 6;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < numLines; i++) sb.append(line);
        String doc = sb.toString();

        List<Chunk> chunks = small().chunk(doc);

        // First chunk starts at line 1
        assertEquals(1, chunks.get(0).startLine());
        // Last chunk ends at the last line
        assertEquals(numLines, chunks.get(chunks.size() - 1).endLine());

        // No chunk should have startLine > endLine
        for (Chunk ch : chunks) {
            assertTrue(ch.startLine() <= ch.endLine());
        }

        // Byte offsets: first chunk starts at 0, last chunk ends at doc byte length
        assertEquals(0L, chunks.get(0).startByte());
        assertEquals(doc.getBytes(StandardCharsets.UTF_8).length,
                     chunks.get(chunks.size() - 1).endByte());
    }

    // -------------------------------------------------------------------------
    // 13. Default constants
    // -------------------------------------------------------------------------

    @Test
    void defaultConstants_matchLockedValues() {
        assertEquals(1024, Chunker.DEFAULT_TARGET_BYTES);
        assertEquals(2048, Chunker.DEFAULT_MAX_BYTES);
        assertEquals(100,  Chunker.DEFAULT_OVERLAP_MIN_BYTES);
        assertEquals(1,    Chunker.DEFAULT_OVERLAP_MIN_LINES);
    }

    // -------------------------------------------------------------------------
    // 14. Single-line document (no newline) stays in one chunk
    // -------------------------------------------------------------------------

    @Test
    void singleLineNoNewline_singleChunk() {
        String doc = "just one line with no newline";
        List<Chunk> chunks = small().chunk(doc);
        assertEquals(1, chunks.size());
        assertEquals(1, chunks.get(0).startLine());
        assertEquals(1, chunks.get(0).endLine());
        assertEquals(doc, chunks.get(0).text());
    }

    // -------------------------------------------------------------------------
    // 15. Oversized line partial=true, normal line partial=false
    // -------------------------------------------------------------------------

    @Test
    void partialFlag_trueOnlyForMidLineSplits() {
        // Normal multi-chunk doc: no partials
        String line = repeat('n', 15) + "\n";
        String doc  = line.repeat(4);
        List<Chunk> normal = small().chunk(doc);
        for (Chunk ch : normal) assertFalse(ch.partial(), "normal chunk should not be partial");

        // Oversized single line: all partials
        String bigLine = repeat('x', 49) + "\n";
        List<Chunk> oversized = small().chunk(bigLine);
        for (Chunk ch : oversized) assertTrue(ch.partial(), "oversized piece should be partial");
    }
}
