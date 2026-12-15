// @file_purpose Single answer to "is a person at a terminal?" that is correct on Java 24 (System.console() is non-null even when stdin/stdout are redirected) and Java 25 (null then)
// @keywords Interactive isTerminal System.console Console tty stdin closed IOError Stream Closed Java 24 Java 25 ticket 2770
package lynxindex;

import java.io.Console;

/** Terminal detection that behaves the same on Java 24 and 25 (ticket 2770). */
public final class Interactive {
    private Interactive() {}

    /**
     * True only when stdin and stdout are a real terminal. On Java 24 {@code System.console()} is
     * non-null even for redirected or closed streams (and then {@code readLine} throws
     * {@code IOError: Stream Closed}), so {@link Console#isTerminal()} must be checked too.
     */
    public static boolean isTerminal() {
        Console c = System.console();
        return c != null && c.isTerminal();
    }
}
