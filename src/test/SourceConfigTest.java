// @file_purpose Tests for the SourceConfig DAL: get/set/delete/list and h_language validation against a temp database (ticket 2381).
// @keywords SourceConfigTest source_config get set delete list h_language checkHLanguage setHLanguage
import lynxindex.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.*;

import static org.junit.jupiter.api.Assertions.*;

public class SourceConfigTest {

    @TempDir
    Path tempDir;

    private SourceConfig cfg;
    private long a, b;

    @BeforeEach
    void setUp() throws Exception {
        Database.initialize(new LynxIndexConfiguration(), tempDir.resolve("t.db").toString());
        Projects projects = new Projects(Database.getConnection());
        a = projects.ensureProject("a", "/tmp/a").id();
        b = projects.ensureProject("b", "/tmp/b").id();
        cfg = new SourceConfig(Database.getConnection());
    }

    @AfterEach
    void tearDown() {
        if (Database.isInitialized()) Database.close();
    }

    @Test
    void getUnset_isNull() throws Exception {
        assertNull(cfg.get(a, "k"));
        assertTrue(cfg.list(a).isEmpty());
    }

    @Test
    void set_thenGet_overwritesAndIsolatesSources() throws Exception {
        cfg.set(a, "k", "v1");
        cfg.set(a, "k", "v2");
        cfg.set(b, "k", "other");
        assertEquals("v2", cfg.get(a, "k"));
        assertEquals("other", cfg.get(b, "k"));
    }

    @Test
    void delete_reportsWhetherARowWasRemoved() throws Exception {
        cfg.set(a, "k", "v");
        assertTrue(cfg.delete(a, "k"));
        assertFalse(cfg.delete(a, "k"));
        assertNull(cfg.get(a, "k"));
    }

    @Test
    void list_returnsAllKeysOrdered() throws Exception {
        cfg.set(a, "z", "1");
        cfg.set(a, "m", "2");
        assertEquals(java.util.List.of("m", "z"), new java.util.ArrayList<>(cfg.list(a).keySet()));
        assertEquals("2", cfg.list(a).get("m"));
    }

    @Test
    void hLanguage_acceptsCAndCpp_clearsOnBlank_rejectsOthers() throws Exception {
        assertNull(cfg.getHLanguage(a));
        cfg.setHLanguage(a, "cpp");
        assertEquals("cpp", cfg.getHLanguage(a));
        cfg.setHLanguage(a, "c");
        assertEquals("c", cfg.getHLanguage(a));
        assertThrows(IllegalArgumentException.class, () -> cfg.setHLanguage(a, "objc"));
        assertThrows(IllegalArgumentException.class, () -> cfg.setHLanguage(a, "CPP"));
        assertEquals("c", cfg.getHLanguage(a), "rejected value must not change the stored one");
        cfg.setHLanguage(a, "");
        assertNull(cfg.getHLanguage(a));
        assertNull(SourceConfig.checkHLanguage(null));
        assertNotNull(SourceConfig.checkHLanguage("c++"));
    }
}
