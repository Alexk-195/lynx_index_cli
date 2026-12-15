// @file_purpose Unit tests for search collapse-in-code (collapseByPath) and limit/max_chunks validation (ticket 1710)
// @keywords search collapse collapseByPath max_chunks matched_chunks validateLimits limit ceiling order
import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.util.List;
import lynxindex.ConsoleOutput;
import lynxindex.MeiliClient.SearchHit;
import lynxindex.commands.SearchCommand;
import org.junit.jupiter.api.Test;

class SearchCollapseTest {

    private static SearchHit hit(long id, String path) {
        return new SearchHit(id, "s", path, 1, 10, "code", "snip", "content");
    }

    private static final List<SearchHit> CHUNKS = List.of(
        hit(1, "s/a.c"), hit(2, "s/b.c"), hit(3, "s/a.c"), hit(4, "s/c.c"), hit(5, "s/b.c"), hit(6, "s/a.c"));

    @Test
    void keepsFirstChunkPerFileInRankOrder() {
        List<SearchHit> out = SearchCommand.collapseByPath(CHUNKS, 10);
        assertEquals(List.of("s/a.c", "s/b.c", "s/c.c"), out.stream().map(SearchHit::path).toList());
        assertEquals(List.of(1L, 2L, 4L), out.stream().map(SearchHit::id).toList(),
            "best (first) chunk per file, never a later one");
    }

    @Test
    void countsChunksPerFileWithinWindow() {
        List<SearchHit> out = SearchCommand.collapseByPath(CHUNKS, 10);
        assertEquals(List.of(3, 2, 1), out.stream().map(SearchHit::matchedChunks).toList());
    }

    @Test
    void limitIsCeilingOnFilesAndCountsStillCoverWindow() {
        List<SearchHit> two = SearchCommand.collapseByPath(CHUNKS, 2);
        assertEquals(List.of("s/a.c", "s/b.c"), two.stream().map(SearchHit::path).toList());
        assertEquals(3, two.get(0).matchedChunks());
        assertEquals(3, SearchCommand.collapseByPath(CHUNKS, 50).size(), "fewer files than limit: return what exists");
    }

    @Test
    void emptyInputGivesEmpty() {
        assertTrue(SearchCommand.collapseByPath(List.of(), 5).isEmpty());
    }

    @Test
    void uncollapsedHitHasMatchedChunksOne() {
        assertEquals(1, hit(1, "s/a.c").matchedChunks());
    }

    @Test
    void validateLimits_rejectsBadValues() {
        assertThrows(IllegalArgumentException.class, () -> SearchCommand.validateLimits(20, 0, true));
        assertThrows(IllegalArgumentException.class, () -> SearchCommand.validateLimits(20, 10, true));
        assertThrows(IllegalArgumentException.class, () -> SearchCommand.validateLimits(0, 100, true));
        assertThrows(IllegalArgumentException.class, () -> SearchCommand.validateLimits(20, 5000, true));
        assertThrows(IllegalArgumentException.class, () -> SearchCommand.validateLimits(5000, 100, false));
    }

    @Test
    void validateLimits_acceptsValidAndIgnoresMaxChunksWithoutCollapse() {
        assertDoesNotThrow(() -> SearchCommand.validateLimits(20, 100, true));
        assertDoesNotThrow(() -> SearchCommand.validateLimits(20, 20, true));
        assertDoesNotThrow(() -> SearchCommand.validateLimits(20, 1, false), "max_chunks ignored without collapse");
    }

    private static String render(boolean collapsed) {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        ConsoleOutput console = new ConsoleOutput(new PrintStream(bos), false);
        List<SearchHit> hits = collapsed ? SearchCommand.collapseByPath(CHUNKS, 10) : CHUNKS;
        SearchCommand.printResults(console, hits, collapsed);
        return bos.toString();
    }

    @Test
    void outputHasSameColumnsInBothModesWithSnippetAndFooter() {
        for (boolean collapsed : new boolean[] {true, false}) {
            String out = render(collapsed);
            assertTrue(out.contains("UID") && out.contains("FILE_UID") && !out.contains("CHUNK_ID"), out);
            assertTrue(out.contains(lynxindex.Uid.format(lynxindex.Uid.Kind.CHUNK, CHUNKS.get(0).id())), out);
            assertTrue(out.contains("SNIPPET") && out.contains("MATCHES") && out.contains("snip"), out);
            assertFalse(out.contains("CHUNKS"), out);
            assertFalse(out.matches("(?s).*\\bID\\b.*"), out);
            assertTrue(out.contains("Next: read_file_lines(uid=<UID>) or read_file_lines(uid=<FILE_UID>, start_line=<a>, end_line=<b>) or read_outline(uid=<FILE_UID>)"), out);
        }
    }
}
