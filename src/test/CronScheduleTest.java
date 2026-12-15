// @file_purpose Tests for CronSchedule parsing, nextAfter, Vixie rule, rollovers and DST handling (ticket 2271)
// @keywords CronSchedule parse nextAfter shortcuts Vixie leap year Europe/Berlin DST spring-forward fall-back never-firing malformed
import lynxindex.CronSchedule;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;

import static org.junit.jupiter.api.Assertions.*;

public class CronScheduleTest {

    private static final ZoneId UTC = ZoneOffset.UTC;
    private static final ZoneId BERLIN = ZoneId.of("Europe/Berlin");

    private static long at(ZoneId z, int y, int mo, int d, int h, int mi) {
        return ZonedDateTime.of(LocalDateTime.of(y, mo, d, h, mi), z).toEpochSecond();
    }

    private static long at(int y, int mo, int d, int h, int mi) {
        return at(UTC, y, mo, d, h, mi);
    }

    private static long next(String expr, long after) {
        return CronSchedule.parse(expr).nextAfter(after, UTC);
    }

    private static String bad(String expr) {
        return assertThrows(IllegalArgumentException.class, () -> CronSchedule.parse(expr)).getMessage();
    }

    @Test
    void wildcardFiresNextMinute() {
        assertEquals(at(2026, 3, 10, 12, 31), next("* * * * *", at(2026, 3, 10, 12, 30)));
        // mid-minute instant: next slot is the following minute start
        assertEquals(at(2026, 3, 10, 12, 31), next("* * * * *", at(2026, 3, 10, 12, 30) + 25));
    }

    @Test
    void singleValue() {
        assertEquals(at(2026, 3, 10, 14, 5), next("5 14 * * *", at(2026, 3, 10, 12, 0)));
        assertEquals(at(2026, 3, 11, 14, 5), next("5 14 * * *", at(2026, 3, 10, 15, 0)));
    }

    @Test
    void rangeListAndStep() {
        assertEquals(at(2026, 3, 10, 9, 0), next("0 9-17 * * *", at(2026, 3, 10, 8, 0)));
        assertEquals(at(2026, 3, 11, 9, 0), next("0 9-17 * * *", at(2026, 3, 10, 17, 0)));
        assertEquals(at(2026, 3, 10, 12, 15), next("0,15,40 * * * *", at(2026, 3, 10, 12, 1)));
        assertEquals(at(2026, 3, 10, 12, 45), next("*/15 * * * *", at(2026, 3, 10, 12, 31)));
        assertEquals(at(2026, 3, 10, 12, 20), next("10-40/10 * * * *", at(2026, 3, 10, 12, 10)));
        assertEquals(at(2026, 3, 10, 13, 10), next("10-40/10 * * * *", at(2026, 3, 10, 12, 40)));
    }

    @Test
    void valueWithStepRunsToMax() {
        // 0 1/6 * * * -> 01, 07, 13, 19
        long t = at(2026, 3, 10, 0, 0);
        int[] expected = {1, 7, 13, 19};
        for (int h : expected) {
            t = next("0 1/6 * * *", t);
            assertEquals(at(2026, 3, 10, h, 0), t);
        }
        t = next("0 1/6 * * *", t);
        assertEquals(at(2026, 3, 11, 1, 0), t);
        assertEquals(at(2026, 3, 10, 12, 50), next("20/30 * * * *", at(2026, 3, 10, 12, 20)));
        // day-of-week 'a/step' ends at Saturday (6), not at the Sunday alias 7: 1/2 = Mon, Wed, Fri
        assertEquals(at(2026, 11, 2, 0, 0), next("0 0 * * 1/2", at(2026, 10, 31, 0, 0)));
    }

    @Test
    void strictlyAfter() {
        long slot = at(2026, 3, 10, 12, 0);
        assertEquals(at(2026, 3, 10, 13, 0), next("0 * * * *", slot));
        assertEquals(slot, next("0 * * * *", slot - 1));
    }

    @Test
    void shortcuts() {
        long from = at(2026, 3, 10, 12, 34); // Tuesday
        assertEquals(at(2026, 3, 10, 13, 0), next("@hourly", from));
        assertEquals(at(2026, 3, 11, 0, 0), next("@daily", from));
        assertEquals(at(2026, 3, 11, 0, 0), next("@midnight", from));
        assertEquals(at(2026, 3, 15, 0, 0), next("@weekly", from)); // Sunday
        assertEquals(at(2026, 4, 1, 0, 0), next("@monthly", from));
        assertEquals(at(2027, 1, 1, 0, 0), next("@yearly", from));
        assertEquals(at(2027, 1, 1, 0, 0), next("@annually", from));
        assertEquals("@daily", CronSchedule.parse("  @daily ").expression());
        assertTrue(bad("@reboot").contains("@reboot"));
    }

    @Test
    void expressionIsTrimmedInput() {
        assertEquals("0 1/6 * * *", CronSchedule.parse("  0 1/6 * * *\t").expression());
    }

    @Test
    void sundayAsZeroAndSeven() {
        long from = at(2026, 3, 10, 12, 0); // Tuesday
        long sunday = at(2026, 3, 15, 3, 0);
        assertEquals(sunday, next("0 3 * * 0", from));
        assertEquals(sunday, next("0 3 * * 7", from));
        assertEquals(sunday, next("0 3 * * SUN", from));
        assertEquals(at(2026, 3, 14, 3, 0), next("0 3 * * 5-7", at(2026, 3, 13, 12, 0))); // Sat
        assertEquals(sunday, next("0 3 * * 5-7", at(2026, 3, 14, 12, 0)));
    }

    @Test
    void weekdaysRange() {
        // Friday 2026-03-13 -> next is Monday 2026-03-16
        assertEquals(at(2026, 3, 16, 2, 30), next("30 2 * * 1-5", at(2026, 3, 13, 12, 0)));
    }

    @Test
    void names() {
        assertEquals(at(2026, 7, 1, 0, 0), next("0 0 1 jul *", at(2026, 3, 10, 0, 0)));
        assertEquals(at(2026, 12, 1, 0, 0), next("0 0 1 Mar-Dec/9 *", at(2026, 3, 10, 0, 0)));
        assertEquals(at(2026, 3, 11, 0, 0), next("0 0 * * wed", at(2026, 3, 10, 0, 0)));
        assertEquals(at(2026, 3, 11, 0, 0), next("0 0 * * MON,WED", at(2026, 3, 10, 0, 0)));
    }

    @Test
    void vixieOrRuleWhenBothRestricted() {
        // 13th of the month OR Friday. 2026-03-10 is Tuesday; Fri is the 13th too -> pick 13th.
        assertEquals(at(2026, 3, 13, 0, 0), next("0 0 13 * 5", at(2026, 3, 10, 12, 0)));
        // after Fri 13th: next Friday 20th (DOW matches) comes before the 13th of April
        assertEquals(at(2026, 3, 20, 0, 0), next("0 0 13 * 5", at(2026, 3, 13, 12, 0)));
        // on 2026-03-14 .. 13th of April vs Fridays: Friday wins first
        assertEquals(at(2026, 3, 27, 0, 0), next("0 0 13 * 5", at(2026, 3, 20, 12, 0)));
        // day-of-month alone restricted: AND with '*' dow
        assertEquals(at(2026, 4, 13, 0, 0), next("0 0 13 * *", at(2026, 3, 13, 12, 0)));
        // dom-only match even though it is not Friday
        assertEquals(at(2026, 4, 13, 0, 0), next("0 0 13 * 5", at(2026, 4, 11, 12, 0)));
    }

    @Test
    void rollovers() {
        assertEquals(at(2026, 3, 11, 0, 0), next("0 0 * * *", at(2026, 3, 10, 23, 59)));
        assertEquals(at(2026, 3, 1, 0, 0), next("0 0 * * *", at(2026, 2, 28, 12, 0)));
        assertEquals(at(2026, 5, 1, 0, 0), next("0 0 1 * *", at(2026, 4, 30, 23, 59)));
        assertEquals(at(2027, 12, 31, 23, 59), next("59 23 31 12 *", at(2026, 12, 31, 23, 59)));
        assertEquals(at(2027, 1, 1, 0, 0), next("0 0 * * *", at(2026, 12, 31, 23, 59)));
        assertEquals(at(2027, 1, 31, 12, 0), next("0 12 31 * *", at(2026, 12, 31, 12, 0)));
        assertEquals(at(2026, 3, 31, 0, 0), next("0 0 31 * *", at(2026, 2, 1, 0, 0)));
        assertEquals(at(2026, 5, 31, 0, 0), next("0 0 31 * *", at(2026, 3, 31, 0, 0)));
    }

    @Test
    void feb29GoesToNextLeapYear() {
        assertEquals(at(2028, 2, 29, 0, 0), next("0 0 29 2 *", at(2026, 3, 1, 0, 0)));
        assertEquals(at(2028, 2, 29, 0, 0), next("0 0 29 2 *", at(2025, 12, 1, 0, 0)));
        assertEquals(at(2032, 2, 29, 0, 0), next("0 0 29 2 *", at(2028, 2, 29, 0, 0)));
        // 2100 is not a leap year: 2096 -> 2104
        assertEquals(at(2104, 2, 29, 0, 0), next("0 0 29 2 *", at(2096, 2, 29, 0, 0)));
    }

    @Test
    void neverFiringRejected() {
        assertTrue(bad("0 0 31 2 *").contains("never fires"));
        assertTrue(bad("0 0 30 2 *").contains("never fires"));
        assertTrue(bad("0 0 31 4,6,9,11 *").contains("never fires"));
        CronSchedule.parse("0 0 29 2 *"); // leap day is fine
    }

    @Test
    void malformedRejectedWithFieldNames() {
        assertTrue(bad("").contains("empty"));
        assertTrue(bad("   ").contains("empty"));
        assertThrows(IllegalArgumentException.class, () -> CronSchedule.parse(null));
        assertTrue(bad("* * * *").contains("5 fields"));
        assertTrue(bad("* * * * * *").contains("5 fields"));
        assertEquals("cron field 'hour': 24 out of range 0-23", bad("0 24 * * *"));
        assertTrue(bad("60 * * * *").contains("'minute'"));
        assertTrue(bad("* * 0 * *").contains("'day-of-month'"));
        assertTrue(bad("* * 32 * *").contains("'day-of-month'"));
        assertTrue(bad("* * * 13 *").contains("'month'"));
        assertTrue(bad("* * * * 8").contains("'day-of-week'"));
        String r = bad("* 5-1 * * *");
        assertTrue(r.contains("'hour'") && r.contains("5-1"), r);
        r = bad("*/0 * * * *");
        assertTrue(r.contains("'minute'") && r.contains("step"), r);
        r = bad("* * * * foo");
        assertTrue(r.contains("'day-of-week'") && r.contains("foo"), r);
        assertTrue(bad("a * * * *").contains("'minute'"));
        assertTrue(bad("1,,2 * * * *").contains("'minute'"));
        assertTrue(bad("*/ * * * *").contains("'minute'"));
        assertTrue(bad("-5 * * * *").contains("'minute'"));
        assertTrue(bad("* * * * 1-").contains("'day-of-week'"));
    }

    @Test
    void springForwardGapFiresAfterGap() {
        // Europe/Berlin 2026-03-29: 02:00 -> 03:00; 02:30 does not exist
        CronSchedule s = CronSchedule.parse("30 2 * * *");
        long gapEnd = at(BERLIN, 2026, 3, 29, 3, 0);
        assertEquals(gapEnd, s.nextAfter(at(BERLIN, 2026, 3, 28, 12, 0), BERLIN));
        // fires once: the next call returns the next day, 02:30 local
        assertEquals(at(BERLIN, 2026, 3, 30, 2, 30), s.nextAfter(gapEnd, BERLIN));
        // normal day before the gap
        assertEquals(at(BERLIN, 2026, 3, 28, 2, 30), s.nextAfter(at(BERLIN, 2026, 3, 28, 0, 0), BERLIN));
    }

    @Test
    void springForwardGapManySlotsFireOnce() {
        CronSchedule s = CronSchedule.parse("*/15 2 * * *");
        long before = at(BERLIN, 2026, 3, 29, 1, 59);
        // 02:00 is in the gap -> 03:00; 02:15/30/45 all collapse onto the same instant
        long first = s.nextAfter(before - 86400, BERLIN);
        assertEquals(at(BERLIN, 2026, 3, 28, 2, 0), first);
        long gapFire = s.nextAfter(at(BERLIN, 2026, 3, 28, 2, 45), BERLIN);
        assertEquals(at(BERLIN, 2026, 3, 29, 3, 0), gapFire);
        assertEquals(at(BERLIN, 2026, 3, 30, 2, 0), s.nextAfter(gapFire, BERLIN));
    }

    @Test
    void fallBackOverlapFiresOnceAtEarlierOccurrence() {
        // Europe/Berlin 2026-10-25: 03:00 CEST -> 02:00 CET; 02:30 occurs twice
        CronSchedule s = CronSchedule.parse("30 2 * * *");
        long earlier = ZonedDateTime.of(LocalDateTime.of(2026, 10, 25, 2, 30), BERLIN)
                .withEarlierOffsetAtOverlap().toEpochSecond();
        long later = ZonedDateTime.of(LocalDateTime.of(2026, 10, 25, 2, 30), BERLIN)
                .withLaterOffsetAtOverlap().toEpochSecond();
        assertEquals(earlier + 3600, later);
        assertEquals(earlier, s.nextAfter(at(BERLIN, 2026, 10, 24, 12, 0), BERLIN));
        // after the first occurrence the second one is skipped: next is the following day
        assertEquals(at(BERLIN, 2026, 10, 26, 2, 30), s.nextAfter(earlier, BERLIN));
        // also from inside the repeated hour
        assertEquals(at(BERLIN, 2026, 10, 26, 2, 30), s.nextAfter(earlier + 1800, BERLIN));
        assertEquals(at(BERLIN, 2026, 10, 26, 2, 30), s.nextAfter(later, BERLIN));
    }

    @Test
    void hourlyAcrossFallBackOverlapHasNoDuplicates() {
        CronSchedule s = CronSchedule.parse("0 * * * *");
        long t = at(BERLIN, 2026, 10, 25, 0, 30);
        long prev = t;
        int fires = 0;
        // 01:00, 02:00 (CEST), 03:00 (CET), 04:00: local hour 02 fires once
        for (int i = 0; i < 4; i++) {
            long n = s.nextAfter(prev, BERLIN);
            assertTrue(n > prev);
            prev = n;
            fires++;
        }
        assertEquals(4, fires);
        assertEquals(at(BERLIN, 2026, 10, 25, 4, 0), prev);
    }
}
