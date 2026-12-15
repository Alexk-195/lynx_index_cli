// @file_purpose Resolves the git HEAD revision (with -dirty marker) of a directory for source provenance
// @keywords git revision HEAD SHA dirty rev-parse status porcelain provenance ProcessBuilder timeout

package lynxindex.refresh;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

public final class GitRevision {
    private GitRevision() {}

    /**
     * Returns the git HEAD SHA for the given directory, or null if the directory is not a
     * git work-tree or git is unavailable. Appends "-dirty" when the working tree has
     * uncommitted changes (staged or unstaged, excluding untracked files) — recorded as-is
     * so callers can detect "indexed from a non-clean tree". Untracked files are NOT
     * counted as dirty because they are not part of the commit and do not affect what git
     * tracks as the revision.
     */
    public static String resolveGitRevision(Path dir) {
        try {
            String sha = runGit(dir, "rev-parse", "HEAD");
            if (sha == null) return null;
            sha = sha.trim();
            String status = runGit(dir, "status", "--porcelain");
            boolean dirty = status != null && !status.isBlank();
            return dirty ? sha + "-dirty" : sha;
        } catch (Exception e) {
            return null;
        }
    }

    private static String runGit(Path dir, String... args) {
        try {
            String[] cmd = new String[args.length + 1];
            cmd[0] = "git";
            System.arraycopy(args, 0, cmd, 1, args.length);
            Process proc = new ProcessBuilder(cmd)
                .directory(dir.toFile())
                .redirectError(ProcessBuilder.Redirect.DISCARD)
                .start();
            // Drain stdout before waiting: output larger than the pipe buffer (~64 KB, e.g.
            // `status --porcelain` on a tree with many untracked files) would otherwise block git
            // until the timeout fires and the revision is lost. The timeout still bounds a git
            // that hangs without writing.
            proc.getOutputStream().close();
            final Process p = proc;
            Thread killer = new Thread(() -> {
                try {
                    if (!p.waitFor(10, TimeUnit.SECONDS)) p.destroyForcibly();
                } catch (InterruptedException ignored) {
                    p.destroyForcibly();
                }
            }, "git-timeout");
            killer.setDaemon(true);
            killer.start();
            byte[] out = proc.getInputStream().readAllBytes();
            if (!proc.waitFor(10, TimeUnit.SECONDS)) { proc.destroyForcibly(); return null; }
            if (proc.exitValue() != 0) return null;
            return new String(out, StandardCharsets.UTF_8);
        } catch (Exception e) {
            return null;
        }
    }
}
