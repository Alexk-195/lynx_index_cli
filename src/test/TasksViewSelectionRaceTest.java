// @file_purpose Deterministic test of the TasksView selected-request lookup when the non-atomic requests() snapshot misses a request that moved between scheduler lists
// @keywords TasksViewSelectionRaceTest selectionRows snapshotRequests selectedId find(id) running queued history snapshot race wrong row 0
import lynxindex.CommandLane;
import lynxindex.RequestScheduler;
import lynxindex.tui.SourcesModel;
import lynxindex.tui.KeyAction;
import lynxindex.tui.KeyEvent;
import lynxindex.tui.TasksView;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/** The request the user just submitted must be selected even if the three snapshots miss it. */
class TasksViewSelectionRaceTest {

    /** A view whose snapshot never contains the given request id: the "in none of the lists" window. */
    private static TasksView blindTo(RequestScheduler s, TasksView.Submitter submitter, long[] hiddenId) {
        return new TasksView(() -> s, submitter, oneSchedule(), () -> false, 60) {
            @Override
            protected List<RequestScheduler.Request> snapshotRequests(RequestScheduler sched) {
                return super.snapshotRequests(sched).stream().filter(r -> r.id() != hiddenId[0]).toList();
            }
        };
    }

    private static SourcesModel.Loader oneSchedule() {
        SourcesModel.Schedule row = new SourcesModel.Schedule(1, "alpha", 3600, true, "git", null, null, null, null);
        SourcesModel.Source src = new SourcesModel.Source(1, "alpha", "", "/tmp/alpha", null, true, null, List.of(row), -1, -1, null);
        return new SourcesModel.Loader() {
            @Override public List<SourcesModel.Source> sources() { return List.of(src); }
            @Override public long[] counts(SourcesModel.Source s) { return new long[] {-1, -1}; }
            @Override public SourcesModel.MeiliCounts meili() { return new SourcesModel.MeiliCounts(null, "off"); }
        };
    }

    @Test
    void submittedRequestMissedBySnapshot_isStillSelected_notRowZero() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        try (RequestScheduler s = new RequestScheduler()) {
            RequestScheduler.Request other = s.submit(RequestScheduler.Origin.MCP, "other", CommandLane.READ, null,
                r -> release.await(10, TimeUnit.SECONDS));
            RequestScheduler.Request mine = s.submit(RequestScheduler.Origin.PROMPT, "mine", CommandLane.READ, null,
                r -> release.await(10, TimeUnit.SECONDS));
            long[] hidden = {-1};
            TasksView view = blindTo(s, line -> mine, hidden);
            try {
                view.onActivate();
                TestWait.waitUntil("the schedule shows the request", () -> !view.schedule().isEmpty());
                assertEquals(1, view.schedule().size());
                view.onKey(KeyEvent.of(KeyAction.TAB));
                view.onKey(new KeyEvent(KeyAction.CHAR, "r")); // submits via the submitter: selectedId = mine
                hidden[0] = mine.id();
                assertFalse(view.requests().stream().anyMatch(r -> r.id() == mine.id()), "snapshot must miss it");
                assertTrue(view.requests().stream().anyMatch(r -> r.id() == other.id()));
                assertSame(mine, view.selected());
            } finally {
                release.countDown();
                view.close();
            }
        }
    }
}
