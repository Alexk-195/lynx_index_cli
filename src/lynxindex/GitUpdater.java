// @file_purpose Runs `git pull --ff-only` and `git clone` with timeout and no credential prompt, for auto_refresh update_type 'git' (ticket 1740) and add_git_repo (ticket 2940)
// @keywords GitUpdater git clone pull ff-only timeout GIT_TERMINAL_PROMPT update_type auto_refresh headRevision PullResult
package lynxindex;

import lynxindex.refresh.GitRevision;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

/**
 * Small wrapper around the git CLI used by {@link AutoRefreshTask} to bring a clone up to date
 * before a scheduled refresh. Never prompts for credentials, never creates merge commits
 * ({@code --ff-only}) and is bounded by a timeout.
 */
public final class GitUpdater {

    /** Default upper bound for one {@code git pull}. */
    public static final long DEFAULT_TIMEOUT_S = 120;

    /** Outcome of a pull: {@code ok} true on exit code 0, else {@code message} holds a short reason. */
    public record PullResult(boolean ok, String message) {}

    private GitUpdater() {}

    public static PullResult pull(Path dir) {
        return pull(dir, DEFAULT_TIMEOUT_S);
    }

    /** Runs {@code git pull --ff-only} in {@code dir}; never throws. */
    public static PullResult pull(Path dir, long timeoutSeconds) {
        return run(java.util.List.of("git", "pull", "--ff-only"), dir, timeoutSeconds, "git-pull-timeout");
    }

    /** Default upper bound for one {@code git clone} (a full clone of a large repository takes minutes). */
    public static final long DEFAULT_CLONE_TIMEOUT_S = 1800;

    /**
     * Runs {@code git clone [--depth n] [--branch b] -- url target} (ticket 2940), with the same
     * never-prompt environment and timeout handling as {@link #pull}; never throws. {@code target}'s
     * parent directory must exist. {@code depth} null or {@code <= 0} and {@code branch} null or blank
     * mean a full clone of the default branch.
     */
    public static PullResult clone(String url, Path target, String branch, Integer depth, long timeoutSeconds) {
        java.util.List<String> cmd = new java.util.ArrayList<>(java.util.List.of("git", "clone"));
        if (depth != null && depth > 0) { cmd.add("--depth"); cmd.add(String.valueOf(depth)); }
        if (branch != null && !branch.isBlank()) { cmd.add("--branch"); cmd.add(branch.trim()); }
        cmd.add("--");
        cmd.add(url);
        cmd.add(target.toString());
        Path parent = target.toAbsolutePath().getParent();
        return run(cmd, parent, timeoutSeconds, "git-clone-timeout");
    }

    private static PullResult run(java.util.List<String> cmd, Path dir, long timeoutSeconds, String threadName) {
        Process proc = null;
        java.util.concurrent.atomic.AtomicBoolean timedOut = new java.util.concurrent.atomic.AtomicBoolean();
        try {
            ProcessBuilder pb = new ProcessBuilder(cmd)
                .directory(dir.toFile())
                .redirectErrorStream(true);
            pb.environment().put("GIT_TERMINAL_PROMPT", "0");
            pb.environment().put("GIT_ASKPASS", "true");
            pb.environment().put("GIT_SSH_COMMAND", "ssh -o BatchMode=yes");
            proc = pb.start();
            proc.getOutputStream().close();
            final Process p = proc;
            Thread killer = new Thread(() -> {
                try {
                    if (!p.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                        timedOut.set(true);
                        // ssh / git-remote-* children hold the output pipe open; kill them too.
                        p.descendants().forEach(ProcessHandle::destroyForcibly);
                        p.destroyForcibly();
                    }
                } catch (InterruptedException e) {
                    p.destroyForcibly();
                }
            }, threadName);
            killer.setDaemon(true);
            killer.start();
            String out = new String(proc.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            proc.waitFor();
            killer.interrupt();
            if (timedOut.get()) return new PullResult(false, "timeout after " + timeoutSeconds + "s");
            if (proc.exitValue() == 0) return new PullResult(true, "");
            return new PullResult(false, lastLine(out, "git exit " + proc.exitValue()));
        } catch (IOException e) {
            return new PullResult(false, e.getMessage() != null ? e.getMessage() : "git not available");
        } catch (InterruptedException e) {
            if (proc != null) proc.destroyForcibly();
            Thread.currentThread().interrupt();
            return new PullResult(false, "interrupted");
        }
    }

    /** Current HEAD SHA (with "-dirty" suffix for an unclean tree), or null if not a git work-tree. */
    public static String headRevision(Path dir) {
        return GitRevision.resolveGitRevision(dir);
    }

    private static String lastLine(String out, String fallback) {
        String last = null;
        for (String line : out.split("\\R")) {
            if (!line.isBlank()) last = line.trim();
        }
        return last != null ? last : fallback;
    }
}
