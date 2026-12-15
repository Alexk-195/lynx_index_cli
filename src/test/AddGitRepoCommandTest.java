// @file_purpose Tests for add_git_repo: clone of a local test repo, source + git auto-refresh row, validation without side effects, failing clone cleanup (ticket 2940)
// @keywords add_git_repo GitUpdater clone git init file url cron interval skip_refresh checkout folder auto_refresh update_type
import lynxindex.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/** No network: the "remote" is a repository created by the test with git init in a temp folder. */
@org.junit.jupiter.api.Tag("slow")
public class AddGitRepoCommandTest {

    @TempDir
    Path tempDir;

    private Path repo;
    private Path checkouts;
    private ByteArrayOutputStream baos;
    private LynxIndexCLI cli;
    private final List<String> created = new ArrayList<>();

    @BeforeEach
    void setUp() throws Exception {
        Database.initialize(new LynxIndexConfiguration(), tempDir.resolve("test.db").toString());
        baos = new ByteArrayOutputStream();
        cli = new LynxIndexCLI();
        cli.initialize();
        cli.setConsole(new ConsoleOutput(new PrintStream(baos), false));
        checkouts = tempDir.resolve("checkouts");

        repo = tempDir.resolve("origin_repo.git");
        Files.createDirectories(repo);
        git(repo, "init", "-b", "main");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 30; i++) sb.append("// line ").append(i).append(" of the sample file\n");
        Files.writeString(repo.resolve("a.c"), sb + "int a(void) { return 1; }\n");
        Files.writeString(repo.resolve("b.c"), sb + "int b(void) { return 2; }\n");
        git(repo, "add", "-A");
        git(repo, "-c", "user.name=t", "-c", "user.email=t@example.invalid", "commit", "-m", "first");
    }

    @AfterEach
    void tearDown() {
        for (String name : created) {
            try { run("remove_source", name); } catch (RuntimeException e) { /* best effort */ }
        }
        if (cli != null) cli.close();
        if (Database.isInitialized()) Database.close();
    }

    private static String git(Path dir, String... args) throws Exception {
        List<String> cmd = new ArrayList<>(List.of("git"));
        cmd.addAll(List.of(args));
        Process p = new ProcessBuilder(cmd).directory(dir.toFile()).redirectErrorStream(true).start();
        String out = new String(p.getInputStream().readAllBytes());
        assertTrue(p.waitFor(60, TimeUnit.SECONDS));
        assertEquals(0, p.exitValue(), "git " + String.join(" ", args) + " failed: " + out);
        return out;
    }

    private String run(String... args) {
        baos.reset();
        cli.setExitCode(0);
        cli.initializeArgs(args);
        cli.runNonInteractive();
        return baos.toString();
    }

    private String uniqueName(String base) {
        String n = base + "_" + System.nanoTime();
        created.add(n);
        return n;
    }

    private String fileUrl() {
        return "file://" + repo.toAbsolutePath();
    }

    private Projects.Entry project(String name) throws Exception {
        return new Projects(Database.getConnection()).findByName(name);
    }

    private List<AutoRefresh.Entry> rows(Projects.Entry p) throws Exception {
        return new AutoRefresh(Database.getConnection()).listBySource(p.id());
    }

    private long fileCount(String name) throws Exception {
        for (Projects.SourceSummary s : new Projects(Database.getConnection()).listAllWithCounts()) {
            if (s.name().equals(name)) return s.fileCount();
        }
        return -1;
    }

    private int sourceCount() throws Exception {
        return new Projects(Database.getConnection()).listAllWithCounts().size();
    }

    @Test
    void addGitRepo_localRepo_clonesRegistersSchedulesAndIndexes() throws Exception {
        String name = uniqueName("gitsrc");
        String out = run("add_git_repo", fileUrl(), "--source", name, "--dir", checkouts.toString(),
            "--description", "sample");

        assertEquals(0, cli.getExitCode(), out);
        assertTrue(Files.isDirectory(checkouts.resolve(name).resolve(".git")), "clone must exist. " + out);
        Projects.Entry p = project(name);
        assertNotNull(p, out);
        assertEquals(checkouts.resolve(name).toString(), p.path());
        List<AutoRefresh.Entry> rows = rows(p);
        assertEquals(1, rows.size(), out);
        assertEquals("git", rows.get(0).updateType());
        assertTrue(rows.get(0).isCron());
        assertEquals("@daily", rows.get(0).cron(), "default schedule");
        assertTrue(fileCount(name) >= 2, "files must be indexed. " + out);
        assertTrue(out.contains("source_list"), "summary names the next command. " + out);
        assertTrue(out.contains(name), out);
    }

    @Test
    void addGitRepo_interval_storesIntervalRow() throws Exception {
        String name = uniqueName("gitint");
        String out = run("add_git_repo", fileUrl(), "--source", name, "--dir", checkouts.toString(),
            "--interval", "300", "--skip_refresh", "true");

        assertEquals(0, cli.getExitCode(), out);
        List<AutoRefresh.Entry> rows = rows(project(name));
        assertEquals(1, rows.size());
        assertFalse(rows.get(0).isCron());
        assertEquals(300, rows.get(0).intervalS());
        assertEquals("git", rows.get(0).updateType());
        assertEquals(0, fileCount(name), "skip_refresh indexes nothing");
    }

    @Test
    void addGitRepo_cronGiven_storesCron() throws Exception {
        String name = uniqueName("gitcron");
        String out = run("add_git_repo", fileUrl(), "--source", name, "--dir", checkouts.toString(),
            "--cron", "0 1/6 * * *", "--skip_refresh", "true");

        assertEquals(0, cli.getExitCode(), out);
        assertEquals("0 1/6 * * *", rows(project(name)).get(0).cron());
    }

    @Test
    void addGitRepo_defaultName_isRepoNameWithoutDotGit_andDefaultFolderIsNextToDatabase() throws Exception {
        String out = run("add_git_repo", repo.toString(), "--skip_refresh", "true");
        created.add("origin_repo");

        assertEquals(0, cli.getExitCode(), out);
        assertNotNull(project("origin_repo"), out);
        assertTrue(Files.isDirectory(tempDir.resolve("repos").resolve("origin_repo").resolve(".git")),
            "default checkout folder is 'repos' next to the database file. " + out);
    }

    @Test
    void addGitRepo_configOverride_isUsedAndRelativeResolvedAgainstDatabaseFolder() throws Exception {
        cli.getConfig().git_checkout_dir = "mirror";
        String name = uniqueName("gitcfg");
        String out = run("add_git_repo", fileUrl(), "--source", name, "--skip_refresh", "true");

        assertEquals(0, cli.getExitCode(), out);
        assertTrue(Files.isDirectory(tempDir.resolve("mirror").resolve(name).resolve(".git")), out);
    }

    @Test
    void addGitRepo_validationErrors_changeNothing() throws Exception {
        String name = uniqueName("gitval");
        int before = sourceCount();

        run("add_git_repo", "-bad", "--source", name, "--dir", checkouts.toString());
        assertEquals(1, cli.getExitCode(), "leading dash");
        run("add_git_repo", "ftp://example.invalid/x.git", "--source", name, "--dir", checkouts.toString());
        assertEquals(1, cli.getExitCode(), "unsupported scheme");
        run("add_git_repo", fileUrl(), "--source", name, "--dir", checkouts.toString(), "--cron", "@daily", "--interval", "300");
        assertEquals(1, cli.getExitCode(), "both cron and interval");
        run("add_git_repo", fileUrl(), "--source", name, "--dir", checkouts.toString(), "--interval", "10");
        assertEquals(1, cli.getExitCode(), "interval below 60");
        run("add_git_repo", fileUrl(), "--source", name, "--dir", checkouts.toString(), "--cron", "not a cron");
        assertEquals(1, cli.getExitCode(), "bad cron");
        run("add_git_repo", fileUrl(), "--source", name, "--dir", checkouts.toString(), "--depth", "0");
        assertEquals(1, cli.getExitCode(), "bad depth");

        assertEquals(before, sourceCount());
        assertFalse(Files.exists(checkouts), "nothing was cloned or created");
    }

    @Test
    void addGitRepo_existingSource_isRefusedWithoutCloning() throws Exception {
        String name = uniqueName("gitdup");
        Path other = tempDir.resolve("other");
        Files.createDirectories(other);
        run("add_source", other.toString(), "--source", name, "--skip_index", "true");
        assertEquals(0, cli.getExitCode());

        String out = run("add_git_repo", fileUrl(), "--source", name, "--dir", checkouts.toString());

        assertEquals(1, cli.getExitCode(), out);
        assertTrue(out.contains("already exists"), out);
        assertFalse(Files.exists(checkouts));
        assertEquals(0, rows(project(name)).size());
    }

    @Test
    void addGitRepo_nonEmptyTargetFolder_isRefusedAndKept() throws Exception {
        String name = uniqueName("gitfull");
        Path target = checkouts.resolve(name);
        Files.createDirectories(target);
        Files.writeString(target.resolve("keep.txt"), "mine");

        String out = run("add_git_repo", fileUrl(), "--source", name, "--dir", checkouts.toString());

        assertEquals(1, cli.getExitCode(), out);
        assertNull(project(name));
        assertTrue(Files.exists(target.resolve("keep.txt")), "an existing folder is never touched");
    }

    @Test
    void addGitRepo_emptyTargetFolder_isUsedAndKept() throws Exception {
        String name = uniqueName("gitempty");
        Files.createDirectories(checkouts.resolve(name));

        String out = run("add_git_repo", fileUrl(), "--source", name, "--dir", checkouts.toString(), "--skip_refresh", "true");

        assertEquals(0, cli.getExitCode(), out);
        assertTrue(Files.isDirectory(checkouts.resolve(name).resolve(".git")));
    }

    @Test
    void addGitRepo_failingClone_addsNothingAndLeavesNoFolder() throws Exception {
        String name = uniqueName("gitfail");
        String missing = "file://" + tempDir.resolve("no_such_repo").toAbsolutePath();

        String out = run("add_git_repo", missing, "--source", name, "--dir", checkouts.toString());

        assertEquals(1, cli.getExitCode(), out);
        assertTrue(out.contains("clone failed"), out);
        assertNull(project(name));
        assertFalse(Files.exists(checkouts.resolve(name)), "created target is removed");
        assertFalse(Files.exists(checkouts), "created, now empty base folder is removed");
    }

    @Test
    void addGitRepo_branchAndDepth_areHonoured() throws Exception {
        git(repo, "checkout", "-b", "side");
        Files.writeString(repo.resolve("side_only.c"), "int side(void) { return 3; }\n");
        git(repo, "add", "-A");
        git(repo, "-c", "user.name=t", "-c", "user.email=t@example.invalid", "commit", "-m", "second");
        git(repo, "checkout", "main");
        String name = uniqueName("gitbr");

        String out = run("add_git_repo", fileUrl(), "--source", name, "--dir", checkouts.toString(),
            "--branch", "side", "--depth", "1", "--skip_refresh", "true");

        assertEquals(0, cli.getExitCode(), out);
        Path clone = checkouts.resolve(name);
        assertTrue(Files.exists(clone.resolve("side_only.c")), "branch checked out");
        assertEquals("1", git(clone, "rev-list", "--count", "HEAD").trim(), "shallow clone");
    }

    @Test
    void addGitRepo_unknownBranch_failsCleanly() throws Exception {
        String name = uniqueName("gitnobr");

        String out = run("add_git_repo", fileUrl(), "--source", name, "--dir", checkouts.toString(), "--branch", "nope");

        assertEquals(1, cli.getExitCode(), out);
        assertNull(project(name));
        try (Stream<Path> s = Files.exists(checkouts) ? Files.list(checkouts) : Stream.empty()) {
            assertEquals(0, s.count(), "no leftover folder");
        }
    }
}
