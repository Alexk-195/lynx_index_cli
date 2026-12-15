// @file_purpose Tests the legacy lynx_find index notice using throw-away Meilisearch indexes only
// @keywords LegacyIndexNotice legacy index warning default renamed explicit name no warning ticket 1942
import lynxindex.*;
import lynxindex.refresh.LegacyIndexNotice;
import org.junit.jupiter.api.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** Uses unique throw-away index names; never touches lynx_find, lynx_index or any real index. */
@org.junit.jupiter.api.Tag("slow")
@org.junit.jupiter.api.Tag("meili")
public class LegacyIndexNoticeTest {
    private MeiliClient meili;
    private String newName;
    private String oldName;

    @BeforeEach
    void setUp() {
        LynxIndexConfiguration cfg = new LynxIndexConfiguration();
        String key = System.getenv(cfg.meili_master_key_env_name);
        meili = new MeiliClient(TestMeili.url(), key);
        TestMeili.assumeAvailable(meili.isReachable(), "Meilisearch not available - skipping");
        TestMeili.assumeAvailable(meili.canAuthenticate(), "Meilisearch authentication failed - skipping");
        long t = System.nanoTime();
        newName = "lynx_test_notice_new_" + t;
        oldName = "lynx_test_notice_old_" + t;
    }

    @AfterEach
    void tearDown() throws Exception {
        if (meili == null || !meili.isReachable()) return;
        for (String n : new String[] {newName, oldName}) {
            try { meili.deleteIndex(n); } catch (Exception ignored) {}
        }
    }

    @Test
    void defaultsAreRenamed() {
        assertEquals("lynx_index", new LynxIndexConfiguration().meili_index_name);
        assertEquals("lynx_index.log", new LynxIndexConfiguration().log_file);
    }

    @Test
    void warnsWhenNewDefaultMissingAndLegacyExists() throws Exception {
        meili.ensureIndexWithSettings(oldName);
        String w = LegacyIndexNotice.check(meili, newName, newName, oldName);
        assertNotNull(w);
        assertTrue(w.contains(newName) && w.contains(oldName) && w.contains("--config") && w.contains("index_push"), w);
        assertFalse(w.contains("\n"), "one line");
    }

    @Test
    void noWarningWhenNewIndexExists() throws Exception {
        meili.ensureIndexWithSettings(oldName);
        meili.ensureIndexWithSettings(newName);
        assertNull(LegacyIndexNotice.check(meili, newName, newName, oldName));
    }

    @Test
    void noWarningWhenLegacyMissing() throws Exception {
        assertNull(LegacyIndexNotice.check(meili, newName, newName, oldName));
    }

    @Test
    void explicitNonDefaultNameNeverWarns() throws Exception {
        meili.ensureIndexWithSettings(oldName);
        assertNull(LegacyIndexNotice.check(meili, "some_explicit_" + newName, newName, oldName));
        assertNull(LegacyIndexNotice.check(meili, oldName, newName, oldName));
    }
}
