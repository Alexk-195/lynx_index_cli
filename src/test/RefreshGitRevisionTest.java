// @file_purpose Tests for refresh git provenance: projects.source_revision follows HEAD and flags a dirty work tree
// @keywords refresh git revision HEAD SHA dirty source_revision provenance
import lynxindex.*;
import org.junit.jupiter.api.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.sql.Statement;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

@org.junit.jupiter.api.Tag("slow")
public class RefreshGitRevisionTest extends RefreshTestBase {

    // -------------------------------------------------------------------------
    // Git provenance: projects.source_revision follows the work tree
    // -------------------------------------------------------------------------

    /** Runs git in {@code dir}; returns trimmed stdout, or null when git fails or is absent. */
    private static String git(Path dir, String... args) {
        try {
            String[] cmd = new String[args.length + 1];
            cmd[0] = "git";
            System.arraycopy(args, 0, cmd, 1, args.length);
            Process p = new ProcessBuilder(cmd).directory(dir.toFile()).start();
            if (!p.waitFor(15, java.util.concurrent.TimeUnit.SECONDS)) { p.destroyForcibly(); return null; }
            String out = new String(p.getInputStream().readAllBytes(),
                                    java.nio.charset.StandardCharsets.UTF_8).trim();
            return p.exitValue() == 0 ? out : null;
        } catch (Exception e) {
            return null;
        }
    }

    /** Creates a git work tree with one commit; returns its directory, or null if git is unusable. */
    private Path initGitRepo() throws Exception {
        Path repo = tempDir.resolve("gitrepo");
        Files.createDirectory(repo);
        Files.writeString(repo.resolve("a.c"), makeLargeContent(2048));
        if (git(repo, "init") == null) return null;
        git(repo, "config", "user.email", "test@example.com");
        git(repo, "config", "user.name", "Test");
        git(repo, "add", "-A");
        git(repo, "commit", "-m", "first");
        return git(repo, "rev-parse", "HEAD") != null ? repo : null;
    }

    /**
     * refresh records the work tree's HEAD in projects.source_revision, so an indexed source
     * says which commit it was built from.
     */
    @Test
    void refresh_recordsGitHeadRevision() throws Exception {
        Path repo = initGitRepo();
        org.junit.jupiter.api.Assumptions.assumeTrue(repo != null,
            "git not usable in this environment — skipping revision test");

        run("refresh", "--dir", repo.toString(), "--source", "gitproj");

        assertEquals(git(repo, "rev-parse", "HEAD"), projects.findByName("gitproj").sourceRevision(),
            "refresh must store the HEAD SHA of the indexed work tree");
    }

    /**
     * A later refresh must move the recorded revision to the new HEAD, and mark a work tree with
     * uncommitted tracked changes as -dirty — otherwise the stored provenance silently rots.
     */
    @Test
    void refresh_updatesRevisionOnNewCommit_andFlagsDirtyTree() throws Exception {
        Path repo = initGitRepo();
        org.junit.jupiter.api.Assumptions.assumeTrue(repo != null,
            "git not usable in this environment — skipping revision test");
        run("refresh", "--dir", repo.toString(), "--source", "gitproj");
        String first = projects.findByName("gitproj").sourceRevision();

        Files.writeString(repo.resolve("a.c"), makeLargeContent(3072));
        git(repo, "add", "-A");
        git(repo, "commit", "-m", "second");
        String second = git(repo, "rev-parse", "HEAD");
        assertNotEquals(first, second, "Precondition: the commit created a new HEAD");

        run("refresh", "--source", "gitproj");
        assertEquals(second, projects.findByName("gitproj").sourceRevision(),
            "refresh must move the recorded revision to the new HEAD");

        // Uncommitted change to a tracked file → HEAD is no longer what is indexed
        Files.writeString(repo.resolve("a.c"), makeLargeContent(4096));
        run("refresh", "--source", "gitproj");
        assertEquals(second + "-dirty", projects.findByName("gitproj").sourceRevision(),
            "an unclean work tree must be recorded as -dirty");
    }

    /** A source that is not a git work tree simply has no revision — refresh must not fail. */
    @Test
    void refresh_nonGitDirectory_leavesRevisionNull() throws Exception {
        writeFile("plain.c", makeLargeContent(2048));
        run("refresh", "--dir", srcDir.toString(), "--source", "plainproj");

        assertNull(projects.findByName("plainproj").sourceRevision(),
            "A non-git source must have no recorded revision");
    }
}
