// @file_purpose Version-ordered registry of schema migrations; defines the latest schema version
// @keywords migrations registry ordered list LATEST_VERSION upgrade chain schema version
package lynxindex.migrations;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;

/**
 * The ordered chain of schema upgrades. To add schema version N+1: create
 * {@code MigrationV<N>toV<N+1>}, append it to {@link #ALL}, and update {@code src/sql/schema.sql}.
 */
public final class SchemaMigrations {
    private SchemaMigrations() {}

    /** Migrations ordered by {@link SchemaMigration#fromVersion()}, starting at version 1, with no gaps. */
    private static final List<SchemaMigration> ALL = List.of(
        new MigrationV1toV2(),
        new MigrationV2toV3(),
        new MigrationV3toV4(),
        new MigrationV4toV5(),
        new MigrationV5toV6(),
        new MigrationV6toV7(),
        new MigrationV7toV8(),
        new MigrationV8toV9(),
        new MigrationV9toV10(),
        new MigrationV10toV11(),
        new MigrationV11toV12(),
        new MigrationV12toV13(),
        new MigrationV13toV14(),
        new MigrationV14toV15(),
        new MigrationV15toV16(),
        new MigrationV16toV17(),
        new MigrationV17toV18(),
        new MigrationV18toV19(),
        new MigrationV19toV20(),
        new MigrationV20toV21(),
        new MigrationV21toV22(),
        new MigrationV22toV23());

    /** The schema version produced by the last migration (equals a fresh database's version). */
    public static final int LATEST_VERSION = ALL.size() + 1;

    /**
     * Applies every migration from {@code fromVersion} up to {@link #LATEST_VERSION} in order.
     * The caller stamps {@code PRAGMA user_version} afterwards.
     *
     * @param fromVersion current version, in {@code 1 .. LATEST_VERSION - 1}
     */
    public static void upgrade(Connection conn, int fromVersion) throws SQLException {
        for (SchemaMigration m : ALL) {
            if (m.fromVersion() >= fromVersion) {
                m.migrate(conn);
            }
        }
    }
}
