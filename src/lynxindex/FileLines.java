// @file_purpose Shared disk reading of a numbered line range of an indexed file, used by read_file_lines and read_element
// @keywords FileLines Slice range printHeader printLines truncationNotice read_file_lines read_element ticket 2443
package lynxindex;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** Reads a line range from disk and numbers it; extracted from ReadLinesCommand (ticket 2443). */
public final class FileLines {
    private FileLines() { }

    /** A user-visible read failure (message shown as is). */
    public static final class ReadError extends Exception {
        public ReadError(String message) { super(message); }
    }

    /** The lines actually read: {@code from}..{@code to} (clamped to the file), {@code total} lines in the file. */
    public record Slice(int from, int to, int total, List<String> lines) { }

    /** Reads the 1-based inclusive range, clamping the end to the file length. */
    public static Slice range(Path disk, int from, int to) throws ReadError {
        Scan sc = scan(disk, from, to);
        if (from > sc.total) throw new ReadError("--start_line " + from + " exceeds file length (" + sc.total + " lines)");
        int end = Math.min(to, sc.total);
        return new Slice(from, end, sc.total, sc.lines);
    }

    /** The first {@code maxLines} lines (0 = all); {@code total} counts the whole file. An empty file gives from 1, to 0. */
    public static Slice head(Path disk, int maxLines) throws ReadError {
        Scan sc = scan(disk, 1, maxLines > 0 ? maxLines : Integer.MAX_VALUE);
        int end = maxLines > 0 ? Math.min(maxLines, sc.total) : sc.total;
        return new Slice(1, end, sc.total, sc.lines);
    }

    private record Scan(int total, List<String> lines) { }

    /**
     * Reads the UTF-8 view of the file once and scans it for line ends like {@code BufferedReader.readLine}
     * (LF, CR, CRLF; no empty last line after a final line end). Only lines {@code from}..{@code to} are decoded;
     * the others are only counted (ticket 3012). UTF-8 continuation bytes never equal 0x0A or 0x0D.
     */
    private static Scan scan(Path disk, int from, int to) throws ReadError {
        if (!Files.isRegularFile(disk)) throw new ReadError("File not found on disk: " + disk);
        byte[] b;
        try {
            b = TextFileReader.readUtf8(disk);
        } catch (IOException e) {
            throw new ReadError("Cannot read file: " + e.getMessage());
        }
        List<String> lines = new ArrayList<>();
        int n = b.length;
        int lineNo = 0;
        int start = 0;
        int i = 0;
        while (start < n) {
            while (i < n && b[i] != '\n' && b[i] != '\r') i++;
            lineNo++;
            if (lineNo >= from && lineNo <= to) lines.add(new String(b, start, i - start, StandardCharsets.UTF_8));
            if (i < n && b[i] == '\r' && i + 1 < n && b[i + 1] == '\n') i++;
            i++;
            start = i;
        }
        return new Scan(lineNo, lines);
    }

    /**
     * Header: {@code path:}, optional {@code uid:} line, then {@code lines: a-b}; with {@code showTotal} the line
     * reads {@code lines: a-b of T}, plus {@code (truncated)} when {@code truncated}. Ends with a blank line.
     */
    public static void printHeader(ConsoleOutput console, String path, String uidLine, Slice slice,
                                   boolean showTotal, boolean truncated) {
        console.println("path: " + path);
        if (uidLine != null) console.println("uid: " + uidLine);
        console.println("lines: " + slice.from() + "-" + slice.to()
            + (showTotal ? " of " + slice.total() + (truncated ? " (truncated)" : "") : ""));
        console.println();
    }

    /** Prints the slice lines, numbered ({@link #number}) or raw. */
    public static void printLines(ConsoleOutput console, Slice slice, boolean numbered) {
        console.print(number(slice.lines(), slice.from(), numbered));
    }

    /** Footer text for a slice cut at max_lines. */
    public static String truncationNotice(Slice slice) {
        return "Truncated at " + slice.to() + "/" + slice.total()
            + " lines. Raise --max_lines or use start_line/end_line for a specific range.";
    }

    /** Ticket 3013 footer of read_file_lines for a slice cut at max_lines; {@code fileUid} is the file's UID. */
    public static String truncationFooter(Slice slice, String fileUid) {
        return "Truncated at " + slice.to() + " of " + slice.total() + " lines. Use " + PN.read_file_lines + "(uid=" + fileUid
            + ", start_line=" + (slice.to() + 1) + ") for more.";
    }

    /** One line per element, {@code "N: text"} with numbers right-aligned to the last line number (or raw), each ended by a newline. */
    public static String number(List<String> lines, int from, boolean numbered) {
        StringBuilder sb = new StringBuilder();
        int width = String.valueOf(from + lines.size() - 1).length();
        int n = from;
        for (String line : lines) {
            sb.append(numbered ? String.format("%" + width + "d: %s", n, line) : line).append('\n');
            n++;
        }
        return sb.toString();
    }
}
