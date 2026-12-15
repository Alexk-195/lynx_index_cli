// @file_purpose Thrown when a long command stops at a safe point because its request was cancelled; the scheduler maps it to state CANCELLED
// @keywords CancelledException CancellationException cancelled request reported output line CANCELLED
package lynxindex;

import java.util.concurrent.CancellationException;

/**
 * A command stopped cleanly because its request was cancelled (ticket 1973). It is a
 * {@link CancellationException}, so {@link RequestScheduler} ends the request in state CANCELLED.
 * The message says where the command stopped (for example how many files a refresh finished).
 *
 * <p>The command registry prints one {@code Cancelled: <command> - <message>} line into the
 * command's output and marks the exception {@link #isReported() reported}, so an enclosing
 * dispatch or the scheduler does not print a second one.
 */
public class CancelledException extends CancellationException {

    private volatile boolean reported;

    public CancelledException(String message) {
        super(message);
    }

    /** True once the "Cancelled:" output line was printed for this exception. */
    public boolean isReported() {
        return reported;
    }

    /** Marks the output line as printed. */
    public void markReported() {
        reported = true;
    }
}
