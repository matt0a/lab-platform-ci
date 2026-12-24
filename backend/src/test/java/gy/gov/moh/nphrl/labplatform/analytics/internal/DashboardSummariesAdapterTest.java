package gy.gov.moh.nphrl.labplatform.analytics.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import gy.gov.moh.nphrl.labplatform.analytics.DashboardSummaries;
import gy.gov.moh.nphrl.labplatform.analytics.PeriodComparison;
import gy.gov.moh.nphrl.labplatform.analytics.PeriodComparison.Window;
import gy.gov.moh.nphrl.labplatform.analytics.internal.DashboardResponse.QcSection;
import gy.gov.moh.nphrl.labplatform.analytics.internal.MetricResponse.Point;
import gy.gov.moh.nphrl.labplatform.config.DepartmentDashboards.Chart;
import gy.gov.moh.nphrl.labplatform.config.DepartmentDashboards.Dashboard;
import gy.gov.moh.nphrl.labplatform.config.DepartmentDashboards.Kpi;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Plan S3.10, row U1-26: which chart is the PDF summary's trend (decision 3), on made-up dashboard files. The file's
 * first {@code results.positivity_rate} chart grouped by week, else its first {@code results.tat_median} chart grouped
 * by week, else none; the chosen chart keeps its own title and {@code ci}. Also (U1a review) the P90 weeks paired
 * with the median weeks, failing closed in both directions, and the QC KPI copy: only {@code qc.status} is summarised.
 */
class DashboardSummariesAdapterTest {

    private static final List<Kpi> KPIS = List.of(new Kpi("results.volume", "Tests completed", null, true, false));

    private static final Chart VOLUME_BY_DAY =
            new Chart("line", "results.volume", "Tests completed per day", null, "day", false);
    private static final Chart ABNORMAL_BY_TEST =
            new Chart("bar", "results.abnormal_rate", "Abnormal results by test", null, "test", false);
    private static final Chart QC_BY_TEST =
            new Chart("bar", "qc.violations", "QC rule violations by test", null, "test", false);
    private static final Chart TURNAROUND_BY_WEEK = new Chart(
            "line", "results.tat_median", "Turnaround time by week (median and 90th percentile)", null, "week", false);
    private static final Chart POSITIVITY_BY_WEEK =
            new Chart("line", "results.positivity_rate", "Made-up test positivity by week", "made_up", "week", true);
    private static final Chart POSITIVITY_BY_TEST =
            new Chart("bar", "results.positivity_rate", "Positivity by test", null, "test", true);

    @Test
    void aPositivityChartByWeekIsChosenEvenAfterATurnaroundChartByWeek() {
        Dashboard file = new Dashboard(
                KPIS, List.of(VOLUME_BY_DAY, TURNAROUND_BY_WEEK, POSITIVITY_BY_TEST, POSITIVITY_BY_WEEK, QC_BY_TEST));

        Chart chosen = DashboardSummariesAdapter.trendChart(file);

        assertThat(chosen).isSameAs(POSITIVITY_BY_WEEK);
        assertThat(chosen.title()).isEqualTo("Made-up test positivity by week");
        assertThat(chosen.ci()).isTrue();
        assertThat(chosen.test()).isEqualTo("made_up");
    }

    @Test
    void theFirstPositivityChartByWeekWinsOverALaterOne() {
        Chart second = new Chart("line", "results.positivity_rate", "Second positivity by week", null, "week", false);
        Dashboard file = new Dashboard(KPIS, List.of(POSITIVITY_BY_WEEK, second));

        assertThat(DashboardSummariesAdapter.trendChart(file)).isSameAs(POSITIVITY_BY_WEEK);
    }

    @Test
    void withTurnaroundByWeekOnlyTheMedianChartIsChosen() {
        Chart p90ByWeek = new Chart("line", "results.tat_p90", "P90 by week", null, "week", false);
        Dashboard file = new Dashboard(
                KPIS, List.of(VOLUME_BY_DAY, ABNORMAL_BY_TEST, p90ByWeek, TURNAROUND_BY_WEEK, QC_BY_TEST));

        Chart chosen = DashboardSummariesAdapter.trendChart(file);

        assertThat(chosen).as("the tat_median chart, never a tat_p90 one").isSameAs(TURNAROUND_BY_WEEK);
        assertThat(chosen.title()).isEqualTo("Turnaround time by week (median and 90th percentile)");
        assertThat(chosen.ci()).isFalse();
    }

    @Test
    void aPositivityChartGroupedByTestIsNotChosen() {
        assertThat(DashboardSummariesAdapter.trendChart(new Dashboard(KPIS, List.of(POSITIVITY_BY_TEST))))
                .as("nothing else: no trend")
                .isNull();
        assertThat(DashboardSummariesAdapter.trendChart(
                        new Dashboard(KPIS, List.of(POSITIVITY_BY_TEST, TURNAROUND_BY_WEEK))))
                .as("the turnaround chart by week instead")
                .isSameAs(TURNAROUND_BY_WEEK);
    }

    @Test
    void aFileWithNeitherHasNoTrend() {
        Chart turnaroundByDay = new Chart("line", "results.tat_median", "Turnaround by day", null, "day", false);
        Chart positivityByRegion =
                new Chart("bar", "results.positivity_rate", "Positivity by region", "made_up", "region", true);
        assertThat(DashboardSummariesAdapter.trendChart(new Dashboard(
                        KPIS,
                        List.of(VOLUME_BY_DAY, ABNORMAL_BY_TEST, QC_BY_TEST, turnaroundByDay, positivityByRegion))))
                .isNull();
        assertThat(DashboardSummariesAdapter.trendChart(Dashboard.EMPTY)).isNull();
    }

    // ---- the P90 weeks beside the median weeks: fail closed in both directions ----

    private static final LocalDate MONDAY = LocalDate.of(2026, 8, 24);

    @Test
    void theP90WeeksArePairedWithTheMedianWeeksByMonday() {
        List<Point> median = List.of(week(MONDAY, 3, 90.0), week(MONDAY.plusWeeks(1), 0, null));
        List<Point> p90 = List.of(week(MONDAY.plusWeeks(1), 0, null), week(MONDAY, 3, 300.0));

        List<DashboardSummaries.Week> weeks = DashboardSummariesAdapter.turnaroundWeeks(median, p90);

        assertThat(weeks).extracting(DashboardSummaries.Week::monday).containsExactly(MONDAY, MONDAY.plusWeeks(1));
        assertThat(weeks.get(0).value().duration()).isEqualTo(new DashboardSummaries.Duration(3, 90.0));
        assertThat(weeks.get(0).p90().duration()).isEqualTo(new DashboardSummaries.Duration(3, 300.0));
        assertThat(weeks.get(1).p90().duration()).isEqualTo(new DashboardSummaries.Duration(0, null));
    }

    @Test
    void mismatchedP90WeeksAreRefusedInBothDirections() {
        Point first = week(MONDAY, 3, 90.0);
        Point second = week(MONDAY.plusWeeks(1), 2, 60.0);
        Point other = week(MONDAY.plusWeeks(5), 2, 60.0);

        assertThatThrownBy(() -> DashboardSummariesAdapter.turnaroundWeeks(List.of(first, second), List.of(first)))
                .as("a median week without its P90")
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> DashboardSummariesAdapter.turnaroundWeeks(List.of(first), List.of(first, second)))
                .as("a P90 week without its median")
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(
                        () -> DashboardSummariesAdapter.turnaroundWeeks(List.of(first, second), List.of(first, other)))
                .as("same size, a P90 key not among the median's")
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(
                        () -> DashboardSummariesAdapter.turnaroundWeeks(List.of(first, second), List.of(first, first)))
                .as("same size, a P90 week twice")
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void aWeekAlwaysHasItsMondayAndItsDays() {
        LocalDate sunday = MONDAY.plusDays(6);
        assertThatThrownBy(() -> new DashboardSummaries.Week(null, MONDAY, sunday, null, null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("monday");
        assertThatThrownBy(() -> new DashboardSummaries.Week(MONDAY, null, sunday, null, null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("firstDay");
        assertThatThrownBy(() -> new DashboardSummaries.Week(MONDAY, MONDAY, null, null, null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("lastDay");
        assertThat(new DashboardSummaries.Week(MONDAY, MONDAY.plusDays(2), sunday, null, null).firstDay())
                .isEqualTo(MONDAY.plusDays(2));
    }

    // ---- QC KPIs: only qc.status is summarised ----

    @Test
    void aReadyQcKpiOtherThanQcStatusIsRefused() {
        MetricResponse violations = qcResponse(
                "qc.violations",
                MetricResponse.Value.ofQcViolations(new MetricResponse.QcViolations(4, 1, 1, 0, List.of())));
        DashboardResponse.Kpi kpi = qcKpi("qc.violations", "QC rule violations", QcSection.of(violations));

        assertThatThrownBy(() -> DashboardSummariesAdapter.kpi(kpi))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("A dashboard QC KPI other than qc.status cannot be summarised.");
    }

    @Test
    void qcStatusIsCopiedAndAnUnavailableSectionKeepsItsStateOnly() {
        MetricResponse status =
                qcResponse("qc.status", MetricResponse.Value.ofQcStatus(new MetricResponse.QcStatus(9, 4, 3, 2, 1, 1)));

        DashboardSummaries.Kpi ready =
                DashboardSummariesAdapter.kpi(qcKpi("qc.status", "QC status", QcSection.of(status)));
        assertThat(ready.qcState()).isEqualTo("READY");
        assertThat(ready.value().qcStatus()).isEqualTo(new DashboardSummaries.QcStatus(9, 4, 3, 2, 1));

        DashboardSummaries.Kpi preparing = DashboardSummariesAdapter.kpi(
                qcKpi("qc.violations", "QC rule violations", QcSection.unavailable("PREPARING")));
        assertThat(preparing.qcState()).isEqualTo("PREPARING");
        assertThat(preparing.value()).isNull();
    }

    private static Point week(LocalDate monday, long n, Double minutes) {
        return new Point(
                monday.toString(),
                null,
                monday,
                monday.plusDays(6),
                MetricResponse.Value.ofDuration(new MetricResponse.Duration(n, minutes, 0, 0)));
    }

    private static DashboardResponse.Kpi qcKpi(String metric, String label, QcSection section) {
        return new DashboardResponse.Kpi(metric, label, null, false, false, null, null, section, null);
    }

    private static MetricResponse qcResponse(String metric, MetricResponse.Value value) {
        Window window = PeriodComparison.between(MONDAY, MONDAY.plusDays(6)).current();
        MetricResponse.Range range = new MetricResponse.Range(
                window.firstDay(), window.lastDay(), window.days(), window.from(), window.to(), null);
        return new MetricResponse(metric, "made-up", null, range, null, null, null, value, null, null, List.of());
    }
}
