// @file_purpose Unit tests for the eval file resolution (single file, comma list, directory of *.md) and the config keys of the removed question search
// @keywords eval resolveEvalFiles directory sorted md question_search removed keys ignored warning ticket 3270
import lynxindex.*;
import lynxindex.commands.EvalCommand;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

public class EvalFileResolveTest {

    @Test
    void resolveEvalFiles_directoryListsSortedMdFiles(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("b.md"), "x");
        Files.writeString(dir.resolve("a.md"), "x");
        Files.writeString(dir.resolve("notes.txt"), "x");
        List<Path> files = EvalCommand.resolveEvalFiles(dir.toString());
        assertEquals(List.of(dir.resolve("a.md"), dir.resolve("b.md")), files);
        assertEquals(2, EvalCommand.resolveEvalFiles(dir.resolve("a.md") + "," + dir.resolve("b.md")).size());
    }

    /** Ticket 3270: a configuration file that still has the question_search_* keys loads, the keys are ignored with one warning. */
    @Test
    void oldConfigWithQuestionSearchKeys_loadsAndWarnsOnce() throws Exception {
        String json = "{\n  \"meili_host\": \"http://127.0.0.1:7799\",\n"
            + "  \"question_search_api_url\": \"https://x.invalid\",\n"
            + "  \"question_search_model\": \"m\",\n  \"question_search_cache_size\": \"5\"\n}";
        PrintStream old = System.err;
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        System.setErr(new PrintStream(err));
        try {
            LynxIndexConfiguration c = LynxIndexConfiguration.fromJson(json);
            assertEquals("http://127.0.0.1:7799", c.meili_host);
            assertFalse(c.toJson().contains("question_search"), "saving drops the removed keys");
        } finally {
            System.setErr(old);
        }
        String text = err.toString();
        assertEquals(1, text.split("question_search_\\* belong to a removed feature", -1).length - 1, text);
    }

    @Test
    void configWithoutRemovedKeys_loadsWithoutWarning() throws Exception {
        PrintStream old = System.err;
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        System.setErr(new PrintStream(err));
        try {
            LynxIndexConfiguration.fromJson("{ \"meili_host\": \"http://h:1\" }");
        } finally {
            System.setErr(old);
        }
        assertFalse(err.toString().contains("removed feature"), err.toString());
    }
}
