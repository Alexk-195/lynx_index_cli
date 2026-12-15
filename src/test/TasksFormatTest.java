// @file_purpose Unit tests of the Tasks view cell formatters (ticket 2170): duration of a request (ms, s, m, h), schedule interval (h, m, s) and next-run text (paused, running, due, in Ns/Nm/NhNm/Nd), reached by reflection because they are package-private
// @keywords TasksFormatTest duration interval nextRun paused due reflection TasksRequestRows TasksScheduleRows
import lynxindex.tui.SourcesModel;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The formatters are package-private in {@code lynxindex.tui} and tests live in the default package,
 * so they are called by reflection. Only the lookup helpers below name the classes: when the code
 * moves, the assertions stay as they are.
 */
public class TasksFormatTest {

    private static final long NOW = 1_000_000;

    private static Object invoke(String cls, String name, Class<?>[] types, Object target, Object... args) throws Exception {
        Method m = Class.forName("lynxindex.tui." + cls).getDeclaredMethod(name, types);
        m.setAccessible(true);
        return m.invoke(target, args);
    }

    private static String duration(long ms) throws Exception {
        return (String) invoke("TasksRequestRows", "duration", new Class<?>[]{long.class}, null, ms);
    }

    private static String interval(int s) throws Exception {
        return (String) invoke("TasksScheduleRows", "interval", new Class<?>[]{int.class}, null, s);
    }

    private static String nextRun(boolean schedulerRunning, long tickS, SourcesModel.Schedule s) throws Exception {
        Constructor<?> c = Class.forName("lynxindex.tui.TasksScheduleRows").getDeclaredConstructor(BooleanSupplier.class, long.class);
        c.setAccessible(true);
        Object rows = c.newInstance((BooleanSupplier) () -> schedulerRunning, tickS);
        return (String) invoke("TasksScheduleRows", "nextRun", new Class<?>[]{SourcesModel.Schedule.class, long.class}, rows, s, NOW);
    }

    private static SourcesModel.Schedule schedule(int intervalS, boolean enabled, Long lastRunAt, String progress) {
        return new SourcesModel.Schedule(1, null, intervalS, enabled, null, lastRunAt, null, progress, null);
    }

    @Test
    void duration_msSecondsMinutesHours() throws Exception {
        assertEquals("-", duration(-1));
        assertEquals("0ms", duration(0));
        assertEquals("950ms", duration(950));
        assertEquals("1.0s", duration(1000));
        assertEquals("4.2s", duration(4200));
        assertEquals("60.0s", duration(59_999));
        assertEquals("1m00s", duration(60_000));
        assertEquals("1m05s", duration(65_000));
        assertEquals("59m59s", duration(3_599_999));
        assertEquals("1h00m", duration(3_600_000));
        assertEquals("2h03m", duration(7_380_000));
    }

    @Test
    void interval_hoursMinutesSeconds() throws Exception {
        assertEquals("1h", interval(3600));
        assertEquals("2h", interval(7200));
        assertEquals("30m", interval(1800));
        assertEquals("90s", interval(90));
        assertEquals("45s", interval(45));
        assertEquals("0h", interval(0));
    }

    @Test
    void nextRun_pausedRunningDueAndCountdown() throws Exception {
        assertEquals("paused", nextRun(true, 60, schedule(600, false, NOW, null)));
        assertEquals("running", nextRun(true, 60, schedule(600, true, NOW - 900, "42%")));
        assertEquals("due (≤60s)", nextRun(true, 60, schedule(3600, true, null, null)));
        assertEquals("due", nextRun(false, 60, schedule(3600, true, null, null)));
        assertEquals("due", nextRun(false, 60, schedule(600, true, NOW - 600, null)));
        assertEquals("in 30s", nextRun(true, 60, schedule(40, true, NOW - 10, null)));
        assertEquals("in 10m", nextRun(true, 60, schedule(600, true, NOW, null)));
        assertEquals("in 1h30m", nextRun(true, 60, schedule(5400, true, NOW, null)));
        assertEquals("in 2h", nextRun(true, 60, schedule(7200, true, NOW, null)));
        assertEquals("in 3d", nextRun(true, 60, schedule(3 * 86_400, true, NOW, null)));
    }
}
