// @file_purpose Tests for the Parsers DAL: name-keyed upsert returns a stable id, new version gets a new id, name format guard (ticket 2381).
// @keywords ParsersTest parsers idFor java@1 java@2 INSERT OR IGNORE same id cache findName
import lynxindex.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.*;

import static org.junit.jupiter.api.Assertions.*;

public class ParsersTest {

    @TempDir
    Path tempDir;

    private Parsers parsers;

    @BeforeEach
    void setUp() throws Exception {
        Database.initialize(new LynxIndexConfiguration(), tempDir.resolve("t.db").toString());
        parsers = new Parsers(Database.getConnection());
    }

    @AfterEach
    void tearDown() {
        if (Database.isInitialized()) Database.close();
    }

    private int count() throws Exception {
        try (Statement s = Database.getConnection().createStatement();
             ResultSet rs = s.executeQuery("SELECT count(*) FROM parsers")) {
            return rs.getInt(1);
        }
    }

    @Test
    void notSeeded_rowCreatedOnFirstUse() throws Exception {
        assertEquals(0, count());
        long id = parsers.idFor("java@1");
        assertEquals(1, count());
        assertEquals("java@1", parsers.findName(id));
    }

    @Test
    void sameNameTwice_sameId_oneRow() throws Exception {
        long first = parsers.idFor("java@1");
        assertEquals(first, parsers.idFor("java@1"));
        assertEquals(first, new Parsers(Database.getConnection()).idFor("java@1"));
        assertEquals(1, count());
    }

    @Test
    void differentVersion_newId() throws Exception {
        long v1 = parsers.idFor("java@1");
        long v2 = parsers.idFor("java@2");
        assertNotEquals(v1, v2);
        assertEquals(2, count());
    }

    @Test
    void existingRowIsReusedWhenCacheIsEmpty() throws Exception {
        long id = parsers.idFor("c@1");
        Parsers.clearCache();
        assertEquals(id, parsers.idFor("c@1"));
        assertEquals(1, count());
    }

    @Test
    void cacheIsPerDatabase() throws Exception {
        parsers.idFor("x@1");
        parsers.idFor("c@1");
        Database.close();
        Database.initialize(new LynxIndexConfiguration(), tempDir.resolve("other.db").toString());
        Parsers other = new Parsers(Database.getConnection());
        assertEquals(1, other.idFor("c@1"), "fresh database must not reuse another database's cached id");
    }

    @Test
    void invalidName_rejected() {
        for (String bad : new String[] {"java", "java@", "Java@1", "java@x", "java@1 ", "tree_sitter_java", null}) {
            assertThrows(IllegalArgumentException.class, () -> parsers.idFor(bad), String.valueOf(bad));
        }
    }
}
