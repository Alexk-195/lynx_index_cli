// @file_purpose Pure static corpus file filter: VCS directory pruning, text/binary detection (TextProbe, rule R7), size ceiling for bulk indexing.
// @keywords SkipReason VCS_DIR BINARY TOO_LARGE isVcsDir hasNoIndexMarker NO_INDEX_MARKER .do_not_index isBinaryFile filterFile BINARY_PROBE_BYTES
package lynxindex;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;

/**
 * Stateless filter decisions for a bulk corpus walk. All methods are pure/static so
 * the logic is unit-testable without touching a real filesystem.
 *
 * <p>Defaults:
 * <ul>
 *   <li>Max file size: {@value #DEFAULT_MAX_FILE_SIZE_BYTES} bytes (512 KB)</li>
 *   <li>Text probe: first {@value #BINARY_PROBE_BYTES} bytes, see {@link TextProbe} (signature, NUL, printable ratio &gt;= 0.90)</li>
 *   <li>VCS dirs: .git, .svn, .hg, .bzr, CVS, SCCS, .cvs, _darcs</li>
 * </ul>
 */
public final class CorpusFilter {

    /** Outcome for a file or directory encountered during a tree walk. */
    public enum SkipReason {
        /** File is accepted for indexing. */
        ACCEPTED,
        /** Directory is a VCS metadata tree — skip the entire subtree. */
        VCS_DIR,
        /** File is not text: binary signature, NUL character or printable ratio below 90% in the probe window (ticket 2930). */
        BINARY,
        /** File exceeds the configured size ceiling. */
        TOO_LARGE
    }

    /** Default maximum file size in bytes (512 KB). */
    public static final long DEFAULT_MAX_FILE_SIZE_BYTES = 512L * 1024;

    /** Bytes sampled for binary detection. */
    public static final int BINARY_PROBE_BYTES = 8192;

    /** Directory names that mark version-control metadata trees. */
    public static final Set<String> VCS_DIR_NAMES = Set.of(
        ".git", ".svn", ".hg", ".bzr", "CVS", "SCCS", ".cvs", "_darcs"
    );

    private CorpusFilter() {}

    /** A directory containing a file with this name is excluded from indexing, with its subtree. */
    public static final String NO_INDEX_MARKER = ".do_not_index";

    /** Returns true if {@code dir} contains the {@link #NO_INDEX_MARKER} file. */
    public static boolean hasNoIndexMarker(Path dir) {
        return Files.isRegularFile(dir.resolve(NO_INDEX_MARKER));
    }

    /**
     * Returns true if {@code dirName} is a VCS metadata directory that should be skipped.
     * Callers should skip the entire subtree when this returns true.
     */
    public static boolean isVcsDir(String dirName) {
        return VCS_DIR_NAMES.contains(dirName);
    }

    /**
     * Decides whether to accept or skip a regular file based on size and binary content.
     * Does NOT check VCS-dir ancestry — callers prune those directories before descending.
     *
     * @param file         path to the file (used for binary probe I/O)
     * @param sizeBytes    file size in bytes (from filesystem attrs — avoids a second stat)
     * @param maxSizeBytes size ceiling; pass 0 to disable the size check
     * @return {@link SkipReason#ACCEPTED}, {@link SkipReason#BINARY} or {@link SkipReason#TOO_LARGE}
     */
    public static SkipReason filterFile(Path file, long sizeBytes, long maxSizeBytes) {
        if (maxSizeBytes > 0 && sizeBytes > maxSizeBytes) {
            return SkipReason.TOO_LARGE;
        }
        TextProbe.Verdict v = probeFile(file);
        if (v != null && !v.text()) return SkipReason.BINARY;
        return SkipReason.ACCEPTED;
    }

    /** The skip reason a failing verdict maps to: BINARY for non-text, null for text (any encoding). */
    public static SkipReason skipReasonOf(TextProbe.Verdict v) {
        if (!v.text()) return SkipReason.BINARY;
        return null;
    }

    /**
     * Probes the first {@value #BINARY_PROBE_BYTES} bytes of the file with {@link TextProbe#probe}.
     * Returns null on I/O error so callers don't silently drop unreadable text files.
     */
    public static TextProbe.Verdict probeFile(Path file) {
        try (InputStream in = Files.newInputStream(file)) {
            byte[] buf = in.readNBytes(BINARY_PROBE_BYTES + 1);
            boolean truncated = buf.length > BINARY_PROBE_BYTES;
            return TextProbe.probe(buf, Math.min(buf.length, BINARY_PROBE_BYTES), truncated);
        } catch (IOException ignored) {
            // Treat unreadable files as text; the content-read step will fail and skip them.
            return null;
        }
    }

    /** Returns true if the file is not accepted as text (binary, or UTF-16/32), see {@link #probeFile}. */
    public static boolean isBinaryFile(Path file) {
        TextProbe.Verdict v = probeFile(file);
        return v != null && !v.text();
    }

    /**
     * Returns true if the byte sample is not text — avoids a second file open when the caller already
     * has the bytes. A sample of {@value #BINARY_PROBE_BYTES} bytes or more counts as the head of a longer file.
     */
    public static boolean isBinarySample(byte[] sample, int length) {
        TextProbe.Verdict v = TextProbe.probe(sample, length, length >= BINARY_PROBE_BYTES);
        return !v.text();
    }
}
