package gy.gov.moh.nphrl.labplatform.analytics.internal;

import static gy.gov.moh.nphrl.labplatform.analytics.internal.MetricsApiSupport.NewResult.numeric;
import static gy.gov.moh.nphrl.labplatform.analytics.internal.MetricsApiSupport.NewResult.qualitative;
import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

/**
 * Where the stored data starts (plan S2.16, D69): every {@code results.*} answer carries {@code dataFrom}, the first
 * Guyana day of receipt with a stored result of the selected test (every test of the department, retired ones
 * included, when none is selected), read from the rollups; null without a stored result and on every {@code qc.*}
 * metric. It does not depend on the period asked for, and the dashboard KPIs and the hub panels built from these
 * metrics carry the same value. Restricted departments: {@code RestrictedDepartmentMetricsIT}; a seed with a same-day
 * cutoff: {@code SeedCutoffAndCounterIT}.
 */
class MetricsDataFromIT extends MetricsApiSupport {

    private static final List<String> RESULTS_METRICS = List.of(
            "results.volume",
            "results.abnormal_rate",
            "results.tat_median",
            "results.tat_p90",
            "results.positivity_rate");

    /** A day before every metric test window ({@link #FIRST_WINDOW_WEEK}), used by this class only. */
    private static final LocalDate BEFORE_EVERY_WINDOW = LocalDate.of(1999, 3, 1);

    @Test
    void aTestWithDataStartsOnItsFirstStoredDayWhateverThePeriod() throws Exception {
        LocalDate d0 = nextWindow();
        String test = newResultTest(HAEM_CHEM);
        store(
                numeric(HAEM_CHEM, test, at(d0.plusDays(5), 9), at(d0.plusDays(5), 10), "5.0"),
                numeric(HAEM_CHEM, test, at(d0.plusDays(3), 9), at(d0.plusDays(3), 11), "8.0", "HIGH"),
                numeric(HAEM_CHEM, test, at(d0.plusDays(6), 9), null, "5.5"));

        for (String metric : RESULTS_METRICS) {
            for (String period : List.of(period(d0, 7), period(d0.plusDays(4), 3), period(d0.plusDays(14), 7))) {
                JsonNode answer = metricOk(HAEM_CHEM_HEAD, metric, "department=haem-chem&test=" + test + "&" + period);
                assertThat(answer.get("dataFrom").asString())
                        .as("%s %s", metric, period)
                        .isEqualTo(d0.plusDays(3).toString());
            }
        }
        assertThat(metricOk(HAEM_CHEM_HEAD, "results.volume", "department=haem-chem&test=" + test + "&range=7d")
                        .get("dataFrom")
                        .asString())
                .as("a preset period (cached)")
                .isEqualTo(d0.plusDays(3).toString());
    }

    @Test
    void aTestWithNoStoredResultHasNoDataFrom() throws Exception {
        LocalDate d0 = nextWindow();
        String test = newResultTest(HAEM_CHEM);

        for (String metric : RESULTS_METRICS) {
            JsonNode answer =
                    metricOk(HAEM_CHEM_HEAD, metric, "department=haem-chem&test=" + test + "&" + period(d0, 7));
            assertThat(answer.has("dataFrom")).as(metric).isTrue();
            assertThat(answer.get("dataFrom").isNull()).as(metric).isTrue();
        }
    }

    @Test
    void everyTestOfTheDepartmentRetiredOnesIncludedCountsWhenNoneIsSelected() throws Exception {
        // Dengue NS1 is retired (S2.15): its stored results still say where the department's data starts.
        store(qualitative(SEROLOGY, "dengue_ns1", at(BEFORE_EVERY_WINDOW, 9), "NEG", 4));
        LocalDate d0 = nextWindow();

        JsonNode department = metricOk(SEROLOGY_HEAD, "results.volume", "department=serology&" + period(d0, 7));
        JsonNode retired =
                metricOk(SEROLOGY_HEAD, "results.volume", "department=serology&test=dengue_ns1&" + period(d0, 7));

        assertThat(department.get("dataFrom").asString())
                .isEqualTo(firstStoredDay(SEROLOGY, null).toString())
                .isEqualTo(BEFORE_EVERY_WINDOW.toString());
        assertThat(retired.get("dataFrom").asString()).isEqualTo(BEFORE_EVERY_WINDOW.toString());
    }

    @Test
    void aBackDatedResultMovesDataFromEarlierOnceTheRollupIsUpdated() throws Exception {
        LocalDate d0 = nextWindow();
        String test = newResultTest(HAEM_CHEM);
        store(numeric(HAEM_CHEM, test, at(d0.plusDays(5), 9), at(d0.plusDays(5), 10), "5.0"));
        String query = "department=haem-chem&test=" + test + "&range=7d";
        assertThat(metricOk(HAEM_CHEM_HEAD, "results.volume", query)
                        .get("dataFrom")
                        .asString())
                .isEqualTo(d0.plusDays(5).toString());

        // Stored raw: the rollup (and with it the metric cache key) has not changed yet.
        store(false, numeric(HAEM_CHEM, test, at(d0.plusDays(1), 9), at(d0.plusDays(1), 10), "5.1"));
        assertThat(metricOk(HAEM_CHEM_HEAD, "results.volume", query)
                        .get("dataFrom")
                        .asString())
                .as("before the rollup update")
                .isEqualTo(d0.plusDays(5).toString());

        UUID testId = testId(HAEM_CHEM, test);
        AccessContextHolder.runInSystemScope(
                "metrics-test", () -> rollups.recompute(HAEM_CHEM, testId, d0.plusDays(1)));

        assertThat(metricOk(HAEM_CHEM_HEAD, "results.volume", query)
                        .get("dataFrom")
                        .asString())
                .as("after the rollup update")
                .isEqualTo(d0.plusDays(1).toString());
    }

    @Test
    void qcMetricsHaveNoDataFrom() throws Exception {
        LocalDate d0 = nextWindow();
        String test = newNumericTest(HAEM_CHEM);
        String query = "department=haem-chem&test=" + test + "&" + period(d0, 7);

        for (String metric : List.of("qc.status", "qc.violations", "qc.precision")) {
            JsonNode answer = metricOk(HAEM_CHEM_HEAD, metric, query);
            assertThat(answer.has("dataFrom")).as(metric).isTrue();
            assertThat(answer.get("dataFrom").isNull()).as(metric).isTrue();
        }
    }

    @Test
    void theDashboardKpisAndChartsCarryTheDataFromOfTheirMetric() throws Exception {
        LocalDate d0 = nextWindow();
        store(
                qualitative(SEROLOGY, "dengue_igm", at(d0.plusDays(2), 9), "POSITIVE", 4),
                numeric(HAEM_CHEM, "glucose", at(d0.plusDays(2), 9), at(d0.plusDays(2), 10), "5.0"));

        for (String[] department : new String[][] {{"haem-chem", HAEM_CHEM_HEAD}, {"serology", SEROLOGY_HEAD}}) {
            UUID id = department[0].equals("haem-chem") ? HAEM_CHEM : SEROLOGY;
            JsonNode dashboard = dashboardOk(department[1], department[0], period(d0, 7));
            for (String section : List.of("kpis", "charts")) {
                for (JsonNode entry : dashboard.get(section)) {
                    String metric = entry.get("metric").asString();
                    if (metric.startsWith("results.")) {
                        String test = entry.get("test").isNull()
                                ? null
                                : entry.get("test").asString();
                        assertThat(text(entry.at("/result/dataFrom")))
                                .as("%s %s %s %s", department[0], section, metric, test)
                                .isEqualTo(text(firstStoredDay(id, test == null ? null : testId(id, test))));
                    } else if (entry.at("/qc/available").asBoolean()) {
                        assertThat(entry.at("/qc/result/dataFrom").isNull())
                                .as("%s %s", department[0], metric)
                                .isTrue();
                    }
                }
            }
        }
    }

    @Test
    void eachHubPanelCarriesItsDepartmentsDataFrom() throws Exception {
        LocalDate d0 = nextWindow();
        store(
                numeric(HAEM_CHEM, "glucose", at(d0, 9), at(d0, 10), "5.0"),
                qualitative(SEROLOGY, "dengue_igm", at(d0, 9), "NEGATIVE", 4));

        MvcResult result = getAs(DIRECTOR, "/api/v1/hub?" + period(d0, 7));
        assertThat(result.getResponse().getStatus())
                .as(result.getResponse().getContentAsString())
                .isEqualTo(200);
        JsonNode panels = json(result).get("departments");
        assertThat(panels).isNotEmpty();
        int resultsPanels = 0;
        for (JsonNode panel : panels) {
            String code = panel.get("department").asString();
            if (panel.get("kind").asString().equals("AMR")) {
                // S3b.10: the AMR panel carries the AMR KPIs, which have no dataFrom (S2.16 left it off them).
                assertThat(panel.get("volume").isNull()).as(code).isTrue();
                assertThat(panel.get("turnaroundMedian").isNull()).as(code).isTrue();
                assertThat(panel.get("amrKpis").toString()).as(code).doesNotContain("dataFrom");
                continue;
            }
            assertThat(panel.get("kind").asString()).as(code).isEqualTo("RESULTS");
            resultsPanels++;
            UUID department = departmentId(code);
            String expected = text(firstStoredDay(department, null));
            assertThat(expected).as("%s has stored results", code).isNotNull();
            assertThat(text(panel.at("/volume/dataFrom"))).as(code).isEqualTo(expected);
            assertThat(text(panel.at("/turnaroundMedian/dataFrom"))).as(code).isEqualTo(expected);
            if (!panel.get("positivity").isNull()) {
                String test = panel.at("/positivity/result/test").asString();
                assertThat(text(panel.at("/positivity/result/dataFrom")))
                        .as("%s positivity", code)
                        .isEqualTo(text(firstStoredDay(department, testId(department, test))));
            }
        }
        assertThat(resultsPanels).as("Haem/Chem and Serology at least").isGreaterThanOrEqualTo(2);
    }

    // ---- helpers ----

    private static String text(JsonNode node) {
        return node.isNull() || node.isMissingNode() ? null : node.asString();
    }

    private static String text(LocalDate day) {
        return day == null ? null : day.toString();
    }

    /** The first rollup day of the department (and test), read directly. */
    private LocalDate firstStoredDay(UUID department, UUID test) {
        String sql = test == null
                ? "SELECT min(day) FROM daily_result_stats WHERE department_id = :department"
                : "SELECT min(day) FROM daily_result_stats WHERE department_id = :department AND test_definition_id = :test";
        var statement = jdbc.sql(sql).param("department", department);
        if (test != null) {
            statement = statement.param("test", test);
        }
        return statement.query(LocalDate.class).single();
    }

    private UUID departmentId(String code) {
        return jdbc.sql("SELECT id FROM department WHERE code = :code")
                .param("code", code)
                .query(UUID.class)
                .single();
    }
}
