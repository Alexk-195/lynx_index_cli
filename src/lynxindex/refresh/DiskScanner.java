// @file_purpose Walks a source directory tree, applying VCS/.do_not_index/binary/size filters, for refresh
// @keywords scan walk walkFileTree DiskFile filter binary oversized VCS do_not_index symlink mtime unchanged skip counters

package lynxindex.refresh;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.LinkedHashMap;
import java.util.Map;

import lynxindex.CancelToken;
import lynxindex.CancelledException;
import lynxindex.ConsoleOutput;
import lynxindex.CorpusFilter;
import lynxindex.Nodes;

public final class DiskScanner {
    private DiskScanner() {}

    /** A file accepted by the walk, with the size and mtime (epoch seconds) the walk saw. */
    public record DiskFile(Path path, long size, long mtime) {}

    /** A file the walk saw but did not accept (BINARY or TOO_LARGE); it keeps a name-only node (ticket 2720). */
    public record SkippedFile(Path path, long size, long mtime, CorpusFilter.SkipReason reason) {}

    /**
     * Accepted files by node path, the skipped files by node path, plus the counts of what the walk
     * skipped. VCS directories and {@code .do_not_index} subtrees are pruned whole and have no nodes.
     */
    public record ScanResult(Map<String, DiskFile> diskFiles, Map<String, SkippedFile> skippedFiles,
                             int skippedBinary, int skippedLarge, int skippedVcsDirs) {}

    /**
     * Walks {@code scanRoot}; node paths are computed relative to {@code walkRoot} (the project
     * root) so scoped and whole-source runs agree on the "&lt;source&gt;/&lt;rel&gt;" scheme.
     */
    public static ScanResult scan(Path walkRoot, Path scanRoot, String sourceName, long maxSizeBytes,
                                  Map<String, Nodes.Entry> indexedFiles,
                                  RefreshProgress progress, ConsoleOutput console) throws IOException {
        Map<String, DiskFile> diskFiles = new LinkedHashMap<>();
        Map<String, SkippedFile> skippedFiles = new LinkedHashMap<>();
        final int[] skipCounters = {0, 0, 0}; // [binary, large, vcsDirs]
        // The walk writes nothing, so it may stop anywhere when the request is cancelled (#1973).
        final CancelToken cancel = CancelToken.current();
        Files.walkFileTree(scanRoot, new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                if (cancel.isCancelled()) {
                    throw new CancelledException("stopped while scanning '" + sourceName
                        + "' (" + diskFiles.size() + " file(s) found); no file was changed");
                }
                String name = dir.getFileName() == null ? "" : dir.getFileName().toString();
                if (!dir.equals(scanRoot) && CorpusFilter.isVcsDir(name)) {
                    skipCounters[2]++;
                    return FileVisitResult.SKIP_SUBTREE;
                }
                // .do_not_index marker: skip this folder and everything below it. Files already
                // indexed there are no longer found on disk, so the prune pass removes them.
                if (CorpusFilter.hasNoIndexMarker(dir)) {
                    skipCounters[2]++;
                    return FileVisitResult.SKIP_SUBTREE;
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                // Skip symlinks — FOLLOW_LINKS is not set, so symlinks to dirs appear here.
                if (attrs.isSymbolicLink()) return FileVisitResult.CONTINUE;
                long size = attrs.size();
                long mtime = attrs.lastModifiedTime().toMillis() / 1000L;
                String rel = walkRoot.relativize(file).toString().replace('\\', '/');
                String nodePath = sourceName + "/" + rel;
                // The binary probe opens the file and reads up to 8 KB. An indexed file whose
                // size and mtime are unchanged was text when it was indexed and is skipped by
                // the mtime pre-filter anyway, so it is accepted without opening it — a no-op
                // run then costs one stat per file instead of one open+read per file.
                Nodes.Entry indexed = indexedFiles.get(nodePath);
                // A skipped node is never shortcut: its limit or content may have changed (#2720).
                boolean unchanged = indexed != null && indexed.stateId() != Nodes.STATE_SKIPPED
                    && Long.valueOf(size).equals(indexed.sizeBytes())
                    && Long.valueOf(mtime).equals(indexed.mtime());
                CorpusFilter.SkipReason reason;
                if (maxSizeBytes > 0 && size > maxSizeBytes) reason = CorpusFilter.SkipReason.TOO_LARGE;
                else if (unchanged) reason = CorpusFilter.SkipReason.ACCEPTED;
                else reason = CorpusFilter.filterFile(file, size, maxSizeBytes);
                switch (reason) {
                    case BINARY   -> {
                        skipCounters[0]++;
                        skippedFiles.put(nodePath, new SkippedFile(file, size, mtime, reason));
                    }
                    case TOO_LARGE -> {
                        skipCounters[1]++;
                        skippedFiles.put(nodePath, new SkippedFile(file, size, mtime, reason));
                    }
                    default -> {
                        diskFiles.put(nodePath, new DiskFile(file, size, mtime));
                        progress.report("scanning", diskFiles.size(), -1, "files");
                        progress.tick(diskFiles.size() + " file(s) found");
                    }
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path file, IOException exc) {
                console.printWarning("cannot access " + file + ": " + exc.getMessage());
                return FileVisitResult.CONTINUE;
            }
        });
        return new ScanResult(diskFiles, skippedFiles, skipCounters[0], skipCounters[1], skipCounters[2]);
    }
}
