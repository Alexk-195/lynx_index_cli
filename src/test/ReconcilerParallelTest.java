// @file_purpose Tests of the parallel reconcile (refresh_parallel / -Dlynx.refresh.parallel=N) with a fake parse worker pool: same result and ids as serial, out-of-order completion, one worker crash, crash lockout shared by all pools, cancel.
// @keywords ReconcilerParallelTest lynx.refresh.parallel preExtract enableParallel FakeParseWorker OrderedParallelScan worker crash lockout cancel disk order identity serial
import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.TreeSet;
import lynxindex.CancelToken;
import lynxindex.Chunks;
import lynxindex.ConsoleOutput;
import lynxindex.Database;
import lynxindex.LynxIndexConfiguration;
import lynxindex.Nodes;
import lynxindex.NodesFts;
import lynxindex.Parsers;
import lynxindex.Projects;
import lynxindex.parsing.ElementIndexer;
import lynxindex.parsing.ElementLimits;
import lynxindex.parsing.ParseWorkerPool;
import lynxindex.refresh.DiskScanner;
import lynxindex.refresh.Reconciler;
import lynxindex.refresh.RefreshProgress;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

@Tag("slow")
class ReconcilerParallelTest {
    @TempDir Path tempDir;
    private Path src;

    private static List<String> fakeCommand() {
        List<String> real = ParseWorkerPool.defaultCommand("64m", Path.of(System.getProperty("java.io.tmpdir")), List.of());
        List<String> c = new ArrayList<>();
        c.add(real.get(0));
        c.add("-Xmx64m");
        c.add("-cp");
        c.add(real.get(real.indexOf("-cp") + 1));
        c.add("FakeParseWorker");
        return c;
    }

    private ParseWorkerPool fakePool(int maxDeaths, AtomicInteger sharedDeaths) {
        return new ParseWorkerPool(fakeCommand(), 10_000, maxDeaths, tempDir, sharedDeaths);
    }

    @AfterEach
    void tearDown() {
        System.clearProperty(Reconciler.PARALLEL_PROPERTY);
        Database.setGateCheck(false);
        if (Database.isInitialized()) Database.close();
        Parsers.clearCache();
    }

    /** Result of one pass over a fresh database. */
    private record Run(Reconciler rec, List<String> snapshot, int deaths, int spawns) {}

    /** Writes the files (name -> text), indexes them into a fresh DB with N parallel threads and snapshots every table. */
    private Run pass(String db, Map<String, String> files, int threads, int maxDeaths, CancelToken token,
                     AtomicInteger checkpoints, int cancelAfter) throws Exception {
        src = tempDir.resolve("src_" + db);
        Files.createDirectories(src);
        for (var e : files.entrySet()) Files.writeString(src.resolve(e.getKey()), e.getValue());
        Database.initialize(new LynxIndexConfiguration(), tempDir.resolve(db + ".db").toString());
        Parsers.clearCache();
        Database.setGateCheck(true);
        Projects.Entry proj = Database.writeChunk(() -> new Projects(Database.getConnection())
            .ensureWithRootNode("src", src.toString(), new Nodes(Database.getConnection())));
        Map<String, DiskScanner.DiskFile> disk = new LinkedHashMap<>();
        for (String name : new java.util.TreeSet<>(files.keySet())) {
            Path p = src.resolve(name);
            disk.put("src/" + name, new DiskScanner.DiskFile(p, Files.size(p), 1_700_000_000_000L));
        }
        System.setProperty(Reconciler.PARALLEL_PROPERTY, String.valueOf(threads));
        AtomicInteger shared = new AtomicInteger(); // one crash counter for the main pool and the extra pools, as in production
        ParseWorkerPool main = fakePool(maxDeaths, shared);
        List<ParseWorkerPool> extras = new ArrayList<>();
        ElementIndexer ix = new ElementIndexer(ElementLimits.DEFAULTS, () -> {}, main);
        ix.setPoolFactoryForTest(() -> { ParseWorkerPool p = fakePool(maxDeaths, shared); extras.add(p); return p; });
        var c = Database.getConnection();
        ConsoleOutput console = new ConsoleOutput(new PrintStream(new ByteArrayOutputStream()), false);
        Runnable checkpoint = () -> {
            if (checkpoints != null && checkpoints.incrementAndGet() == cancelAfter) token.cancel();
        };
        Reconciler rec;
        try (CancelToken.Scope s = CancelToken.bind(token == null ? CancelToken.NONE : token)) {
            rec = new Reconciler(new Nodes(c), new Chunks(c), new NodesFts(c), proj, console,
                new RefreshProgress(console, null), checkpoint, ix);
            rec.reconcile(disk, new HashMap<>());
        }
        int deaths = main.deaths(), spawns = main.spawns();
        for (ParseWorkerPool p : extras) { deaths += p.deaths(); spawns += p.spawns(); }
        ix.close();
        return new Run(rec, snapshot(), deaths, spawns);
    }

    private static List<String> snapshot() throws Exception {
        List<String> out = new ArrayList<>();
        String[][] q = {
            {"nodes", "SELECT id,parent_id,type_id,state_id,path,hash,size_bytes FROM nodes ORDER BY id"},
            {"chunks", "SELECT id,file_id,start_byte,end_byte,start_line,end_line,partial FROM chunks ORDER BY id"},
            {"elements", "SELECT id,file_id,parent_id,kind,qualified_name,start_line,end_line,doc_text FROM elements ORDER BY id"},
            {"parsed", "SELECT file_id,parser_id,error IS NOT NULL FROM parsed_files ORDER BY file_id"}};
        Database.read(() -> {
            try (var st = Database.getConnection().createStatement()) {
                for (String[] t : q) {
                    try (var rs = st.executeQuery(t[1])) {
                        int n = rs.getMetaData().getColumnCount();
                        while (rs.next()) {
                            StringBuilder sb = new StringBuilder(t[0]);
                            for (int i = 1; i <= n; i++) sb.append('|').append(rs.getObject(i));
                            out.add(sb.toString());
                        }
                    }
                }
            }
            return null;
        });
        return out;
    }

    /** 24 java files, distinct byte lengths (the fake worker names its element "n" + length); SLOW ones finish late. */
    private static Map<String, String> files(String... specials) {
        Map<String, String> m = new LinkedHashMap<>();
        for (int i = 0; i < 24; i++) {
            m.put(String.format("F%02d.java", i), "class F" + i + " { } // " + "x".repeat(i * 3));
        }
        for (int i = 0; i + 1 < specials.length; i += 2) {
            m.put(specials[i], "class S { } // " + specials[i + 1] + " " + "y".repeat(i));
        }
        return m;
    }

    @Test
    void parallelEqualsSerialEvenWhenFilesFinishOutOfOrder() throws Exception {
        // the first files are slow in the worker, the later ones overtake them in the prefetch window
        Map<String, String> f = files("F00.java", "SLOW", "F01.java", "SLOW", "F02.java", "SLOW");
        Run serial = pass("serial", f, 0, 5, null, null, 0);
        Database.close();
        Run par = pass("par4", f, 4, 5, null, null, 0);
        assertEquals(24, serial.rec().added);
        assertEquals(serial.rec().added, par.rec().added);
        assertEquals(24, par.rec().elementFilesParsed);
        assertEquals(serial.snapshot(), par.snapshot(), "ids, chunks, elements and parse state equal serial (strict disk order)");
        // every file got the element of its own bytes (no mix-up between prefetched results)
        assertEquals(24, par.snapshot().stream().filter(x -> x.startsWith("elements|")).count());
        long mixed = Database.read(() -> {
            try (var st = Database.getConnection().createStatement();
                 var rs = st.executeQuery("SELECT COUNT(*) FROM elements e JOIN nodes n ON n.id = e.file_id "
                     + "WHERE e.qualified_name <> 'n' || n.size_bytes")) {
                rs.next();
                return rs.getLong(1);
            }
        });
        assertEquals(0, mixed);
        assertTrue(par.spawns() >= 2, "extra worker processes were used: " + par.spawns());
    }

    @Test
    void oneWorkerCrashCostsOnlyThatFile() throws Exception {
        Map<String, String> f = files("F07x.java", "DIE");
        Run serial = pass("serial", f, 0, 5, null, null, 0);
        Database.close();
        Run par = pass("par4", f, 4, 5, null, null, 0);
        assertEquals(1, serial.rec().elementFailures);
        assertEquals(1, par.rec().elementFailures, "exactly the DIE file failed");
        assertEquals(0, par.rec().elementSkipped);
        assertEquals(24, par.rec().elementFilesParsed, "all other files were parsed, the crashed worker was respawned");
        assertEquals(1, par.deaths());
        assertEquals(serial.snapshot(), par.snapshot());
    }

    @Test
    void crashStormLimitCountsAllPoolsTogether() throws Exception {
        // 12 crashing files, limit 2 deaths in total, 2 threads: the pools share one counter, so the run stops after 2 deaths
        // (one more only if a second worker already had a file in flight), not after 2 per pool; the rest of the files is skipped
        Map<String, String> f = new LinkedHashMap<>();
        for (int i = 0; i < 12; i++) f.put(String.format("D%02d.java", i), "class D { } // DIE " + i);
        Run par = pass("storm", f, 2, 2, null, null, 0);
        assertTrue(par.deaths() >= 2 && par.deaths() <= 3, "deaths " + par.deaths());
        assertEquals(12, par.rec().added, "every file is still in the index (name and chunks)");
        assertEquals(par.deaths(), par.rec().elementFailures);
        assertEquals(12 - par.deaths(), par.rec().elementSkipped);
        assertEquals(0, par.rec().elementFilesParsed);
    }

    @Test
    void sharedCounterStopsAPoolThatHasNoDeathOfItsOwn() throws Exception {
        AtomicInteger shared = new AtomicInteger(1);
        try (ParseWorkerPool a = fakePool(2, shared); ParseWorkerPool b = fakePool(2, shared)) {
            assertFalse(a.isStopped());
            shared.incrementAndGet(); // a death in another pool
            assertTrue(a.isStopped() && b.isStopped());
            assertEquals(0, a.deaths());
        }
        try (ParseWorkerPool alone = fakePool(2, null)) {
            assertFalse(alone.isStopped(), "without a shared counter the pool counts its own deaths only");
        }
    }

    /** Two refreshes of one tree (the second after files were removed, renamed and changed) with N threads; the snapshot after each. */
    private List<String> twoRefreshes(String db, int threads, int[] counts) throws Exception {
        Map<String, String> v1 = files();
        src = tempDir.resolve("src_" + db);
        Files.createDirectories(src);
        for (var e : v1.entrySet()) Files.writeString(src.resolve(e.getKey()), e.getValue());
        Database.initialize(new LynxIndexConfiguration(), tempDir.resolve(db + ".db").toString());
        Parsers.clearCache();
        Database.setGateCheck(true);
        Projects.Entry proj = Database.writeChunk(() -> new Projects(Database.getConnection())
            .ensureWithRootNode("src", src.toString(), new Nodes(Database.getConnection())));
        System.setProperty(Reconciler.PARALLEL_PROPERTY, String.valueOf(threads));
        Map<String, Nodes.Entry> indexed = new HashMap<>();
        for (int round = 1; round <= 2; round++) {
            if (round == 2) {
                for (String n : new String[] {"F03.java", "F04.java", "F05.java"}) Files.delete(src.resolve(n)); // removed
                Files.move(src.resolve("F10.java"), src.resolve("R10.java")); // renamed, same bytes
                Files.move(src.resolve("F11.java"), src.resolve("R11.java"));
                Files.writeString(src.resolve("F12.java"), "class F12 { } // changed content, other length");
                Files.writeString(src.resolve("N99.java"), "class N99 { } // new file");
            }
            Map<String, DiskScanner.DiskFile> disk = new LinkedHashMap<>();
            try (var names = Files.list(src)) {
                for (String name : new TreeSet<>(names.map(x -> x.getFileName().toString()).toList())) {
                    Path p = src.resolve(name);
                    disk.put("src/" + name, new DiskScanner.DiskFile(p, Files.size(p), 1_700_000_000_000L));
                }
            }
            AtomicInteger shared = new AtomicInteger();
            ParseWorkerPool main = fakePool(5, shared);
            ElementIndexer ix = new ElementIndexer(ElementLimits.DEFAULTS, () -> {}, main);
            ix.setPoolFactoryForTest(() -> fakePool(5, shared));
            var c = Database.getConnection();
            ConsoleOutput console = new ConsoleOutput(new PrintStream(new ByteArrayOutputStream()), false);
            Reconciler rec = new Reconciler(new Nodes(c), new Chunks(c), new NodesFts(c), proj, console,
                new RefreshProgress(console, null), () -> {}, ix);
            try {
                rec.reconcile(disk, indexed);
                rec.prune(disk, indexed);
            } finally {
                ix.close();
            }
            if (round == 2) { counts[0] = rec.added; counts[1] = rec.updated; counts[2] = rec.removed; counts[3] = rec.unchanged; }
            indexed = new HashMap<>();
            for (Nodes.Entry n : Database.read(() -> new Nodes(Database.getConnection()).listFilesByProject(proj.id()))) {
                indexed.put(n.path(), n);
            }
        }
        return snapshot();
    }

    @Test
    void refreshWithRemovedRenamedAndChangedFilesEqualsSerial() throws Exception {
        int[] serialCounts = new int[4], parCounts = new int[4];
        List<String> serial = twoRefreshes("rserial", 0, serialCounts);
        Database.close();
        List<String> par = twoRefreshes("rpar", 3, parCounts);
        assertArrayEquals(new int[] {3, 1, 5, 18}, serialCounts, "added (2 renamed + 1 new), updated, removed (3 + 2 old names), unchanged");
        assertArrayEquals(serialCounts, parCounts);
        assertEquals(serial, par, "ids, chunks, elements and parse state after removal, rename and change equal serial");
        assertTrue(par.stream().noneMatch(x -> x.startsWith("nodes|") && (x.contains("F03.java") || x.contains("F10.java"))));
        assertTrue(par.stream().anyMatch(x -> x.startsWith("nodes|") && x.contains("R10.java")));
    }

    @Test
    void cancelStopsBetweenFilesAndLeavesNoHalfFile() throws Exception {
        Map<String, String> f = files();
        CancelToken token = new CancelToken();
        AtomicInteger cp = new AtomicInteger();
        Run par = org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(Duration.ofSeconds(60),
            () -> pass("cancel", f, 4, 5, token, cp, 12));
        System.out.println("S3EVAL cancel added=" + par.rec().added + " processed=" + par.rec().processedFiles);
        assertTrue(par.rec().cancelled);
        assertTrue(par.rec().added > 0 && par.rec().added < 24, "stopped part way: " + par.rec().added);
        // every committed file is complete: chunk rows and a parse state without the in-progress marker
        long nodes = par.snapshot().stream().filter(s -> s.startsWith("nodes|") && s.contains(".java")).count();
        long parsed = par.snapshot().stream().filter(s -> s.startsWith("parsed|")).count();
        assertEquals(nodes, parsed);
        assertEquals(par.rec().added, nodes);
    }
}
