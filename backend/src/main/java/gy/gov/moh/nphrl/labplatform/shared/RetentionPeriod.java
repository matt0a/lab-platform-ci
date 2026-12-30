package gy.gov.moh.nphrl.labplatform.shared;

import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.Period;
import java.time.format.DateTimeParseException;
import java.util.Objects;

/**
 * How long one kind of row is kept (main-application plan, section 5d, part (g); step M4.16a): {@code keep} (never
 * purged), or an ISO-8601 period of years, months, weeks or days, greater than zero (for example {@code P7D},
 * {@code P2Y}). Read from a setting by the {@code retention} module's properties record; a target never holds one.
 *
 * <p><b>A final class, not a record</b> (plan round 5, suggestion 8): no settings record has a component of this type, so
 * the settings stay plain texts, Spring Boot converts nothing, and {@code EnvironmentDocTest} sees one setting per
 * component.
 *
 * <p><b>Refusals never repeat the value</b>: {@link #parse} throws {@link IllegalArgumentException} with the fixed text
 * {@link #INVALID}.
 *
 * <p><b>Comparing periods.</b> A period of months or years has no fixed length (a month is 28 to 31 days, a year 365 or
 * 366), and the retention job subtracts it as calendar time in Guyana (plan Erratum 2, E2-6). So {@link #atLeast} and
 * {@link #atMost} compare two periods by subtracting both from every day of a whole four-year leap cycle
 * ({@value #SWEEP_DAYS} days from {@link #SWEEP_START}): a period is "at least" another only if it reaches as far back
 * or further from every one of those days, and "at most" only if it never reaches further back. So {@code P1M} is at
 * most {@code P90D}, {@code P3M} is not (it can be 92 days), and {@code P2Y} is at least {@code P2Y}. Between 1901 and
 * 2099 every year falls in the same four-year pattern of month lengths, so the cycle covers every case of those years.
 */
public final class RetentionPeriod {

    /** The setting's value for "never purged". Exactly this text, in lower case. */
    public static final String KEEP = "keep";

    /** The refusal of a text that is neither {@link #KEEP} nor a period greater than zero; repeats no value. */
    public static final String INVALID = "A retention period must be \"keep\" or an ISO-8601 period of years, months,"
            + " weeks or days greater than zero, with no negative part (for example P7D).";

    /** The first day of the four-year cycle the comparisons sweep: a 1 March, so both of its Februaries follow it. */
    static final LocalDate SWEEP_START = LocalDate.of(2024, 3, 1);

    /** The days of one four-year leap cycle. */
    static final int SWEEP_DAYS = 1461;

    private static final RetentionPeriod KEEP_FOREVER = new RetentionPeriod(null);

    /** The period, or null for {@link #KEEP}. */
    private final Period period;

    private RetentionPeriod(Period period) {
        this.period = period;
    }

    /** Never purged. */
    public static RetentionPeriod keep() {
        return KEEP_FOREVER;
    }

    /**
     * Rows older than {@code period} are purged.
     *
     * @throws IllegalArgumentException if the period is zero or has a negative part ({@link #INVALID})
     */
    public static RetentionPeriod of(Period period) {
        Objects.requireNonNull(period, "period");
        if (period.isZero() || period.getYears() < 0 || period.getMonths() < 0 || period.getDays() < 0) {
            throw new IllegalArgumentException(INVALID);
        }
        return new RetentionPeriod(period);
    }

    /**
     * {@link #KEEP}, or an ISO-8601 period ({@link Period#parse}) greater than zero with no negative part.
     *
     * @throws IllegalArgumentException with {@link #INVALID} for anything else (null included); the value is not
     *     repeated, and the parser's own exception, whose message holds the text, is not kept as the cause
     */
    public static RetentionPeriod parse(String text) {
        if (text == null) {
            throw new IllegalArgumentException(INVALID);
        }
        if (KEEP.equals(text)) {
            return KEEP_FOREVER;
        }
        Period parsed;
        try {
            parsed = Period.parse(text);
        } catch (DateTimeParseException malformed) {
            // Not chained: DateTimeParseException's message and parsed text hold the value.
            throw new IllegalArgumentException(INVALID);
        }
        return of(parsed);
    }

    /** Whether this is {@link #KEEP}. */
    public boolean keeps() {
        return period == null;
    }

    /**
     * The period.
     *
     * @throws IllegalStateException if this is {@link #KEEP}
     */
    public Period period() {
        if (period == null) {
            throw new IllegalStateException("A retention period of \"keep\" has no length.");
        }
        return period;
    }

    /**
     * Whether rows are kept at least as long as {@code floor}, from every day of the cycle (see the class note).
     * {@link #KEEP} is at least every period.
     */
    public boolean atLeast(Period floor) {
        requirePositive(floor);
        if (period == null) {
            return true;
        }
        for (int day = 0; day < SWEEP_DAYS; day++) {
            LocalDate from = SWEEP_START.plusDays(day);
            LocalDate floorStart = from.minus(floor);
            LocalDate start = reachedFrom(from);
            if (start != null && start.isAfter(floorStart)) {
                return false;
            }
        }
        return true;
    }

    /**
     * Whether rows are kept at most as long as {@code ceiling}, from every day of the cycle (see the class note).
     * {@link #KEEP} is at most no period.
     */
    public boolean atMost(Period ceiling) {
        requirePositive(ceiling);
        if (period == null) {
            return false;
        }
        for (int day = 0; day < SWEEP_DAYS; day++) {
            LocalDate from = SWEEP_START.plusDays(day);
            LocalDate ceilingStart = from.minus(ceiling);
            LocalDate start = reachedFrom(from);
            if (start == null || start.isBefore(ceilingStart)) {
                return false;
            }
        }
        return true;
    }

    /** {@code from} minus this period, or null when that lies before the first date Java can hold (longer than any). */
    private LocalDate reachedFrom(LocalDate from) {
        try {
            return from.minus(period);
        } catch (DateTimeException | ArithmeticException beyondTheCalendar) {
            return null;
        }
    }

    private static void requirePositive(Period limit) {
        Objects.requireNonNull(limit, "limit");
        if (limit.isZero() || limit.isNegative()) {
            throw new IllegalArgumentException("A limit must be a period greater than zero.");
        }
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof RetentionPeriod that && Objects.equals(period, that.period);
    }

    @Override
    public int hashCode() {
        return Objects.hashCode(period);
    }

    /** {@link #KEEP} or the ISO-8601 text of the period. */
    @Override
    public String toString() {
        return period == null ? KEEP : period.toString();
    }
}
