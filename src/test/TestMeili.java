// @file_purpose Shared test helper: the Meilisearch URL the integration tests use (dedicated test instance from run.sh)
// @keywords TestMeili url lynx.meili_test_url MEILI_TEST_URL dedicated test Meilisearch port 7700 opt-in
/** Where integration tests find Meilisearch (ticket 2985): {@code -Dlynx.meili_test_url}, set by {@code ./run.sh test*}. */
final class TestMeili {
    /** Strict mode: with {@code LYNX_REQUIRE_MEILI=1} (set by {@code ./run.sh test*}) a missing Meilisearch fails instead of skipping. */
    static boolean strict() {
        return "1".equals(System.getenv("LYNX_REQUIRE_MEILI"));
    }

    /** Replaces {@code assumeTrue(meili available)}: skips when Meilisearch is missing, but fails in strict mode. */
    static void assumeAvailable(boolean available, String message) {
        if (!available && strict()) {
            org.junit.jupiter.api.Assertions.fail("LYNX_REQUIRE_MEILI=1 but Meilisearch is not available: " + message);
        }
        org.junit.jupiter.api.Assumptions.assumeTrue(available, message);
    }

    private TestMeili() {}

    /** The test Meilisearch URL; falls back to http://localhost:7700 only when run outside run.sh (e.g. from an IDE). */
    static String url() {
        String v = System.getProperty("lynx.meili_test_url");
        return v == null || v.isBlank() ? "http://localhost:7700" : v;
    }
}
