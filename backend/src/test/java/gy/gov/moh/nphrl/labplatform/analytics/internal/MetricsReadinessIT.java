package gy.gov.moh.nphrl.labplatform.analytics.internal;

import static gy.gov.moh.nphrl.labplatform.analytics.internal.MetricsApiSupport.NewResult.qualitative;
import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.SqlFixtures;
import gy.gov.moh.nphrl.labplatform.analytics.StatisticsPreparingException;
import gy.gov.moh.nphrl.labplatform.qc.QcPreparationState;
import gy.gov.moh.nphrl.labplatform.qc.QcPreparingException;
import gy.gov.moh.nphrl.labplatform.qc.QcReadiness;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

/**
 * The QC readiness contract (plan S2.5) and the rollup readiness of S2.4a, through the real endpoints: while QC results
 * are being prepared (PREPARING, FAILED, DISABLED) every standalone {@code qc.*} metric answers 503 with
 * {@code Retry-After}, while the dashboard answers 200 with typed unavailable QC sections that hold no values and
 * unaffected results figures; after recovery to READY the same requests return the evaluated values. A run whose
 * readings are not evaluated yet is never reported as accepted, even while the state says READY. While the rollups are
 * being built, {@code results.*} metrics and the dashboard answer 503 "Statistics are being prepared".
 */
class MetricsReadinessIT extends MetricsApiSupport {

    private static final List<String> QC_METRICS = List.of("qc.status", "qc.violations", "qc.precision");

    @ParameterizedTest(name = "{0}")
    @EnumSource(
            value = QcPreparationState.class,
            names = {"PREPARING", "FAILED", "DISABLED"})
    void whileQcResultsAreNotReadyQcMetricsAre503AndTheDashboardShowsUnavailableSections(QcPreparationState state)
            throws Exception {
        LocalDate d0 = nextWindow();
        String period = period(d0, 14);
        store(qualitative(SEROLOGY, "dengue_igm", at(d0, 9), "POSITIVE", 4));
        String test = qcRunsInWindow(d0);

        qcReadiness.force(state);
        for (String metric : QC_METRICS) {
            for (String department : List.of("haem-chem", "serology")) {
                MvcResult preparing = metric(DIRECTOR, metric, "department=" + department + "&" + period);
                assertQcPreparing(preparing, metric + " " + department);
            }
        }
        assertQcPreparing(
                metric(HAEM_CHEM_HEAD, "qc.status", "department=haem-chem&groupBy=test&" + period), "grouped");
        for (String department : List.of("haem-chem", "serology")) {
            JsonNode dashboard = dashboardOk(DIRECTOR, department, period);
            assertQcSectionsUnavailable(dashboard, state);
        }
        JsonNode serology = dashboardOk(SEROLOGY_HEAD, "serology", period);
        assertThat(entry(serology.get("kpis"), "results.volume", "dengue_igm")
                        .at("/result/value/count")
                        .asLong())
                .as("results figures are unaffected")
                .isEqualTo(1);
        assertThat(metricOk(SEROLOGY_HEAD, "results.volume", "department=serology&" + period)
                        .at("/value/count")
                        .asLong())
                .isEqualTo(1);

        qcReadiness.release();
        JsonNode recovered = metricOk(HAEM_CHEM_HEAD, "qc.status", "department=haem-chem&test=" + test + "&" + period);
        assertThat(recovered.at("/value/qcStatus/runs").asLong()).isEqualTo(2);
        assertThat(recovered.at("/value/qcStatus/rejected").asLong()).isEqualTo(1);
        for (String metric : QC_METRICS) {
            assertThat(metric(DIRECTOR, metric, "department=haem-chem&" + period)
                            .getResponse()
                            .getStatus())
                    .as(metric + " after recovery")
                    .isEqualTo(200);
        }
        JsonNode dashboard = dashboardOk(HAEM_CHEM_HEAD, "haem-chem", period);
        JsonNode status = entry(dashboard.get("kpis"), "qc.status", null).get("qc");
        assertThat(status.get("available").asBoolean()).isTrue();
        assertThat(status.get("state").asString()).isEqualTo("READY");
        assertThat(status.at("/result/value/qcStatus/rejected").asLong()).isEqualTo(1);
    }

    /**
     * Raw readings written without the evaluation (as a seed does before the backfill) while the state still says
     * READY: the figures are refused as "being prepared", never counted as accepted runs; after the evaluation they
     * appear with their real status.
     */
    @Test
    void aRunWithAnUnevaluatedReadingIsNeverReportedAsAccepted() throws Exception {
        LocalDate d0 = nextWindow();
        String period = period(d0, 14);
        String test = newNumericTest(HAEM_CHEM);
        UUID lot = numericLot(HAEM_CHEM, test, 1, "RAW-L1", "5.0", "0.15", at(d0.minusDays(30), 0));
        SqlFixtures fixtures = new SqlFixtures(jdbc);
        UUID run = fixtures.qcRun(HAEM_CHEM, testId(HAEM_CHEM, test), at(d0, 8));
        fixtures.numericQcMeasurement(
                HAEM_CHEM, testId(HAEM_CHEM, test), run, lot, 5.9, at(d0, 8), userId(HAEM_CHEM_ENTRY));
        assertThat(qcReadiness.state()).isEqualTo(QcPreparationState.READY);

        assertQcPreparing(metric(HAEM_CHEM_HEAD, "qc.status", "department=haem-chem&" + period), "status");
        assertQcPreparing(
                metric(HAEM_CHEM_HEAD, "qc.status", "department=haem-chem&test=" + test + "&groupBy=day&" + period),
                "status by day");
        assertQcPreparing(metric(HAEM_CHEM_HEAD, "qc.violations", "department=haem-chem&" + period), "violations");
        JsonNode dashboard = dashboardOk(HAEM_CHEM_HEAD, "haem-chem", period);
        JsonNode status = entry(dashboard.get("kpis"), "qc.status", null).get("qc");
        assertThat(status.get("available").asBoolean()).isFalse();
        assertThat(status.get("state").asString()).isEqualTo("PREPARING");
        assertThat(status.get("result").isNull()).isTrue();

        reevaluate(HAEM_CHEM_HEAD, HAEM_CHEM, test);

        JsonNode evaluated = metricOk(HAEM_CHEM_HEAD, "qc.status", "department=haem-chem&test=" + test + "&" + period);
        assertThat(evaluated.at("/value/qcStatus/runs").asLong()).isEqualTo(1);
        assertThat(evaluated.at("/value/qcStatus/accepted").asLong()).isZero();
        assertThat(evaluated.at("/value/qcStatus/rejected").asLong())
                .as("z = +6: 1-3s")
                .isEqualTo(1);
    }

    @Test
    void whileTheRollupsAreBuiltResultsMetricsAndTheDashboardAre503() throws Exception {
        LocalDate d0 = nextWindow();
        String period = period(d0, 7);

        rollupReadiness.forceBuilding(true);
        for (String metric : List.of(
                "results.volume",
                "results.positivity_rate",
                "results.abnormal_rate",
                "results.tat_median",
                "results.tat_p90")) {
            MvcResult building = metric(SEROLOGY_HEAD, metric, "department=serology&" + period);
            assertThat(building.getResponse().getStatus()).as(metric).isEqualTo(503);
            assertThat(building.getResponse().getHeader(HttpHeaders.RETRY_AFTER))
                    .isEqualTo("10");
            assertThat(json(building).get("title").asString()).isEqualTo(StatisticsPreparingException.TITLE);
        }
        MvcResult dashboard = dashboard(SEROLOGY_HEAD, "serology", period);
        assertThat(dashboard.getResponse().getStatus()).isEqualTo(503);
        assertThat(dashboard.getResponse().getHeader(HttpHeaders.RETRY_AFTER)).isEqualTo("10");
        assertThat(metric(SEROLOGY_HEAD, "qc.status", "department=serology&" + period)
                        .getResponse()
                        .getStatus())
                .as("QC metrics do not read the rollups")
                .isEqualTo(200);

        rollupReadiness.forceBuilding(false);
        assertThat(metric(SEROLOGY_HEAD, "results.volume", "department=serology&" + period)
                        .getResponse()
                        .getStatus())
                .isEqualTo(200);
        assertThat(dashboard(SEROLOGY_HEAD, "serology", period).getResponse().getStatus())
                .isEqualTo(200);
    }

    @Test
    void readinessIsCheckedAfterAccessSoA503NeverConfirmsAForeignDepartment() throws Exception {
        qcReadiness.force(QcPreparationState.PREPARING);
        rollupReadiness.forceBuilding(true);

        assertThat(metric(SEROLOGY_ENTRY, "qc.status", "department=haem-chem")
                        .getResponse()
                        .getStatus())
                .isEqualTo(404);
        assertThat(metric(SEROLOGY_ENTRY, "results.volume", "department=haem-chem")
                        .getResponse()
                        .getStatus())
                .isEqualTo(404);
        assertThat(dashboard(SEROLOGY_ENTRY, "haem-chem", "").getResponse().getStatus())
                .isEqualTo(404);
    }

    /** Two runs of a fresh Haem/Chem test on day 0 (accepted) and day 1 (rejected: z = +4.0). */
    private String qcRunsInWindow(LocalDate d0) {
        String test = newNumericTest(HAEM_CHEM);
        UUID level1 = numericLot(HAEM_CHEM, test, 1, "RDY-L1", "5.0", "0.15", at(d0.minusDays(30), 0));
        run(HAEM_CHEM_ENTRY, HAEM_CHEM, test, at(d0, 8), reading(level1, "5.0", at(d0, 8)));
        run(HAEM_CHEM_ENTRY, HAEM_CHEM, test, at(d0.plusDays(1), 8), reading(level1, "5.6", at(d0.plusDays(1), 8)));
        return test;
    }

    private void assertQcPreparing(MvcResult result, String what) throws Exception {
        assertThat(result.getResponse().getStatus()).as(what).isEqualTo(503);
        assertThat(result.getResponse().getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        assertThat(result.getResponse().getHeader(HttpHeaders.RETRY_AFTER))
                .isEqualTo(Long.toString(QcReadiness.RETRY_AFTER.toSeconds()));
        JsonNode problem = json(result);
        assertThat(problem.get("title").asString()).isEqualTo(QcPreparingException.TITLE);
        assertThat(problem.get("instance").asString()).isEqualTo("/");
        assertThat(result.getResponse().getContentAsString())
                .as("no QC values in the answer")
                .doesNotContain("qcStatus")
                .doesNotContain("runs");
    }

    private static void assertQcSectionsUnavailable(JsonNode dashboard, QcPreparationState state) {
        int qcEntries = 0;
        int resultsEntries = 0;
        for (String list : List.of("kpis", "charts")) {
            for (JsonNode entry : dashboard.get(list)) {
                if (entry.get("metric").asString().startsWith("qc.")) {
                    qcEntries++;
                    JsonNode qc = entry.get("qc");
                    assertThat(qc.get("available").asBoolean()).isFalse();
                    assertThat(qc.get("state").asString()).isEqualTo(state.name());
                    assertThat(qc.get("result").isNull())
                            .as("no counts, statuses or values")
                            .isTrue();
                    assertThat(entry.get("result").isNull()).isTrue();
                    assertThat(entry.toString()).doesNotContain("qcStatus").doesNotContain("ACCEPTED");
                } else {
                    resultsEntries++;
                    assertThat(entry.get("qc").isNull()).isTrue();
                    assertThat(entry.get("result").isObject()).isTrue();
                }
            }
        }
        assertThat(qcEntries).isPositive();
        assertThat(resultsEntries).isPositive();
    }
}
