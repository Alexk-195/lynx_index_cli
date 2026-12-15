// @file_purpose Interface of one SQLite schema migration step (version N to N+1)
// @keywords migration schema step interface fromVersion migrate user_version
package lynxindex.migrations;

import java.sql.Connection;
import java.sql.SQLException;

/** One idempotent schema upgrade from {@link #fromVersion()} to {@code fromVersion() + 1}. */
public interface SchemaMigration {

    /** The schema version this step upgrades from; the step leads to {@code fromVersion() + 1}. */
    int fromVersion();

    /** Applies the step. Must be safe to re-run on an already-migrated database. */
    void migrate(Connection conn) throws SQLException;
}
