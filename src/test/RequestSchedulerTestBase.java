// @file_purpose Abstract fixture for the RequestScheduler tests: create(), thread-leak check in @AfterEach, blocker/record/awaitAll helpers
// @keywords RequestScheduler test fixture base class leaked threads preexisting snapshot blocker latch awaitAll
import lynxindex.RequestScheduler;
import lynxindex.SchedulerBase.Request;
import lynxindex.SchedulerBase.ShutdownMode;
import org.junit.jupiter.api.*;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Ticket 2070: shared fixture of the RequestScheduler*Test classes (split of the former single
 * RequestSchedulerTest). Pure Java with fake commands; all waits are latch based.
 */
abstract class RequestSchedulerTestBase {

    protected static final long T = 5000; // generous upper bound; latches return as soon as ready

    protected RequestScheduler scheduler;

    protected RequestScheduler create(int readThreads, int maxReads, int maxExclusive, int history) {
        scheduler = new RequestScheduler(
            new RequestScheduler.Options(readThreads, maxReads, maxExclusive, history));
        return scheduler;
    }

    /**
     * Scheduler threads alive before the test (e.g. a CLI another test class left open, whose
     * scheduler is lazily created since ticket 1974); only threads started by this test count.
     */
    private Set<Thread> preexisting = Set.of();

    @BeforeEach
    void recordPreexistingThreads() {
        preexisting = schedulerThreads();
    }

    private static Set<Thread> schedulerThreads() {
        Set<Thread> out = new HashSet<>();
        for (Thread t : Thread.getAllStackTraces().keySet()) {
            if (t.isAlive() && t.getName().startsWith(RequestScheduler.THREAD_PREFIX)) out.add(t);
        }
        return out;
    }

    @AfterEach
    void tearDown() throws Exception {
        if (scheduler != null) {
            scheduler.shutdown(ShutdownMode.CANCEL);
            assertTrue(scheduler.awaitTermination(T), "scheduler threads did not stop");
        }
        assertEquals(0, liveSchedulerThreads(), "leaked scheduler threads");
    }

    protected long liveSchedulerThreads() {
        return schedulerThreads().stream().filter(t -> !preexisting.contains(t)).count();
    }

    /** A work that signals {@code started} and blocks until {@code release}. */
    protected static RequestScheduler.Work blocker(CountDownLatch started, CountDownLatch release) {
        return r -> {
            started.countDown();
            assertTrue(release.await(T, TimeUnit.MILLISECONDS));
        };
    }

    protected static RequestScheduler.Work record(List<String> order, String name) {
        return r -> order.add(name);
    }

    protected static void awaitAll(Request... rs) throws InterruptedException {
        for (Request r : rs) assertTrue(r.await(T), "not finished: " + r);
    }
}
