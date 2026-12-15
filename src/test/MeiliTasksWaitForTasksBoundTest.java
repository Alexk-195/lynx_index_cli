// @file_purpose Unit test for the bounded wait decision and timeout message of MeiliTasks.waitForTasks
// @keywords MeiliTasks waitForTasks effectiveLimitMs timeoutMessage NO_TIMEOUT_WAIT_LIMIT_MS meilisearch timeout
import lynxindex.MeiliTasks;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertFalse;

/** Tests the helpers of {@code waitForTasks}; the polling loop itself is not unit-tested (needs HTTP). */
class MeiliTasksWaitForTasksBoundTest {

    @Test
    void nonPositiveTimeoutUsesLimit() {
        assertEquals(MeiliTasks.NO_TIMEOUT_WAIT_LIMIT_MS, MeiliTasks.effectiveLimitMs(0));
        assertEquals(MeiliTasks.NO_TIMEOUT_WAIT_LIMIT_MS, MeiliTasks.effectiveLimitMs(-5));
    }

    @Test
    void configuredMinutesSetTheLimit() {
        try {
            MeiliTasks.configureWaitLimit(5);
            assertEquals(5 * 60_000L, MeiliTasks.effectiveLimitMs(0));
            MeiliTasks.configureWaitLimit(0);
            assertEquals(MeiliTasks.NO_TIMEOUT_WAIT_LIMIT_MS, MeiliTasks.effectiveLimitMs(0));
            MeiliTasks.configureWaitLimit(-3);
            assertEquals(MeiliTasks.NO_TIMEOUT_WAIT_LIMIT_MS, MeiliTasks.effectiveLimitMs(0));
        } finally {
            MeiliTasks.configureWaitLimit(MeiliTasks.NO_TIMEOUT_WAIT_LIMIT_MS / 60_000);
        }
    }

    @Test
    void positiveTimeoutKept() {
        assertEquals(1234L, MeiliTasks.effectiveLimitMs(1234));
    }

    @Test
    void messageCapsUidList() {
        List<Long> pending = new ArrayList<>();
        for (long i = 1; i <= 13; i++) pending.add(i);
        String m = MeiliTasks.timeoutMessage(pending, 20, 120_000);
        assertTrue(m.contains("13 of 20"));
        assertTrue(m.contains("120000ms"));
        assertTrue(m.contains("10]") && m.contains("and 3 more"));
        assertFalse(m.contains("11"));
    }

    @Test
    void messageWithoutOverflow() {
        String m = MeiliTasks.timeoutMessage(List.of(7L, 8L), 2, 50);
        assertTrue(m.contains("[7, 8]"));
        assertFalse(m.contains("more"));
    }
}
