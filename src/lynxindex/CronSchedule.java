// @file_purpose Immutable 5-field cron expression parser and next-fire-time calculator with Vixie DOM/DOW rule and DST handling (ticket 2271, spec 2270)
// @keywords CronSchedule cron parse nextAfter expression Vixie day-of-month day-of-week shortcuts @daily DST ZonedDateTime auto_refresh
package lynxindex;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.zone.ZoneOffsetTransition;
import java.time.zone.ZoneRules;
import java.util.BitSet;
import java.util.Locale;
import java.util.Map;

/**
 * A parsed 5-field cron expression (minute hour day-of-month month day-of-week), immutable.
 * Pure logic: no DB, no scheduler. Supports {@code *}, numbers, {@code a-b}, comma lists,
 * {@code /step} on {@code *}, {@code a-b} and {@code a}, optional month/weekday names, and the
 * {@code @hourly @daily @midnight @weekly @monthly @yearly @annually} shortcuts.
 *
 * <p>Day-of-month and day-of-week follow the Vixie rule: if both fields are restricted (neither
 * starts with {@code *}), a day matches when either matches.
 *
 * <p>DST: a fire time inside a spring-forward gap fires at the first valid instant after the gap;
 * a time occurring twice in a fall-back overlap fires once, at the earlier occurrence.
 */
public final class CronSchedule {

    /** Bounded search window used to reject never-firing expressions at parse time. */
    private static final int VALIDATION_YEARS = 5;
    /** Search window of {@link #nextAfter}; wide enough for the 2096 to 2104 leap-year gap. */
    private static final int SEARCH_YEARS = 9;
    /** Fixed reference date (a leap year) so parse-time validation is deterministic. */
    private static final LocalDate VALIDATION_START = LocalDate.of(2000, 1, 1);

    private static final Map<String, String> SHORTCUTS = Map.of(
            "@hourly", "0 * * * *",
            "@daily", "0 0 * * *",
            "@midnight", "0 0 * * *",
            "@weekly", "0 0 * * 0",
            "@monthly", "0 0 1 * *",
            "@yearly", "0 0 1 1 *",
            "@annually", "0 0 1 1 *");

    private static final String[] MONTH_NAMES =
            {"JAN", "FEB", "MAR", "APR", "MAY", "JUN", "JUL", "AUG", "SEP", "OCT", "NOV", "DEC"};
    private static final String[] DOW_NAMES = {"SUN", "MON", "TUE", "WED", "THU", "FRI", "SAT"};

    private final String expression;
    private final BitSet minutes;
    private final BitSet hours;
    private final BitSet daysOfMonth;
    private final BitSet months;
    private final BitSet daysOfWeek; // 0 = Sunday .. 6 = Saturday
    private final boolean domRestricted;
    private final boolean dowRestricted;

    private CronSchedule(String expression, BitSet minutes, BitSet hours, BitSet daysOfMonth,
                         BitSet months, BitSet daysOfWeek, boolean domRestricted, boolean dowRestricted) {
        this.expression = expression;
        this.minutes = minutes;
        this.hours = hours;
        this.daysOfMonth = daysOfMonth;
        this.months = months;
        this.daysOfWeek = daysOfWeek;
        this.domRestricted = domRestricted;
        this.dowRestricted = dowRestricted;
    }

    /**
     * Parses and validates a cron expression.
     *
     * @throws IllegalArgumentException naming the offending field and value, or when the
     *         expression never fires (e.g. {@code 0 0 31 2 *})
     */
    public static CronSchedule parse(String expr) {
        if (expr == null || expr.trim().isEmpty()) {
            throw new IllegalArgumentException("cron expression is empty");
        }
        String trimmed = expr.trim();
        String body = trimmed;
        if (trimmed.startsWith("@")) {
            body = SHORTCUTS.get(trimmed.toLowerCase(Locale.ROOT));
            if (body == null) {
                throw new IllegalArgumentException("cron shortcut '" + trimmed + "' is not supported"
                        + " (use @hourly, @daily, @midnight, @weekly, @monthly, @yearly or @annually)");
            }
        }
        String[] f = body.split("\\s+");
        if (f.length != 5) {
            throw new IllegalArgumentException("cron expression '" + trimmed + "' must have 5 fields"
                    + " (minute hour day-of-month month day-of-week), got " + f.length);
        }
        BitSet min = parseField("minute", f[0], 0, 59, null, 0);
        BitSet hour = parseField("hour", f[1], 0, 23, null, 0);
        BitSet dom = parseField("day-of-month", f[2], 1, 31, null, 0);
        BitSet mon = parseField("month", f[3], 1, 12, MONTH_NAMES, 1);
        BitSet dow = parseField("day-of-week", f[4], 0, 7, DOW_NAMES, 0);
        if (dow.get(7)) { // 7 = Sunday
            dow.set(0);
            dow.clear(7);
        }
        CronSchedule s = new CronSchedule(trimmed, min, hour, dom, mon, dow,
                !f[2].startsWith("*"), !f[4].startsWith("*"));
        long start = VALIDATION_START.atStartOfDay(ZoneOffset.UTC).toEpochSecond() - 1;
        if (s.search(start, ZoneOffset.UTC, VALIDATION_YEARS) < 0) {
            throw new IllegalArgumentException("cron expression '" + trimmed + "' never fires"
                    + " (no fire time within " + VALIDATION_YEARS + " years)");
        }
        return s;
    }

    /** The trimmed input as given (shortcut kept as typed). */
    public String expression() {
        return expression;
    }

    /**
     * First fire time strictly after {@code epochSeconds}, in epoch seconds at the start of the
     * minute, evaluated in {@code zone}.
     *
     * @throws IllegalStateException if no fire time exists within the search window
     */
    public long nextAfter(long epochSeconds, ZoneId zone) {
        long r = search(epochSeconds, zone, SEARCH_YEARS);
        if (r < 0) {
            throw new IllegalStateException("cron expression '" + expression + "' has no fire time after "
                    + Instant.ofEpochSecond(epochSeconds));
        }
        return r;
    }

    @Override
    public String toString() {
        return expression;
    }

    // -- search -----------------------------------------------------------------------------

    private long search(long after, ZoneId zone, int years) {
        ZoneRules rules = zone.getRules();
        LocalDate date = ZonedDateTime.ofInstant(Instant.ofEpochSecond(after), zone).toLocalDate();
        LocalDate end = date.plusYears(years);
        for (; date.isBefore(end); date = date.plusDays(1)) {
            if (!months.get(date.getMonthValue()) || !dayMatches(date)) continue;
            for (int h = hours.nextSetBit(0); h >= 0; h = hours.nextSetBit(h + 1)) {
                for (int m = minutes.nextSetBit(0); m >= 0; m = minutes.nextSetBit(m + 1)) {
                    long t = toEpoch(date.atTime(h, m), zone, rules);
                    if (t > after) return t;
                }
            }
        }
        return -1;
    }

    private boolean dayMatches(LocalDate d) {
        boolean domOk = daysOfMonth.get(d.getDayOfMonth());
        boolean dowOk = daysOfWeek.get(d.getDayOfWeek().getValue() % 7);
        if (domRestricted && dowRestricted) return domOk || dowOk;
        return domOk && dowOk;
    }

    /** Gap: first valid instant after the gap. Overlap: earlier offset. */
    private static long toEpoch(LocalDateTime ldt, ZoneId zone, ZoneRules rules) {
        if (rules.getValidOffsets(ldt).isEmpty()) {
            ZoneOffsetTransition tr = rules.getTransition(ldt);
            return tr.getInstant().getEpochSecond();
        }
        return ZonedDateTime.ofLocal(ldt, zone, null).toEpochSecond();
    }

    // -- field parsing ----------------------------------------------------------------------

    private static BitSet parseField(String name, String text, int min, int max, String[] names, int nameBase) {
        BitSet set = new BitSet();
        if (text.isEmpty()) throw fieldError(name, "empty value");
        for (String part : text.split(",", -1)) {
            if (part.isEmpty()) throw fieldError(name, "empty list item in '" + text + "'");
            String rangePart = part;
            int step = 1;
            boolean hasStep = false;
            int slash = part.indexOf('/');
            if (slash >= 0) {
                rangePart = part.substring(0, slash);
                String stepText = part.substring(slash + 1);
                step = number(name, stepText, null, 0, part);
                if (step <= 0) throw fieldError(name, "step " + step + " must be positive");
                hasStep = true;
            }
            int lo, hi;
            if (rangePart.equals("*")) {
                lo = min;
                hi = name.equals("day-of-week") ? 6 : max;
            } else if (rangePart.indexOf('-') > 0) {
                int dash = rangePart.indexOf('-');
                lo = number(name, rangePart.substring(0, dash), names, nameBase, part);
                hi = number(name, rangePart.substring(dash + 1), names, nameBase, part);
                checkRange(name, lo, min, max);
                checkRange(name, hi, min, max);
                if (lo > hi) throw fieldError(name, "range " + rangePart + " start is greater than end");
            } else {
                lo = number(name, rangePart, names, nameBase, part);
                checkRange(name, lo, min, max);
                hi = hasStep ? (name.equals("day-of-week") ? 6 : max) : lo; // 'a/step' on day-of-week ends at Saturday
            }
            for (int v = lo; v <= hi; v += step) set.set(v);
        }
        return set;
    }

    private static void checkRange(String name, int v, int min, int max) {
        if (v < min || v > max) {
            throw fieldError(name, v + " out of range " + min + "-" + max);
        }
    }

    private static int number(String name, String s, String[] names, int nameBase, String context) {
        if (s.matches("\\d{1,9}")) return Integer.parseInt(s);
        if (names != null) {
            for (int i = 0; i < names.length; i++) {
                if (names[i].equalsIgnoreCase(s)) return i + nameBase;
            }
        }
        throw fieldError(name, "invalid value '" + s + "'"
                + (context.equals(s) ? "" : " in '" + context + "'"));
    }

    private static IllegalArgumentException fieldError(String name, String detail) {
        return new IllegalArgumentException("cron field '" + name + "': " + detail);
    }
}
