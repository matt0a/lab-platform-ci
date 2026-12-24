package gy.gov.moh.nphrl.labplatform.analytics;

import java.math.BigDecimal;
import java.math.MathContext;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;

/**
 * The change of a metric between the current and the previous period ({@code lab-qc-statistics}: "Period
 * comparison"), plus the windows themselves.
 *
 * <ul>
 *   <li>{@link Kind#VALUE} (counts, TAT minutes, means): {@code absoluteChange = current − previous} and
 *       {@code percentChange = (current − previous) / previous × 100}, which is null when previous is 0 (shown as
 *       "n/a, no data in previous period").
 *   <li>{@link Kind#RATE} (fractions in [0, 1], such as positivity): the change is in percentage points,
 *       {@code percentagePointChange = (current − previous) × 100}; {@code absoluteChange} is the same difference
 *       as a fraction, and {@code percentChange} is always null (no percent of a percent).
 * </ul>
 *
 * <p>When either side is null (for example a suppressed rate), every change is null. A change that does not fit in
 * a double is null, never Infinity. The percent change is computed in decimal from the exact values of the inputs
 * (a double, or a count as a whole number), so it is correct even when {@code current − previous} itself is too
 * large for a double (for example {@code 1e308} vs {@code −1e308} is −200%). Full precision, no rounding.
 *
 * <p>Windows ({@link #lastDays(int, LocalDate)}, {@link #between(LocalDate, LocalDate)}) are whole America/Guyana
 * calendar days, converted to half-open UTC instant ranges {@code [from, to)} for queries. The previous window has
 * the same number of days and ends the day before the current one starts.
 *
 * @param kind whether the values are plain values or rates
 * @param current value in the current period, or null
 * @param previous value in the previous period, or null
 * @param absoluteChange current − previous (a fraction for rates), or null
 * @param percentChange percent change for values, or null (always null for rates)
 * @param percentagePointChange change in percentage points for rates, or null (always null for values)
 */
public record PeriodComparison(
        Kind kind,
        Double current,
        Double previous,
        Double absoluteChange,
        Double percentChange,
        Double percentagePointChange) {

    /** The lab's time zone: calendar days and "today" are Guyana days (UTC−4, no daylight saving). */
    public static final ZoneId ZONE = ZoneId.of("America/Guyana");

    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

    /** What the compared numbers are. */
    public enum Kind {
        /** Counts and measured quantities: absolute and percent change. */
        VALUE,
        /** Fractions in [0, 1]: change in percentage points. */
        RATE
    }

    /** Validates the contract: finite or null values, and only the change fields that apply to the kind. */
    public PeriodComparison {
        if (kind == null) {
            throw new IllegalArgumentException("kind must not be null");
        }
        Finite.requireFiniteOrNull(current, "current");
        Finite.requireFiniteOrNull(previous, "previous");
        Finite.requireFiniteOrNull(absoluteChange, "absoluteChange");
        Finite.requireFiniteOrNull(percentChange, "percentChange");
        Finite.requireFiniteOrNull(percentagePointChange, "percentagePointChange");
        if (kind == Kind.VALUE && percentagePointChange != null) {
            throw new IllegalArgumentException("values have no percentage-point change");
        }
        if (kind == Kind.RATE && percentChange != null) {
            throw new IllegalArgumentException("rates have no percent change");
        }
    }

    /**
     * Compares two values (null = no value).
     *
     * @throws IllegalArgumentException if a value is NaN or infinite
     */
    public static PeriodComparison ofValues(Double current, Double previous) {
        requireFiniteInput(current, "current");
        requireFiniteInput(previous, "previous");
        if (current == null || previous == null) {
            return new PeriodComparison(Kind.VALUE, current, previous, null, null, null);
        }
        // new BigDecimal(double) is the exact binary value: no rounding before the division.
        Double percent = percentChange(new BigDecimal(current), new BigDecimal(previous));
        return new PeriodComparison(Kind.VALUE, current, previous, Finite.orNull(current - previous), percent, null);
    }

    /**
     * Compares two counts.
     *
     * @throws IllegalArgumentException if a count is negative
     */
    public static PeriodComparison ofCounts(long current, long previous) {
        if (current < 0 || previous < 0) {
            throw new IllegalArgumentException("counts must not be negative");
        }
        // Both counts are non-negative, so the long difference cannot overflow; it and the percent change use the
        // exact counts (large counts are not all representable as doubles).
        return new PeriodComparison(
                Kind.VALUE,
                (double) current,
                (double) previous,
                (double) (current - previous),
                percentChange(BigDecimal.valueOf(current), BigDecimal.valueOf(previous)),
                null);
    }

    /**
     * Compares two rates given as fractions in [0, 1] (null = suppressed, no tests); the change is in percentage
     * points.
     *
     * @throws IllegalArgumentException if a rate is not finite or outside [0, 1]
     */
    public static PeriodComparison ofRates(Double current, Double previous) {
        requireRate(current, "current");
        requireRate(previous, "previous");
        if (current == null || previous == null) {
            return new PeriodComparison(Kind.RATE, current, previous, null, null, null);
        }
        // Both rates are in [0, 1], so the difference is in [−1, 1] and the points in [−100, 100]: no overflow.
        double difference = current - previous;
        return new PeriodComparison(Kind.RATE, current, previous, difference, null, difference * 100);
    }

    /** {@code (current − previous) / previous × 100} from exact inputs; null when previous is 0 or on overflow. */
    private static Double percentChange(BigDecimal current, BigDecimal previous) {
        if (previous.signum() == 0) {
            return null;
        }
        BigDecimal percent = current.subtract(previous).multiply(HUNDRED).divide(previous, MathContext.DECIMAL128);
        return Finite.orNull(percent.doubleValue());
    }

    /**
     * The {@code days} Guyana calendar days ending on {@code lastDay} inclusive ("last 30 days" = the 30 days ending
     * today), and the same number of days before them.
     *
     * @throws IllegalArgumentException if {@code days} &lt; 1 or {@code lastDay} is null
     */
    public static Windows lastDays(int days, LocalDate lastDay) {
        if (days < 1) {
            throw new IllegalArgumentException("days must be at least 1");
        }
        if (lastDay == null) {
            throw new IllegalArgumentException("lastDay must not be null");
        }
        return between(lastDay.minusDays(days - 1L), lastDay);
    }

    /**
     * As {@link #lastDays(int, LocalDate)}, ending today in Guyana according to {@code clock} (whatever the
     * clock's own zone).
     */
    public static Windows lastDays(int days, Clock clock) {
        if (clock == null) {
            throw new IllegalArgumentException("clock must not be null");
        }
        return lastDays(days, LocalDate.ofInstant(clock.instant(), ZONE));
    }

    /**
     * The Guyana calendar days {@code firstDay} to {@code lastDay} inclusive (a custom range), and the same number
     * of days immediately before.
     *
     * @throws IllegalArgumentException if a day is null or {@code lastDay} is before {@code firstDay}
     */
    public static Windows between(LocalDate firstDay, LocalDate lastDay) {
        if (firstDay == null || lastDay == null) {
            throw new IllegalArgumentException("firstDay and lastDay must not be null");
        }
        if (lastDay.isBefore(firstDay)) {
            throw new IllegalArgumentException("lastDay must not be before firstDay");
        }
        long days = ChronoUnit.DAYS.between(firstDay, lastDay) + 1;
        Window current = Window.of(firstDay, lastDay);
        Window previous = Window.of(firstDay.minusDays(days), firstDay.minusDays(1));
        return new Windows(current, previous);
    }

    private static void requireFiniteInput(Double value, String name) {
        if (value != null) {
            Finite.require(value, name);
        }
    }

    private static void requireRate(Double value, String name) {
        requireFiniteInput(value, name);
        if (value != null && (value < 0 || value > 1)) {
            throw new IllegalArgumentException(name + " rate must be a fraction within [0, 1]");
        }
    }

    /**
     * A window of whole Guyana calendar days and its UTC query range.
     *
     * @param firstDay first Guyana calendar day, inclusive
     * @param lastDay last Guyana calendar day, inclusive
     * @param from start of {@code firstDay} in Guyana, as a UTC instant (inclusive)
     * @param to start of the day after {@code lastDay} in Guyana, as a UTC instant (exclusive)
     */
    public record Window(LocalDate firstDay, LocalDate lastDay, Instant from, Instant to) {

        /** Validates that the days are in order and the instants are their Guyana day boundaries. */
        public Window {
            if (firstDay == null || lastDay == null || from == null || to == null) {
                throw new IllegalArgumentException("window fields must not be null");
            }
            if (lastDay.isBefore(firstDay)) {
                throw new IllegalArgumentException("lastDay must not be before firstDay");
            }
            if (!from.equals(startOf(firstDay)) || !to.equals(startOf(lastDay.plusDays(1)))) {
                throw new IllegalArgumentException("from and to must be the Guyana day boundaries");
            }
        }

        /** The window of Guyana days {@code firstDay} to {@code lastDay} inclusive. */
        public static Window of(LocalDate firstDay, LocalDate lastDay) {
            return new Window(firstDay, lastDay, startOf(firstDay), startOf(lastDay.plusDays(1)));
        }

        /** Number of calendar days in the window. */
        public long days() {
            return ChronoUnit.DAYS.between(firstDay, lastDay) + 1;
        }

        private static Instant startOf(LocalDate day) {
            return day.atStartOfDay(ZONE).toInstant();
        }
    }

    /**
     * The current window and the previous window of the same length immediately before it.
     *
     * @param current the current window
     * @param previous the previous window; its {@code to} equals the current window's {@code from}
     */
    public record Windows(Window current, Window previous) {

        /** Validates that both windows are present and adjacent. */
        public Windows {
            if (current == null || previous == null) {
                throw new IllegalArgumentException("windows must not be null");
            }
            if (!previous.to().equals(current.from())) {
                throw new IllegalArgumentException("the previous window must end where the current one starts");
            }
        }
    }
}
