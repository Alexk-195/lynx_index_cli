// @file_purpose Tests that Meilisearch task waits are bounded and the timeout message names uid and last status
// @keywords MeiliTasksBoundedWaitTest awaitTerminal NO_TIMEOUT_WAIT_LIMIT_MS bounded wait hang last status
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import lynxindex.MeiliClient;

import java.io.IOException;

import static org.junit.jupiter.api.Assertions.*;

class MeiliTasksBoundedWaitTest {

    @BeforeEach
    void fastPoll() { MeiliClient.POLL_INTERVAL_MS = 1; }

    @AfterEach
    void restorePoll() { MeiliClient.POLL_INTERVAL_MS = MeiliClient.DEFAULT_POLL_INTERVAL_MS; }

    @Test
    void stuckProcessing_timesOutWithUidLimitAndStatus() {
        IOException e = assertThrows(IOException.class,
            () -> MeiliClient.awaitTerminal(4711L, 50, uid -> "processing"));
        assertTrue(e.getMessage().contains("4711"), e.getMessage());
        assertTrue(e.getMessage().contains("50ms"), e.getMessage());
        assertTrue(e.getMessage().contains("'processing'"), e.getMessage());
        assertFalse(e.getMessage().contains("unexpected"), e.getMessage());
    }

    @Test
    void unknownStatus_isReportedAsUnexpected() {
        IOException e = assertThrows(IOException.class,
            () -> MeiliClient.awaitTerminal(9L, 20, uid -> "unknown"));
        assertTrue(e.getMessage().contains("'unknown'"), e.getMessage());
        assertTrue(e.getMessage().contains("unexpected status"), e.getMessage());
    }
}
