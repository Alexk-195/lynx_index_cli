// @file_purpose Tests for refresh source arguments: optional --dir from the database and the no-argument error
// @keywords refresh dir database source list no-args error unknown source
import lynxindex.*;
import org.junit.jupiter.api.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.sql.Statement;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

@org.junit.jupiter.api.Tag("slow")
public class RefreshSourceArgsTest extends RefreshTestBase {

    // -------------------------------------------------------------------------
    // Optional --dir: read directory from the database
    // -------------------------------------------------------------------------

    /**
     * After a first refresh registers the source with its path, a subsequent
     * refresh with --source but no --dir reads the directory from the database.
     */
    @Test
    void refreshWithoutDir_readsDirectoryFromDatabase() throws Exception {
        writeFile("first.c", makeLargeContent(2048));
        run("refresh", "--dir", srcDir.toString(), "--source", "mylib");
        assertNotNull(nodes.findByPath("mylib/first.c"), "Node must exist after first refresh");

        // Add a new file, then refresh with source only (no --dir)
        writeFile("second.c", makeLargeContent(2048));
        String out = run("refresh", "--source", "mylib");

        assertTrue(out.contains("Using directory from database"),
            "Must report reading dir from database. Got: " + out);
        assertNotNull(nodes.findByPath("mylib/second.c"),
            "New file must be indexed when dir is read from database");
    }

    /**
     * refresh --source for an unknown source (never indexed) must error, since
     * there is no directory recorded in the database to fall back to.
     */
    @Test
    void refreshWithoutDir_unknownSource_errors() throws Exception {
        String out = run("refresh", "--source", "never_indexed");
        assertTrue(out.contains("not found in database"),
            "Unknown source without --dir must error. Got: " + out);
    }

    // -------------------------------------------------------------------------
    // No arguments: an error with a hint (ticket 2982, was a source listing)
    // -------------------------------------------------------------------------

    @Test
    void refreshNoArgs_isErrorNamingSources() throws Exception {
        writeFile("a.c", makeLargeContent(2048));
        run("refresh", "--dir", srcDir.toString(), "--source", "alpha");

        String out = run("refresh");
        assertTrue(out.contains("refresh needs --source"), "Got: " + out);
        assertTrue(out.contains("alpha"), "Must name the indexed source 'alpha'. Got: " + out);
        assertEquals(1, cli.getExitCode());
    }

    @Test
    void refreshNoArgs_noSources_saysSo() throws Exception {
        String out = run("refresh");
        assertTrue(out.contains("no sources indexed"), "Got: " + out);
        assertEquals(1, cli.getExitCode());
    }

}
