// @file_purpose Unit tests for CorpusFilter: VCS dir detection, binary sniff, size ceiling — no real tree I/O.
// @keywords CorpusFilter isVcsDir binary isBinarySample BINARY_PROBE_BYTES filterFile TOO_LARGE
import lynxindex.CorpusFilter;
import lynxindex.CorpusFilter.SkipReason;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

public class CorpusFilterTest {

    @TempDir
    Path tempDir;

    // -------------------------------------------------------------------------
    // isVcsDir — known VCS names
    // -------------------------------------------------------------------------

    @Test
    void hasNoIndexMarker_detectsMarkerFile() throws Exception {
        assertFalse(CorpusFilter.hasNoIndexMarker(tempDir));
        Files.writeString(tempDir.resolve(".do_not_index"), "");
        assertTrue(CorpusFilter.hasNoIndexMarker(tempDir));
    }

    @Test
    void isVcsDir_git_true() {
        assertTrue(CorpusFilter.isVcsDir(".git"));
    }

    @Test
    void isVcsDir_svn_true() {
        assertTrue(CorpusFilter.isVcsDir(".svn"));
    }

    @Test
    void isVcsDir_hg_true() {
        assertTrue(CorpusFilter.isVcsDir(".hg"));
    }

    @Test
    void isVcsDir_bzr_true() {
        assertTrue(CorpusFilter.isVcsDir(".bzr"));
    }

    @Test
    void isVcsDir_cvs_upper_true() {
        assertTrue(CorpusFilter.isVcsDir("CVS"));
    }

    @Test
    void isVcsDir_sccs_true() {
        assertTrue(CorpusFilter.isVcsDir("SCCS"));
    }

    @Test
    void isVcsDir_darcs_true() {
        assertTrue(CorpusFilter.isVcsDir("_darcs"));
    }

    @Test
    void isVcsDir_normalDirName_false() {
        assertFalse(CorpusFilter.isVcsDir("src"));
        assertFalse(CorpusFilter.isVcsDir("drivers"));
        assertFalse(CorpusFilter.isVcsDir("include"));
        assertFalse(CorpusFilter.isVcsDir("git")); // no leading dot
    }

    // -------------------------------------------------------------------------
    // filterFile — size ceiling
    // -------------------------------------------------------------------------

    @Test
    void filterFile_underSizeCeiling_accepted() throws Exception {
        Path f = tempDir.resolve("small.c");
        Files.writeString(f, "int main() { return 0; }\n");
        long size = Files.size(f);

        SkipReason r = CorpusFilter.filterFile(f, size, 512 * 1024);
        assertEquals(SkipReason.ACCEPTED, r);
    }

    @Test
    void filterFile_exactlySizeCeiling_accepted() throws Exception {
        Path f = tempDir.resolve("exact.c");
        byte[] data = new byte[512];
        for (int i = 0; i < data.length; i++) data[i] = 'a';
        Files.write(f, data);

        SkipReason r = CorpusFilter.filterFile(f, data.length, 512);
        assertEquals(SkipReason.ACCEPTED, r, "File exactly at ceiling should be accepted");
    }

    @Test
    void filterFile_overSizeCeiling_tooLarge() throws Exception {
        Path f = tempDir.resolve("large.c");
        byte[] data = new byte[600];
        for (int i = 0; i < data.length; i++) data[i] = 'a';
        Files.write(f, data);

        SkipReason r = CorpusFilter.filterFile(f, data.length, 512);
        assertEquals(SkipReason.TOO_LARGE, r);
    }

    @Test
    void filterFile_zeroCeiling_disablesSizeCheck() throws Exception {
        Path f = tempDir.resolve("huge.c");
        // 1 MB of text content (no nulls)
        byte[] data = new byte[1024 * 1024];
        for (int i = 0; i < data.length; i++) data[i] = 'x';
        Files.write(f, data);

        SkipReason r = CorpusFilter.filterFile(f, data.length, 0);
        assertEquals(SkipReason.ACCEPTED, r, "Zero ceiling should disable size check");
    }

    // -------------------------------------------------------------------------
    // filterFile — binary detection via null bytes
    // -------------------------------------------------------------------------

    @Test
    void filterFile_binaryFile_nullInFirst8k_binary() throws Exception {
        Path f = tempDir.resolve("binary.bin");
        byte[] data = new byte[100];
        data[0] = 0x7f;
        data[1] = 'E';
        data[2] = 'L';
        data[3] = 'F';
        data[50] = 0; // null byte
        Files.write(f, data);

        SkipReason r = CorpusFilter.filterFile(f, data.length, 512 * 1024);
        assertEquals(SkipReason.BINARY, r);
    }

    @Test
    void filterFile_textFile_noNull_accepted() throws Exception {
        Path f = tempDir.resolve("main.c");
        String src = "#include <stdio.h>\nint main() {\n    printf(\"hello\\n\");\n    return 0;\n}\n";
        Files.writeString(f, src);

        SkipReason r = CorpusFilter.filterFile(f, Files.size(f), 512 * 1024);
        assertEquals(SkipReason.ACCEPTED, r);
    }

    @Test
    void filterFile_nullBeyond8kProbe_accepted() throws Exception {
        // Null byte lives beyond the 8 KB probe window → treated as text.
        Path f = tempDir.resolve("mostly_text.c");
        byte[] data = new byte[CorpusFilter.BINARY_PROBE_BYTES + 100];
        for (int i = 0; i < data.length; i++) data[i] = 'a';
        data[CorpusFilter.BINARY_PROBE_BYTES + 10] = 0; // beyond probe
        Files.write(f, data);

        SkipReason r = CorpusFilter.filterFile(f, data.length, 0);
        assertEquals(SkipReason.ACCEPTED, r, "Null beyond probe window should not trigger binary");
    }

    // -------------------------------------------------------------------------
    // filterFile — size check takes priority over binary check
    // -------------------------------------------------------------------------

    @Test
    void filterFile_binaryAndTooLarge_tooLargeWins() throws Exception {
        Path f = tempDir.resolve("binary_large.bin");
        byte[] data = new byte[600];
        data[50] = 0;
        Files.write(f, data);

        SkipReason r = CorpusFilter.filterFile(f, data.length, 512);
        assertEquals(SkipReason.TOO_LARGE, r, "Size check should be evaluated before binary probe");
    }

    // -------------------------------------------------------------------------
    // isBinarySample
    // -------------------------------------------------------------------------

    @Test
    void isBinarySample_noNull_false() {
        byte[] sample = "hello world\n".getBytes();
        assertFalse(CorpusFilter.isBinarySample(sample, sample.length));
    }

    @Test
    void isBinarySample_withNull_true() {
        byte[] sample = new byte[]{0x7f, 0x45, 0x4c, 0x46, 0x00, 0x00};
        assertTrue(CorpusFilter.isBinarySample(sample, sample.length));
    }

    @Test
    void isBinarySample_lengthZero_false() {
        assertFalse(CorpusFilter.isBinarySample(new byte[100], 0));
    }

    // -------------------------------------------------------------------------
    // isBinaryFile — empty file
    // -------------------------------------------------------------------------

    @Test
    void isBinaryFile_emptyFile_false() throws Exception {
        Path f = tempDir.resolve("empty.c");
        Files.writeString(f, "");
        assertFalse(CorpusFilter.isBinaryFile(f));
    }

    // -------------------------------------------------------------------------
    // DEFAULT_MAX_FILE_SIZE_BYTES constant
    // -------------------------------------------------------------------------

    @Test
    void defaultMaxFileSizeBytes_is512KB() {
        assertEquals(512L * 1024, CorpusFilter.DEFAULT_MAX_FILE_SIZE_BYTES);
    }
}
