// @file_purpose Unit tests for IdentifierSplitter: camelCase, PascalCase, acronyms, digits, snake_case, SCREAMING_CASE and text scanning
// @keywords IdentifierSplitter splitIdentifier splitText camelCase snake_case acronym digits content_words ticket 2550
import lynxindex.IdentifierSplitter;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

public class IdentifierSplitterTest {

    @Test void camelCase() {
        assertEquals(List.of("upload", "with", "retry"), IdentifierSplitter.splitIdentifier("uploadWithRetry"));
    }

    @Test void pascalCase() {
        assertEquals(List.of("upload", "with", "retry"), IdentifierSplitter.splitIdentifier("UploadWithRetry"));
    }

    @Test void acronymFollowedByWordAndDigit() {
        assertEquals(List.of("http", "server", "2"), IdentifierSplitter.splitIdentifier("HTTPServer2"));
    }

    @Test void acronymInTheMiddle() {
        assertEquals(List.of("parse", "xml", "file"), IdentifierSplitter.splitIdentifier("parseXMLFile"));
        assertEquals(List.of("get", "url"), IdentifierSplitter.splitIdentifier("getURL"));
    }

    @Test void snakeCase() {
        assertEquals(List.of("upload", "with", "retry"), IdentifierSplitter.splitIdentifier("upload_with_retry"));
    }

    @Test void screamingCase() {
        assertEquals(List.of("upload", "retry"), IdentifierSplitter.splitIdentifier("UPLOAD_RETRY"));
        assertEquals(List.of("max", "path", "len"), IdentifierSplitter.splitIdentifier("MAX_PATH_LEN"));
    }

    @Test void digitsSplit() {
        assertEquals(List.of("utf", "8"), IdentifierSplitter.splitIdentifier("utf8"));
        assertEquals(List.of("md", "5", "sum"), IdentifierSplitter.splitIdentifier("md5Sum"));
    }

    @Test void leadingAndRepeatedUnderscores() {
        assertEquals(List.of("kmalloc"), IdentifierSplitter.splitIdentifier("__kmalloc"));
        assertEquals(List.of("a", "b"), IdentifierSplitter.splitIdentifier("a__b"));
    }

    @Test void plainWordAndEmpty() {
        assertEquals(List.of("retry"), IdentifierSplitter.splitIdentifier("retry"));
        assertEquals(List.of("retry"), IdentifierSplitter.splitIdentifier("Retry"));
        assertEquals(List.of("html"), IdentifierSplitter.splitIdentifier("HTML"));
        assertTrue(IdentifierSplitter.splitIdentifier("").isEmpty());
        assertTrue(IdentifierSplitter.splitIdentifier(null).isEmpty());
    }

    @Test void splitTextSkipsPlainWordsAndDeduplicates() {
        assertEquals("upload with retry",
            IdentifierSplitter.splitText("call uploadWithRetry(x); then upload_with_retry again"));
        assertEquals("", IdentifierSplitter.splitText("plain words only, and Title Case"));
        assertEquals("", IdentifierSplitter.splitText(""));
        assertEquals("", IdentifierSplitter.splitText(null));
    }

    @Test void splitTextSeveralIdentifiersAndPunctuation() {
        assertEquals("http server 2 upload retry",
            IdentifierSplitter.splitText("new HTTPServer2(); // UPLOAD_RETRY"));
        assertEquals("foo bar", IdentifierSplitter.splitText("a->fooBar.baz"));
    }

    @Test void splitTextSkipsTokensStartingWithDigit() {
        assertEquals("", IdentifierSplitter.splitText("0xFF 1024 16kb 3D"));
    }
}
