// @file_purpose Scheduler lane of a command: READ (concurrent) or EXCLUSIVE (one at a time)
// @keywords lane read exclusive scheduler classification command registry write
package lynxindex;

/**
 * Request-scheduler lane of a command (ticket 1971, epic #1970). Every command declares its
 * lane once, as {@code lane(read|exclusive)} in {@code commands/commands.def}; the generator
 * rejects a command without one, so there is no implicit default.
 *
 * <p>Rule: a command that writes the SQLite DB or Meilisearch (or other persistent state such
 * as a config file), or that holds the DB for a long time, is {@link #EXCLUSIVE}. Everything
 * else is {@link #READ}.
 */
public enum CommandLane {
    /** Read-side command; may run concurrently with other reads (bounded pool). */
    READ,
    /** Writes or long DB hold; runs one at a time, FIFO, in the exclusive lane. */
    EXCLUSIVE
}
