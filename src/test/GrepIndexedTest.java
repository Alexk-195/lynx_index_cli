// @file_purpose Tests of grep through the trigram index (ticket 3024): identical output with index=true and index=false over an edge corpus, the patterns of scripts/grep_index/patterns_edge.tsv, random corpus identifiers and all option combinations; pending (changed, new, deleted) files, the freshness trade-off, sources without a complete index, profile lines.
// @keywords GrepIndexedTest grep index parameter identity edge patterns random identifiers fixed ignore_case count limit ext source non_utf8 pending changed new deleted freshness stale index_file profile GrepItemSource GrepIndexCache UTF-8 path order supplementary alternation tickets 3024 3025
import lynxindex.*;
import org.junit.jupiter.api.*;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

/** grep with the index must return exactly what a full disk scan returns, for every source whose pending set is correct. */
@Tag("slow")
public class GrepIndexedTest extends RefreshTestBase {

    private Path srcB;

    @BeforeEach
    void corpus() throws Exception {
        srcB = tempDir.resolve("srcb");
        Files.createDirectory(srcB);
        Random rnd = new Random(3024);
        String[] vocab = new String[160];
        for (int i = 0; i < vocab.length; i++) vocab[i] = "word" + Integer.toString(i * 7919 % 100000, 36) + (i % 5 == 0 ? "_node" : "") + (i % 11 == 0 ? "X" : "");
        for (int f = 0; f < 90; f++) {
            StringBuilder sb = new StringBuilder();
            int lines = 5 + rnd.nextInt(40);
            for (int l = 0; l < lines; l++) {
                sb.append("int ").append(vocab[rnd.nextInt(vocab.length)]).append(" = ").append(vocab[rnd.nextInt(vocab.length)]).append("(")
                  .append(rnd.nextInt(1000)).append(");");
                if (rnd.nextInt(9) == 0) sb.append(" // TODO(security) ").append(vocab[rnd.nextInt(vocab.length)]);
                if (rnd.nextInt(13) == 0) sb.append(" p->ops->open(x);");
                sb.append(rnd.nextInt(7) == 0 ? "\r\n" : "\n");
            }
            String ext = new String[]{".c", ".h", ".txt", ".cfg", ""}[f % 5];
            Path dir = f % 3 == 0 ? srcDir : srcB;
            writeAt(dir, "d" + f % 4 + "/f" + f + ext, sb.toString().getBytes(StandardCharsets.UTF_8));
        }
        writeAt(srcDir, "k/kmalloc.c", "void *kmalloc_node(void);\nKMALLOC_node x;\nxkmalloc_nodey\nint ptr->ops->open(0);\n".getBytes(StandardCharsets.UTF_8));
        writeAt(srcB, "k/more.c", "static void *kmalloc_node(int);\nstatic int __init foo_init(void)\n{\r\n\treturn ptr;\r\n}\nEXPORT_SYMBOL(foo_init);\n".getBytes(StandardCharsets.UTF_8));
        writeAt(srcDir, "k/ml.c", "int f(void)\n{\n\treturn ptr;\n}\n0;\n}\nEXPORT_SYMBOL(f);\n(void)\r\n(void);\rstatic\n".getBytes(StandardCharsets.UTF_8));
        writeAt(srcDir, "u/umlaut.txt", "Herr M\u00fcller, Gr\u00f6\u00dfe, gr\u00f6\u00dfe, \u20ac 100, \u6f22\u5b57, foo_init(void)\n".getBytes(StandardCharsets.UTF_8));
        writeAt(srcB, "u/latin1.c", new byte[]{'k', 'm', 'a', 'l', 'l', 'o', 'c', '_', 'n', 'o', 'd', 'e', ' ', (byte) 0xE9, '\n'});
        writeAt(srcB, "u/bin.dat", new byte[]{0, 1, 2, 'k', 'm', 'a', 'l', 'l', 'o', 'c', '_', 'n', 'o', 'd', 'e', 0, 0});
        byte[] u16 = "foo_init(void)\nkmalloc_node\n".getBytes(StandardCharsets.UTF_16LE);
        byte[] bom = new byte[u16.length + 2];
        bom[0] = (byte) 0xFF; bom[1] = (byte) 0xFE;
        System.arraycopy(u16, 0, bom, 2, u16.length);
        writeAt(srcDir, "u/utf16.c", bom);
        writeAt(srcDir, "u/long.c", ("x".repeat(3000) + "kmalloc_node" + "y".repeat(3000) + "\n").getBytes(StandardCharsets.UTF_8));
        writeAt(srcDir, "t/fd.c", "fd".getBytes(StandardCharsets.UTF_8));
        writeAt(srcDir, "t/ab.c", "ab".getBytes(StandardCharsets.UTF_8));
        writeAt(srcDir, "t/empty.c", new byte[0]);
        writeAt(srcB, "t/foo.txt", "foo_init and kmalloc_node\n".getBytes(StandardCharsets.UTF_8));
        // names that sort differently in UTF-16 and in UTF-8 (U+E000 before U+10000 in bytes), and a dot-file and an extension-less file
        writeAt(srcDir, "z/\uE000.c", "kmalloc_node e000\n".getBytes(StandardCharsets.UTF_8));
        writeAt(srcDir, "z/\uD800\uDC00.c", "kmalloc_node u10000\n".getBytes(StandardCharsets.UTF_8));
        writeAt(srcDir, "z/.kmalloc_node", "kmalloc_node dotfile\n".getBytes(StandardCharsets.UTF_8));
        refresh("ka", srcDir);
        refresh("kb", srcB);
    }

    private static void writeAt(Path root, String rel, byte[] data) throws Exception {
        Path f = root.resolve(rel);
        Files.createDirectories(f.getParent());
        Files.write(f, data);
    }

    private void refresh(String source, Path dir) { run("refresh", "--dir", dir.toString(), "--source", source); }

    // ---------------------------------------------------------------- comparison

    /** Output without the profile block and without the per-call "files scanned" figure, which the index legitimately changes. */
    private static String body(String out) {
        int i = out.indexOf("Profile (grep)");
        String b = i < 0 ? out : out.substring(0, i);
        return b.replaceAll("\\(\\d+ file\\(s\\) scanned\\)", "(N file(s) scanned)");
    }

    /** The profile counters that must not depend on the index: hits, skipped and included non-UTF-8 files. */
    private static String counters(String out) {
        StringBuilder sb = new StringBuilder();
        for (String l : out.split("\n")) {
            if (l.startsWith("  skipped:") || l.startsWith("  non-UTF-8 included") || l.startsWith("  files with hits")
                    || l.startsWith("  early stop")) {
                sb.append(l.replaceAll("after \\d+ file\\(s\\)", "after N file(s)")).append('\n');
            }
        }
        return sb.toString();
    }

    private String grep(boolean index, String pattern, String... flags) {
        List<String> a = new ArrayList<>(List.of("grep", pattern));
        a.addAll(List.of(flags));
        a.addAll(List.of("--index", String.valueOf(index), "--profile", "true"));
        return run(a.toArray(new String[0]));
    }

    /** Runs the call with and without the index, asserts identical results and returns the indexed output. */
    private String same(String pattern, String... flags) {
        String off = grep(false, pattern, flags);
        String on = grep(true, pattern, flags);
        String what = pattern.replace("\n", "\\n").replace("\r", "\\r") + " " + String.join(" ", flags);
        assertEquals(body(off), body(on), "rows differ for: " + what);
        assertEquals(counters(off), counters(on), "counters differ for: " + what);
        return on;
    }

    private static String unesc(String s) { return s.replace("\\n", "\n").replace("\\r", "\r").replace("\\t", "\t"); }

    // ---------------------------------------------------------------- tests

    @Test
    void edgePatternsOfThePrototypeAreIdentical() throws Exception {
        Path tsv = Path.of("scripts/grep_index/patterns_edge.tsv");
        assertTrue(Files.exists(tsv), "run tests from the project root");
        int n = 0, indexUsed = 0;
        for (String line : Files.readAllLines(tsv, StandardCharsets.UTF_8)) {
            if (line.isBlank() || line.startsWith("#")) continue;
            String[] c = line.split("\t", 3);
            List<String> flags = new ArrayList<>();
            for (String f : c[1].split(",")) {
                if (f.equals("fixed")) flags.addAll(List.of("--fixed", "true"));
                else if (f.equals("ic")) flags.addAll(List.of("--ignore_case", "true"));
                else if (f.equals("count")) flags.addAll(List.of("--count", "true"));
                else if (f.startsWith("limit=")) flags.addAll(List.of("--limit", f.substring(6)));
                else if (f.startsWith("source=")) flags.addAll(List.of("--source", f.substring(7)));
                else if (f.startsWith("ext=")) flags.addAll(List.of("--ext", f.substring(4)));
            }
            String on = same(unesc(c[2]), flags.toArray(new String[0]));
            n++;
            if (on.contains("yes (")) indexUsed++;
        }
        assertTrue(n >= 30, "patterns read: " + n);
        assertTrue(indexUsed >= 15, "the index must have been used for most patterns: " + indexUsed);
    }

    @Test
    void randomCorpusIdentifiersWithAllOptionCombinations() throws Exception {
        List<String> idents = new ArrayList<>();
        Matcher m = Pattern.compile("[A-Za-z_][A-Za-z0-9_]{3,}").matcher(allText());
        Set<String> seen = new LinkedHashSet<>();
        while (m.find()) seen.add(m.group());
        List<String> all = new ArrayList<>(seen);
        Collections.shuffle(all, new Random(30240));
        idents.addAll(all.subList(0, 20));
        idents.add("kmalloc_node");
        int indexUsed = 0;
        for (String id : idents) {
            for (boolean fixed : new boolean[]{true, false}) for (boolean ic : new boolean[]{false, true})
            for (boolean count : new boolean[]{false, true}) for (String limit : new String[]{"1", "1000"}) {
                List<String> f = new ArrayList<>(List.of("--limit", limit));
                if (fixed) f.addAll(List.of("--fixed", "true"));
                if (ic) f.addAll(List.of("--ignore_case", "true"));
                if (count) f.addAll(List.of("--count", "true"));
                if (same(id, f.toArray(new String[0])).contains("yes (")) indexUsed++;
            }
            same(id, "--limit", "1000", "--ext", ".c");
            same(id, "--limit", "1000", "--source", "kb");
            same(id, "--limit", "1000", "--source", "kb,ka", "--ext", "h");
            same(id.toUpperCase(Locale.ROOT), "--limit", "1000", "--ignore_case", "true", "--fixed", "true", "--non_utf8", "true");
        }
        assertTrue(indexUsed > 300, "index used: " + indexUsed);
        for (String s : new String[]{"->", "::", "TODO(security)", "p->ops->open(", "\u6f22\u5b57", "\u20ac", "M\u00fcller", "gr\u00f6\u00dfe", "foo_init(void)\r"}) {
            same(s, "--fixed", "true", "--limit", "1000");
            same(s, "--fixed", "true", "--count", "true");
            same(s, "--fixed", "true", "--limit", "1", "--non_utf8", "true");
        }
        same("kmalloc_node", "--fixed", "true", "--non_utf8", "true", "--limit", "1000");
        same("kmalloc_node", "--non_utf8", "true", "--count", "true");
        same("foo_init\\(void\\)", "--ignore_case", "true", "--limit", "1000");
        same("{\n\treturn ptr", "--fixed", "true", "--limit", "1000");
        same("{\r\n\treturn ptr", "--fixed", "true", "--limit", "1000");
    }

    private String allText() throws Exception {
        StringBuilder sb = new StringBuilder();
        for (Path root : new Path[]{srcDir, srcB}) {
            try (var s = Files.walk(root)) {
                for (Path p : s.filter(Files::isRegularFile).toList()) sb.append(new String(Files.readAllBytes(p), StandardCharsets.ISO_8859_1)).append('\n');
            }
        }
        return sb.toString();
    }

    @Test
    void rareLiteralOpensOnlyItsCandidates() {
        String on = grep(true, "kmalloc_node", "--fixed", "true", "--source", "ka");
        assertTrue(on.contains("index ka") && on.contains("yes ("), on);
        Matcher m = Pattern.compile("files listed / opened\\s+(\\d+) / (\\d+)").matcher(on);
        assertTrue(m.find(), on);
        long indexed = Long.parseLong(m.group(1));
        m = Pattern.compile("files listed / opened\\s+(\\d+) / (\\d+)").matcher(grep(false, "kmalloc_node", "--fixed", "true", "--source", "ka"));
        assertTrue(m.find());
        assertTrue(indexed < Long.parseLong(m.group(1)) / 2, "indexed " + indexed + " vs scan " + m.group(1));
        assertTrue(on.contains("index grams / lists read"), on);
        assertTrue(on.contains("index candidates / pending"), on);
        assertTrue(on.contains("index lookup time"), on);
        assertTrue(grep(false, "kmalloc_node").contains("off (index=false)"));
    }

    @Test
    void shortLiteralAndRegexWithoutLiteralScanAndSayWhy() {
        assertTrue(same("fd", "--fixed", "true").contains("no: no literal of 3+ bytes"));
        assertTrue(same("[A-Z]{6}_[A-Z]{4}").contains("no: no literal of 3+ bytes"));
        assertTrue(same("kmalloc_node|ab").contains("no: no literal"), "an alternative without a literal makes the whole pattern unusable");
    }

    /** Regexes whose literals come from alternation, groups, small classes, optional parts and flags (ticket 3025): identical to a full scan. */
    @Test
    void alternationAndGroupPatternsAreIdenticalAndUseTheIndex() {
        String[] patterns = {
            "kmalloc_node|kzalloc_node", "kmalloc_node|__init", "(kmalloc|KMALLOC)_node", "(?:foo_init|EXPORT_SYMBOL)\\(", "TODO\\(security\\)|p->ops->open",
            "k[mz]alloc_node", "kmalloc(_node)?", "kmalloc_node+", "(kmalloc_node){1,2}", "foo_init\\(void\\)|return ptr", "(?i)kmalloc_NODE|foo_INIT",
            "(?<n>kmalloc|foo)_(node|init)", "^int word\\w+ = word", "(a|b)kmalloc_node", "kmalloc_node(?=;)|foo_init(?!x)", "(?<=\\*)kmalloc_node",
            "\\bkmalloc_node\\b|\\bfoo_init\\b", "(kmalloc_node).*\\1", "M\u00fcller|gr\u00f6\u00dfe", "(?i)m\u00fcller|KMALLOC", "zzqx_nosuch|zzqx_other",
            "kmalloc_node|ab|foo_init", "(foo_init|kmalloc_node)*x", "x*(foo_init|kmalloc_node)", "foo_init\\(void\\)$|^static", "ptr->ops->open|\\*kmalloc_node"
        };
        int used = 0;
        for (String p : patterns) {
            for (String[] flags : new String[][]{{"--limit", "1000"}, {"--limit", "1"}, {"--count", "true"}, {"--limit", "1000", "--ignore_case", "true"},
                    {"--limit", "1000", "--ext", ".c"}, {"--limit", "1000", "--source", "kb"}, {"--limit", "1000", "--non_utf8", "true"}}) {
                if (same(p, flags).contains("yes (")) used++;
            }
        }
        assertTrue(used > patterns.length * 5, "the index must have been used for the alternations: " + used);
        String out = grep(true, "kmalloc_node|kzalloc_node", "--limit", "1000", "--source", "ka");
        assertTrue(out.contains("index ka") && out.contains("yes ("), out);
        assertTrue(Pattern.compile("index grams / lists read\\s+(\\d+) / (\\d+)").matcher(out).find(), out);
    }

    @Test
    void sourceWithoutCompleteIndexIsScannedUnchanged() throws Exception {
        String before = same("kmalloc_node", "--fixed", "true", "--limit", "1000");
        assertTrue(before.contains("index ka") && before.contains("yes ("), before);
        run("grep_index", "drop", "--source", "kb");
        String out = same("kmalloc_node", "--fixed", "true", "--limit", "1000");
        assertTrue(out.contains("no: no index"), out);
        assertTrue(out.contains("yes ("), "ka still uses its index: " + out);
        run("grep_index", "drop");
        assertTrue(same("kmalloc_node", "--limit", "1000").contains("no: no index"));
    }

    // ---------------------------------------------------------------- pending files

    private long nodeId(String path) throws Exception {
        Nodes.Entry e = nodes.findByPath(path);
        assertNotNull(e, path);
        return e.id();
    }

    /** Writes new content to a file of the corpus and tells the database as refresh would (size and hash change: the node becomes pending). */
    private void changeNode(String source, Path root, String rel, String content) throws Exception {
        Path f = root.resolve(rel);
        Files.writeString(f, content);
        Projects.Entry p = projects.findByName(source);
        Nodes.Entry e = nodes.findByPath(source + "/" + rel);
        nodes.addOrUpdate(p.id(), e == null ? p.rootNodeId() : e.parentId(), Nodes.TYPE_FILE, source + "/" + rel, (long) content.length(), 1_800_000_000L);
        nodes.setHash(nodeId(source + "/" + rel), content.hashCode() * 31L + 7);
    }

    private long pendingCount() throws Exception {
        try (var st = conn.createStatement(); var rs = st.executeQuery("SELECT COUNT(*) FROM grep_index_pending")) { return rs.next() ? rs.getLong(1) : -1; }
    }

    @Test
    void pendingChangedNewAndDeletedFilesAreExact() throws Exception {
        assertEquals(0, pendingCount(), "refresh left nothing pending");
        // changed: a file gains a literal the index never saw; another loses one the index has
        changeNode("ka", srcDir, "k/kmalloc.c", "int pending_gain_token = 1;\n");           // lost kmalloc_node, gained pending_gain_token
        changeNode("kb", srcB, "t/foo.txt", "foo_init and kmalloc_node and pending_gain_token\n");
        // new: file and node that the index does not know
        Files.createDirectories(srcDir.resolve("n"));
        changeNode("ka", srcDir, "n/brand_new.c", "kmalloc_node brand new pending_gain_token\n");
        // deleted: node gone (pending row without node) and its file gone
        long delId = nodeId("ka/z/.kmalloc_node");
        Files.delete(srcDir.resolve("z/.kmalloc_node"));
        try (var st = conn.createStatement()) { // the node row only; its chunks are irrelevant to grep
            st.execute("PRAGMA foreign_keys = OFF");
            st.execute("DELETE FROM nodes WHERE id = " + delId);
            st.execute("PRAGMA foreign_keys = ON");
        }
        // a pending file whose path sorts between index candidates in UTF-8 byte order
        changeNode("ka", srcDir, "z/\uE001.c", "kmalloc_node e001\n");
        assertTrue(pendingCount() >= 5, "pending rows: " + pendingCount());

        for (String lit : new String[]{"kmalloc_node", "pending_gain_token", "KMALLOC_node", "foo_init", "e001", "dotfile"}) {
            for (String[] flags : new String[][]{{"--limit", "1000"}, {"--limit", "1"}, {"--count", "true"}, {"--limit", "1000", "--ext", ".c"},
                    {"--limit", "1000", "--ignore_case", "true"}, {"--limit", "1000", "--source", "kb"}}) {
                List<String> f = new ArrayList<>(List.of("--fixed", "true"));
                f.addAll(List.of(flags));
                same(lit, f.toArray(new String[0]));
            }
        }
        String out = grep(true, "pending_gain_token", "--fixed", "true", "--limit", "1000");
        assertTrue(out.contains("ka/n/brand_new.c") && out.contains("kb/t/foo.txt") && out.contains("ka/k/kmalloc.c"), out);
        assertFalse(out.contains("dotfile"), out);
        String km = grep(true, "kmalloc_node", "--fixed", "true", "--limit", "1000");
        assertTrue(km.contains("ka/z/\uE001.c") && km.contains("ka/n/brand_new.c"), km);
        assertFalse(km.contains("ka/z/.kmalloc_node"), "deleted node must not come from a stale index entry: " + km);
        assertFalse(km.contains("ka/k/kmalloc.c:"), "changed file is read on its current content: " + km);
        // UTF-8 byte order: U+E000 and U+E001 sort before the supplementary U+10000
        assertTrue(km.indexOf("\uE000.c") < km.indexOf("\uE001.c") && km.indexOf("\uE001.c") < km.indexOf("\uD800\uDC00.c"), km);
        assertTrue(km.contains("pending file(s))"), km);
    }

    @Test
    void indexFileAndRefreshKeepTheIndexUsedAndExact() throws Exception {
        Path f = srcDir.resolve("k/kmalloc.c");
        Files.writeString(f, "int refreshed_token = 1;\nkmalloc_node again\n");
        Files.setLastModifiedTime(f, java.nio.file.attribute.FileTime.fromMillis(1_900_000_000_000L));
        refresh("ka", srcDir);
        assertEquals(0, pendingCount());
        same("refreshed_token", "--fixed", "true");
        String out = same("kmalloc_node", "--fixed", "true", "--limit", "1000");
        assertTrue(out.contains("0 pending file(s)"), out);
        Files.delete(srcDir.resolve("k/ml.c"));
        refresh("ka", srcDir);
        same("EXPORT_SYMBOL(f)", "--fixed", "true");
        same("return ptr", "--limit", "1000");
    }

    @Test
    void freshnessOnlyHidesNewOccurrencesInFilesNotYetRefreshed() throws Exception {
        // edited on disk without a refresh: the node is not pending, the index still describes the old content
        Files.writeString(srcDir.resolve("k/kmalloc.c"), "int stale_new_token = 1;\n");
        String idx = grep(true, "stale_new_token", "--fixed", "true");
        String scan = grep(false, "stale_new_token", "--fixed", "true");
        assertTrue(body(idx).contains("No matches"), "the index does not know the new text before the next refresh: " + idx);
        assertTrue(scan.contains("ka/k/kmalloc.c"), "index=false finds it: " + scan);
        // text the index remembers but the file lost: verified on the current bytes, so never a false row
        String old = grep(true, "KMALLOC_node", "--fixed", "true", "--source", "ka");
        assertFalse(old.contains("ka/k/kmalloc.c:"), old);
        assertEquals(body(grep(false, "KMALLOC_node", "--fixed", "true", "--source", "ka")), body(old));
        run("refresh", "--dir", srcDir.toString(), "--source", "ka");
        assertTrue(grep(true, "stale_new_token", "--fixed", "true").contains("ka/k/kmalloc.c"));
    }

    @Test
    void cacheFollowsMergeAndRebuild() throws Exception {
        String a = same("kmalloc_node", "--fixed", "true", "--limit", "1000");
        run("grep_index", "merge");
        assertEquals(body(a), body(same("kmalloc_node", "--fixed", "true", "--limit", "1000")));
        run("grep_index", "build");
        assertEquals(body(a), body(same("kmalloc_node", "--fixed", "true", "--limit", "1000")));
        Files.writeString(srcDir.resolve("k/extra_cache.c"), "kmalloc_node cache\n");
        run("index_file", srcDir.resolve("k/extra_cache.c").toString(), "--source", "ka");
        assertTrue(same("kmalloc_node", "--fixed", "true", "--limit", "1000").contains("ka/k/extra_cache.c"));
    }
}
