// @file_purpose Shared polling helper for tests: wait until a condition holds or fail with a timeout
// @keywords waitUntil poll timeout condition BooleanSupplier test utility wait
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.fail;

/** The single {@code waitUntil} used by tests (ticket 2050); defaults 20 s timeout, 1 ms poll. */
final class TestWait {
    private TestWait() {}

    static void waitUntil(String what, BooleanSupplier cond) throws InterruptedException {
        waitUntil(what, cond, 20, 1);
    }

    static void waitUntil(String what, BooleanSupplier cond, long timeoutSeconds, long pollMillis)
            throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds);
        while (!cond.getAsBoolean()) {
            if (System.nanoTime() > deadline) fail("timed out waiting for: " + what);
            Thread.sleep(pollMillis);
        }
    }
}
