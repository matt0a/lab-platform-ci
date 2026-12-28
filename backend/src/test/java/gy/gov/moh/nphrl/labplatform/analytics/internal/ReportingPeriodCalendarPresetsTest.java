package gy.gov.moh.nphrl.labplatform.analytics.internal;

import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.analytics.PeriodComparison;
import gy.gov.moh.nphrl.labplatform.analytics.PeriodComparison.Window;
import gy.gov.moh.nphrl.labplatform.shared.Problems.FieldError;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The calendar presets of S2.15 (D61), without Spring: {@code quarter} ("This quarter") runs from the first day of the
 * current calendar quarter to today and {@code year} ("This year") from 1 January to today, both in Guyana calendar
 * days; the previous period has the same number of days and ends the day before, as for the other presets. Expected
 * windows are written out by hand.
 */
class ReportingPeriodCalendarPresetsTest {

    private static ReportingPeriod parse(String range, LocalDate today) {
        List<FieldError> errors = new ArrayList<>();
        ReportingPeriod period = ReportingPeriod.parse(range, null, null, today, errors);
        assertThat(errors).as("errors for %s on %s", range, today).isEmpty();
        return period;
    }

    @ParameterizedTest(name = "quarter on {0}: {1} to {0} ({2} days), previous {3} to {4}")
    @CsvSource({
        // First and last day of each quarter.
        "2026-01-01, 2026-01-01, 1, 2025-12-31, 2025-12-31",
        "2026-03-31, 2026-01-01, 90, 2025-10-03, 2025-12-31",
        "2026-04-01, 2026-04-01, 1, 2026-03-31, 2026-03-31",
        "2026-06-30, 2026-04-01, 91, 2025-12-31, 2026-03-31",
        "2026-07-01, 2026-07-01, 1, 2026-06-30, 2026-06-30",
        "2026-09-30, 2026-07-01, 92, 2026-03-31, 2026-06-30",
        "2026-10-01, 2026-10-01, 1, 2026-09-30, 2026-09-30",
        "2026-12-31, 2026-10-01, 92, 2026-07-01, 2026-09-30",
        // Mid-quarter, and February of a leap year.
        "2026-11-21, 2026-10-01, 52, 2026-08-10, 2026-09-30",
        "2024-02-29, 2024-01-01, 60, 2023-11-02, 2023-12-31"
    })
    void thisQuarterRunsFromTheFirstDayOfTheCalendarQuarterToToday(
            LocalDate today, LocalDate first, long days, LocalDate previousFirst, LocalDate previousLast) {
        ReportingPeriod period = parse("quarter", today);

        assertThat(period.preset()).isEqualTo("quarter");
        assertWindow(period.windows().current(), first, today, days);
        assertWindow(period.windows().previous(), previousFirst, previousLast, days);
        assertThat(ReportingPeriod.firstDayOfQuarter(today)).isEqualTo(first);
    }

    @ParameterizedTest(name = "year on {0}: {1} days, previous {2} to {3}")
    @CsvSource({
        "2026-01-01, 1, 2025-12-31, 2025-12-31",
        "2026-01-02, 2, 2025-12-30, 2025-12-31",
        "2026-11-21, 325, 2025-02-10, 2025-12-31",
        "2026-12-31, 365, 2025-01-01, 2025-12-31",
        // A leap year: 366 days, the most a period may have.
        "2024-12-31, 366, 2022-12-31, 2023-12-31",
        "2025-12-31, 365, 2024-01-02, 2024-12-31"
    })
    void thisYearRunsFromTheFirstOfJanuaryToToday(
            LocalDate today, long days, LocalDate previousFirst, LocalDate previousLast) {
        ReportingPeriod period = parse("year", today);

        assertThat(period.preset()).isEqualTo("year");
        assertWindow(period.windows().current(), LocalDate.of(today.getYear(), 1, 1), today, days);
        assertThat(period.windows().previous().firstDay()).isEqualTo(previousFirst);
        assertThat(period.windows().previous().lastDay()).isEqualTo(previousLast);
        assertThat(period.windows().previous().days()).isEqualTo(days);
        assertThat(days).isLessThanOrEqualTo(ReportingPeriod.MAX_DAYS);
    }

    /** Days are Guyana days (UTC-4): a quarter or year starts at 04:00 UTC on its first day. */
    @Test
    void theWindowsAreHalfOpenUtcRangesOfGuyanaDays() {
        ReportingPeriod quarter = parse("quarter", LocalDate.parse("2026-04-15"));
        assertThat(quarter.windows().current().from()).isEqualTo(Instant.parse("2026-04-01T04:00:00Z"));
        assertThat(quarter.windows().current().to()).isEqualTo(Instant.parse("2026-04-16T04:00:00Z"));
        assertThat(quarter.windows().previous().to()).isEqualTo(Instant.parse("2026-04-01T04:00:00Z"));

        ReportingPeriod year = parse("year", LocalDate.parse("2027-01-01"));
        assertThat(year.windows().current().from()).isEqualTo(Instant.parse("2027-01-01T04:00:00Z"));
        assertThat(year.windows().current().to()).isEqualTo(Instant.parse("2027-01-02T04:00:00Z"));
    }

    /**
     * "Today" is the Guyana date of the clock (as {@code MetricsService.today()} takes it): at 23:59 on 31 March in
     * Guyana it is already 1 April in UTC, but "this quarter" is still the first quarter.
     */
    @Test
    void todayIsTheGuyanaDateNotTheUtcDate() {
        Instant lateOn31March = Instant.parse("2026-04-01T03:59:00Z");
        LocalDate today = LocalDate.ofInstant(lateOn31March, PeriodComparison.ZONE);

        assertThat(today).isEqualTo(LocalDate.parse("2026-03-31"));
        assertWindow(parse("quarter", today).windows().current(), LocalDate.parse("2026-01-01"), today, 90);
        assertWindow(
                parse("quarter", LocalDate.ofInstant(Instant.parse("2026-04-01T04:00:00Z"), PeriodComparison.ZONE))
                        .windows()
                        .current(),
                LocalDate.parse("2026-04-01"),
                LocalDate.parse("2026-04-01"),
                1);
        LocalDate newYearsEve = LocalDate.ofInstant(Instant.parse("2027-01-01T03:59:59Z"), PeriodComparison.ZONE);
        assertWindow(
                parse("year", newYearsEve).windows().current(),
                LocalDate.parse("2026-01-01"),
                LocalDate.parse("2026-12-31"),
                365);
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"Quarter", "QUARTER", "q", "1q", "this-quarter", "years", "YEAR", "1y", "ytd"})
    void otherSpellingsAreRefusedWithTheFixedMessage(String range) {
        List<FieldError> errors = new ArrayList<>();

        assertThat(ReportingPeriod.parse(range, null, null, LocalDate.parse("2026-11-21"), errors))
                .isNull();
        assertThat(errors).containsExactly(new FieldError("range", "must be 7d, 30d, 60d, 90d, quarter or year"));
    }

    @Test
    void aCalendarPresetIsNotCombinedWithACustomRange() {
        List<FieldError> errors = new ArrayList<>();

        assertThat(ReportingPeriod.parse("quarter", "2026-10-01", "2026-11-01", LocalDate.parse("2026-11-21"), errors))
                .isNull();
        assertThat(errors).containsExactly(new FieldError("range", "use either range or from and to, not both"));
    }

    private static void assertWindow(Window window, LocalDate first, LocalDate last, long days) {
        assertThat(window.firstDay()).isEqualTo(first);
        assertThat(window.lastDay()).isEqualTo(last);
        assertThat(window.days()).isEqualTo(days);
    }
}
