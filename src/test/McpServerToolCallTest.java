// @file_purpose Tests for McpProtocolHandler tools/call: offline (DB-only) tool calls, error shaping, help
// @keywords tools/call find_files list_folder read_file_lines help isError unknown tool missing param offline
import lynxindex.*;
import org.junit.jupiter.api.*;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

@org.junit.jupiter.api.Tag("slow")
public class McpServerToolCallTest extends McpServerTestBase {

    // =========================================================================
    // Offline tool call tests (DB only, no Meili)
    // =========================================================================

    @Test
    void toolCall_findFile_emptyDB_returnsCleanNoResultMessage() throws Exception {
        String text = toolCallText("find_files", "{\"name\":\"socket.c\"}");
        assertFalse(text.startsWith("Error:"), "Should not be an error, got: " + text);
        assertTrue(text.contains("socket.c") || text.contains("No") || text.contains("0"),
            "Expected empty-result message, got: " + text);
    }

    @Test
    void toolCall_findFile_emptyResult_isNotError() throws Exception {
        JsonNode result = toolCallResult("find_files", "{\"name\":\"xyzzy_no_such_file\"}");
        assertFalse(result.path("isError").asBoolean(),
            "Empty result should not be isError=true");
    }

    @Test
    void toolCall_removedOldToolNames_areGenericUnknownTool() throws Exception {
        for (String old : new String[]{"get_chunk", "expand_context", "get_file", "find_file", "explore_structure"}) {
            JsonNode result = toolCallResult(old, "{}");
            assertTrue(result.path("isError").asBoolean(), old + " must be rejected");
            String text = result.path("content").get(0).path("text").asText();
            assertTrue(text.contains("Unknown tool: " + old), "Expected generic Unknown tool error, got: " + text);
            assertFalse(text.contains("read_") || text.contains("list_folder") || text.contains("find_files"),
                "No rename hint expected, got: " + text);
        }
    }

    @Test
    void toolCall_oldParameterNames_areNotAccepted() throws Exception {
        JsonNode r1 = toolCallResult("read_file_lines", "{\"id\":1}");
        assertTrue(r1.path("isError").asBoolean(), "old param 'id' must not satisfy uid");
        assertTrue(r1.path("content").get(0).path("text").asText().contains("Give path"));
        JsonNode r2 = toolCallResult("read_file_lines", "{\"path\":\"a/b\",\"start\":1,\"end\":2}");
        assertTrue(r2.path("isError").asBoolean(), "old params start/end are ignored; the unknown path is the error");
    }

    @Test
    void toolCall_removedReaders_answerNoticeNamingReadFileLines() throws Exception {
        for (String old : new String[]{"read_chunk", "read_file", "read_lines"}) {
            JsonNode result = toolCallResult(old, "{\"uid\":\"C-1\"}");
            assertTrue(result.path("isError").asBoolean(), old + " must be rejected");
            String text = result.path("content").get(0).path("text").asText();
            assertEquals("Error: Unknown tool: " + old + ". Replaced by read_file_lines in 9.11.0: read_file_lines(uid=C-...) for a search hit,"
                + " read_file_lines(path, start_line, end_line) for a range.", text);
        }
    }

    @Test
    void toolCall_readFileLines_fileUid_showsWholeFile() throws Exception {
        indexFile("hintme.txt", "fileuidproj");
        Nodes.Entry node = new Nodes(Database.getConnection()).findByPath("fileuidproj/hintme.txt");
        assertNotNull(node);
        String fileUid = Uid.format(Uid.Kind.FILE, node.id());
        String text = toolCallText("read_file_lines", "{\"uid\":\"" + fileUid + "\"}");
        assertTrue(text.startsWith("path: fileuidproj/hintme.txt\nuid: " + fileUid + "\n"), text);
        assertTrue(text.contains("1: line1"), text);
    }

    @Test
    void toolCall_readFileLines_routes_andPlainNumberError() throws Exception {
        indexFile("rfl.txt", "rflproj");
        Nodes nodes = new Nodes(Database.getConnection());
        Nodes.Entry node = nodes.findByPath("rflproj/rfl.txt");
        assertNotNull(node);
        String fileUid = Uid.format(Uid.Kind.FILE, node.id());
        Chunks.Entry chunk = new Chunks(Database.getConnection()).add(node.id(), 0, 1, 2, 2, false);
        String chunkUid = Uid.format(Uid.Kind.CHUNK, chunk.id());

        String file = toolCallText("read_file_lines", "{\"path\":\"rflproj/rfl.txt\"}");
        assertTrue(file.startsWith("path: rflproj/rfl.txt\nuid: " + fileUid + "\nlines: 1-3 of 3\n1: line1\n2: line2\n3: line3"), file);

        String chunkOut = toolCallText("read_file_lines", "{\"uid\":\"" + chunkUid + "\",\"context_lines\":0}");
        assertTrue(chunkOut.contains("uid: " + chunkUid + " (file " + fileUid + ")\nlines: 2-2 of 3\n2: line2"), chunkOut);

        String ranged = toolCallText("read_file_lines", "{\"uid\":\"" + chunkUid + "\",\"start_line\":1,\"end_line\":1}");
        assertTrue(ranged.startsWith("Hint: " + chunkUid + " is a chunk of " + fileUid + "; showing the requested lines 1-1."), ranged);

        String folder = toolCallText("read_file_lines", "{\"path\":\"rflproj\"}");
        assertTrue(folder.startsWith("Hint: ") && folder.contains("is a folder; showing its entries.") && folder.contains(fileUid), folder);

        JsonNode plain = toolCallResult("read_file_lines", "{\"uid\":\"" + node.id() + "\"}");
        assertTrue(plain.path("isError").asBoolean());
        assertTrue(plain.path("content").get(0).path("text").asText().contains("is a plain number: give a UID with its prefix, F-"));

        JsonNode none = toolCallResult("read_file_lines", "{}");
        assertTrue(none.path("content").get(0).path("text").asText().contains("Give path"), none.toString());
    }

    @Test
    void toolCall_outlineOnFolder_andListFolderOnChunk_showFolderListing() throws Exception {
        indexFile("lst.txt", "lstproj");
        Nodes nodes = new Nodes(Database.getConnection());
        Nodes.Entry node = nodes.findByPath("lstproj/lst.txt");
        Chunks.Entry chunk = new Chunks(Database.getConnection()).add(node.id(), 0, 1, 2, 2, false);
        String chunkUid = Uid.format(Uid.Kind.CHUNK, chunk.id());
        String fileUid = Uid.format(Uid.Kind.FILE, node.id());
        String out = toolCallText("list_folder", "{\"uid\":\"" + chunkUid + "\"}");
        assertTrue(out.startsWith("Hint: " + chunkUid + " is a chunk of file " + fileUid + "; showing its folder F-"), out);
        assertTrue(out.contains("lstproj/lst.txt  [file]  " + fileUid), out);
        String rootUid = Uid.format(Uid.Kind.FILE, nodes.findByPath("lstproj").id());
        String ol = toolCallText("outline", "{\"path\":\"lstproj\"}");
        assertTrue(ol.startsWith("Hint: " + rootUid + " is a folder; showing its entries."), ol);
        assertTrue(ol.contains("lstproj/lst.txt  [file]  " + fileUid), ol);
    }

    @Test
    void toolCall_exploreStructure_unknownSource_isError() throws Exception {
        JsonNode result = toolCallResult("list_folder", "{\"source\":\"nonexistent\"}");
        assertTrue(result.path("isError").asBoolean(), "Unknown source should produce isError=true");
        String text = result.path("content").get(0).path("text").asText();
        assertTrue(text.startsWith("Error:"), "Expected 'Error:' prefix, got: " + text);
        assertFalse(text.contains("Exception"), "Should not contain stack trace class names");
    }

    @Test
    void toolCall_findFile_withIndexedFile_returnsHit() throws Exception {
        indexFile("mysocket.c", "testproject");
        String text = toolCallText("find_files", "{\"name\":\"socket\"}");
        assertTrue(text.contains("mysocket.c"), "Expected filename in result, got: " + text);
    }

    @Test
    void toolCall_exploreStructure_withIndexedFile_showsChildren() throws Exception {
        indexFile("alpha.c", "myproj");
        String text = toolCallText("list_folder", "{\"source\":\"myproj\"}");
        assertTrue(text.contains("alpha.c"), "Expected file in structure, got: " + text);
    }

    @Test
    void toolCall_search_meiliUnreachable_isError() throws Exception {
        cli.getConfig().meili_host = "http://localhost:19999";
        JsonNode result = toolCallResult("search", "{\"query\":\"tcp\"}");
        assertTrue(result.path("isError").asBoolean(),
            "Unreachable Meili should produce isError=true");
        String text = result.path("content").get(0).path("text").asText();
        assertTrue(text.startsWith("Error:"),
            "Expected 'Error:' prefix for unreachable Meili, got: " + text);
        assertFalse(text.contains("at lynxindex"),
            "Should not contain stack trace lines, got: " + text);
    }

    @Test
    void toolCall_getChunk_unknownPath_isError() throws Exception {
        JsonNode result = toolCallResult("read_file_lines",
            "{\"path\":\"no/such/file.c\",\"start_line\":1,\"end_line\":10}");
        assertTrue(result.path("isError").asBoolean());
        String text = result.path("content").get(0).path("text").asText();
        assertTrue(text.startsWith("Error:"), "Expected error message, got: " + text);
    }

    @Test
    void searchWithQuestion_isRemovedAndAnswersWithTheRemovedNotice_ticket3270() throws Exception {
        JsonNode result = toolCallResult("search_with_question",
            "{\"question\":\"how does X work?\",\"keywords\":\"x\"}");
        assertTrue(result.path("isError").asBoolean(), result.toString());
        String text = result.path("content").get(0).path("text").asText();
        assertTrue(text.contains("Removed in 10.12.0") && text.contains("search"), text);
    }

    @Test
    void toolCall_unknownTool_isError() throws Exception {
        JsonNode result = toolCallResult("no_such_tool", "{\"x\":\"y\"}");
        // The tool is not in the registry so dispatchStructured returns false
        assertTrue(result.path("isError").asBoolean());
    }

    @Test
    void toolCall_missingRequiredParam_isError() throws Exception {
        // search without 'query'
        JsonNode result = toolCallResult("search", "{\"source\":\"linux\"}");
        assertTrue(result.path("isError").asBoolean());
        String text = result.path("content").get(0).path("text").asText();
        assertTrue(text.startsWith("Error:"), "Expected 'Error:' prefix, got: " + text);
    }

    @Test
    void toolCall_help_returnsReference() throws Exception {
        String text = toolCallText("help", "{}");
        assertTrue(text.contains("LYNX_INDEX QUICK REFERENCE"), "Expected header in help output");
        assertTrue(text.contains("PATH FORMAT"),  "Expected path format section");
        assertTrue(text.contains("WORKFLOW"),     "Expected workflow section");
        assertTrue(text.contains("SOURCE PARAMETER"), "Expected source rules section");
        assertTrue(text.contains("SORT FIELDS"),  "Expected sort fields section");
        assertTrue(text.contains("mtime"),        "Expected mtime listed as sort field");
        // must be idempotent — calling twice returns identical content
        String text2 = toolCallText("help", "{}");
        assertEquals(text, text2, "help output must be idempotent");
    }


    // -- Ticket 2300: grep over MCP --

    private void indexTextFile(String filename, String source, String content) throws Exception {
        java.nio.file.Path f = tempDir.resolve(filename);
        java.nio.file.Files.writeString(f, content);
        cli.initializeArgs(new String[]{"index_file", f.toString(), "--source", source});
        cli.runNonInteractive();
    }

    @Test
    void toolCall_grep_returnsMatchLines_withoutProfileBlock() throws Exception {
        indexTextFile("slab.c", "grepsrc", "int a;\nvoid KmallocNode(void);\nint b;\n");
        JsonNode result = toolCallResult("grep", "{\"pattern\":\"KmallocNode\",\"fixed\":true,\"source\":\"grepsrc\"}");
        assertFalse(result.path("isError").asBoolean(), "got: " + result);
        String text = result.path("content").get(0).path("text").asText();
        assertTrue(text.contains("slab.c") && text.contains("KmallocNode"), "match line expected, got: " + text);
        assertFalse(text.contains("Profile (grep)"), "no profiling block by default over MCP, got: " + text);
    }

    @Test
    void toolCall_grep_caseSensitive_andProfileOptIn() throws Exception {
        indexTextFile("case.c", "grepsrc2", "Hello\n");
        String miss = toolCallText("grep", "{\"pattern\":\"hello\",\"source\":\"grepsrc2\"}");
        assertTrue(miss.contains("No matches"), "grep is case-sensitive by default, got: " + miss);
        String hit = toolCallText("grep", "{\"pattern\":\"hello\",\"ignore_case\":true,\"source\":\"grepsrc2\",\"profile\":true}");
        assertTrue(hit.contains("case.c"), "got: " + hit);
        assertTrue(hit.contains("Profile (grep)"), "profile=true must print the block, got: " + hit);
    }

    @Test
    void toolCall_count_withoutMeili_isCleanError_andNeedsQuery() throws Exception {
        cli.getConfig().meili_host = "http://localhost:19999";
        JsonNode result = toolCallResult("count", "{\"query\":\"anything\"}");
        assertTrue(result.path("isError").asBoolean(), "Meili unreachable must be an error");
        JsonNode missing = toolCallResult("count", "{}");
        assertTrue(missing.path("isError").asBoolean());
        assertTrue(missing.path("content").get(0).path("text").asText().contains("count needs: query"));
    }

    @Test
    void toolCall_dbQuery_isRemovedFromMcp_ticket3260() throws Exception {
        JsonNode r = toolCallResult("db_query", "{\"sql\":\"SELECT 1\"}");
        assertTrue(r.path("isError").asBoolean(), r.toString());
        String text = r.path("content").get(0).path("text").asText();
        assertTrue(text.contains("Removed from MCP") && text.contains("search_by_element"), text);
        assertFalse(text.contains("(1 row"), "the SQL must not run over MCP");
    }
}
