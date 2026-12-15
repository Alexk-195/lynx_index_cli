// @file_purpose Ticket 1975 tests: every exclusive command accesses the DB only under the gate; gate check reporting; chunked remove_source
// @keywords gate check exclusive commands dispatchCaptured remove_source write chunks DbGate violations Meilisearch
import lynxindex.*;
import lynxindex.refresh.RefreshMeiliSync;
import org.junit.jupiter.api.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Ticket 1975: the DB gate covers all exclusive commands. Fixture: {@link GateTestBase}. */
@org.junit.jupiter.api.Tag("meili")
@org.junit.jupiter.api.Tag("slow")
public class ExclusiveCommandsGateTest extends GateTestBase {

    @Test
    void allCommands_touchTheDbOnlyUnderTheGate() throws Exception {
        String all = runEveryCommandUnderGateCheck("alpha", false);
    }

    /** Same with a live Meilisearch (isolated test index), so the sync/verify/reindex paths run too. */
    @Test
    void allCommands_touchTheDbOnlyUnderTheGate_withMeilisearch() throws Exception {
        LynxIndexConfiguration fresh = LynxIndexConfiguration.loadOrDefault(null, null);
        cli.getConfig().meili_host = TestMeili.url();
        TestMeili.assumeAvailable(
            MeiliClient.fromConfig(cli.getConfig()).canAuthenticate(),
            "Meilisearch not available");
        String src = "gate1975_" + System.nanoTime();
        String all = runEveryCommandUnderGateCheck(src, true);
        assertTrue(all.contains("Result: OK"), "verify passed after refresh/reindex:\n" + all);
    }

    private String runEveryCommandUnderGateCheck(String src, boolean meili) throws Exception {
        // ticket 3100: set_summary is disabled in the def; the gate coverage of its code stays through a direct registration
        cli.getCommandRegistry().register(new lynxindex.commands.SetSummaryCommand(), CommandLane.EXCLUSIVE);
        cli.getCommandRegistry().register(new lynxindex.commands.SummaryCommand(), CommandLane.READ);
        makeCorpus(30, 30);
        Path extra = corpus.resolve("extra.c");
        Files.writeString(extra, content(999, 25, "x"));
        Path cfgOut = tempDir.resolve("written.json");
        Path sidecar = tempDir.resolve("summaries.txt");
        Files.writeString(sidecar, src + "/d0/file_0.c\tfirst file\n");
        String push = meili ? "true" : "false";

        Database.setGateCheck(true);
        List<String> lines = List.of(
            "add_source " + corpus + " --source " + src + " --description \"test corpus\"",
            "refresh --source " + src,
            "refresh --source " + src + " --folder d3",
            "refresh",
            "refresh_all",
            "index_file " + extra + " --source " + src + " --push " + push,
            "index_remove " + src + "/extra.c",
            "change_source " + src + " --description \"changed\"",
            "set_summary " + src + "/d0/file_0.c --text \"hello\"",
            "set_summary --bulk " + sidecar,
            "auto_refresh_add --source " + src + " --interval 3600",
            "auto_refresh_list",
            "auto_refresh_trigger --id 1",
            "auto_refresh_set --id 1 --enabled false",
            "auto_refresh_remove --id 1",
            "reindex --source " + src,
            "verify --source " + src + " --fix true",
            "verify --source " + src,
            "init",
            "write_config --output " + cfgOut,
            "list_sources --detailed true",
            "find_files file_2",
            "list_folder " + src,
            "recent --source " + src,
            "read_file_lines " + src + "/d2/file_2.c --start_line 1 --end_line 3",
            "status --details true --tables true",
            "summary " + src + "/d0/file_0.c",
            "read_file_lines " + src + "/d0/file_0.c",
            "grep file_1_line --source " + src,
            "search padding --source " + src,
            "count padding --source " + src,
            "eval --source " + src,
            "version",
            "change_source " + src + " --name " + src + "_b",
            "remove_source " + src + "_b",
            "reindex --source " + src); // drops the pre-rename Meili docs (no chunks left)
        StringBuilder all = new StringBuilder();
        for (String line : lines) {
            String out;
            try {
                out = run(line);
            } catch (RuntimeException e) {
                out = "THREW " + e;
            }
            all.append("$ ").append(line).append('\n').append(out).append('\n');
        }
        List<String> violations = Database.gateViolations();
        Database.setGateCheck(false);
        assertEquals(List.of(), violations, "DB access outside the gate:\n" + all);
        assertFalse(all.toString().contains("THREW"), all.toString());
        assertEquals(0, scalar("SELECT COUNT(*) FROM projects"), "remove_source removed everything:\n" + all);
        assertEquals(0, scalar("SELECT COUNT(*) FROM nodes"));
        assertEquals(0, scalar("SELECT COUNT(*) FROM chunks"));
        assertTrue(Files.exists(cfgOut));
        return all.toString();
    }

    @Test
    void gateCheck_reportsAccessOutsideTheGate_andWritesUnderReadOnly() throws Exception {
        Database.setGateCheck(true);
        assertThrows(IllegalStateException.class,
            () -> Database.getConnection().createStatement().close());
        Database.acquireRead();
        try {
            assertThrows(IllegalStateException.class,
                () -> Database.getConnection().prepareStatement("DELETE FROM chunks").close());
            Database.getConnection().prepareStatement("SELECT 1").close(); // reads are fine
        } finally {
            Database.releaseRead();
        }
        assertEquals(2, Database.gateViolations().size(), Database.gateViolations().toString());
    }

    @Test
    void removeSource_deletesInWriteChunks_andLeavesNothing() throws Exception {
        makeCorpus(50, 20);
        cli.getConfig().db_gate_write_chunk_rows = "7";
        run("add_source " + corpus + " --source gone");
        assertEquals(50, scalar("SELECT COUNT(*) FROM nodes WHERE type_id = " + Nodes.TYPE_FILE));
        long before = Database.gate().snapshot().writeChunks();
        String out = run("remove_source gone");
        long chunksUsed = Database.gate().snapshot().writeChunks() - before;
        assertTrue(out.contains("Removed source 'gone'"), out);
        assertTrue(chunksUsed >= 50 / 7 + 1 + 1, "8 file chunks + 1 final chunk, used " + chunksUsed);
        assertEquals(0, scalar("SELECT COUNT(*) FROM projects"));
        assertEquals(0, scalar("SELECT COUNT(*) FROM nodes"));
        assertEquals(0, scalar("SELECT COUNT(*) FROM chunks"));
        assertEquals(0, scalar("SELECT COUNT(*) FROM nodes_fts"));
    }
}
