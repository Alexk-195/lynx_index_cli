// @file_purpose Ticket 3013: read_file_lines (CLI) decision table rows 1-16, caps, context, numbering, header and footer texts, plain-number rejection
// @keywords read_file_lines ReadFileLinesCommand decision table chunk file folder skipped max_lines context_lines print_line_numbers plain number Hint truncated footer 3013
import lynxindex.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

@org.junit.jupiter.api.Tag("slow")
public class ReadFileLinesTest {

    @TempDir
    Path tempDir;

    private ByteArrayOutputStream baos;
    private LynxIndexCLI cli;
    private Path file;
    private long fileId;
    private long chunkId;
    private long lateChunkId;
    private String fileUid;
    private String chunkUid;
    private String lateChunkUid;
    private String folderUid;

    @BeforeEach
    void setUp() throws Exception {
        Database.initialize(new LynxIndexConfiguration(), tempDir.resolve("test.db").toString());
        baos = new ByteArrayOutputStream();
        cli = new LynxIndexCLI();
        cli.initialize();
        cli.setConsole(new ConsoleOutput(new PrintStream(baos), false));

        file = tempDir.resolve("widget.txt");
        writeLines(40);
        run("index_file", file.toString(), "--source", "proj");
        Nodes nodes = new Nodes(Database.getConnection());
        Nodes.Entry node = nodes.findByPath("proj/widget.txt");
        assertNotNull(node);
        fileId = node.id();
        fileUid = Uid.format(Uid.Kind.FILE, fileId);
        // two chunks of known lines: 11-20 and 31-40
        Chunks chunks = new Chunks(Database.getConnection());
        chunkId = chunks.add(fileId, 0, 1, 11, 20, false).id();
        lateChunkId = chunks.add(fileId, 0, 1, 31, 40, false).id();
        chunkUid = Uid.format(Uid.Kind.CHUNK, chunkId);
        lateChunkUid = Uid.format(Uid.Kind.CHUNK, lateChunkId);
        Nodes.Entry folder = nodes.findByPath("proj");
        assertNotNull(folder, "project root folder node");
        folderUid = Uid.format(Uid.Kind.FILE, folder.id());
    }

    @AfterEach
    void tearDown() {
        if (Database.isInitialized()) Database.close();
    }

    private void writeLines(int n) throws Exception {
        StringBuilder sb = new StringBuilder();
        for (int i = 1; i <= n; i++) sb.append("line ").append(i).append("\n");
        Files.writeString(file, sb.toString());
    }

    private String run(String... args) {
        baos.reset();
        cli.initializeArgs(args);
        cli.runNonInteractive();
        return baos.toString();
    }

    private static String[] lines(String out) {
        return out.stripLeading().split("\n", -1);
    }

    private String header(String uidLine, String range) {
        return "path: proj/widget.txt\nuid: " + uidLine + "\nlines: " + range + "\n\n";
    }

    // ---- rows 1-4: file ----

    @Test
    void row1_wholeFile_byPath() {
        String out = run("read_file_lines", "proj/widget.txt");
        assertTrue(out.startsWith(header(fileUid, "1-40 of 40")), out);
        assertTrue(out.contains(" 1: line 1\n") && out.contains("40: line 40\n"), out);
        assertFalse(out.contains("Truncated"), out);
    }

    @Test
    void row1_wholeFile_byFileUid_lowerCase() {
        String out = run("read_file_lines", "--uid", fileUid.toLowerCase());
        assertTrue(out.startsWith(header(fileUid, "1-40 of 40")), out);
    }

    @Test
    void row2_startLineAlone_is21Lines() {
        String out = run("read_file_lines", "proj/widget.txt", "--start_line", "5");
        assertTrue(out.startsWith(header(fileUid, "5-25 of 40")), out);
        assertTrue(out.contains(" 5: line 5\n") && out.contains("25: line 25\n") && !out.contains("26: line 26"), out);
    }

    @Test
    void row2_startLineAlone_withContext_clampsAtEnd() {
        String out = run("read_file_lines", "proj/widget.txt", "--start_line", "30", "--context_lines", "5");
        assertTrue(out.startsWith(header(fileUid, "25-40 of 40")), out);
    }

    @Test
    void row3_endLineAlone_is21LinesEnding() {
        String out = run("read_file_lines", "proj/widget.txt", "--end_line", "30");
        assertTrue(out.startsWith(header(fileUid, "10-30 of 40")), out);
    }

    @Test
    void row3_endLineAlone_nearStart_clampsAtOne() {
        String out = run("read_file_lines", "proj/widget.txt", "--end_line", "5");
        assertTrue(out.startsWith(header(fileUid, "1-5 of 40")), out);
    }

    @Test
    void row3_endLinePastFileEnd_isClampedToFileLength() {
        String out = run("read_file_lines", "proj/widget.txt", "--end_line", "1000");
        assertTrue(out.startsWith(header(fileUid, "20-40 of 40")), out);
    }

    @Test
    void row4_startAndEnd_contextDefaultsToZero() {
        String out = run("read_file_lines", "proj/widget.txt", "--start_line", "10", "--end_line", "12");
        assertEquals(header(fileUid, "10-12 of 40") + "10: line 10\n11: line 11\n12: line 12\n", out.stripLeading());
    }

    @Test
    void row4_context_addsLinesAboveAndBelow_clamped() {
        assertTrue(run("read_file_lines", "proj/widget.txt", "--start_line", "10", "--end_line", "12", "--context_lines", "2")
            .startsWith(header(fileUid, "8-14 of 40")));
        assertTrue(run("read_file_lines", "proj/widget.txt", "--start_line", "2", "--end_line", "39", "--context_lines", "5")
            .startsWith(header(fileUid, "1-40 of 40")));
    }

    @Test
    void wholeFile_ignoresContextLines() {
        String out = run("read_file_lines", "proj/widget.txt", "--context_lines", "5");
        assertTrue(out.startsWith(header(fileUid, "1-40 of 40")), out);
    }

    // ---- rows 5-8: chunk ----

    @Test
    void row5_chunk_defaultContext10() {
        String out = run("read_file_lines", "--uid", chunkUid);
        assertTrue(out.startsWith(header(chunkUid + " (file " + fileUid + ")", "1-30 of 40")), out);
        assertFalse(out.contains("Hint:"), out);
    }

    @Test
    void row5_chunk_contextZeroFiveAndClampedAtEnd() {
        assertTrue(run("read_file_lines", "--uid", chunkUid, "--context_lines", "0")
            .startsWith(header(chunkUid + " (file " + fileUid + ")", "11-20 of 40")));
        assertTrue(run("read_file_lines", "--uid", chunkUid, "--context_lines", "5")
            .startsWith(header(chunkUid + " (file " + fileUid + ")", "6-25 of 40")));
        assertTrue(run("read_file_lines", "--uid", lateChunkUid)
            .startsWith(header(lateChunkUid + " (file " + fileUid + ")", "21-40 of 40")));
    }

    @Test
    void row5_chunkUid_inPath_isUid_noHint() {
        String out = run("read_file_lines", chunkUid);
        assertTrue(out.startsWith(header(chunkUid + " (file " + fileUid + ")", "1-30 of 40")), out);
    }

    @Test
    void row5_negativeContext_isError() {
        String out = run("read_file_lines", "--uid", chunkUid, "--context_lines", "-1");
        assertTrue(out.contains("context_lines must be 0 or more"), out);
    }

    @Test
    void row6_chunkWithRange_hintAndFileLines() {
        String out = run("read_file_lines", "--uid", chunkUid, "--start_line", "3", "--end_line", "5");
        assertEquals("Hint: " + chunkUid + " is a chunk of " + fileUid + "; showing the requested lines 3-5."
            + " Omit start_line/end_line to get the chunk with context.\n"
            + header(fileUid, "3-5 of 40") + "3: line 3\n4: line 4\n5: line 5\n", out.stripLeading());
    }

    @Test
    void row7_chunkWithStartOnly_hint21Lines() {
        String out = run("read_file_lines", "--uid", chunkUid, "--start_line", "3");
        assertTrue(out.startsWith("Hint: " + chunkUid + " is a chunk of " + fileUid + "; showing the requested lines 3-23."), out);
        assertTrue(out.contains(header(fileUid, "3-23 of 40")), out);
    }

    @Test
    void row8_chunkWithEndOnly_hint21Lines() {
        String out = run("read_file_lines", "--uid", chunkUid, "--end_line", "30");
        assertTrue(out.startsWith("Hint: " + chunkUid + " is a chunk of " + fileUid + "; showing the requested lines 10-30."), out);
        assertTrue(out.contains(header(fileUid, "10-30 of 40")), out);
    }

    // ---- row 9: folder ----

    @Test
    void row9_folder_listingWithHint_rangeIgnored() {
        String expectHint = "Hint: " + folderUid + " is a folder; showing its entries. Use read_file_lines(uid=...) with a file UID below, or list_folder(uid="
            + folderUid + ", depth=2).";
        String out = run("read_file_lines", "proj");
        assertEquals(expectHint, lines(out)[0], out);
        assertTrue(out.contains("proj/widget.txt  [file]  " + fileUid), out);
        String out2 = run("read_file_lines", "--uid", folderUid, "--start_line", "3", "--end_line", "9");
        assertEquals(expectHint, lines(out2)[0], out2);
        assertTrue(out2.contains(fileUid), out2);
    }

    // ---- rows 10-16: errors ----

    @Test
    void row10_skippedFile_error() throws Exception {
        new Nodes(Database.getConnection()).setSkipped(fileId, "BINARY");
        String expect = "file not indexed: BINARY (proj/widget.txt is known by name only; its content is not indexed or readable through this tool)";
        assertTrue(run("read_file_lines", "proj/widget.txt").contains(expect));
        assertTrue(run("read_file_lines", "--uid", fileUid).contains(expect));
    }

    @Test
    void row11_startPastEnd_error() {
        assertTrue(run("read_file_lines", "proj/widget.txt", "--start_line", "41")
            .contains("start_line 41 exceeds file length (40 lines)"));
        assertTrue(run("read_file_lines", "--uid", chunkUid, "--start_line", "99", "--end_line", "100")
            .contains("start_line 99 exceeds file length (40 lines)"));
    }

    @Test
    void row12_startAfterEnd_error() {
        assertTrue(run("read_file_lines", "proj/widget.txt", "--start_line", "9", "--end_line", "3")
            .contains("end_line must be >= start_line"));
    }

    @Test
    void row13_chunkPastEndOfShrunkFile_error() throws Exception {
        writeLines(20);
        String out = run("read_file_lines", "--uid", lateChunkUid);
        assertTrue(out.contains(lateChunkUid + " lines 31-40 are past the end of proj/widget.txt (20 lines on disk):"
            + " the file changed since indexing; search again"), out);
        assertFalse(out.contains("fromIndex"), out);
        assertTrue(run("read_file_lines", "--uid", chunkUid).startsWith(header(chunkUid + " (file " + fileUid + ")", "1-20 of 20")));
    }

    @Test
    void row14_plainNumber_inUid_namesBothForms() {
        long n = fileId;
        String expect = "'" + n + "' is a plain number: give a UID with its prefix, " + Uid.format(Uid.Kind.FILE, n)
            + " for file " + n + " or " + Uid.format(Uid.Kind.CHUNK, n) + " for chunk " + n + ".";
        String out = run("read_file_lines", "--uid", String.valueOf(n));
        assertTrue(out.contains(expect), out);
        assertTrue(out.contains("F-") && out.contains("C-"), out);
    }

    @Test
    void row14_plainNumber_inPath_isRejected() {
        String out = run("read_file_lines", "4711");
        assertTrue(out.contains("'4711' is a plain number: give a UID with its prefix, " + Uid.format(Uid.Kind.FILE, 4711)
            + " for file 4711 or " + Uid.format(Uid.Kind.CHUNK, 4711) + " for chunk 4711."), out);
    }

    @Test
    void row15_invalidUnknownAndArgumentErrors() {
        assertTrue(run("read_file_lines", "--uid", "F-ZZZZZ9").contains("invalid UID (probable typo)"));
        String unknown = Uid.format(Uid.Kind.FILE, 999999);
        assertTrue(run("read_file_lines", "--uid", unknown).contains("Unknown file UID " + unknown));
        String unknownChunk = Uid.format(Uid.Kind.CHUNK, 999999);
        assertTrue(run("read_file_lines", "--uid", unknownChunk).contains("Unknown chunk UID " + unknownChunk));
        assertTrue(run("read_file_lines", "proj/nope.txt").contains("Unknown path: proj/nope.txt"));
        assertTrue(run("read_file_lines", "proj/widget.txt", "--uid", fileUid).contains("Give either path or uid, not both."));
        assertTrue(run("read_file_lines").contains("Give path (project-prefixed file path) or uid"));
    }

    @Test
    void row16_missingOnDisk_error() throws Exception {
        Files.delete(file);
        assertTrue(run("read_file_lines", "proj/widget.txt").contains("File not found on disk: "));
    }

    // ---- caps, numbering ----

    @Test
    void maxLines3_truncatesWithHeaderAndFooter() {
        String out = run("read_file_lines", "proj/widget.txt", "--max_lines", "3");
        assertEquals(header(fileUid, "1-3 of 40 (truncated)") + "1: line 1\n2: line 2\n3: line 3\n\n"
            + "Truncated at 3 of 40 lines. Use read_file_lines(uid=" + fileUid + ", start_line=4) for more.\n", out.stripLeading());
    }

    @Test
    void maxLines_capsEveryRoute() {
        String chunk = run("read_file_lines", "--uid", chunkUid, "--max_lines", "3");
        assertTrue(chunk.startsWith(header(chunkUid + " (file " + fileUid + ")", "1-3 of 40 (truncated)")), chunk);
        String range = run("read_file_lines", "proj/widget.txt", "--start_line", "5", "--end_line", "30", "--max_lines", "3");
        assertTrue(range.startsWith(header(fileUid, "5-7 of 40 (truncated)")), range);
        assertTrue(range.contains("start_line=8) for more."), range);
    }

    @Test
    void maxLines0_isNoLimit_defaultCapsAt500() throws Exception {
        writeLines(600);
        String capped = run("read_file_lines", "proj/widget.txt");
        assertTrue(capped.startsWith(header(fileUid, "1-500 of 600 (truncated)")), capped.substring(0, 120));
        assertTrue(capped.contains("Truncated at 500 of 600 lines. Use read_file_lines(uid=" + fileUid + ", start_line=501) for more."));
        String all = run("read_file_lines", "proj/widget.txt", "--max_lines", "0");
        assertTrue(all.startsWith(header(fileUid, "1-600 of 600")), all.substring(0, 120));
        assertFalse(all.contains("Truncated"));
    }

    @Test
    void maxLinesNegative_isError() {
        assertTrue(run("read_file_lines", "proj/widget.txt", "--max_lines", "-1").contains("max_lines must be 0 (no limit) or more"));
    }

    @Test
    void printLineNumbersFalse_givesRawLines() {
        String out = run("read_file_lines", "proj/widget.txt", "--start_line", "9", "--end_line", "11", "--print_line_numbers", "false");
        assertEquals(header(fileUid, "9-11 of 40") + "line 9\nline 10\nline 11\n", out.stripLeading());
    }

    @Test
    void numbers_areRightAlignedToWidestShown() {
        String out = run("read_file_lines", "proj/widget.txt", "--start_line", "8", "--end_line", "10");
        assertTrue(out.contains(" 8: line 8\n 9: line 9\n10: line 10\n"), out);
    }

    @Test
    void emptyFile_showsEmptyHeader() throws Exception {
        Files.writeString(file, "");
        String out = run("read_file_lines", "proj/widget.txt");
        assertTrue(out.startsWith(header(fileUid, "0-0 of 0")), out);
        assertTrue(run("read_file_lines", "proj/widget.txt", "--start_line", "1").contains("start_line 1 exceeds file length (0 lines)"));
    }

    // ---- cases ported from the removed ReadLinesCommandTest / ReadChunkCommandTest (ticket 3014) ----

    @Test
    void startLineZero_isErrorWithoutStackTrace() {
        String out = run("read_file_lines", "proj/widget.txt", "--start_line", "0", "--end_line", "5");
        assertTrue(out.contains("Error:") || out.contains("\u2717"), out);
        assertFalse(out.contains("Exception"), out);
    }

    @Test
    void firstAndLastLine_singleLineRanges() {
        assertEquals(header(fileUid, "1-1 of 40") + "1: line 1\n",
            run("read_file_lines", "proj/widget.txt", "--start_line", "1", "--end_line", "1").stripLeading());
        assertEquals(header(fileUid, "40-40 of 40") + "40: line 40\n",
            run("read_file_lines", "proj/widget.txt", "--start_line", "40", "--end_line", "40").stripLeading());
    }

    @Test
    void plainMode_noAnsiCodes() {
        assertFalse(run("read_file_lines", "proj/widget.txt", "--start_line", "1", "--end_line", "3").contains("\u001B["));
        assertFalse(run("read_file_lines", "--uid", chunkUid).contains("\u001B["));
    }

    @Test
    void unknownChunkUid_isErrorNamingRefresh() {
        String out = run("read_file_lines", "--uid", Uid.format(Uid.Kind.CHUNK, 99999));
        assertTrue(out.contains("Unknown chunk UID"), out);
    }
}
