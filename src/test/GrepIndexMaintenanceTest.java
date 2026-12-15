// @file_purpose Tests of the grep index maintenance (ticket 3023): pending triggers, refresh delta and first build, index_file, index_remove, remove_source, rename, skipped and error files, crash safety, merge, grep_index status/build/drop/verify, index versus scan equality.
// @keywords GrepIndexMaintenanceTest grep_index_pending triggers metadata only refresh delta segment superseded removed skipped binary too large error state index_file index_remove remove_source change_source rename crash pending survives exact scan equality status build drop merge verify fix hash mismatch ticket 3023
import lynxindex.*;
import org.junit.jupiter.api.*;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/** The grep index must describe the database: every node it may be wrong for is pending, and refresh keeps it current. */
@Tag("slow")
public class GrepIndexMaintenanceTest extends RefreshTestBase {

    // ---------------------------------------------------------------- helpers

    private long pid(String source) throws Exception {
        Projects.Entry p = projects.findByName(source);
        assertNotNull(p, "source " + source);
        return p.id();
    }

    private Path idxDir(String source) throws Exception { return GrepIndexMaintainer.dirFor(pid(source)); }

    private long scalar(String sql, Object... args) throws Exception {
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) ps.setObject(i + 1, args[i]);
            try (ResultSet rs = ps.executeQuery()) { return rs.next() ? rs.getLong(1) : 0; }
        }
    }

    private long pending(String source) throws Exception {
        return scalar("SELECT COUNT(*) FROM grep_index_pending WHERE project_id = ?", pid(source));
    }

    private Set<String> pendingPaths(String source) throws Exception {
        Set<String> out = new TreeSet<>();
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT n.path FROM grep_index_pending p JOIN nodes n ON n.id = p.node_id WHERE p.project_id = ?")) {
            ps.setLong(1, pid(source));
            try (ResultSet rs = ps.executeQuery()) { while (rs.next()) out.add(rs.getString(1)); }
        }
        return out;
    }

    private GrepIndexAdmin.VerifyResult verify(String source) throws Exception {
        return GrepIndexAdmin.verify(projects.findByName(source), true);
    }

    private void assertVerified(String source) throws Exception {
        GrepIndexAdmin.VerifyResult v = verify(source);
        assertTrue(v.ok(), v.toString());
        assertEquals("complete", v.state(), v.toString());
    }

    /** Files of the source (state not skipped) that contain the literal, found by reading every file on disk (the scan). */
    private Set<String> scan(String source, String lit) throws Exception {
        return matches(source, lit, null);
    }

    /** Same through the index: only candidates of the index and pending files are read. Equal to {@link #scan} when the index is exact. */
    private Set<String> viaIndex(String source, String lit) throws Exception {
        Path dir = idxDir(source);
        Set<Long> cand = new HashSet<>();
        try (GrepIndexStore store = GrepIndexStore.open(dir)) {
            assertNotNull(store, "index exists");
            assertTrue(store.isComplete(), "index complete");
            List<GrepIndexStore.Candidate> c = store.candidates(lit.getBytes(StandardCharsets.UTF_8), false, GrepIndexReader.DEFAULT_MAX_LISTS);
            assertNotNull(c);
            for (GrepIndexStore.Candidate x : c) cand.add(x.nodeId());
        }
        try (PreparedStatement ps = conn.prepareStatement("SELECT node_id FROM grep_index_pending WHERE project_id = ?")) {
            ps.setLong(1, pid(source));
            try (ResultSet rs = ps.executeQuery()) { while (rs.next()) cand.add(rs.getLong(1)); }
        }
        return matches(source, lit, cand);
    }

    private Set<String> matches(String source, String lit, Set<Long> only) throws Exception {
        Set<String> out = new TreeSet<>();
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT id, path FROM nodes WHERE project_id = ? AND type_id = 1 AND state_id <> 5")) {
            ps.setLong(1, pid(source));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    if (only != null && !only.contains(rs.getLong(1))) continue;
                    String path = rs.getString(2);
                    Path f = srcDir.resolve(GrepIndexMaintainer.relPath(path));
                    try {
                        if (new String(Files.readAllBytes(f), StandardCharsets.ISO_8859_1).contains(lit)) out.add(path);
                    } catch (java.io.IOException e) { /* gone or unreadable: no match, as in grep */ }
                }
            }
        }
        return out;
    }

    private void assertSameAsScan(String source, String... lits) throws Exception {
        for (String lit : lits) assertEquals(scan(source, lit), viaIndex(source, lit), "literal " + lit);
    }

    private void touch(Path f, long sec) throws Exception { Files.setLastModifiedTime(f, FileTime.fromMillis(sec * 1000L)); }

    private void refresh(String source) { run("refresh", "--dir", srcDir.toString(), "--source", source); }

    // ---------------------------------------------------------------- triggers

    @Test
    void triggersFireOnContentStateAndDeleteButNotOnMetadataOnly() throws Exception {
        Projects.Entry p = projects.ensureWithRootNode("t", srcDir.toString(), nodes);
        Statement st = conn.createStatement();
        st.execute("DELETE FROM grep_index_pending");
        Nodes.UpsertResult r = nodes.addOrUpdate(p.id(), p.rootNodeId(), Nodes.TYPE_FILE, "t/a.c", 10L, 100L);
        long id = r.entry().id();
        assertEquals(1, scalar("SELECT COUNT(*) FROM grep_index_pending WHERE node_id = ?", id), "insert fires");
        // a directory node never fires
        Nodes.UpsertResult d = nodes.addOrUpdate(p.id(), p.rootNodeId(), Nodes.TYPE_DIR, "t/sub", null, null);
        assertEquals(0, scalar("SELECT COUNT(*) FROM grep_index_pending WHERE node_id = ?", d.entry().id()));

        st.execute("DELETE FROM grep_index_pending");
        nodes.updateMetadataOnly(id, p.rootNodeId(), 200L);
        assertEquals(0, scalar("SELECT COUNT(*) FROM grep_index_pending"), "metadata-only update must not fire");
        nodes.setState(id, nodes.findById(id).stateId());
        nodes.setHash(id, nodes.findById(id).hash());
        assertEquals(0, scalar("SELECT COUNT(*) FROM grep_index_pending"), "writing the same values must not fire");

        nodes.setHash(id, 77L);
        assertEquals(1, scalar("SELECT COUNT(*) FROM grep_index_pending"), "hash change fires");
        st.execute("DELETE FROM grep_index_pending");
        nodes.setState(id, Nodes.STATE_ERROR);
        assertEquals(1, scalar("SELECT COUNT(*) FROM grep_index_pending"), "state change fires");
        st.execute("DELETE FROM grep_index_pending");
        nodes.addOrUpdate(p.id(), p.rootNodeId(), Nodes.TYPE_FILE, "t/a.c", 11L, 100L);
        assertEquals(1, scalar("SELECT COUNT(*) FROM grep_index_pending"), "size change fires");
        st.execute("DELETE FROM grep_index_pending");
        nodes.delete(id);
        assertEquals(1, scalar("SELECT COUNT(*) FROM grep_index_pending WHERE node_id = ?", id), "delete fires (row outlives the node)");
        assertEquals(p.id(), scalar("SELECT project_id FROM grep_index_pending WHERE node_id = ?", id));
    }

    @Test
    void metadataOnlyRefreshLeavesNothingPending() throws Exception {
        Path f = writeFile("m.c", "int meta_token = 1;\n");
        touch(f, 1_000_000_000L);
        refresh("m");
        assertEquals(0, pending("m"));
        touch(f, 2_000_000_000L);
        String out = run("refresh", "--dir", srcDir.toString(), "--source", "m");
        assertTrue(out.contains("meta_only=1"), out);
        assertEquals(0, pending("m"), "a metadata-only update must not make the file pending");
    }

    // ---------------------------------------------------------------- refresh: first build and deltas

    @Test
    void firstRefreshBuildsCompleteIndexAndClearsPending() throws Exception {
        writeFile("a.c", "int alpha_token;\n");
        writeNestedFile("sub/b.c", "int beta_token;\n");
        writeFile("c.txt", "gamma_token\n");
        refresh("s");
        assertEquals(0, pending("s"));
        assertVerified("s");
        GrepIndexAdmin.Status st = GrepIndexAdmin.status(projects.findByName("s"));
        assertEquals("complete", st.state());
        assertEquals(3, st.docs());
        assertSameAsScan("s", "alpha_token", "beta_token", "gamma_token", "int ", "nothing_here");
    }

    @Test
    void addChangeDeleteSequenceKeepsIndexEqualToScan() throws Exception {
        Path a = writeFile("a.c", "int alpha_token;\n");
        Path b = writeFile("b.c", "int beta_token;\n");
        touch(a, 1_000_000_000L);
        touch(b, 1_000_000_000L);
        refresh("s");
        assertVerified("s");

        // add
        writeFile("new.c", "int delta_token;\n");
        refresh("s");
        assertEquals(0, pending("s"));
        assertVerified("s");
        assertSameAsScan("s", "delta_token", "alpha_token");
        assertTrue(GrepIndexAdmin.status(projects.findByName("s")).segments() >= 2, "the delta is a new segment");

        // change: the old words disappear, new ones appear
        Files.writeString(a, "int epsilon_token; // changed\n");
        touch(a, 1_500_000_000L);
        refresh("s");
        assertEquals(0, pending("s"));
        assertVerified("s");
        assertSameAsScan("s", "alpha_token", "epsilon_token", "beta_token");
        assertEquals(Set.of("s/a.c"), scan("s", "epsilon_token"));

        // delete
        Files.delete(b);
        refresh("s");
        assertEquals(0, pending("s"));
        assertVerified("s");
        assertSameAsScan("s", "beta_token", "epsilon_token");
        assertEquals(2, GrepIndexAdmin.status(projects.findByName("s")).docs());
    }

    @Test
    void randomSequenceOfRefreshesStaysEqualToScan() throws Exception {
        Random rnd = new Random(3023);
        String[] words = {"foo_alpha", "bar_beta", "baz_gamma", "qux_delta", "zed_eps"};
        long t = 1_000_000_000L;
        refresh("r"); // empty source: complete empty index
        for (int round = 0; round < 12; round++) {
            for (int k = 0; k < 4; k++) {
                String name = "f" + rnd.nextInt(8) + ".c";
                Path f = srcDir.resolve(name);
                int op = rnd.nextInt(4);
                if (op == 0 && Files.exists(f)) Files.delete(f);
                else Files.writeString(f, "x " + words[rnd.nextInt(5)] + " " + words[rnd.nextInt(5)] + "\n// round " + round + "\n");
                if (Files.exists(f)) touch(f, t += 10);
            }
            refresh("r");
            assertEquals(0, pending("r"), "round " + round);
            assertVerified("r");
            assertSameAsScan("r", words);
        }
    }

    @Test
    void renameSourceKeepsTheIndexValid() throws Exception {
        writeFile("a.c", "int alpha_token;\n");
        refresh("old");
        long id = pid("old");
        run("change_source", "old", "--name", "newname");
        if (projects.findByName("newname") == null) { // argument spelling of the command
            fail("rename failed: " + baos);
        }
        assertEquals(id, pid("newname"));
        assertEquals(0, pending("newname"), "a rename changes no path relative to the root");
        assertVerified("newname");
        assertSameAsScan("newname", "alpha_token");
    }

    @Test
    void fileBecomingBinaryOrTooLargeLeavesTheIndex() throws Exception {
        Path a = writeFile("a.c", "int alpha_token;\n");
        Path b = writeFile("b.c", "int beta_token;\n");
        touch(a, 1_000_000_000L);
        touch(b, 1_000_000_000L);
        refresh("s");
        assertVerified("s");
        // a becomes binary (NUL bytes)
        Files.write(a, new byte[] {0, 1, 2, 0, 0, 3, 'a', 'l', 'p', 'h', 'a', '_', 't', 'o', 'k', 'e', 'n', 0, 0, 0});
        touch(a, 1_100_000_000L);
        refresh("s");
        assertEquals(Nodes.STATE_SKIPPED, nodes.findByPath("s/a.c").stateId());
        assertEquals(0, pending("s"));
        assertVerified("s");
        assertEquals(1, GrepIndexAdmin.status(projects.findByName("s")).docs(), "the skipped file has no entry");
        assertSameAsScan("s", "alpha_token", "beta_token");

        // b becomes too large for max_file_kb 1
        Files.writeString(b, "int beta_token;\n" + "// padding line to grow the file\n".repeat(200));
        touch(b, 1_200_000_000L);
        run("refresh", "--dir", srcDir.toString(), "--source", "s", "--max_file_kb", "1");
        assertEquals(Nodes.STATE_SKIPPED, nodes.findByPath("s/b.c").stateId());
        assertEquals(0, pending("s"));
        assertVerified("s");
        assertEquals(0, GrepIndexAdmin.status(projects.findByName("s")).docs());
        // and back: indexable again
        run("refresh", "--dir", srcDir.toString(), "--source", "s", "--max_file_kb", "512");
        assertEquals(0, pending("s"));
        assertVerified("s");
        assertSameAsScan("s", "beta_token");
    }

    @Test
    void errorStateFileIsPendingFreeAndIndexedAsEmpty() throws Exception {
        writeFile("ok.c", "int ok_token;\n");
        Path secret = writeFile("secret.c", "int secret_token;\n");
        boolean changed = secret.toFile().setReadable(false);
        Assumptions.assumeTrue(changed && !Files.isReadable(secret), "permissions are not enforced here (root?)");
        try {
            refresh("e");
            assertEquals(Nodes.STATE_ERROR, nodes.findByPath("e/secret.c").stateId());
            assertEquals(0, pending("e"));
            assertVerified("e");
            assertSameAsScan("e", "ok_token", "secret_token");
        } finally {
            secret.toFile().setReadable(true);
        }
    }

    // ---------------------------------------------------------------- index_file, index_remove, remove_source

    @Test
    void indexFileAndIndexRemoveKeepTheIndexCurrent() throws Exception {
        writeFile("a.c", "int alpha_token;\n");
        refresh("s");
        Path n = writeFile("n.c", "int nu_token;\n");
        run("index_file", n.toString(), "--source", "s", "--push", "false");
        assertEquals(0, pending("s"));
        assertVerified("s");
        assertSameAsScan("s", "nu_token");
        assertEquals(Set.of("s/n.c"), viaIndex("s", "nu_token"));

        Files.writeString(n, "int xi_token;\n");
        run("index_file", n.toString(), "--source", "s", "--push", "false");
        assertEquals(0, pending("s"));
        assertVerified("s");
        assertSameAsScan("s", "nu_token", "xi_token");

        run("index_remove", "s/n.c");
        assertEquals(0, pending("s"));
        assertVerified("s");
        Files.delete(n);
        assertSameAsScan("s", "xi_token");
    }

    @Test
    void removeSourceDropsIndexAndPendingRows() throws Exception {
        writeFile("a.c", "int alpha_token;\n");
        writeFile("b.c", "int beta_token;\n");
        refresh("gone");
        long id = pid("gone");
        Path dir = GrepIndexMaintainer.dirFor(id);
        assertTrue(Files.isDirectory(dir));
        run("remove_source", "gone");
        assertFalse(Files.exists(dir), "index directory removed");
        assertEquals(0, scalar("SELECT COUNT(*) FROM grep_index_pending WHERE project_id = ?", id));
    }

    // ---------------------------------------------------------------- crash safety

    @Test
    void changeCommittedButIndexNotFlushedStaysExactThroughPending() throws Exception {
        Path a = writeFile("a.c", "int alpha_token;\n");
        writeFile("b.c", "int beta_token;\n");
        refresh("s");
        assertVerified("s");

        // The refresh transaction committed, the process died before the index flush: simulate the committed DB state only.
        Files.writeString(a, "int crashed_token;\n");
        Nodes.Entry node = nodes.findByPath("s/a.c");
        long newSize = Files.size(a);
        Database.writeChunk(() -> {
            nodes.addOrUpdate(node.projectId(), node.parentId(), Nodes.TYPE_FILE, "s/a.c", newSize, 5L);
            nodes.setHash(node.id(), 12345L);
        });
        assertEquals(Set.of("s/a.c"), pendingPaths("s"), "the changed node is pending");
        // grep stays exact: the index still lists the old content, pending files are read in full
        assertSameAsScan("s", "alpha_token", "crashed_token", "beta_token");
        assertTrue(verify("s").ok(), "pending nodes are excused by verify");

        // The next refresh flushes it again
        refresh("s");
        assertEquals(0, pending("s"));
        assertVerified("s");
        assertSameAsScan("s", "alpha_token", "crashed_token");
    }

    @Test
    void pendingLeftBehindIsIndexedFromDiskByTheNextSync() throws Exception {
        writeFile("a.c", "int alpha_token;\n");
        writeFile("b.c", "int beta_token;\n");
        refresh("s");
        // simulate a flush that wrote the segment but crashed before clearing pending: mark pending again for an unchanged node
        Nodes.Entry b = nodes.findByPath("s/b.c");
        Database.writeChunk(() -> conn.createStatement().execute(
            "INSERT OR IGNORE INTO grep_index_pending(node_id, project_id) VALUES (" + b.id() + ", " + b.projectId() + ")"));
        assertEquals(1, pending("s"));
        refresh("s");
        assertEquals(0, pending("s"), "the unchanged node is re-read from disk and its pending row cleared");
        assertVerified("s");
        assertEquals(2, GrepIndexAdmin.status(projects.findByName("s")).docs(), "no duplicate live entry");
    }

    @Test
    void clearIsCompareAndDelete() throws Exception {
        writeFile("a.c", "int alpha_token;\n");
        refresh("s");
        Nodes.Entry a = nodes.findByPath("s/a.c");
        GrepPending gp = new GrepPending(conn);
        GrepPending.Stamp stamp = new GrepPending.Stamp(a.id(), true, Nodes.TYPE_FILE, a.stateId(), a.hash(), a.sizeBytes());
        // the node changes after the stamp was taken: the pending row must survive a clear with the old stamp
        Database.writeChunk(() -> nodes.setHash(a.id(), 999L));
        assertEquals(1, pending("s"));
        assertEquals(0, Database.writeChunk(() -> gp.clear(List.of(stamp))));
        assertEquals(1, pending("s"));
        GrepPending.Stamp fresh = new GrepPending.Stamp(a.id(), true, Nodes.TYPE_FILE, a.stateId(), 999L, a.sizeBytes());
        assertEquals(1, Database.writeChunk(() -> gp.clear(List.of(fresh))));
        assertEquals(0, pending("s"));
    }

    // ---------------------------------------------------------------- scoped refresh, merge

    @Test
    void scopedRefreshWithAnExistingIndexUpdatesIt() throws Exception {
        writeNestedFile("src/a.c", "int alpha_token;\n");
        writeNestedFile("doc/b.txt", "beta_token\n");
        refresh("s");
        assertVerified("s");
        writeNestedFile("src/new.c", "int delta_token;\n");
        run("refresh", "--source", "s", "--folder", "src");
        assertEquals(0, pending("s"));
        assertVerified("s");
        assertSameAsScan("s", "delta_token", "beta_token");
    }

    @Test
    void mergeDropsDeletedDocsAndKeepsTheResult() throws Exception {
        Path a = writeFile("a.c", "int alpha_token;\n");
        writeFile("b.c", "int beta_token;\n");
        touch(a, 1_000_000_000L);
        refresh("s");
        for (int i = 0; i < 3; i++) {
            Files.writeString(a, "int alpha_token; // v" + i + "\n");
            touch(a, 1_100_000_000L + i * 10L);
            refresh("s");
        }
        GrepIndexAdmin.Status before = GrepIndexAdmin.status(projects.findByName("s"));
        assertEquals(4, before.segments());
        assertEquals(3, before.deletedDocs(), "superseded entries are deleted, not duplicated");
        assertTrue(GrepIndexMaintainer.merge(pid("s"), true));
        GrepIndexAdmin.Status after = GrepIndexAdmin.status(projects.findByName("s"));
        assertEquals(1, after.segments());
        assertEquals(0, after.deletedDocs());
        assertEquals(2, after.docs());
        assertVerified("s");
        assertSameAsScan("s", "alpha_token", "beta_token");
    }

    @Test
    void backgroundRefreshMergesAbovePolicyThreshold() throws Exception {
        Path a = writeFile("a.c", "int alpha_token;\n");
        touch(a, 1_000_000_000L);
        refresh("s");
        for (int i = 0; i < GrepIndexStore.MAX_SEGMENTS + 1; i++) {
            Files.writeString(a, "int alpha_token; // v" + i + "\n");
            touch(a, 1_100_000_000L + i * 10L);
            var res = lynxindex.commands.RefreshCommand.refreshOneSource(cli, "s", srcDir.toString(), null,
                new lynxindex.refresh.MeiliGate(), null, () -> { }, false, null); // verbose=false: like auto-refresh
            assertTrue(res.ok());
        }
        GrepIndexAdmin.Status st = GrepIndexAdmin.status(projects.findByName("s"));
        assertTrue(st.segments() <= GrepIndexStore.MAX_SEGMENTS, "merged by the background refresh: " + st);
        assertVerified("s");
    }

    // ---------------------------------------------------------------- grep_index command

    @Test
    void commandStatusBuildDropVerify() throws Exception {
        writeFile("a.c", "int alpha_token;\n");
        writeNestedFile("d/b.c", "int beta_token;\n");
        refresh("s");

        String status = run("grep_index", "status", "--source", "s");
        assertTrue(status.contains("complete") && status.contains("files=2") && status.contains("docs=2") && status.contains("pending=0"), status);

        String drop = run("grep_index", "drop", "--source", "s");
        assertTrue(drop.contains("dropped"), drop);
        assertTrue(run("grep_index", "status", "--source", "s").contains("none"));
        assertTrue(run("grep_index", "verify", "--source", "s").contains("OK"));

        String build = run("grep_index", "build", "--source", "s");
        assertTrue(build.contains("built: 2 file(s)"), build);
        assertVerified("s");
        assertEquals(0, pending("s"));
        assertSameAsScan("s", "alpha_token", "beta_token");
        String ok = run("grep_index", "verify", "--source", "s", "--deep");
        assertTrue(ok.contains("OK") && ok.contains("docs=2"), ok);
        assertEquals(0, cli.getExitCode());
    }

    @Test
    void verifyReportsMismatchAndFixRebuilds() throws Exception {
        Path a = writeFile("a.c", "int alpha_token;\n");
        writeFile("b.c", "int beta_token;\n");
        refresh("s");
        // damage: change a node's hash without its pending row (what a wrong index would look like)
        Nodes.Entry node = nodes.findByPath("s/a.c");
        Database.writeChunk(() -> {
            nodes.setHash(node.id(), 4242L);
            conn.createStatement().execute("DELETE FROM grep_index_pending");
        });
        GrepIndexAdmin.VerifyResult v = verify("s");
        assertFalse(v.ok());
        assertEquals(1, v.hashMismatch(), v.toString());

        String out = run("grep_index", "verify", "--source", "s");
        assertTrue(out.contains("MISMATCH"), out);
        assertEquals(1, cli.getExitCode());

        out = run("grep_index", "verify", "--source", "s", "--fix");
        assertTrue(out.contains("MISMATCH") && out.contains("built:") && out.contains("OK"), out);
        assertTrue(verify("s").ok());
    }

    @Test
    void sourceWithoutIndexIsBuiltByTheNextFullRefresh() throws Exception {
        writeFile("a.c", "int alpha_token;\n");
        refresh("s");
        run("grep_index", "drop", "--source", "s");
        assertEquals("none", GrepIndexAdmin.status(projects.findByName("s")).state());
        // a node change while there is no index just stays pending ...
        Files.writeString(srcDir.resolve("a.c"), "int alpha_token; // v2\n");
        run("refresh", "--dir", srcDir.toString(), "--source", "s");
        // ... and the full refresh builds the index
        assertEquals("complete", GrepIndexAdmin.status(projects.findByName("s")).state());
        assertEquals(0, pending("s"));
        assertVerified("s");
    }
}
