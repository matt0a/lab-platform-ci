package gy.gov.moh.nphrl.labplatform.exports.internal;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.time.temporal.TemporalAdjusters;

/**
 * Numbers and dates as the dashboard writes them, for the PDF summary (plan S3.10, decision 6), pinned against the
 * frontend by the shared case file ({@code NumberTextTest}). Rounding is for display only; every input is the API's full
 * precision.
 *
 * <ul>
 *   <li>Numbers ({@code formatNumber}): the shortest decimal that round-trips the double ({@link BigDecimal#valueOf}, as
 *       {@code Intl.NumberFormat} reads it), rounded half up (away from zero) to the decimals, grouped with "," every
 *       three digits, "." before the decimals ("en-GB"); a result of zero has no minus sign.
 *   <li>Percentages, one rule since S3.6: the tiles' {@code formatPercent} ({@link #tilePercent}), which tidies the
 *       scaled value to 15 significant digits first; the weekly tables, their intervals and the period lines
 *       ({@link #chartPercent}) use it too, so a table never reads 41.4% under a 41.5% tile.
 *   <li>Dates: "27 May 2026", "18 Nov", ranges "24 Aug - 21 Nov 2026" with an en dash (both years across a year end), as
 *       {@code formatDateRange} writes them, with ordinary spaces. Dates are Guyana calendar days already: no time zone
 *       arithmetic happens here, and "today" is always a parameter, never the system clock.
 * </ul>
 */
final class NumberText {

    /** A missing value in a table cell: an en dash, as the dashboard's tables write it. */
    static final String NO_VALUE = "\u2013";

    /** Between the ends of a date range. */
    static final String RANGE_DASH = " \u2013 ";

    private static final String[] MONTHS = {
        "Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"
    };

    private static final int MAX_DECIMALS = 6;

    private static final MathContext FIFTEEN_DIGITS = new MathContext(15, RoundingMode.HALF_UP);

    private static final double MINUTES_PER_HOUR = 60;

    private NumberText() {}

    /** {@code formatNumber(value, decimals)}: "1,284", "1,234,567.9", "-1.01", "0.0" for -0.04 at one decimal. */
    static String number(double value, int decimals) {
        if (!Double.isFinite(value)) {
            throw new IllegalArgumentException("Not a finite number");
        }
        if (decimals < 0 || decimals > MAX_DECIMALS) {
            throw new IllegalArgumentException("decimals must be a whole number from 0 to 6");
        }
        return grouped(BigDecimal.valueOf(value).setScale(decimals, RoundingMode.HALF_UP));
    }

    /** A count with thousands separators: "1,284". */
    static String count(long count) {
        return grouped(BigDecimal.valueOf(count));
    }

    /**
     * Minutes as hours, the one conversion of the summary: {@code minutes / 60} as the dashboard divides it (the same
     * double), at full precision; rounding is for display only.
     */
    static double toHours(double minutes) {
        return minutes / MINUTES_PER_HOUR;
    }

    /** A turnaround in minutes as hours with one decimal, without the unit: 252 minutes is "4.2". */
    static String hours(double minutes) {
        return number(toHours(minutes), 1);
    }

    /**
     * The tile rule ({@code formatPercent}): {@code p * 100} as JavaScript computes it, its exact binary value to 15
     * significant digits ({@code toPrecision(15)}, half up for a value that is not negative), then one decimal half up:
     * 0.4145 is "41.5%".
     */
    static String tilePercent(double proportion) {
        return tilePercentFigure(proportion) + "%";
    }

    /** The tile rule's digits without the "%": 0.4145 is "41.5". */
    private static String tilePercentFigure(double proportion) {
        double scaled = requireProportion(proportion) * 100;
        BigDecimal tidied = new BigDecimal(scaled).round(FIFTEEN_DIGITS);
        return grouped(tidied.setScale(1, RoundingMode.HALF_UP));
    }

    /**
     * A share in the weekly tables, their intervals and the period lines: since S3.6 the tile rule
     * ({@link #tilePercent}), as the dashboard's {@code positivityChart}, {@code rateBarChart} and {@code positivityLine}
     * now write it ({@code formatPercent}): 0.4145 is "41.5%".
     */
    static String chartPercent(double proportion) {
        return tilePercent(proportion);
    }

    /** {@link #chartPercent}'s digits without the "%" the column header carries: 0.4145 is "41.5". */
    static String chartPercentFigure(double proportion) {
        return tilePercentFigure(proportion);
    }

    /** "27 May 2026". */
    static String date(LocalDate day) {
        return day.getDayOfMonth() + " " + MONTHS[day.getMonthValue() - 1] + " " + day.getYear();
    }

    /** "18 Nov". */
    static String dayMonth(LocalDate day) {
        return day.getDayOfMonth() + " " + MONTHS[day.getMonthValue() - 1];
    }

    /** {@code formatDateRange} with the year: "12 Nov - 18 Nov 2026", "2 Dec 2025 - 30 Jan 2026", "21 Nov 2026". */
    static String dateRange(LocalDate from, LocalDate to) {
        if (from.isAfter(to)) {
            throw new IllegalArgumentException("The start of a date range must not be after its end");
        }
        if (from.getYear() != to.getYear()) {
            return date(from) + RANGE_DASH + date(to);
        }
        if (from.equals(to)) {
            return date(to);
        }
        return dayMonth(from) + RANGE_DASH + date(to);
    }

    /** {@code inPeriod}: "on 21 Nov 2026" for one day, "in 12 Nov - 18 Nov 2026" for a range. */
    static String inPeriod(String rangeLabel) {
        return (rangeLabel.contains("\u2013") ? "in " : "on ") + rangeLabel;
    }

    /** Days from {@code from} to {@code to}, both included. */
    static long inclusiveDays(LocalDate from, LocalDate to) {
        return ChronoUnit.DAYS.between(from, to) + 1;
    }

    /** The Monday of the Monday-to-Sunday week holding {@code day}. */
    static LocalDate mondayOf(LocalDate day) {
        return day.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
    }

    private static double requireProportion(double proportion) {
        if (!Double.isFinite(proportion) || proportion < 0 || proportion > 1) {
            throw new IllegalArgumentException("A proportion runs from 0 to 1");
        }
        return proportion;
    }

    /** Groups the whole part of a rounded number; zero never carries a minus sign (BigDecimal has no negative zero). */
    private static String grouped(BigDecimal rounded) {
        String plain = rounded.abs().toPlainString();
        int point = plain.indexOf('.');
        String whole = point < 0 ? plain : plain.substring(0, point);
        StringBuilder text = new StringBuilder(plain.length() + whole.length() / 3 + 1);
        if (rounded.signum() < 0) {
            text.append('-');
        }
        for (int index = 0; index < whole.length(); index++) {
            if (index > 0 && (whole.length() - index) % 3 == 0) {
                text.append(',');
            }
            text.append(whole.charAt(index));
        }
        if (point >= 0) {
            text.append(plain, point, plain.length());
        }
        return text.toString();
    }
}
