package gy.gov.moh.nphrl.labplatform.exports.internal;

import gy.gov.moh.nphrl.labplatform.analytics.DashboardSummaries;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * The weekly trend table of the PDF summary (plan S3.10, decision 3 and "Page 2"): positivity or turnaround by Monday
 * week, from the file's trend chart, following the dashboard's rules ({@code rateSpec.ts}, {@code positivityChart.ts},
 * {@code turnaroundSpec.ts}, {@code turnaroundChart.ts}); {@code TrendTableTest} runs the shared case file's trend
 * cases.
 *
 * <ul>
 *   <li>{@code NO_DATA}: nothing was counted in the period; the PDF prints only the no-data line.
 *   <li>{@code TEXT_ONLY}: data, but no whole Monday to Sunday week that is over; the period's own line and the reason
 *       ({@code WEEK_NOT_OVER} when the one week has all seven days but is not over) come before the rows.
 *   <li>{@code WEEKS}: the rows only.
 * </ul>
 *
 * <p>Every week is a row, part weeks and the week holding today included. Figures are kept at full precision; the cell
 * texts ({@link SummaryTexts}) use the tile rule for percentages (S3.6). Positivity below 30 eligible results that week is
 * low confidence (an asterisk on page 2); turnaround is never marked low confidence, as on the dashboard. "Today" is a
 * parameter (a Guyana calendar day), never the system clock.
 *
 * @param kind positivity or turnaround
 * @param title the chart's own title in the department file
 * @param ci the chart's own {@code ci} (the positivity table has its interval column whatever it says)
 * @param state no data, text only, or weeks
 * @param reason {@code TEXT_ONLY} only: why no week is drawn, else null
 * @param noDataLine {@code NO_DATA} only: "No eligible results in 24 Aug - 21 Nov 2026.", else null
 * @param periodLine {@code TEXT_ONLY} only: the period's own figures in words, else null
 * @param rows every week of the period ({@code TEXT_ONLY} and {@code WEEKS}); empty for {@code NO_DATA}
 */
record TrendTable(
        Kind kind,
        String title,
        boolean ci,
        State state,
        Reason reason,
        String noDataLine,
        String periodLine,
        List<Row> rows) {

    TrendTable {
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(state, "state");
        rows = List.copyOf(rows);
    }

    /** What the table shows. */
    enum Kind {
        POSITIVITY,
        TURNAROUND
    }

    enum State {
        NO_DATA,
        TEXT_ONLY,
        WEEKS
    }

    enum Reason {
        /** No whole Monday to Sunday week in the period. */
        NEEDS_WHOLE_WEEK,
        /** The one week has all seven days but is not over. */
        WEEK_NOT_OVER
    }

    /** What a week row covers. */
    enum WeekKind {
        /** Seven days, over. */
        WHOLE,
        /** A part week at either end of the period. */
        PART,
        /** The week holding today. */
        THIS_WEEK_SO_FAR
    }

    /**
     * One Monday week.
     *
     * @param monday the week's Monday (may be before the period)
     * @param kind whole, part, or this week so far
     * @param days the week's days inside the period
     * @param n eligible results (positivity) or results released (turnaround)
     * @param positive positivity: the positives, null where the week has no eligible result
     * @param rate positivity: the share, null where the week has no eligible result
     * @param lower positivity: the interval's lower bound, null where there is no interval
     * @param upper positivity: the interval's upper bound, null where there is no interval
     * @param lowConfidence positivity: 0 &lt; n &lt; 30 (never for turnaround)
     * @param medianHours turnaround: the median in hours, null where no result was released
     * @param p90Hours turnaround: the 90th percentile in hours, null where no result was released or there is none
     */
    record Row(
            LocalDate monday,
            WeekKind kind,
            int days,
            long n,
            Long positive,
            Double rate,
            Double lower,
            Double upper,
            boolean lowConfidence,
            Double medianHours,
            Double p90Hours) {

        Row {
            Objects.requireNonNull(monday, "monday");
            Objects.requireNonNull(kind, "kind");
        }
    }

    /**
     * The table of the file's trend chart, or empty when the file has none (the selection is U1a's).
     *
     * @param trend the trend chart's figures, or null
     * @param range the period
     * @param today today in Guyana
     */
    static Optional<TrendTable> of(DashboardSummaries.Trend trend, DashboardSummaries.Range range, LocalDate today) {
        if (trend == null) {
            return Optional.empty();
        }
        Objects.requireNonNull(range, "range");
        Objects.requireNonNull(today, "today");
        boolean positivity = trend.kind() == DashboardSummaries.TrendKind.POSITIVITY;
        Kind kind = positivity ? Kind.POSITIVITY : Kind.TURNAROUND;
        if (!hasData(positivity, trend.total())) {
            return Optional.of(new TrendTable(
                    kind,
                    trend.title(),
                    trend.ci(),
                    State.NO_DATA,
                    null,
                    SummaryTexts.noDataLine(kind, range.firstDay(), range.lastDay()),
                    null,
                    List.of()));
        }
        List<Row> rows = new ArrayList<>();
        boolean anyWeekData = false;
        boolean anyWhole = false;
        for (DashboardSummaries.Week week : trend.weeks()) {
            Row row = positivity ? positivityRow(week, today) : turnaroundRow(week, today);
            rows.add(row);
            anyWhole |= row.kind() == WeekKind.WHOLE;
            anyWeekData |= positivity ? row.rate() != null : row.n() > 0;
        }
        if (anyWhole || !anyWeekData) {
            return Optional.of(new TrendTable(kind, trend.title(), trend.ci(), State.WEEKS, null, null, null, rows));
        }
        boolean allSevenDays = !trend.weeks().isEmpty()
                && trend.weeks().stream()
                        .allMatch(week -> NumberText.inclusiveDays(week.firstDay(), week.lastDay()) == 7);
        return Optional.of(new TrendTable(
                kind,
                trend.title(),
                trend.ci(),
                State.TEXT_ONLY,
                allSevenDays ? Reason.WEEK_NOT_OVER : Reason.NEEDS_WHOLE_WEEK,
                null,
                positivity ? positivityLine(trend) : turnaroundLine(trend),
                rows));
    }

    /** {@code hasRateData} / {@code hasTurnaroundData}: something was counted in the period. */
    private static boolean hasData(boolean positivity, DashboardSummaries.Value total) {
        if (positivity) {
            return total.rate() != null && total.rate().denominator() > 0;
        }
        return total.duration() != null && total.duration().n() > 0;
    }

    /** {@code partWeek}: fewer than seven days in the period, or the week holding today. */
    private static WeekKind weekKind(DashboardSummaries.Week week, LocalDate today) {
        boolean soFar = !today.isBefore(week.firstDay()) && !today.isAfter(week.lastDay());
        if (soFar) {
            return WeekKind.THIS_WEEK_SO_FAR;
        }
        return NumberText.inclusiveDays(week.firstDay(), week.lastDay()) < 7 ? WeekKind.PART : WeekKind.WHOLE;
    }

    private static Row positivityRow(DashboardSummaries.Week week, LocalDate today) {
        DashboardSummaries.Rate rate =
                week.value() == null ? null : week.value().rate();
        long tests = rate == null ? 0 : rate.denominator();
        boolean data = tests > 0 && rate.rate() != null;
        boolean band = data && rate.lower() != null && rate.upper() != null;
        return new Row(
                week.monday(),
                weekKind(week, today),
                (int) NumberText.inclusiveDays(week.firstDay(), week.lastDay()),
                tests,
                data ? rate.numerator() : null,
                data ? rate.rate() : null,
                band ? rate.lower() : null,
                band ? rate.upper() : null,
                data && tests < KpiStates.LOW_CONFIDENCE_N,
                null,
                null);
    }

    private static Row turnaroundRow(DashboardSummaries.Week week, LocalDate today) {
        DashboardSummaries.Duration median =
                week.value() == null ? null : week.value().duration();
        DashboardSummaries.Duration p90 = week.p90() == null ? null : week.p90().duration();
        long results = median == null ? 0 : median.n();
        return new Row(
                week.monday(),
                weekKind(week, today),
                (int) NumberText.inclusiveDays(week.firstDay(), week.lastDay()),
                results,
                null,
                null,
                null,
                null,
                false,
                hours(results, median == null ? null : median.minutes()),
                hours(results, p90 == null ? null : p90.minutes()));
    }

    private static Double hours(long results, Double minutes) {
        return results > 0 && minutes != null ? NumberText.toHours(minutes) : null;
    }

    private static String positivityLine(DashboardSummaries.Trend trend) {
        DashboardSummaries.Rate rate = trend.total().rate();
        return SummaryTexts.positivityLine(
                trend.seriesName(), rate.rate(), rate.lower(), rate.upper(), rate.denominator());
    }

    private static String turnaroundLine(DashboardSummaries.Trend trend) {
        DashboardSummaries.Duration median = trend.total().duration();
        DashboardSummaries.Value p90 = trend.p90Total();
        Double p90Minutes =
                p90 == null || p90.duration() == null ? null : p90.duration().minutes();
        // The P90's name is the trend's own (the dashboard's legend name, from the analytics API).
        return SummaryTexts.turnaroundLine(
                median.n(), median.minutes(), p90 == null ? null : trend.p90SeriesName(), p90Minutes);
    }
}
