package gy.gov.moh.nphrl.labplatform.analytics.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import gy.gov.moh.nphrl.labplatform.config.DepartmentDashboards;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.ErrorResponseException;

/**
 * The metric catalogue and the parsing of metric parameters (plan S2.5), without Spring: names, groupings and
 * comparisons per metric, presets and custom periods in Guyana calendar days, and every invalid input as a 400 field
 * error with a fixed message.
 */
class MetricQueryTest {

    private static final LocalDate TODAY = LocalDate.parse("2026-11-19");

    @Test
    void theCatalogueNamesExactlyTheConfigVocabulary() {
        Set<String> names =
                Arrays.stream(Metric.values()).map(Metric::metricName).collect(Collectors.toSet());

        Set<String> amrNames =
                Arrays.stream(AmrMetric.values()).map(AmrMetric::metricName).collect(Collectors.toSet());

        // S3b.9a: the results and QC catalogue plus the AMR catalogue, and nothing else.
        assertThat(amrNames).isEqualTo(DepartmentDashboards.AMR_METRICS);
        assertThat(names).doesNotContainAnyElementsOf(amrNames);
        assertThat(java.util.stream.Stream.concat(names.stream(), amrNames.stream())
                        .collect(Collectors.toSet()))
                .isEqualTo(DepartmentDashboards.METRICS);
        assertThat(names).doesNotContain("qc.cv");
        assertThat(Arrays.stream(AmrMetric.values())
                        .filter(AmrMetric::takesSpecimen)
                        .map(AmrMetric::metricName)
                        .collect(Collectors.toSet()))
                .as("the AMR metrics a KPI may limit to a specimen group")
                .isEqualTo(DepartmentDashboards.SPECIMEN_METRICS);
        assertThat(List.copyOf(AmrFigures.SPECIMENS.keySet())).isEqualTo(DepartmentDashboards.SPECIMENS);
        assertThat(Arrays.stream(Grouping.values()).map(Grouping::code).toList())
                .isEqualTo(DepartmentDashboards.GROUP_BY);
    }

    @Test
    void onlyResultsMetricsAreCachedAndComparable() {
        for (Metric metric : Metric.values()) {
            boolean results = metric.metricName().startsWith("results.");
            assertThat(metric.isResults()).as(metric.metricName()).isEqualTo(results);
            assertThat(metric.isQc()).isEqualTo(!results);
            assertThat(metric.comparable()).isEqualTo(results);
        }
        assertThat(MetricCache.CACHED_PREFIX).isEqualTo("results.");
    }

    @Test
    void qcMetricsAreNeverGroupedByRegionAndPrecisionNeverGrouped() {
        assertThat(EnumSet.allOf(Grouping.class).stream().filter(Metric.QC_STATUS::supports))
                .containsExactly(Grouping.DAY, Grouping.WEEK, Grouping.TEST);
        assertThat(EnumSet.allOf(Grouping.class).stream().filter(Metric.QC_VIOLATIONS::supports))
                .containsExactly(Grouping.DAY, Grouping.WEEK, Grouping.TEST);
        assertThat(EnumSet.allOf(Grouping.class).stream().filter(Metric.QC_PRECISION::supports))
                .isEmpty();
        assertThat(EnumSet.allOf(Grouping.class).stream().filter(Metric.VOLUME::supports))
                .containsExactly(Grouping.values());
        assertThat(Metric.TAT_MEDIAN.fraction()).isEqualTo(0.5);
        assertThat(Metric.TAT_P90.fraction()).isEqualTo(0.9);
    }

    @Test
    void withoutAPeriodTheLast30GuyanaDaysEndingToday() {
        MetricQuery query = parse("results.volume", Map.of("department", "serology"));

        assertThat(query.period().preset()).isEqualTo("30d");
        assertThat(query.period().windows().current().firstDay()).isEqualTo(TODAY.minusDays(29));
        assertThat(query.period().windows().current().lastDay()).isEqualTo(TODAY);
        assertThat(query.period().windows().previous().lastDay()).isEqualTo(TODAY.minusDays(30));
        // Guyana is UTC-4 all year: the day starts at 04:00 UTC.
        assertThat(query.period().windows().current().to()).isEqualTo(Instant.parse("2026-11-20T04:00:00Z"));
        assertThat(query.groupBy()).isNull();
        assertThat(query.comparePrevious()).isFalse();
        assertThat(query.test()).isNull();
        assertThat(query.lot()).isNull();
    }

    @Test
    void presetsAndCustomPeriods() {
        for (Map.Entry<String, Integer> preset : ReportingPeriod.PRESETS.entrySet()) {
            MetricQuery query = parse("results.volume", Map.of("department", "serology", "range", preset.getKey()));
            assertThat(query.period().windows().current().days())
                    .isEqualTo(preset.getValue().longValue());
            assertThat(query.period().preset()).isEqualTo(preset.getKey());
        }
        MetricQuery custom =
                parse("results.volume", Map.of("department", "serology", "from", "2026-01-01", "to", "2026-12-31"));
        assertThat(custom.period().preset()).isNull();
        assertThat(custom.period().windows().current().days()).isEqualTo(365);
        assertThat(custom.period().windows().previous().firstDay()).isEqualTo(LocalDate.parse("2025-01-01"));
        MetricQuery longest =
                parse("results.volume", Map.of("department", "serology", "from", "2024-01-01", "to", "2024-12-31"));
        assertThat(longest.period().windows().current().days()).isEqualTo(366);
        MetricQuery oneDay =
                parse("results.volume", Map.of("department", "serology", "from", "2026-11-19", "to", "2026-11-19"));
        assertThat(oneDay.period().windows().current().days()).isEqualTo(1);
    }

    @Test
    void groupingComparisonTestAndLotAreRead() {
        UUID lot = UUID.randomUUID();
        MetricQuery precision =
                parse("qc.precision", Map.of("department", "haem-chem", "test", "glucose", "lot", lot.toString()));
        assertThat(precision.lot()).isEqualTo(lot);
        assertThat(precision.test()).isEqualTo("glucose");

        MetricQuery grouped = parse(
                "results.positivity_rate", Map.of("department", "serology", "groupBy", "week", "compare", "previous"));
        assertThat(grouped.groupBy()).isEqualTo(Grouping.WEEK);
        assertThat(grouped.comparePrevious()).isTrue();
        assertThat(grouped.metric()).isEqualTo(Metric.POSITIVITY_RATE);
    }

    @Test
    void anUnknownMetricIs404() {
        for (String name : List.of("qc.cv", "results", "results.volume ", "RESULTS.VOLUME", "")) {
            assertThatThrownBy(() -> parse(name, Map.of("department", "serology")))
                    .isInstanceOfSatisfying(ErrorResponseException.class, problem -> {
                        assertThat(problem.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
                        assertThat(problem.getBody().getDetail()).isEqualTo(MetricQuery.METRIC_NOT_FOUND);
                    });
        }
    }

    @Test
    void everyInvalidInputIsAFieldError() {
        assertInvalid("results.volume", Map.of(), "department", "is required");
        assertInvalid("results.volume", Map.of("department", "x".repeat(65)), "department", "is too long");
        assertInvalid(
                "results.volume", Map.of("department", "serology", "test", "x".repeat(65)), "test", "is too long");
        assertInvalid(
                "results.volume",
                Map.of("department", "serology", "range", "1y"),
                "range",
                "must be 7d, 30d, 60d, 90d, quarter or year");
        assertInvalid(
                "results.volume",
                Map.of("department", "serology", "range", "7d", "to", "2026-11-01"),
                "range",
                "use either range or from and to, not both");
        assertInvalid(
                "results.volume",
                Map.of("department", "serology", "from", "2026-11-01"),
                "to",
                "is required with from");
        assertInvalid(
                "results.volume",
                Map.of("department", "serology", "from", "11/01/2026", "to", "2026-11-02"),
                "from",
                "must be a date from 2000-01-01 to 2099-12-31, e.g. 2026-11-17");
        assertInvalid(
                "results.volume",
                Map.of("department", "serology", "from", "2026-11-02", "to", "2026-11-01"),
                "to",
                "must not be before from");
        assertInvalid(
                "results.volume",
                Map.of("department", "serology", "from", "2025-01-01", "to", "2026-01-02"),
                "to",
                "the range can be at most 366 days");
        assertInvalid(
                "results.volume",
                Map.of("department", "serology", "from", "2099-12-31", "to", "2100-01-01"),
                "to",
                "must be a date from 2000-01-01 to 2099-12-31, e.g. 2026-11-17");
        assertInvalid(
                "results.volume",
                Map.of("department", "serology", "groupBy", "month"),
                "groupBy",
                "must be day, week, region or test");
        assertInvalid(
                "qc.status",
                Map.of("department", "serology", "groupBy", "region"),
                "groupBy",
                "is not available for this metric");
        assertInvalid(
                "qc.precision",
                Map.of("department", "serology", "groupBy", "day"),
                "groupBy",
                "is not available for this metric");
        assertInvalid(
                "results.volume", Map.of("department", "serology", "compare", "year"), "compare", "must be previous");
        assertInvalid(
                "qc.status",
                Map.of("department", "serology", "compare", "previous"),
                "compare",
                "is available for results metrics only");
        assertInvalid(
                "results.volume",
                Map.of("department", "serology", "lot", UUID.randomUUID().toString()),
                "lot",
                "is available for qc.precision only");
        assertInvalid(
                "qc.precision", Map.of("department", "serology", "lot", "1-2-3-4-5"), "lot", "must be a QC lot id");
        assertInvalid(
                "qc.precision", Map.of("department", "serology", "lot", "x".repeat(36)), "lot", "must be a QC lot id");
    }

    @Test
    void theCacheParametersCoverEveryInputButTheScope() {
        MetricQuery a = parse("results.volume", Map.of("department", "serology", "groupBy", "day"));
        MetricQuery b = parse("results.volume", Map.of("department", "serology", "groupBy", "week"));
        MetricQuery c = parse("results.volume", Map.of("department", "serology", "groupBy", "day", "range", "7d"));
        MetricQuery d =
                parse("results.volume", Map.of("department", "serology", "groupBy", "day", "compare", "previous"));

        assertThat(Set.of(
                        a.cacheParameters("t1"),
                        b.cacheParameters("t1"),
                        c.cacheParameters("t1"),
                        d.cacheParameters("t1"),
                        a.cacheParameters("t1,t2")))
                .hasSize(5);
        assertThat(a.cacheParameters("t1"))
                .isEqualTo(parse("results.volume", Map.of("department", "serology", "groupBy", "day"))
                        .cacheParameters("t1"));
        // The answer names the test and the preset, so they are part of the key even when the rows are the same.
        MetricQuery oneTest = parse("results.volume", Map.of("department", "serology", "test", "dengue_ns1"));
        MetricQuery everyTest = parse("results.volume", Map.of("department", "serology"));
        assertThat(oneTest.cacheParameters("t1")).isNotEqualTo(everyTest.cacheParameters("t1"));
        MetricQuery preset = parse("results.volume", Map.of("department", "serology", "range", "7d"));
        MetricQuery sameDays = parse(
                "results.volume",
                Map.of("department", "serology", "from", TODAY.minusDays(6).toString(), "to", TODAY.toString()));
        assertThat(preset.cacheParameters("t1")).isNotEqualTo(sameDays.cacheParameters("t1"));
    }

    private static void assertInvalid(String metric, Map<String, String> parameters, String field, String message) {
        assertThatThrownBy(() -> parse(metric, parameters))
                .as("%s %s", metric, parameters)
                .isInstanceOfSatisfying(ErrorResponseException.class, problem -> {
                    assertThat(problem.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
                    Object errors = problem.getBody().getProperties().get("errors");
                    assertThat(errors.toString()).contains("field=" + field).contains("message=" + message);
                });
    }

    private static MetricQuery parse(String metric, Map<String, String> parameters) {
        return MetricQuery.parse(
                metric,
                parameters.get("department"),
                parameters.get("test"),
                parameters.get("range"),
                parameters.get("from"),
                parameters.get("to"),
                parameters.get("groupBy"),
                parameters.get("compare"),
                parameters.get("lot"),
                TODAY);
    }
}
