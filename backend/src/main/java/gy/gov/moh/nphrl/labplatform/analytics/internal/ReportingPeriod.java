package gy.gov.moh.nphrl.labplatform.analytics.internal;

import gy.gov.moh.nphrl.labplatform.analytics.PeriodComparison;
import gy.gov.moh.nphrl.labplatform.analytics.PeriodComparison.Windows;
import gy.gov.moh.nphrl.labplatform.shared.Problems.FieldError;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * The period a metric or dashboard covers (plan S2.5): a preset ({@code 7d}, {@code 30d}, {@code 60d}, {@code 90d},
 * the days ending today; {@code quarter} and {@code year}, S2.15: "this quarter" from the first day of the current
 * calendar quarter and "this year" from 1 January, each to today) or a custom range {@code from}–{@code to}, all whole
 * America/Guyana calendar days, inclusive, at most {@value #MAX_DAYS} days (as the frontend's range picker). With
 * neither, the last 30 days. The previous period has the same number of days and ends the day before, for the calendar
 * presets too (so "this quarter" on 10 February compares 1 January to 10 February with the 41 days before 1 January).
 *
 * @param preset the preset used, or null for a custom range
 * @param windows the current and the previous window
 */
record ReportingPeriod(String preset, Windows windows) {

    static final int MAX_DAYS = 366;

    static final String DEFAULT_PRESET = "30d";

    static final Map<String, Integer> PRESETS = Map.of("7d", 7, "30d", 30, "60d", 60, "90d", 90);

    /** "This quarter" (S2.15): from the first day of the current calendar quarter in Guyana to today. */
    static final String QUARTER = "quarter";

    /** "This year" (S2.15): from 1 January in Guyana to today. */
    static final String YEAR = "year";

    static final String RANGE_INVALID = "must be 7d, 30d, 60d, 90d, quarter or year";

    /** Custom ranges stay within these days, so a previous period always exists and nothing overflows. */
    static final LocalDate EARLIEST = LocalDate.of(2000, 1, 1);

    static final LocalDate LATEST = LocalDate.of(2099, 12, 31);

    ReportingPeriod {
        Objects.requireNonNull(windows, "windows");
    }

    /**
     * Parses the period parameters, adding a field error (fixed text, never the submitted value) for each problem.
     *
     * @param today today in Guyana
     * @return the period, or null when an error was added
     */
    static ReportingPeriod parse(String range, String from, String to, LocalDate today, List<FieldError> errors) {
        boolean hasRange = range != null && !range.isBlank();
        boolean hasFrom = from != null && !from.isBlank();
        boolean hasTo = to != null && !to.isBlank();
        if (hasRange && (hasFrom || hasTo)) {
            errors.add(new FieldError("range", "use either range or from and to, not both"));
            return null;
        }
        if (hasRange) {
            if (QUARTER.equals(range)) {
                return new ReportingPeriod(range, PeriodComparison.between(firstDayOfQuarter(today), today));
            }
            if (YEAR.equals(range)) {
                return new ReportingPeriod(range, PeriodComparison.between(today.withDayOfYear(1), today));
            }
            Integer days = PRESETS.get(range);
            if (days == null) {
                errors.add(new FieldError("range", RANGE_INVALID));
                return null;
            }
            return new ReportingPeriod(range, PeriodComparison.lastDays(days, today));
        }
        if (!hasFrom && !hasTo) {
            return new ReportingPeriod(DEFAULT_PRESET, PeriodComparison.lastDays(PRESETS.get(DEFAULT_PRESET), today));
        }
        if (!hasFrom) {
            errors.add(new FieldError("from", "is required with to"));
        }
        if (!hasTo) {
            errors.add(new FieldError("to", "is required with from"));
        }
        LocalDate first = hasFrom ? date("from", from, errors) : null;
        LocalDate last = hasTo ? date("to", to, errors) : null;
        if (first == null || last == null) {
            return null;
        }
        if (last.isBefore(first)) {
            errors.add(new FieldError("to", "must not be before from"));
            return null;
        }
        if (ChronoUnit.DAYS.between(first, last) + 1 > MAX_DAYS) {
            errors.add(new FieldError("to", "the range can be at most " + MAX_DAYS + " days"));
            return null;
        }
        return new ReportingPeriod(null, PeriodComparison.between(first, last));
    }

    /** 1 January, 1 April, 1 July or 1 October: the first day of {@code day}'s calendar quarter. */
    static LocalDate firstDayOfQuarter(LocalDate day) {
        int firstMonth = (day.getMonthValue() - 1) / 3 * 3 + 1;
        return LocalDate.of(day.getYear(), firstMonth, 1);
    }

    private static LocalDate date(String field, String value, List<FieldError> errors) {
        try {
            LocalDate date = LocalDate.parse(value);
            if (!date.isBefore(EARLIEST) && !date.isAfter(LATEST)) {
                return date;
            }
        } catch (DateTimeParseException notADate) {
            // reported below
        }
        errors.add(new FieldError(field, "must be a date from 2000-01-01 to 2099-12-31, e.g. 2026-11-17"));
        return null;
    }
}
