// @file_purpose Status section: PASS/WARN/FAIL environment checks with fix hints (ex doctor)
// @keywords status checks doctor PASS WARN FAIL FTS5 Meilisearch auth master key env
package lynxindex.status;

import lynxindex.PN;
import lynxindex.ConfigValues;
import lynxindex.Database;
import lynxindex.LynxIndexConfiguration;
import lynxindex.MeiliClient;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/** Runs the environment/configuration checks. Never throws; every failure becomes a check row. */
public final class StatusChecksSection {

    public record Check(String name, String status, String detail) {}

    public record Result(List<Check> checks) {
        public int fails() { return count("FAIL"); }
        public int warns() { return count("WARN"); }
        private int count(String s) {
            int n = 0;
            for (Check c : checks) if (s.equals(c.status())) n++;
            return n;
        }
        public String summary() {
            return fails() == 0
                ? (warns() == 0 ? "All checks passed" : "OK with " + warns() + " warning(s)")
                : fails() + " check(s) FAILED, " + warns() + " warning(s)";
        }
    }

    private StatusChecksSection() {}

    /**
     * @param sourceCount number of indexed sources (unfiltered)
     * @param meili       client for the configured server
     * @param reachable   result of {@code meili.isReachable()}, computed once by the caller
     */
    public static Result collect(Connection conn, LynxIndexConfiguration config, int sourceCount,
                                 MeiliClient meili, boolean reachable) {
        List<Check> checks = new ArrayList<>();
        checks.add(new Check("Java runtime", "PASS", System.getProperty("java.version")));

        try {
            int actual = StatusDatabaseSection.readUserVersion(conn);
            int expected = lynxindex.DatabaseSchema.SCHEMA_VERSION;
            checks.add(actual == expected
                ? new Check("DB schema", "PASS", "v" + actual)
                : new Check("DB schema", "FAIL", "v" + actual + " != expected v" + expected
                    + "; recreate the database"));
        } catch (SQLException e) {
            checks.add(new Check("DB schema", "FAIL", e.getMessage()));
        }

        try {
            checks.add(Database.hasFts5(conn)
                ? new Check("SQLite FTS5", "PASS", "available")
                : new Check("SQLite FTS5", "FAIL", "SQLite lacks FTS5; find_files/filename search unavailable"));
        } catch (SQLException e) {
            checks.add(new Check("SQLite FTS5", "FAIL", e.getMessage()));
        }

        checks.add(reachable
            ? new Check("Meili reachable", "PASS", config.meili_host)
            : new Check("Meili reachable", "FAIL", "not reachable at " + config.meili_host + "; start Meilisearch"));
        if (reachable) {
            boolean authed;
            try {
                authed = meili.canAuthenticate();
            } catch (RuntimeException e) {
                authed = false;
            }
            checks.add(authed
                ? new Check("Meili auth", "PASS", "authenticated")
                : new Check("Meili auth", "FAIL", "auth failed; check master key env var"));
        }

        String keyEnv = config.meili_master_key_env_name;
        if (!ConfigValues.isUnset(keyEnv)) {
            String val = System.getenv(keyEnv);
            checks.add(val != null && !val.isBlank()
                ? new Check("Master key env", "PASS", keyEnv + " is set")
                : new Check("Master key env", "WARN", keyEnv + " unset; needed only if Meili auth is enabled"));
        } else {
            checks.add(new Check("Master key env", "PASS", "auth disabled (None)"));
        }

        checks.add(sourceCount > 0
            ? new Check("Indexed sources", "PASS", sourceCount + " source(s)")
            : new Check("Indexed sources", "WARN", "none indexed; run '" + PN.refresh + " --dir <path> --source <name>'"));

        if (reachable) {
            try {
                long docs = meili.countDocuments(config.meili_index_name);
                checks.add(new Check("Meili index", "PASS", config.meili_index_name + " (" + docs + " doc(s))"));
            } catch (Exception e) {
                if (e instanceof InterruptedException) Thread.currentThread().interrupt();
                checks.add(new Check("Meili index", "WARN",
                    "index '" + config.meili_index_name + "' not readable; run '" + PN.init + "' or '" + PN.reindex + "'"));
            }
        }
        return new Result(checks);
    }
}
