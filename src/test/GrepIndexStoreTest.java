// @file_purpose Tests for the grep index segment files and directory (ticket 3022): round trip, multi-segment merge, deletion bitset, manifest atomic replace, UTF-8 byte path order, one read per posting list, truncated or corrupt segments.
// @keywords GrepIndexStoreTest GrepIndexWriter GrepIndexReader GrepIndexFormat round trip merge segments deletion bitset manifest atomic replace orphan cleanup path order UTF-8 byte order supplementary character corrupt truncated header CRC flip byte positioned read maxLists ticket 3022
import lynxindex.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

public class GrepIndexStoreTest {

    @TempDir Path dir;

    private static byte[] b(String s) { return s.getBytes(StandardCharsets.UTF_8); }

    private Path idx() { return dir.resolve("idx"); }

    private void write(int maxDocs, String... pathsAndText) throws IOException {
        GrepIndexWriter w = new GrepIndexWriter(idx(), 5, GrepIndexWriter.DEFAULT_MAX_BYTES, maxDocs, GrepIndexWriter.DEFAULT_MAX_PAIRS);
        for (int i = 0; i < pathsAndText.length; i += 2) w.add(100 + i / 2, 0xABC0 + i, pathsAndText[i], b(pathsAndText[i + 1]));
        w.finish();
    }

    private static List<String> paths(List<GrepIndexStore.Candidate> c) {
        List<String> r = new ArrayList<>();
        for (GrepIndexStore.Candidate x : c) r.add(x.path());
        return r;
    }

    private static List<String> files(Path d) throws IOException {
        List<String> r = new ArrayList<>();
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(d)) { for (Path p : ds) r.add(p.getFileName().toString()); }
        Collections.sort(r);
        return r;
    }

    // ---------------------------------------------------------------- round trip

    @Test
    void roundTripKeepsDocTableAndPostings() throws IOException {
        write(1000, "b/two.c", "int main() { return 0; }", "a/one.c", "int x; // main entry", "c/three.h", "#define MAIN 1");
        try (GrepIndexStore s = GrepIndexStore.open(idx())) {
            assertTrue(s.isComplete());
            assertEquals(1, s.segmentCount());
            s.verify();
            GrepIndexReader r = s.readers().get(0);
            assertEquals(5, r.projectId());
            assertEquals(3, r.docCount());
            // doc table is in path order and carries node id, hash and relative path
            assertEquals("a/one.c", r.path(0));
            assertEquals(101, r.nodeId(0));
            assertEquals(0xABC0 + 2, r.hash(0));
            assertEquals("b/two.c", r.path(1));
            assertEquals(100, r.nodeId(1));
            assertEquals("c/three.h", r.path(2));
            assertEquals(List.of("a/one.c", "b/two.c"), paths(s.candidates(b("main"), false, 6)));
            assertEquals(List.of("c/three.h"), paths(s.candidates(b("MAIN"), false, 6)));
            assertEquals(List.of("a/one.c", "b/two.c", "c/three.h"), paths(s.candidates(b("main"), true, 6)));
            assertEquals(List.of(), paths(s.candidates(b("zzzz"), false, 6)));
            int g = ('m' << 16) | ('a' << 8) | 'i';
            assertEquals(2, r.count(g));
            assertArrayEquals(new int[]{0, 1}, r.postings(g));
        }
    }

    @Test
    void oneListIsOnePositionedReadAndAMissingGramReadsNothing() throws IOException {
        List<String> a = new ArrayList<>();
        for (int i = 0; i < 40; i++) { a.add(String.format("f%02d", i)); a.add("common token " + i + (i < 3 ? " rare_thing" : "")); }
        write(1000, a.toArray(new String[0]));
        try (GrepIndexStore s = GrepIndexStore.open(idx())) {
            GrepIndexReader r = s.readers().get(0);
            long r0 = r.readCount();
            assertNull(r.candidates(b("ab"), false, 6));
            assertEquals(0, r.candidates(b("common qqq"), false, 6).length);
            assertEquals(r0, r.readCount(), "a gram missing from the directory returns without any read");
            // 40 docs hold "common": the rarest gram only is read when maxLists is 1; the result is still a superset
            int[] one = r.candidates(b("common"), false, 1);
            assertEquals(r0 + 1, r.readCount());
            assertEquals(40, one.length);
            long r1 = r.readCount();
            int[] exact = r.candidates(b("rare_thing"), false, 6);
            assertArrayEquals(new int[]{0, 1, 2}, exact);
            assertTrue(r.readCount() - r1 <= 1 + 1, "stops after the list that leaves at most 16 candidates");
            r1 = r.readCount();
            r.candidates(b("common token"), false, 3);
            assertTrue(r.readCount() - r1 <= 3, "maxLists bounds the reads");
        }
    }

    @Test
    void writerFlushesWhenItsInputBoundIsReached() throws IOException {
        GrepIndexWriter w = new GrepIndexWriter(idx(), 1, 50, 1000, GrepIndexWriter.DEFAULT_MAX_PAIRS);
        for (int i = 0; i < 10; i++) w.add(i, 0, "p" + i, b("0123456789 abcdefghij " + i));
        assertTrue(w.segmentCount() >= 3, "byte bound forces several segments");
        w.finish();
        try (GrepIndexStore s = GrepIndexStore.open(idx())) {
            assertEquals(10, s.totalDocs());
            assertEquals(10, s.candidates(b("0123"), false, 6).size());
        }
        GrepIndexWriter w2 = new GrepIndexWriter(dir.resolve("idx2"), 1, Long.MAX_VALUE, 1000, 20);
        for (int i = 0; i < 10; i++) w2.add(i, 0, "p" + i, b("0123456789 abcdefghij " + i));
        assertTrue(w2.segmentCount() >= 3, "pair bound forces several segments");
    }

    // ---------------------------------------------------------------- multi segment and merge

    @Test
    void mergeOfSeveralSegmentsKeepsCandidatesAndPathOrder() throws IOException {
        List<String> a = new ArrayList<>();
        Random rnd = new Random(11);
        for (int i = 0; i < 25; i++) {
            a.add(String.format("dir%d/file%02d.txt", rnd.nextInt(4), 24 - i));
            a.add("alpha" + (i % 3) + " beta" + (i % 5) + " gamma");
        }
        write(4, a.toArray(new String[0]));
        try (GrepIndexStore s = GrepIndexStore.open(idx())) {
            assertEquals(7, s.segmentCount());
            Map<String, List<String>> before = new TreeMap<>();
            for (String lit : new String[]{"alpha1", "beta3", "gamma", "a1 b", "nothing"}) before.put(lit, paths(s.candidates(b(lit), false, 6)));
            List<String> sorted = new ArrayList<>(before.get("gamma"));
            sorted.sort((x, y) -> Arrays.compareUnsigned(b(x), b(y)));
            assertEquals(sorted, before.get("gamma"), "candidates across segments come in path order");
            s.merge();
            assertEquals(1, s.segmentCount());
            assertEquals(25, s.totalDocs());
            s.verify();
            for (Map.Entry<String, List<String>> e : before.entrySet()) assertEquals(e.getValue(), paths(s.candidates(b(e.getKey()), false, 6)), e.getKey());
            GrepIndexReader r = s.readers().get(0);
            for (int i = 1; i < r.docCount(); i++) assertTrue(Arrays.compareUnsigned(r.pathBytes(i - 1), r.pathBytes(i)) <= 0);
        }
        // reopening sees the merged state; the old segment files are gone
        try (GrepIndexStore s = GrepIndexStore.open(idx())) {
            assertEquals(1, s.segmentCount());
        }
        assertEquals(List.of("manifest.json", "seg-8.lgti"), files(idx()));
    }

    @Test
    void mergePolicyAskForMoreThanEightSegmentsOrTwentyPercentDeleted() throws IOException {
        List<String> a = new ArrayList<>();
        for (int i = 0; i < 9; i++) { a.add("p" + i); a.add("content " + i); }
        write(1, a.toArray(new String[0]));
        try (GrepIndexStore s = GrepIndexStore.open(idx())) {
            assertEquals(9, s.segmentCount());
            assertTrue(s.needsMerge());
            s.merge();
            assertFalse(s.needsMerge());
            assertEquals(0, s.markDeleted(Set.of(999L)));
            s.markDeleted(100);
            assertFalse(s.needsMerge(), "1 of 9 deleted is 11%");
            s.markDeleted(101);
            assertTrue(s.needsMerge(), "2 of 9 deleted is 22%");
        }
    }

    // ---------------------------------------------------------------- deletion bitset

    @Test
    void deletedDocsAreNotCandidatesAndSurviveReopenAndMerge() throws IOException {
        write(2, "a", "shared words one", "b", "shared words two", "c", "shared words three", "d", "other");
        try (GrepIndexStore s = GrepIndexStore.open(idx())) {
            assertEquals(List.of("a", "b", "c"), paths(s.candidates(b("shared"), false, 6)));
            assertEquals(2, s.markDeleted(Set.of(100L, 102L)));
            assertEquals(0, s.markDeleted(100), "already deleted");
            assertEquals(List.of("b"), paths(s.candidates(b("shared"), false, 6)));
            assertEquals(2, s.deletedDocs());
            assertEquals(2, s.liveDocs());
        }
        assertTrue(files(idx()).contains("seg-1.del") && files(idx()).contains("seg-2.del"));
        assertFalse(files(idx()).stream().anyMatch(n -> n.endsWith(".tmp")), "atomic rewrite leaves no temp file");
        try (GrepIndexStore s = GrepIndexStore.open(idx())) {
            assertEquals(List.of("b"), paths(s.candidates(b("shared"), false, 6)));
            s.merge();
            assertEquals(2, s.totalDocs(), "merge drops the deleted docs");
            assertEquals(0, s.deletedDocs());
            assertEquals(List.of("b"), paths(s.candidates(b("shared"), false, 6)));
            assertEquals(List.of("d"), paths(s.candidates(b("other"), false, 6)));
        }
        assertEquals(List.of("manifest.json", "seg-3.lgti"), files(idx()));
    }

    @Test
    void corruptDeletionFileIsDetected() throws IOException {
        write(1000, "a", "shared words one", "b", "shared words two");
        try (GrepIndexStore s = GrepIndexStore.open(idx())) { s.markDeleted(100); }
        Path del = idx().resolve("seg-1.del");
        byte[] d = Files.readAllBytes(del);
        for (int i = 0; i < d.length; i++) {
            byte[] c = d.clone();
            c[i] ^= 0x10;
            Files.write(del, c);
            assertThrows(GrepIndexFormat.CorruptException.class, () -> GrepIndexStore.open(idx()).close(), "flip at " + i);
        }
        Files.write(del, Arrays.copyOf(d, d.length - 1));
        assertThrows(GrepIndexFormat.CorruptException.class, () -> GrepIndexStore.open(idx()).close());
    }

    // ---------------------------------------------------------------- manifest

    @Test
    void manifestSaysBuildingUntilFinishAndIsReplacedAtomically() throws IOException {
        GrepIndexWriter w = new GrepIndexWriter(idx(), 5, 10, 1000, GrepIndexWriter.DEFAULT_MAX_PAIRS);
        assertEquals(GrepIndexFormat.STATE_BUILDING, GrepIndexFormat.Manifest.load(idx()).state);
        w.add(1, 0, "a", b("some text here"));
        w.add(2, 0, "b", b("more text there"));
        try (GrepIndexStore s = GrepIndexStore.open(idx())) {
            assertFalse(s.isComplete());
            assertEquals(2, s.segmentCount(), "a flushed segment is already listed while building");
        }
        w.finish();
        GrepIndexFormat.Manifest m = GrepIndexFormat.Manifest.load(idx());
        assertEquals(GrepIndexFormat.STATE_COMPLETE, m.state);
        assertEquals(GrepIndexFormat.FORMAT_VERSION, m.format);
        assertEquals(List.of("seg-1.lgti", "seg-2.lgti"), m.segments);
        assertEquals(3, m.nextSegment);
        assertFalse(files(idx()).stream().anyMatch(n -> n.endsWith(".tmp")));
        // saving again replaces the file in place, never leaving a partial manifest behind
        for (int i = 0; i < 20; i++) { m.save(idx()); assertEquals(m.segments, GrepIndexFormat.Manifest.load(idx()).segments); }
        assertFalse(files(idx()).stream().anyMatch(n -> n.endsWith(".tmp")));
    }

    @Test
    void anInterruptedRunLeavesOrphansThatTheNextWriterRemoves() throws IOException {
        write(1000, "a", "some text");
        Files.write(idx().resolve("seg-9.lgti"), new byte[]{1, 2, 3});
        Files.write(idx().resolve("seg-10.lgti.tmp"), new byte[]{1});
        Files.write(idx().resolve("seg-10.lgti.tmp.post"), new byte[]{1});
        Files.write(idx().resolve("seg-9.del"), new byte[]{1});
        try (GrepIndexStore s = GrepIndexStore.open(idx())) { assertEquals(1, s.segmentCount()); } // orphans are ignored by readers
        new GrepIndexWriter(idx(), 5);
        assertEquals(List.of("manifest.json", "seg-1.lgti"), files(idx()));
    }

    @Test
    void absentAndMalformedManifests() throws IOException {
        assertNull(GrepIndexStore.open(dir.resolve("none")));
        Files.createDirectories(idx());
        for (String bad : new String[]{"", "not json", "[]", "{}", "{\"format\":2,\"state\":\"complete\",\"next_segment\":1,\"segments\":[]}",
                "{\"format\":1,\"state\":\"complete\",\"next_segment\":1,\"segments\":[\"seg-1.lgti\"]}"}) {
            Files.writeString(idx().resolve("manifest.json"), bad);
            assertThrows(GrepIndexFormat.CorruptException.class, () -> GrepIndexStore.open(idx()).close(), bad);
        }
    }

    // ---------------------------------------------------------------- path order

    @Test
    void pathOrderIsUtf8ByteOrderNotJavaStringOrder() throws IOException {
        String bmp = "/x.c", supp = "𐀀/x.c", ascii = "z/x.c";
        assertTrue(supp.compareTo(bmp) < 0, "Java String order puts the supplementary character first");
        assertTrue(GrepGrams.comparePaths(bmp, supp) < 0, "UTF-8 byte order puts U+E000 first");
        assertTrue(GrepGrams.comparePaths(ascii, bmp) < 0);
        write(1000, supp, "needle text", bmp, "needle text", ascii, "needle text");
        try (GrepIndexStore s = GrepIndexStore.open(idx())) {
            GrepIndexReader r = s.readers().get(0);
            assertEquals(List.of(ascii, bmp, supp), List.of(r.path(0), r.path(1), r.path(2)));
            assertEquals(List.of(ascii, bmp, supp), paths(s.candidates(b("needle"), false, 6)));
        }
        // across segments and after a merge
        Path other = dir.resolve("idx3");
        GrepIndexWriter w = new GrepIndexWriter(other, 1, Long.MAX_VALUE, 1, Long.MAX_VALUE);
        w.add(1, 0, supp, b("needle text")); w.add(2, 0, bmp, b("needle text")); w.add(3, 0, ascii, b("needle text"));
        w.finish();
        try (GrepIndexStore s = GrepIndexStore.open(other)) {
            assertEquals(3, s.segmentCount());
            assertEquals(List.of(ascii, bmp, supp), paths(s.candidates(b("needle"), false, 6)));
            s.merge();
            assertEquals(List.of(ascii, bmp, supp), paths(s.candidates(b("needle"), false, 6)));
            assertEquals(bmp, s.readers().get(0).path(1));
        }
    }

    // ---------------------------------------------------------------- corruption

    private Path smallSegment() throws IOException {
        write(1000, "a/one.c", "int main() { return 0; }", "b/two.c", "static int foo(void)\r\n{\r\n}");
        return idx().resolve("seg-1.lgti");
    }

    @Test
    void everyTruncationOfASegmentIsDetected() throws IOException {
        Path seg = smallSegment();
        byte[] full = Files.readAllBytes(seg);
        for (int len = 0; len < full.length; len++) {
            Files.write(seg, Arrays.copyOf(full, len));
            final int l = len;
            assertThrows(GrepIndexFormat.CorruptException.class, () -> GrepIndexReader.open(seg).close(), "truncated to " + l);
        }
        Files.write(seg, Arrays.copyOf(full, full.length + 3));
        assertThrows(GrepIndexFormat.CorruptException.class, () -> GrepIndexReader.open(seg).close(), "extended");
        Files.write(seg, full);
        GrepIndexReader.open(seg).close();
    }

    @Test
    void everySingleByteFlipIsDetectedByOpenOrVerify() throws IOException {
        Path seg = smallSegment();
        byte[] full = Files.readAllBytes(seg);
        int headerFlips = 0;
        for (int i = 0; i < full.length; i++) {
            byte[] c = full.clone();
            c[i] ^= 0x01;
            Files.write(seg, c);
            final int pos = i;
            assertThrows(GrepIndexFormat.CorruptException.class, () -> {
                try (GrepIndexReader r = GrepIndexReader.open(seg)) { r.verify(); }
            }, "flip at byte " + pos);
            if (i < GrepIndexFormat.HEADER_SIZE) {
                headerFlips++;
                assertThrows(GrepIndexFormat.CorruptException.class, () -> GrepIndexReader.open(seg).close(), "header CRC detects a flip at byte " + pos);
            }
        }
        assertEquals(GrepIndexFormat.HEADER_SIZE, headerFlips);
        Files.write(seg, full);
        try (GrepIndexReader r = GrepIndexReader.open(seg)) { r.verify(); }
    }

    @Test
    void wrongMagicAndUnsupportedVersionAreRejected() throws IOException {
        Path seg = smallSegment();
        byte[] full = Files.readAllBytes(seg);
        byte[] bad = full.clone();
        bad[0] = 'X';
        Files.write(seg, bad);
        assertTrue(assertThrows(GrepIndexFormat.CorruptException.class, () -> GrepIndexReader.open(seg)).getMessage().contains("magic"));
        // a version bump with a valid header CRC is reported as unsupported
        byte[] v = full.clone();
        v[4] = 2;
        java.util.zip.CRC32 crc = new java.util.zip.CRC32();
        crc.update(v, 0, 124);
        long c = crc.getValue();
        for (int i = 0; i < 4; i++) v[124 + i] = (byte) (c >>> (8 * i));
        Files.write(seg, v);
        assertTrue(assertThrows(GrepIndexFormat.CorruptException.class, () -> GrepIndexReader.open(seg)).getMessage().contains("version"));
    }

    @Test
    void aStoreWithAMissingSegmentFileIsCorrupt() throws IOException {
        smallSegment();
        Files.delete(idx().resolve("seg-1.lgti"));
        assertThrows(GrepIndexFormat.CorruptException.class, () -> GrepIndexStore.open(idx()));
    }
}
