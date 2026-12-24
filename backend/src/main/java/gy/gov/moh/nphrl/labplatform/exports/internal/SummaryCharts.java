package gy.gov.moh.nphrl.labplatform.exports.internal;

import gy.gov.moh.nphrl.labplatform.analytics.AmrSummaries;
import gy.gov.moh.nphrl.labplatform.exports.internal.ChartLayout.Bar;
import gy.gov.moh.nphrl.labplatform.exports.internal.ChartLayout.BarSeries;
import gy.gov.moh.nphrl.labplatform.exports.internal.ChartLayout.Bars;
import gy.gov.moh.nphrl.labplatform.exports.internal.ChartLayout.Bucket;
import gy.gov.moh.nphrl.labplatform.exports.internal.ChartLayout.Chart;
import gy.gov.moh.nphrl.labplatform.exports.internal.ChartLayout.Line;
import gy.gov.moh.nphrl.labplatform.exports.internal.ChartLayout.Marker;
import gy.gov.moh.nphrl.labplatform.exports.internal.ChartLayout.Point;
import gy.gov.moh.nphrl.labplatform.exports.internal.ChartLayout.Scale;
import gy.gov.moh.nphrl.labplatform.exports.internal.ChartLayout.Series;
import gy.gov.moh.nphrl.labplatform.exports.internal.ChartLayout.Shape;
import gy.gov.moh.nphrl.labplatform.exports.internal.ChartLayout.TextOnly;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Which two charts the PDF summary draws, with their titles, and what each shows (plan S3.10, U2-1 to U2-4): the same
 * figures as the page-2 tables, from the same U1b results ({@link VolumeTable}, {@link TrendTable}) and Microbiology
 * figures, so a chart and its table can never disagree.
 *
 * <ul>
 *   <li>Results, chart 1: tests completed, built as the dashboard's {@code volumeChart} builds its points (the shared
 *       case file's {@code expected.chart}, U2-3): daily up to 31 days (today hollow, days before the data gaps);
 *       beyond, only whole Monday weeks that are over (the week the data starts in hollow, weeks before the data gaps),
 *       part weeks named in a note. Its title is the volume table's ("Tests completed per day", " per week" beyond 31
 *       days).
 *   <li>Results, chart 2: the file's weekly trend chart under its own title (positivity with its band, low-confidence
 *       weeks hollow, weeks with no eligible result gaps; or turnaround, median and P90), whole weeks that are over only;
 *       with no data or no whole week, the dashboard's lines instead of a plot. No trend chart in the file: no chart 2.
 *   <li>Microbiology: cultures received by month and priority resistance in the period (screened and with the
 *       phenotype, per phenotype, labelled as the phenotype tiles), each for all facilities or the chosen one.
 * </ul>
 *
 * <p>Figures only: phenotypes by code, no antibiotic named, ranked or recommended (D51).
 */
final class SummaryCharts {

    private SummaryCharts() {}

    // ---------------------------------------------------------------- results

    /** The two charts of a results department: tests completed, then the trend (absent without one). */
    static List<Chart> results(
            VolumeTable volume,
            String volumeChartTitle,
            TrendTable trend,
            String p90Name,
            LocalDate first,
            LocalDate last) {
        List<Chart> charts = new ArrayList<>();
        charts.add(volume(volume, volumeChartTitle, first, last));
        if (trend != null) {
            charts.add(trend(trend, p90Name, first, last));
        }
        return charts;
    }

    /** The tests-completed chart (U2-3). */
    static Chart volume(VolumeTable table, String chartTitle, LocalDate first, LocalDate last) {
        Bucket bucket = table.daily() ? Bucket.DAY : Bucket.WEEK;
        List<Point> points = volumePoints(table);
        List<String> notes = new ArrayList<>();
        for (VolumeTable.Note note : table.notes()) {
            // "No data in this range." is stated inside the empty plot and stays under the page-2 table.
            if (note.kind() != VolumeTable.NoteKind.NO_DATA) {
                notes.add(note.text());
            }
        }
        boolean anyData = table.rows().stream().anyMatch(row -> row.count() != null);
        if (!table.daily() && anyData) {
            List<String> parts = new ArrayList<>();
            List<VolumeTable.Row> rows = table.rows();
            for (int index = 0; index < rows.size(); index++) {
                VolumeTable.Row row = rows.get(index);
                if (row.kind() == VolumeTable.Kind.THIS_WEEK_SO_FAR) {
                    parts.add(SummaryPdf.thisWeekSoFar(row.first(), row.last()));
                } else if (!plottedWeek(row)) {
                    parts.add(SummaryPdf.partWeek(row.first(), row.last()));
                }
            }
            if (!parts.isEmpty()) {
                notes.add(SummaryPdf.partWeeksNote(parts));
            }
        }
        Line line = new Line(
                bucket,
                Scale.COUNT,
                table.daily() ? SummaryPdf.AXIS_DATE : SummaryPdf.AXIS_WEEK,
                table.daily() ? SummaryPdf.AXIS_TESTS_PER_DAY : SummaryPdf.AXIS_TESTS_PER_WEEK,
                List.of(new Series(SummaryPdf.TESTS, Shape.CIRCLE, PdfTokens.CHART_1, points)),
                false);
        return new Chart(
                ResultsSummaryContent.volumeTitle(chartTitle, table.daily()),
                NumberText.dateRange(first, last),
                notes,
                line);
    }

    /**
     * The volume chart's plotted points, as the dashboard's {@code volumeChart} draws them: daily, every day (before
     * the data a gap, today hollow); weekly, every Monday-to-Sunday week wholly inside the range that does not hold
     * today (before the data a gap, the week the data starts in hollow), part weeks and this week left out.
     */
    static List<Point> volumePoints(VolumeTable table) {
        List<Point> points = new ArrayList<>();
        for (VolumeTable.Row row : table.rows()) {
            if (table.daily()) {
                points.add(
                        switch (row.kind()) {
                            case BEFORE_DATA -> Point.of(row.first(), null, Marker.GAP);
                            case DAY_SO_FAR -> Point.of(row.first(), (double) row.count(), Marker.HOLLOW);
                            default -> Point.of(row.first(), (double) row.count(), Marker.SOLID);
                        });
            } else if (plottedWeek(row)) {
                points.add(
                        switch (row.kind()) {
                            case BEFORE_DATA -> Point.of(row.first(), null, Marker.GAP);
                            case HOLLOW -> Point.of(row.first(), (double) row.count(), Marker.HOLLOW);
                            default -> Point.of(row.first(), (double) row.count(), Marker.SOLID);
                        });
            }
        }
        return points;
    }

    /** A weekly row the chart draws: a whole week that is over, the week the data starts in, or a whole week before it. */
    private static boolean plottedWeek(VolumeTable.Row row) {
        return switch (row.kind()) {
            case WHOLE, HOLLOW -> true;
            case BEFORE_DATA -> NumberText.inclusiveDays(row.first(), row.last()) == 7;
            default -> false;
        };
    }

    /** The trend chart (positivity or turnaround by week), under the file chart's own title. */
    static Chart trend(TrendTable table, String p90Name, LocalDate first, LocalDate last) {
        String period = NumberText.dateRange(first, last);
        if (table.state() == TrendTable.State.NO_DATA) {
            return new Chart(table.title(), period, List.of(), new TextOnly(List.of(table.noDataLine())));
        }
        if (table.state() == TrendTable.State.TEXT_ONLY) {
            return new Chart(
                    table.title(),
                    period,
                    List.of(),
                    new TextOnly(List.of(table.periodLine(), SummaryTexts.reason(table.reason()))));
        }
        boolean positivity = table.kind() == TrendTable.Kind.POSITIVITY;
        List<Point> main = new ArrayList<>();
        List<Point> p90 = new ArrayList<>();
        List<String> parts = new ArrayList<>();
        for (TrendTable.Row row : table.rows()) {
            LocalDate firstDay = row.monday().isBefore(first) ? first : row.monday();
            LocalDate sunday = row.monday().plusDays(6);
            LocalDate lastDay = sunday.isAfter(last) ? last : sunday;
            switch (row.kind()) {
                case THIS_WEEK_SO_FAR -> parts.add(SummaryPdf.thisWeekSoFar(firstDay, lastDay));
                case PART -> parts.add(SummaryPdf.partWeek(firstDay, lastDay));
                case WHOLE -> {
                    if (positivity) {
                        main.add(
                                row.rate() == null
                                        ? Point.of(row.monday(), null, Marker.GAP)
                                        : new Point(
                                                row.monday(),
                                                row.rate(),
                                                row.lowConfidence() ? Marker.HOLLOW : Marker.SOLID,
                                                row.lower(),
                                                row.upper()));
                    } else {
                        main.add(hours(row.monday(), row.medianHours()));
                        p90.add(hours(row.monday(), row.p90Hours()));
                    }
                }
            }
        }
        List<String> notes = new ArrayList<>();
        if (positivity && main.stream().anyMatch(point -> point.marker() == Marker.HOLLOW)) {
            notes.add(SummaryPdf.POSITIVITY_HOLLOW_NOTE);
        }
        if (main.stream().anyMatch(point -> point.marker() == Marker.GAP)) {
            notes.add(positivity ? SummaryPdf.POSITIVITY_GAPS_NOTE : SummaryPdf.TURNAROUND_GAPS_NOTE);
        }
        if (!parts.isEmpty()) {
            notes.add(SummaryPdf.partWeeksNote(parts));
        }
        List<Series> series = new ArrayList<>();
        if (positivity) {
            series.add(new Series(table.title(), Shape.CIRCLE, PdfTokens.CHART_1, main));
        } else {
            series.add(new Series(TURNAROUND_MEDIAN, Shape.CIRCLE, PdfTokens.CHART_1, main));
            if (p90Name != null) {
                series.add(new Series(p90Name, Shape.TRIANGLE, PdfTokens.CHART_2, p90));
            }
        }
        Line line = new Line(
                Bucket.WEEK,
                positivity ? Scale.PERCENT : Scale.HOURS,
                SummaryPdf.AXIS_WEEK,
                positivity ? SummaryPdf.AXIS_POSITIVITY : SummaryPdf.AXIS_HOURS,
                series,
                positivity);
        return new Chart(table.title(), period, notes, line);
    }

    /** The turnaround median's legend name, as the dashboard's ({@code MEDIAN_NAME}, {@code turnaroundChart.ts}). */
    static final String TURNAROUND_MEDIAN = "Median";

    private static Point hours(LocalDate monday, Double hours) {
        return hours == null ? Point.of(monday, null, Marker.GAP) : Point.of(monday, hours, Marker.SOLID);
    }

    // ---------------------------------------------------------------- Microbiology

    /** Microbiology's two charts: cultures received by month, then priority resistance in the period. */
    static List<Chart> micro(
            List<AmrSummaries.Month> months,
            List<KpiStates.AmrTile> tiles,
            Map<String, AmrSummaries.Phenotype> phenotypes,
            String scope,
            LocalDate first,
            LocalDate last) {
        return List.of(cultures(months, scope, first, last), resistance(tiles, phenotypes, scope, first, last));
    }

    /** Cultures received by month, every month of the period (part months named in a note), "Aug 2026" labels. */
    static Chart cultures(List<AmrSummaries.Month> months, String scope, LocalDate first, LocalDate last) {
        List<Bar> bars = new ArrayList<>();
        List<String> part = new ArrayList<>();
        for (AmrSummaries.Month month : months) {
            String label = SummaryPdf.month(month.firstDay());
            bars.add(new Bar(label, List.of(month.count()), null, false));
            if (!CultureSummaryContent.monthDays(month).isEmpty()) {
                part.add(label);
            }
        }
        List<String> notes = part.isEmpty() ? List.of() : List.of(SummaryPdf.partMonthsNote(part));
        return new Chart(
                SummaryPdf.CULTURES_BY_MONTH + ", " + scope,
                NumberText.dateRange(first, last),
                notes,
                new Bars(
                        SummaryPdf.AXIS_MONTH,
                        SummaryPdf.AXIS_CULTURES,
                        List.of(new BarSeries(SummaryPdf.CULTURES_RECEIVED, PdfTokens.CHART_1)),
                        bars));
    }

    /**
     * Priority resistance in the period: per phenotype (by code, in the dashboard's order), screened isolates and
     * isolates with the phenotype, labelled as its tile: the share ("31.4%") from 30 screened, "Too few isolates" from 1
     * to 29 screened (or isolates but none screened), "No isolates" with none.
     */
    static Chart resistance(
            List<KpiStates.AmrTile> tiles,
            Map<String, AmrSummaries.Phenotype> phenotypes,
            String scope,
            LocalDate first,
            LocalDate last) {
        List<Bar> bars = new ArrayList<>();
        for (String code : CultureExportSummary.PHENOTYPE_ORDER) {
            AmrSummaries.Phenotype entry = phenotypes.get(code);
            String label = CultureExportSummary.PHENOTYPE_LABELS.get(code);
            KpiStates.AmrTile tile = tiles.stream()
                    .filter(candidate -> candidate.label().equals(label))
                    .findFirst()
                    .orElse(null);
            if (entry == null || tile == null) {
                continue;
            }
            boolean shown = tile.state() == KpiStates.AmrState.SHOWN;
            bars.add(new Bar(code, List.of(entry.screened(), entry.resistant()), tile.headline(), shown));
        }
        return new Chart(
                SummaryPdf.RESISTANCE_IN_PERIOD + ", " + scope,
                NumberText.dateRange(first, last),
                bars.isEmpty() ? List.of() : List.of(SummaryPdf.RESISTANCE_LABELS_NOTE),
                new Bars(
                        SummaryPdf.AXIS_PHENOTYPE,
                        SummaryPdf.AXIS_ISOLATES,
                        List.of(
                                new BarSeries(SummaryPdf.SERIES_SCREENED, PdfTokens.CHART_1),
                                new BarSeries(SummaryPdf.SERIES_WITH_PHENOTYPE, PdfTokens.CHART_2)),
                        bars));
    }
}
