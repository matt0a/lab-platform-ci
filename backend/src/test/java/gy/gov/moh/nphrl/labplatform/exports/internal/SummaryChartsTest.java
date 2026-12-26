package gy.gov.moh.nphrl.labplatform.exports.internal;

import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.analytics.DashboardSummaries;
import gy.gov.moh.nphrl.labplatform.exports.internal.ChartLayout.Chart;
import gy.gov.moh.nphrl.labplatform.exports.internal.ChartLayout.Line;
import gy.gov.moh.nphrl.labplatform.exports.internal.ChartLayout.Marker;
import gy.gov.moh.nphrl.labplatform.exports.internal.ChartLayout.Point;
import gy.gov.moh.nphrl.labplatform.exports.internal.ChartLayout.Scale;
import gy.gov.moh.nphrl.labplatform.exports.internal.ChartLayout.Shape;
import gy.gov.moh.nphrl.labplatform.exports.internal.ChartLayout.TextOnly;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Which charts the PDF summary draws and their titles (plan S3.10, U2-1): tests completed per day or per week (31 and
 * 32 days); the trend under the file chart's own title; Microbiology's two charts for all facilities or the facility;
 * no chart 2 without a trend chart. Also what the trend chart plots: whole weeks that are over only, low confidence
 * hollow, no eligible result a gap, the band; turnaround median and P90.
 */
class SummaryChartsTest {

    static final LocalDate TODAY = SummaryPdfWriterTest.TODAY;

    @Test
    void resultsChartsAreTestsCompletedThenTheFilesTrend() {
        for (int days : List.of(31, 32)) {
            LocalDate first = TODAY.minusDays(days - 1L);
            SummaryDocument serology =
                    SummaryPdfWriterTest.results("Serology", SummaryFixtures.serology(first, TODAY, false, "READY"));
            assertThat(serology.charts())
                    .extracting(Chart::title)
                    .containsExactly(
                            days == 31 ? "Tests completed per day" : "Tests completed per week",
                            "Dengue IgM positivity by week");
            SummaryDocument haemChem = SummaryPdfWriterTest.results(
                    "Haematology/Chemistry", SummaryFixtures.haemChem(first, TODAY, false, "READY"));
            assertThat(haemChem.charts())
                    .extracting(Chart::title)
                    .containsExactly(
                            days == 31 ? "Tests completed per day" : "Tests completed per week",
                            "Turnaround time by week (median and 90th percentile)");
            // The period under each title.
            assertThat(haemChem.charts()).extracting(Chart::period).containsOnly(NumberText.dateRange(first, TODAY));
        }
    }

    @Test
    void aFileWithoutATrendChartHasNoChart2() {
        DashboardSummaries.Summary figures = SummaryFixtures.haemChem(TODAY.minusDays(89), TODAY, false, "READY");
        DashboardSummaries.Summary noTrend = new DashboardSummaries.Summary(
                figures.range(), figures.previousRange(), figures.kpis(), figures.volume(), null);
        SummaryDocument document = SummaryPdfWriterTest.results("Haematology/Chemistry", noTrend);
        assertThat(document.charts()).extracting(Chart::title).containsExactly("Tests completed per week");
        assertThat(document.page2().trend()).isNull();
        // Still two pages that fit, with the one chart on the left.
        SummaryPdfWriter.Layout layout = SummaryPdfWriterTest.WRITER.layout(document);
        assertThat(layout.charts()).hasSize(1);
        assertThat(SummaryPdfWriterTest.fitProblems(layout, "no trend")).isEmpty();
    }

    @Test
    void microbiologyChartsAreForAllFacilitiesOrTheFacility() {
        LocalDate first = TODAY.minusDays(89);
        SummaryFixtures.Micro micro = SummaryFixtures.micro(first, TODAY, false);
        SummaryDocument national = CultureSummaryContent.of(
                SummaryFixtures.microHeading(first, TODAY, null, SummaryPdfWriterTest.GENERATED),
                micro.figures(),
                micro.months(),
                micro.antibiogram(),
                SummaryFixtures.referenceCodes());
        assertThat(national.charts())
                .extracting(Chart::title)
                .containsExactly(
                        "Cultures received by month, all facilities",
                        "Priority resistance in the period, all facilities");
        SummaryDocument facility = CultureSummaryContent.of(
                SummaryFixtures.microHeading(
                        first,
                        TODAY,
                        new CultureExportSummary.FacilityName("DEMO-B", "Demo Hospital B (made-up)"),
                        SummaryPdfWriterTest.GENERATED),
                micro.figures(),
                micro.months(),
                micro.antibiogram(),
                SummaryFixtures.referenceCodes());
        assertThat(facility.charts())
                .extracting(Chart::title)
                .containsExactly("Cultures received by month, DEMO-B", "Priority resistance in the period, DEMO-B");
    }

    /**
     * Positivity by week: whole weeks that are over only, low confidence hollow, no eligible result a gap, with its band;
     * the part weeks named in a note.
     */
    @Test
    void thePositivityChartDrawsWholeWeeksOnly() {
        LocalDate first = LocalDate.of(2026, 8, 20);
        LocalDate last = TODAY;
        DashboardSummaries.Range range = SummaryFixtures.range(first, last);
        List<DashboardSummaries.Week> weeks = new java.util.ArrayList<>();
        int index = 0;
        for (LocalDate monday = NumberText.mondayOf(first); !monday.isAfter(last); monday = monday.plusDays(7)) {
            DashboardSummaries.Value value = switch (index % 3) {
                case 0 -> SummaryFixtures.rate(10, 40, 0.25, 0.14, 0.4);
                case 1 -> SummaryFixtures.rate(5, 20, 0.25, 0.11, 0.47);
                default -> SummaryFixtures.rate(0, 0, null, null, null);
            };
            LocalDate from = monday.isBefore(first) ? first : monday;
            LocalDate to = monday.plusDays(6).isAfter(last) ? last : monday.plusDays(6);
            weeks.add(new DashboardSummaries.Week(monday, from, to, value, null));
            index++;
        }
        DashboardSummaries.Trend trend = new DashboardSummaries.Trend(
                DashboardSummaries.TrendKind.POSITIVITY,
                "Dengue IgM positivity by week",
                "Dengue IgM positivity",
                null,
                true,
                SummaryFixtures.rate(200, 800, 0.25, 0.22, 0.28),
                null,
                weeks);
        TrendTable table = TrendTable.of(trend, range, TODAY).orElseThrow();
        Chart chart = SummaryCharts.trend(table, null, first, last);
        assertThat(chart.title()).isEqualTo("Dengue IgM positivity by week");
        Line line = (Line) chart.spec();
        assertThat(line.scale()).isEqualTo(Scale.PERCENT);
        assertThat(line.band()).isTrue();
        assertThat(line.yTitle()).isEqualTo("Positivity (%)");
        List<Point> points = line.series().getFirst().points();
        // 20 Aug (a Thursday) to 22 Nov (today, a Sunday): the first and the last week are not drawn.
        assertThat(points.getFirst().date()).isEqualTo(LocalDate.of(2026, 8, 24));
        assertThat(points.getLast().date()).isEqualTo(LocalDate.of(2026, 11, 9));
        assertThat(points).extracting(Point::marker).contains(Marker.SOLID, Marker.HOLLOW, Marker.GAP);
        for (Point point : points) {
            TrendTable.Row row = table.rows().stream()
                    .filter(candidate -> candidate.monday().equals(point.date()))
                    .findFirst()
                    .orElseThrow();
            assertThat(row.kind()).isEqualTo(TrendTable.WeekKind.WHOLE);
            assertThat(point.marker())
                    .isEqualTo(row.rate() == null ? Marker.GAP : row.lowConfidence() ? Marker.HOLLOW : Marker.SOLID);
            assertThat(point.lower()).isEqualTo(row.lower());
        }
        assertThat(chart.notes())
                .containsExactly(
                        "Hollow marker: read with care, fewer than 30 eligible results that week.",
                        "Gaps show weeks with no eligible results.",
                        "The part week 20 Aug – 23 Aug and this week so far (16 Nov – 22 Nov) are not drawn;"
                                + " page 2 lists them.");
    }

    /** Turnaround by week: the median (circles, palette 1) and the P90 (triangles, palette 2), named as on the dashboard. */
    @Test
    void theTurnaroundChartHasTheMedianAndTheP90() {
        LocalDate first = TODAY.minusDays(89);
        DashboardSummaries.Summary figures = SummaryFixtures.haemChem(first, TODAY, false, "READY");
        TrendTable table =
                TrendTable.of(figures.trend(), figures.range(), TODAY).orElseThrow();
        Chart chart = SummaryCharts.trend(table, SummaryCases.P90_SERIES_NAME, first, TODAY);
        Line line = (Line) chart.spec();
        assertThat(line.scale()).isEqualTo(Scale.HOURS);
        assertThat(line.band()).isFalse();
        assertThat(line.series())
                .extracting(ChartLayout.Series::name)
                .containsExactly("Median", "90th percentile (P90)");
        assertThat(line.series()).extracting(ChartLayout.Series::shape).containsExactly(Shape.CIRCLE, Shape.TRIANGLE);
        assertThat(line.series())
                .extracting(ChartLayout.Series::colour)
                .containsExactly(PdfTokens.CHART_1, PdfTokens.CHART_2);
        assertThat(line.series().getFirst().points()).allMatch(point -> point.value() == 4.2);
    }

    /** With no data or no whole week, the chart is the dashboard's lines instead of a plot. */
    @Test
    void withoutAWholeWeekTheTrendChartIsText() {
        DashboardSummaries.Summary week = SummaryFixtures.serology(TODAY.minusDays(6), TODAY, false, "READY");
        TrendTable table = TrendTable.of(week.trend(), week.range(), TODAY).orElseThrow();
        assertThat(table.state()).isEqualTo(TrendTable.State.TEXT_ONLY);
        Chart chart = SummaryCharts.trend(table, null, TODAY.minusDays(6), TODAY);
        assertThat(chart.spec()).isInstanceOf(TextOnly.class);
        assertThat(((TextOnly) chart.spec()).lines()).containsExactly(table.periodLine(), SummaryTexts.WEEK_NOT_OVER);
        assertThat(chart.notes()).isEmpty();
    }
}
