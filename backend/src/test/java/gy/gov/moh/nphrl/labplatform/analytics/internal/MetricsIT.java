package gy.gov.moh.nphrl.labplatform.analytics.internal;

import static gy.gov.moh.nphrl.labplatform.analytics.internal.MetricsApiSupport.NewResult.numeric;
import static gy.gov.moh.nphrl.labplatform.analytics.internal.MetricsApiSupport.NewResult.qualitative;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import gy.gov.moh.nphrl.labplatform.analytics.Percentiles;
import gy.gov.moh.nphrl.labplatform.analytics.WilsonInterval;
import gy.gov.moh.nphrl.labplatform.qc.internal.QcWriteResult;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

/**
 * The named metrics and the department dashboard (plan S2.5) on hand-built fixtures through the real API: every value
 * equals the hand-computed one, every grouping and comparison, and the errors (unknown metric 404, invalid parameters
 * 400 with field errors, foreign or unknown department and test 404, missing permission 403).
 */
class MetricsIT extends MetricsApiSupport {

    private static final double EXACT = 1e-9;

    // ---- results.* from the rollups ----

    @Test
    void volumeAndPositivityEqualTheHandComputedValuesWithTheirComparison() throws Exception {
        LocalDate d0 = nextWindow();
        storeSerologyFixture(d0);
        String period = period(d0, 14);

        JsonNode volume = metricOk(
                SEROLOGY_HEAD, "results.volume", "department=serology&test=dengue_ns1&compare=previous&" + period);
        assertThat(volume.get("metric").asString()).isEqualTo("results.volume");
        assertThat(volume.get("department").asString()).isEqualTo("serology");
        assertThat(volume.get("test").asString()).isEqualTo("dengue_ns1");
        assertThat(volume.at("/value/count").asLong()).isEqualTo(6);
        assertThat(volume.at("/previous/count").asLong()).isEqualTo(2);
        assertThat(volume.at("/change/kind").asString()).isEqualTo("VALUE");
        assertThat(volume.at("/change/absoluteChange").asDouble()).isEqualTo(4.0);
        assertThat(volume.at("/change/percentChange").asDouble()).isEqualTo(200.0);
        assertThat(volume.at("/change/percentagePointChange").isNull()).isTrue();
        assertThat(volume.at("/range/firstDay").asString()).isEqualTo(d0.toString());
        assertThat(volume.at("/range/lastDay").asString())
                .isEqualTo(d0.plusDays(13).toString());
        assertThat(volume.at("/range/days").asLong()).isEqualTo(14);
        assertThat(volume.at("/range/from").asString()).isEqualTo(at(d0, 0).toString());
        assertThat(volume.at("/range/to").asString())
                .isEqualTo(at(d0.plusDays(14), 0).toString());
        assertThat(volume.at("/range/preset").isNull()).isTrue();
        assertThat(volume.at("/previousRange/firstDay").asString())
                .isEqualTo(d0.minusDays(14).toString());
        assertThat(volume.at("/previousRange/lastDay").asString())
                .isEqualTo(d0.minusDays(1).toString());
        assertThat(volume.get("series")).isEmpty();
        assertThat(volume.get("groupBy").isNull()).isTrue();

        // 3 positive out of 5 that count (the EQV is left out), against 0 of 2 before.
        JsonNode positivity = metricOk(
                SEROLOGY_HEAD,
                "results.positivity_rate",
                "department=serology&test=dengue_ns1&compare=previous&" + period);
        WilsonInterval expected = WilsonInterval.of(3, 5);
        JsonNode rate = positivity.at("/value/rate");
        assertThat(rate.get("numerator").asLong()).isEqualTo(3);
        assertThat(rate.get("denominator").asLong()).isEqualTo(5);
        assertThat(rate.get("rate").asDouble()).isCloseTo(0.6, within(EXACT));
        assertThat(rate.get("lower").asDouble()).isEqualTo(expected.lower());
        assertThat(rate.get("upper").asDouble()).isEqualTo(expected.upper());
        assertThat(rate.get("lowConfidence").asBoolean()).isTrue();
        assertThat(positivity.at("/previous/rate/rate").asDouble()).isEqualTo(0.0);
        assertThat(positivity.at("/change/kind").asString()).isEqualTo("RATE");
        assertThat(positivity.at("/change/percentagePointChange").asDouble()).isCloseTo(60.0, within(EXACT));
        assertThat(positivity.at("/change/percentChange").isNull())
                .as("no percent of a percent")
                .isTrue();

        JsonNode departmentVolume = metricOk(SEROLOGY_HEAD, "results.volume", "department=serology&" + period);
        assertThat(departmentVolume.get("test").isNull()).isTrue();
        assertThat(departmentVolume.at("/value/count").asLong()).isEqualTo(8);
        assertThat(departmentVolume.get("previous").isNull()).isTrue();
        assertThat(departmentVolume.get("change").isNull()).isTrue();
    }

    @Test
    void positivityByTestSuppressesATestWithoutResults() throws Exception {
        LocalDate d0 = nextWindow();
        storeSerologyFixture(d0);

        JsonNode byTest = metricOk(
                SEROLOGY_ENTRY, "results.positivity_rate", "department=serology&groupBy=test&" + period(d0, 14));

        assertThat(byTest.get("groupBy").asString()).isEqualTo("test");
        assertThat(byTest.at("/value/rate/numerator").asLong()).isEqualTo(4);
        assertThat(byTest.at("/value/rate/denominator").asLong()).isEqualTo(7);
        // S2.15: the fixture's tests are retired; they keep their points and labels because they have results here,
        // and the tests offered now are points too (suppressed: no results).
        assertThat(keys(byTest))
                .containsExactly("dengue_igm", "dengue_ns1", "hiv_elisa", "hiv_rapid", "hiv_screen", "syphilis_rpr");
        for (String offered : List.of("dengue_igm", "hiv_elisa", "hiv_rapid")) {
            assertThat(point(byTest, offered).at("/value/rate/denominator").asLong())
                    .as(offered)
                    .isZero();
            assertThat(point(byTest, offered).at("/value/rate/rate").isNull())
                    .as(offered)
                    .isTrue();
        }
        JsonNode dengue = point(byTest, "dengue_ns1");
        assertThat(dengue.get("label").asString()).isEqualTo("Dengue NS1 antigen");
        assertThat(dengue.at("/value/rate/rate").asDouble()).isCloseTo(0.6, within(EXACT));
        assertThat(point(byTest, "hiv_screen").at("/value/rate/rate").asDouble())
                .isEqualTo(0.5);
        JsonNode syphilis = point(byTest, "syphilis_rpr").at("/value/rate");
        assertThat(syphilis.get("denominator").asLong()).isZero();
        assertThat(syphilis.get("rate").isNull()).as("no tests: suppressed").isTrue();
        assertThat(syphilis.get("lower").isNull()).isTrue();
        assertThat(syphilis.get("upper").isNull()).isTrue();
        assertThat(syphilis.get("lowConfidence").asBoolean()).isFalse();
    }

    @Test
    void volumeByDayWeekAndRegionFillsEveryPoint() throws Exception {
        LocalDate d0 = nextWindow();
        storeSerologyFixture(d0);
        String query = "department=serology&test=dengue_ns1&" + period(d0, 14);

        JsonNode byDay = metricOk(SEROLOGY_HEAD, "results.volume", query + "&groupBy=day");
        assertThat(byDay.get("series")).hasSize(14);
        List<Long> counts = new ArrayList<>();
        byDay.get("series").forEach(point -> counts.add(point.at("/value/count").asLong()));
        assertThat(counts).containsExactly(3L, 2L, 0L, 0L, 0L, 0L, 0L, 0L, 1L, 0L, 0L, 0L, 0L, 0L);
        JsonNode first = byDay.get("series").get(0);
        assertThat(first.get("key").asString()).isEqualTo(d0.toString());
        assertThat(first.get("firstDay").asString()).isEqualTo(d0.toString());
        assertThat(first.get("lastDay").asString()).isEqualTo(d0.toString());
        assertThat(first.get("label").isNull()).isTrue();

        JsonNode byWeek = metricOk(SEROLOGY_HEAD, "results.volume", query + "&groupBy=week");
        assertThat(keys(byWeek)).containsExactly(d0.toString(), d0.plusDays(7).toString());
        assertThat(point(byWeek, d0.toString()).at("/value/count").asLong()).isEqualTo(5);
        assertThat(point(byWeek, d0.plusDays(7).toString()).at("/value/count").asLong())
                .isEqualTo(1);
        assertThat(point(byWeek, d0.plusDays(7).toString()).get("lastDay").asString())
                .isEqualTo(d0.plusDays(13).toString());

        JsonNode byRegion = metricOk(SEROLOGY_HEAD, "results.volume", query + "&groupBy=region");
        assertThat(keys(byRegion)).containsExactly("1", "2", "3", "4", "5", "6", "7", "8", "9", "10");
        assertThat(point(byRegion, "4").at("/value/count").asLong()).isEqualTo(4);
        assertThat(point(byRegion, "4").get("label").asString()).isEqualTo("Region 4");
        assertThat(point(byRegion, "2").at("/value/count").asLong()).isEqualTo(2);
        assertThat(point(byRegion, "6").at("/value/count").asLong())
                .as("the HIV results are not Dengue NS1")
                .isZero();
    }

    @Test
    void weeksAreClippedToTheRequestedPeriod() throws Exception {
        LocalDate d0 = nextWindow();
        storeSerologyFixture(d0);

        JsonNode byWeek = metricOk(
                SEROLOGY_HEAD,
                "results.volume",
                "department=serology&test=dengue_ns1&groupBy=week&from=" + d0.plusDays(2) + "&to=" + d0.plusDays(9));

        assertThat(keys(byWeek)).containsExactly(d0.toString(), d0.plusDays(7).toString());
        JsonNode first = point(byWeek, d0.toString());
        assertThat(first.get("firstDay").asString()).isEqualTo(d0.plusDays(2).toString());
        assertThat(first.get("lastDay").asString()).isEqualTo(d0.plusDays(6).toString());
        assertThat(first.at("/value/count").asLong()).isZero();
        JsonNode second = point(byWeek, d0.plusDays(7).toString());
        assertThat(second.get("firstDay").asString()).isEqualTo(d0.plusDays(7).toString());
        assertThat(second.get("lastDay").asString()).isEqualTo(d0.plusDays(9).toString());
        assertThat(second.at("/value/count").asLong()).isEqualTo(1);
    }

    @Test
    void abnormalRateAndTurnaroundTimesEqualTheHandComputedValues() throws Exception {
        LocalDate d0 = nextWindow();
        storeGlucoseFixture(d0);
        String query = "department=haem-chem&test=glucose&" + period(d0, 14);

        // 2 flagged out of 5 (the unreleased result counts in the volume), against 0 of 1 before.
        JsonNode abnormal = metricOk(HAEM_CHEM_HEAD, "results.abnormal_rate", query + "&compare=previous");
        assertThat(abnormal.at("/value/rate/numerator").asLong()).isEqualTo(2);
        assertThat(abnormal.at("/value/rate/denominator").asLong()).isEqualTo(5);
        assertThat(abnormal.at("/value/rate/rate").asDouble()).isCloseTo(0.4, within(EXACT));
        assertThat(abnormal.at("/change/percentagePointChange").asDouble()).isCloseTo(40.0, within(EXACT));

        // Durations 60, 120, 240 and 600 minutes; the unreleased result is left out and counted.
        JsonNode median = metricOk(HAEM_CHEM_HEAD, "results.tat_median", query + "&compare=previous");
        assertThat(median.at("/value/duration/n").asLong()).isEqualTo(4);
        assertThat(median.at("/value/duration/minutes").asDouble()).isEqualTo(180.0);
        assertThat(median.at("/value/duration/unreleased").asLong()).isEqualTo(1);
        assertThat(median.at("/value/duration/negative").asLong()).isZero();
        assertThat(median.at("/value/duration/minutes").asDouble())
                .as("SQL percentile_cont equals the Java statistics library")
                .isEqualTo(Percentiles.cont(new double[] {60, 120, 240, 600}, 0.5));
        assertThat(median.at("/previous/duration/minutes").asDouble()).isEqualTo(30.0);
        assertThat(median.at("/change/absoluteChange").asDouble()).isEqualTo(150.0);
        assertThat(median.at("/change/percentChange").asDouble()).isEqualTo(500.0);

        JsonNode p90 = metricOk(HAEM_CHEM_HEAD, "results.tat_p90", query);
        // h = (4 - 1) * 0.9 = 2.7: 240 + 0.7 * (600 - 240) = 492.
        assertThat(p90.at("/value/duration/minutes").asDouble()).isCloseTo(492.0, within(EXACT));
        assertThat(p90.at("/value/duration/minutes").asDouble())
                .isCloseTo(Percentiles.cont(new double[] {60, 120, 240, 600}, 0.9), within(EXACT));

        JsonNode byDay = metricOk(HAEM_CHEM_HEAD, "results.tat_median", query + "&groupBy=day");
        assertThat(point(byDay, d0.toString()).at("/value/duration/minutes").asDouble())
                .isEqualTo(90.0);
        JsonNode second = point(byDay, d0.plusDays(1).toString()).at("/value/duration");
        assertThat(second.get("minutes").asDouble()).isEqualTo(420.0);
        assertThat(second.get("unreleased").asLong()).isEqualTo(1);
        JsonNode empty = point(byDay, d0.plusDays(2).toString()).at("/value/duration");
        assertThat(empty.get("n").asLong()).isZero();
        assertThat(empty.get("minutes").isNull())
                .as("n = 0 gives null, never 0")
                .isTrue();

        JsonNode byRegion = metricOk(HAEM_CHEM_HEAD, "results.tat_median", query + "&groupBy=region");
        assertThat(point(byRegion, "4").at("/value/duration/minutes").asDouble())
                .isEqualTo(180.0);
        assertThat(point(byRegion, "5").at("/value/duration/minutes").isNull()).isTrue();

        JsonNode byTest =
                metricOk(HAEM_CHEM_HEAD, "results.tat_median", "department=haem-chem&groupBy=test&" + period(d0, 14));
        assertThat(point(byTest, "glucose").at("/value/duration/minutes").asDouble())
                .isEqualTo(180.0);
        assertThat(point(byTest, "wbc").at("/value/duration/n").asLong()).isZero();
        assertThat(keys(byTest)).contains("creatinine", "glucose", "haemoglobin", "wbc");
    }

    // ---- qc.* ----

    @Test
    void qcStatusAndViolationsEqualTheEvaluatedRuns() throws Exception {
        LocalDate d0 = nextWindow();
        QcFixture fixture = qcFixture(d0);
        String query = "department=haem-chem&test=" + fixture.test() + "&" + period(d0, 14);

        JsonNode status = metricOk(HAEM_CHEM_HEAD, "qc.status", query).at("/value/qcStatus");
        assertThat(status.get("runs").asLong()).isEqualTo(4);
        assertThat(status.get("accepted").asLong()).isEqualTo(2);
        assertThat(status.get("warning").asLong()).isEqualTo(1);
        assertThat(status.get("rejected").asLong()).isEqualTo(1);
        assertThat(status.get("reviewOpen").asLong()).isEqualTo(1);
        assertThat(status.get("reviewClosed").asLong()).isZero();

        JsonNode byWeek = metricOk(HAEM_CHEM_HEAD, "qc.status", query + "&groupBy=week");
        assertThat(point(byWeek, d0.toString()).at("/value/qcStatus/runs").asLong())
                .isEqualTo(3);
        assertThat(point(byWeek, d0.plusDays(7).toString())
                        .at("/value/qcStatus/accepted")
                        .asLong())
                .isEqualTo(1);
        JsonNode byDay = metricOk(HAEM_CHEM_HEAD, "qc.status", query + "&groupBy=day");
        assertThat(byDay.get("series")).hasSize(14);
        assertThat(point(byDay, d0.plusDays(2).toString())
                        .at("/value/qcStatus/rejected")
                        .asLong())
                .isEqualTo(1);
        JsonNode byTest = metricOk(HAEM_CHEM_HEAD, "qc.status", "department=haem-chem&groupBy=test&" + period(d0, 14));
        assertThat(point(byTest, fixture.test()).at("/value/qcStatus/runs").asLong())
                .isEqualTo(4);
        assertThat(point(byTest, "glucose").at("/value/qcStatus/runs").asLong()).isZero();

        // R2 L1 z = +2.2 (1-2s); R3 L1 z = +4.0 (1-2s, 1-3s, and 2-2s with R2 L1).
        JsonNode violations = metricOk(HAEM_CHEM_HEAD, "qc.violations", query).at("/value/qcViolations");
        assertThat(violations.get("readings").asLong()).isEqualTo(8);
        assertThat(violations.get("flagged").asLong()).isEqualTo(2);
        assertThat(violations.get("warnings").asLong()).isEqualTo(2);
        assertThat(violations.get("rejections").asLong()).isEqualTo(2);
        Map<String, Long> byRule = new java.util.LinkedHashMap<>();
        violations
                .get("byRule")
                .forEach(rule -> byRule.put(
                        rule.get("rule").asString(), rule.get("count").asLong()));
        assertThat(byRule)
                .containsExactly(
                        Map.entry("1-2s", 2L),
                        Map.entry("1-3s", 1L),
                        Map.entry("2-2s", 1L),
                        Map.entry("R-4s", 0L),
                        Map.entry("4-1s", 0L),
                        Map.entry("10x", 0L),
                        Map.entry("KIT_CONTROL_MISMATCH", 0L),
                        Map.entry("KIT_LIMIT", 0L));
        JsonNode violationsByDay = metricOk(HAEM_CHEM_HEAD, "qc.violations", query + "&groupBy=day");
        assertThat(point(violationsByDay, d0.plusDays(2).toString())
                        .at("/value/qcViolations/rejections")
                        .asLong())
                .isEqualTo(2);
        assertThat(point(violationsByDay, d0.plusDays(1).toString())
                        .at("/value/qcViolations/warnings")
                        .asLong())
                .isEqualTo(1);
    }

    /**
     * S3.13 U4a5, row 21 (D107): limit runs count in qc.status and qc.violations like any run (KIT_LIMIT by rule), and
     * qc.precision gives a limit lot the existing refusal (404, as a lot it does not chart) and no series.
     */
    @Test
    void limitRunsCountInQcStatusAndViolationsAndQcPrecisionRefusesALimitLot() throws Exception {
        LocalDate d0 = nextWindow();
        // The configured HIV Ag/Ab ELISA, with lots of its own in this test's window only: a new Serology test would
        // join the other tests' lists of Serology tests in this shared database.
        String test = "hiv_elisa";
        UUID testId = testId(SEROLOGY, test);
        UUID ncMean = limitLot(testId, 1, "Negative control mean", "BELOW", "0.150", d0);
        UUID agPc = limitLot(testId, 4, "Antigen positive control", "ABOVE", "0.900", d0);
        // Day 0 valid; day 1 the antigen positive control on its limit; day 2 both controls outside.
        String[][] values = {{"0.065", "1.700"}, {"0.070", "0.900"}, {"0.163", "0.840"}};
        for (int day = 0; day < values.length; day++) {
            Instant runAt = at(d0.plusDays(day), 9);
            run(
                    SEROLOGY_ENTRY,
                    SEROLOGY,
                    test,
                    runAt,
                    reading(ncMean, values[day][0], runAt),
                    reading(agPc, values[day][1], runAt));
        }
        String query = "department=serology&test=" + test + "&" + period(d0, 14);

        JsonNode status = metricOk(SEROLOGY_HEAD, "qc.status", query).at("/value/qcStatus");
        assertThat(status.get("runs").asLong()).isEqualTo(3);
        assertThat(status.get("accepted").asLong()).isEqualTo(1);
        assertThat(status.get("warning").asLong())
                .as("a limit control has no warning")
                .isZero();
        assertThat(status.get("rejected").asLong()).isEqualTo(2);
        assertThat(status.get("reviewOpen").asLong()).isEqualTo(2);
        JsonNode violations = metricOk(SEROLOGY_HEAD, "qc.violations", query).at("/value/qcViolations");
        assertThat(violations.get("readings").asLong()).isEqualTo(6);
        assertThat(violations.get("flagged").asLong()).isEqualTo(3);
        assertThat(violations.get("warnings").asLong()).isZero();
        assertThat(violations.get("rejections").asLong()).isEqualTo(3);
        Map<String, Long> byRule = new java.util.LinkedHashMap<>();
        violations
                .get("byRule")
                .forEach(rule -> byRule.put(
                        rule.get("rule").asString(), rule.get("count").asLong()));
        assertThat(byRule).containsEntry("KIT_LIMIT", 3L).containsEntry("KIT_CONTROL_MISMATCH", 0L);
        byRule.forEach((rule, count) -> {
            if (!rule.equals("KIT_LIMIT")) {
                assertThat(count).as(rule).isZero();
            }
        });

        assertThat(metric(SEROLOGY_HEAD, "qc.precision", "department=serology&test=" + test + "&lot=" + agPc)
                        .getResponse()
                        .getStatus())
                .as("a limit lot gets the existing refusal for a lot qc.precision does not cover")
                .isEqualTo(404);
        assertThat(metricOk(SEROLOGY_HEAD, "qc.precision", query).at("/value/qcPrecision"))
                .as("no precision series for limit lots")
                .isEmpty();
        assertThat(metric(HAEM_CHEM_HEAD, "qc.status", query).getResponse().getStatus())
                .as("another department's user")
                .isEqualTo(404);
    }

    /**
     * A limit control lot (S3.13 U4a, D107) of a Serology test, in use only during the two weeks from {@code d0} (this
     * test's window), so no other test's period meets it.
     */
    private UUID limitLot(UUID testId, int level, String name, String side, String limit, LocalDate d0) {
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO qc_lot (id, department_id, test_definition_id, control_type, level, control_name,
                                            lot_no, limit_side, limit_value, valid_from, valid_to)
                        VALUES (:id, :department, :test, 'LIMIT', :level, :name, :lotNo, :side, :limit, :validFrom,
                                :validTo)
                        """)
                .param("id", id)
                .param("department", SEROLOGY)
                .param("test", testId)
                .param("level", level)
                .param("name", name)
                .param("lotNo", "MQC-HIVE-" + id.toString().substring(0, 8))
                .param("side", side)
                .param("limit", new BigDecimal(limit))
                .param("validFrom", gy.gov.moh.nphrl.labplatform.SqlFixtures.utc(at(d0, 0)))
                .param("validTo", gy.gov.moh.nphrl.labplatform.SqlFixtures.utc(at(d0.plusDays(14), 0)))
                .update();
        return id;
    }

    @Test
    void qcPrecisionIsOneSeriesPerLotWithTheHandComputedStatistics() throws Exception {
        LocalDate d0 = nextWindow();
        QcFixture fixture = qcFixture(d0);

        JsonNode precision = metricOk(
                        HAEM_CHEM_HEAD,
                        "qc.precision",
                        "department=haem-chem&test=" + fixture.test() + "&" + period(d0, 14))
                .at("/value/qcPrecision");

        assertThat(precision).hasSize(2);
        JsonNode level1 = precision.get(0);
        assertThat(level1.get("lotId").asString()).isEqualTo(fixture.level1().toString());
        assertThat(level1.get("level").asInt()).isEqualTo(1);
        assertThat(level1.get("test").asString()).isEqualTo(fixture.test());
        assertThat(level1.get("targetMean").asDouble()).isEqualTo(5.0);
        assertThat(level1.get("targetSd").asDouble()).isEqualTo(0.15);
        // Day 2's run is REJECTED, so both of its readings are left out (D47, S2.5b): one from each level.
        assertThat(level1.get("n").asLong()).isEqualTo(3);
        assertThat(level1.get("excludedRejected").asLong()).isEqualTo(1);
        // 5.00, 5.33, 4.95: mean 15.28 / 3, squared deviations sum 77.9114 - 15.28² / 3 = 0.2558 / 3, s = sqrt(that
        // / 2).
        double mean1 = 15.28 / 3;
        double sd1 = Math.sqrt(0.2558 / 3 / 2);
        assertThat(level1.get("mean").asDouble()).isCloseTo(mean1, within(EXACT));
        assertThat(level1.get("sd").asDouble()).isCloseTo(sd1, within(EXACT));
        assertThat(level1.get("cvPercent").asDouble()).isCloseTo(sd1 / mean1 * 100, within(EXACT));
        JsonNode level2 = precision.get(1);
        assertThat(level2.get("level").asInt()).isEqualTo(2);
        assertThat(level2.get("n").asLong()).isEqualTo(3);
        assertThat(level2.get("excludedRejected").asLong())
                .as("the unflagged level-2 reading of the rejected run")
                .isEqualTo(1);
        // 15.0, 15.0, 15.1: mean 45.1 / 3, squared deviations sum 0.02 / 3, s = sqrt(0.01 / 3).
        double mean2 = 45.1 / 3;
        double sd2 = Math.sqrt(0.01 / 3);
        assertThat(level2.get("mean").asDouble()).isCloseTo(mean2, within(EXACT));
        assertThat(level2.get("sd").asDouble()).isCloseTo(sd2, within(EXACT));
        assertThat(level2.get("cvPercent").asDouble()).isCloseTo(sd2 / mean2 * 100, within(EXACT));
    }

    /** The plan's acceptance case: two levels at 5 and 15 mmol/L without spread are two series with CV 0. */
    @Test
    void qcPrecisionNeverPoolsLevelsOrLots() throws Exception {
        LocalDate d0 = nextWindow();
        String test = newNumericTest(HAEM_CHEM);
        UUID level1 = numericLot(HAEM_CHEM, test, 1, "PRE-L1-A", "5.0", "0.15", at(d0.minusDays(30), 0));
        UUID level2 = numericLot(HAEM_CHEM, test, 2, "PRE-L2", "15.0", "0.4", at(d0.minusDays(30), 0));
        UUID level3 = numericLot(HAEM_CHEM, test, 3, "PRE-L3", "0.0", "0.1", at(d0.minusDays(30), 0));
        jdbc.sql("UPDATE qc_lot SET valid_to = :to WHERE id = :id")
                .param("to", gy.gov.moh.nphrl.labplatform.SqlFixtures.utc(at(d0.plusDays(5), 0)))
                .param("id", level1)
                .update();
        UUID level1b = numericLot(HAEM_CHEM, test, 1, "PRE-L1-B", "5.2", "0.15", at(d0.plusDays(5), 0));
        for (int day = 0; day < 3; day++) {
            run(
                    HAEM_CHEM_ENTRY,
                    HAEM_CHEM,
                    test,
                    at(d0.plusDays(day), 8),
                    reading(level1, "5.0", at(d0.plusDays(day), 8)),
                    reading(level2, "15.0", at(d0.plusDays(day), 8).plusSeconds(60)),
                    reading(level3, "0.0", at(d0.plusDays(day), 8).plusSeconds(120)));
        }
        for (int day = 6; day < 8; day++) {
            run(
                    HAEM_CHEM_ENTRY,
                    HAEM_CHEM,
                    test,
                    at(d0.plusDays(day), 8),
                    reading(level1b, "5.2", at(d0.plusDays(day), 8)),
                    reading(level2, "15.0", at(d0.plusDays(day), 8).plusSeconds(60)));
        }
        String query = "department=haem-chem&test=" + test + "&" + period(d0, 14);

        JsonNode series = metricOk(HAEM_CHEM_HEAD, "qc.precision", query).at("/value/qcPrecision");

        assertThat(lots(series)).containsExactly(level1, level1b, level2, level3);
        assertSeries(series.get(0), 3, 5.0, 0.0, 0.0);
        assertSeries(series.get(1), 2, 5.2, 0.0, 0.0);
        assertSeries(series.get(2), 5, 15.0, 0.0, 0.0);
        JsonNode zeroMean = series.get(3);
        assertThat(zeroMean.get("mean").asDouble()).isEqualTo(0.0);
        assertThat(zeroMean.get("sd").asDouble()).isEqualTo(0.0);
        assertThat(zeroMean.get("cvPercent").isNull())
                .as("a mean of 0 gives a null CV")
                .isTrue();
        series.forEach(lot -> assertThat(
                        lot.get("cvPercent").isNull() || lot.get("cvPercent").asDouble() == 0.0)
                .as("never a pooled CV (about 55%% for 5 and 15 together)")
                .isTrue());

        JsonNode one = metricOk(HAEM_CHEM_HEAD, "qc.precision", query + "&lot=" + level1b)
                .at("/value/qcPrecision");
        assertThat(lots(one)).containsExactly(level1b);
        JsonNode single = metricOk(
                        HAEM_CHEM_HEAD,
                        "qc.precision",
                        "department=haem-chem&test=" + test + "&lot=" + level1b + "&" + period(d0.plusDays(6), 1))
                .at("/value/qcPrecision/0");
        assertThat(single.get("n").asLong()).isEqualTo(1);
        assertThat(single.get("mean").asDouble()).isEqualTo(5.2);
        assertThat(single.get("sd").isNull()).as("n = 1 gives the mean only").isTrue();
        assertThat(single.get("cvPercent").isNull()).isTrue();
        JsonNode none = metricOk(
                        HAEM_CHEM_HEAD,
                        "qc.precision",
                        "department=haem-chem&test=" + test + "&lot=" + level1b + "&" + period(d0.plusDays(10), 2))
                .at("/value/qcPrecision/0");
        assertThat(none.get("n").asLong()).isZero();
        assertThat(none.get("mean").isNull()).as("n = 0 gives nulls").isTrue();
        assertThat(none.get("sd").isNull()).isTrue();
        assertThat(none.get("cvPercent").isNull()).isTrue();

        assertThat(metric(HAEM_CHEM_HEAD, "qc.precision", "department=haem-chem&test=glucose&lot=" + level1)
                        .getResponse()
                        .getStatus())
                .as("a lot of another test")
                .isEqualTo(404);
        assertThat(metric(SEROLOGY_HEAD, "qc.precision", "department=serology&lot=" + level1)
                        .getResponse()
                        .getStatus())
                .as("a lot of another department")
                .isEqualTo(404);
        assertThat(metric(HAEM_CHEM_HEAD, "qc.precision", "department=haem-chem&lot=" + UUID.randomUUID())
                        .getResponse()
                        .getStatus())
                .isEqualTo(404);
    }

    // ---- day boundaries (S2.5 review): Guyana midnight is 04:00Z ----

    /**
     * Results just before and exactly at the period's first Guyana midnight (04:00Z), just before and exactly at its
     * exclusive end: only the two inside count, each in its own Guyana day and week; the one just before the start
     * belongs to the previous period.
     */
    @Test
    void resultsAtTheGuyanaMidnightBoundariesFallInTheRightPeriodDayAndWeek() throws Exception {
        LocalDate d0 = nextWindow();
        java.time.Instant start = at(d0, 0);
        java.time.Instant end = at(d0.plusDays(14), 0);
        assertThat(start.toString()).as("Guyana midnight is 04:00Z").endsWith("T04:00:00Z");
        store(
                qualitative(SEROLOGY, "dengue_ns1", start.minusMillis(1), "NEG", 4),
                qualitative(SEROLOGY, "dengue_ns1", start, "POS", 4),
                qualitative(SEROLOGY, "dengue_ns1", end.minusMillis(1), "POS", 4),
                qualitative(SEROLOGY, "dengue_ns1", end, "NEG", 4));
        String query = "department=serology&test=dengue_ns1&" + period(d0, 14);

        JsonNode volume = metricOk(SEROLOGY_HEAD, "results.volume", query + "&compare=previous");
        assertThat(volume.at("/value/count").asLong()).isEqualTo(2);
        assertThat(volume.at("/previous/count").asLong())
                .as("just before the start")
                .isEqualTo(1);
        JsonNode byDay = metricOk(SEROLOGY_HEAD, "results.volume", query + "&groupBy=day");
        List<Long> counts = new ArrayList<>();
        byDay.get("series").forEach(point -> counts.add(point.at("/value/count").asLong()));
        assertThat(counts).containsExactly(1L, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 1L);
        JsonNode byWeek = metricOk(SEROLOGY_HEAD, "results.volume", query + "&groupBy=week");
        assertThat(point(byWeek, d0.toString()).at("/value/count").asLong()).isEqualTo(1);
        assertThat(point(byWeek, d0.plusDays(7).toString()).at("/value/count").asLong())
                .isEqualTo(1);
        JsonNode positivity = metricOk(SEROLOGY_HEAD, "results.positivity_rate", query);
        assertThat(positivity.at("/value/rate/numerator").asLong()).isEqualTo(2);
        assertThat(positivity.at("/value/rate/denominator").asLong()).isEqualTo(2);

        // The raw turnaround query uses the same boundaries as the rollups.
        JsonNode turnaround = metricOk(SEROLOGY_HEAD, "results.tat_median", query + "&groupBy=day");
        assertThat(turnaround.at("/value/duration/n").asLong()).isEqualTo(2);
        assertThat(turnaround.get("series").get(0).at("/value/duration/n").asLong())
                .isEqualTo(1);
        assertThat(turnaround.get("series").get(13).at("/value/duration/n").asLong())
                .isEqualTo(1);
        JsonNode turnaroundByWeek = metricOk(SEROLOGY_HEAD, "results.tat_median", query + "&groupBy=week");
        assertThat(point(turnaroundByWeek, d0.toString())
                        .at("/value/duration/n")
                        .asLong())
                .isEqualTo(1);
    }

    /**
     * QC periods and buckets follow the run's time, not the reading's: a run exactly at the first Guyana midnight whose
     * reading was measured the evening before counts on the first day; a run exactly at the exclusive end whose
     * reading was measured inside the period does not count; a run late on the last day whose reading was measured
     * after midnight counts on the last day.
     */
    @Test
    void qcRunsCountByTheirRunTimeAtTheGuyanaMidnightBoundaries() throws Exception {
        LocalDate d0 = nextWindow();
        String test = newNumericTest(HAEM_CHEM);
        UUID lot = numericLot(HAEM_CHEM, test, 1, "BND-L1", "5.0", "0.15", at(d0.minusDays(30), 0));
        java.time.Instant start = at(d0, 0);
        java.time.Instant end = at(d0.plusDays(14), 0);
        run(HAEM_CHEM_ENTRY, HAEM_CHEM, test, start, reading(lot, "5.0", start.minusSeconds(3600)));
        run(HAEM_CHEM_ENTRY, HAEM_CHEM, test, end.minusSeconds(60), reading(lot, "5.1", end.plusSeconds(1800)));
        run(HAEM_CHEM_ENTRY, HAEM_CHEM, test, end, reading(lot, "4.9", end.minusSeconds(1800)));
        run(HAEM_CHEM_ENTRY, HAEM_CHEM, test, start.minusMillis(1), reading(lot, "5.0", start.plusSeconds(1800)));
        String query = "department=haem-chem&test=" + test + "&" + period(d0, 14);

        JsonNode status = metricOk(HAEM_CHEM_HEAD, "qc.status", query + "&groupBy=day");
        assertThat(status.at("/value/qcStatus/runs").asLong()).isEqualTo(2);
        List<Long> runs = new ArrayList<>();
        status.get("series")
                .forEach(point -> runs.add(point.at("/value/qcStatus/runs").asLong()));
        assertThat(runs).containsExactly(1L, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 1L);
        JsonNode byWeek = metricOk(HAEM_CHEM_HEAD, "qc.status", query + "&groupBy=week");
        assertThat(point(byWeek, d0.toString()).at("/value/qcStatus/runs").asLong())
                .isEqualTo(1);
        assertThat(point(byWeek, d0.plusDays(7).toString())
                        .at("/value/qcStatus/runs")
                        .asLong())
                .isEqualTo(1);
        JsonNode violations = metricOk(HAEM_CHEM_HEAD, "qc.violations", query + "&groupBy=day");
        assertThat(violations.at("/value/qcViolations/readings").asLong()).isEqualTo(2);
        assertThat(violations
                        .get("series")
                        .get(0)
                        .at("/value/qcViolations/readings")
                        .asLong())
                .isEqualTo(1);
        assertThat(violations
                        .get("series")
                        .get(13)
                        .at("/value/qcViolations/readings")
                        .asLong())
                .isEqualTo(1);
        JsonNode precision = metricOk(HAEM_CHEM_HEAD, "qc.precision", query).at("/value/qcPrecision/0");
        assertThat(precision.get("n").asLong()).as("5.0 and 5.1, by run time").isEqualTo(2);
        assertThat(precision.get("mean").asDouble()).isCloseTo(5.05, within(EXACT));
    }

    // ---- the cache (S2.5 review): presets only, bounded ----

    /**
     * Custom periods are computed for their caller and never stored, so many distinct ranges leave the cache as it
     * was; a preset period is stored and keeps following the rollup version (S2.4b): the raw rows of a save change the
     * turnaround time at once for a custom period, while the stored preset answer changes when the save's rollup
     * recompute raises the version.
     */
    @Test
    void customPeriodsAreNeverStoredAndPresetsFollowTheRollupVersion() throws Exception {
        LocalDate today = LocalDate.now(GUYANA);
        LocalDate yesterday = today.minusDays(1);
        int before = cache.storedEntries();
        for (int i = 0; i < 40; i++) {
            LocalDate first = LocalDate.of(2003, 1, 1).plusDays(i);
            metricOk(SEROLOGY_HEAD, "results.volume", "department=serology&groupBy=day&" + period(first, 300));
        }
        assertThat(cache.storedEntries())
                .as("40 distinct custom periods stored nothing")
                .isLessThanOrEqualTo(before);

        store(qualitative(SEROLOGY, "dengue_ns1", at(yesterday, 10), "POS", 4));
        String preset = "department=serology&test=dengue_ns1&range=7d";
        String custom = "department=serology&test=dengue_ns1&" + period(today.minusDays(6), 7);
        long n = metricOk(SEROLOGY_HEAD, "results.tat_median", preset)
                .at("/value/duration/n")
                .asLong();
        assertThat(n).isPositive();

        List<StoredResult> saved = store(false, qualitative(SEROLOGY, "dengue_ns1", at(yesterday, 11), "NEG", 4));
        assertThat(metricOk(SEROLOGY_HEAD, "results.tat_median", preset)
                        .at("/value/duration/n")
                        .asLong())
                .as("the preset answer is stored: unchanged until the rollup version moves")
                .isEqualTo(n);
        assertThat(metricOk(SEROLOGY_HEAD, "results.tat_median", custom)
                        .at("/value/duration/n")
                        .asLong())
                .as("the custom period is computed afresh")
                .isEqualTo(n + 1);

        gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder.runInSystemScope(
                "metrics-test", () -> rollups.recompute(SEROLOGY, testId(SEROLOGY, "dengue_ns1"), yesterday));
        assertThat(metricOk(SEROLOGY_HEAD, "results.tat_median", preset)
                        .at("/value/duration/n")
                        .asLong())
                .as("the recompute raised the version: the next preset request sees the save")
                .isEqualTo(n + 1);
        assertThat(saved).hasSize(1);
    }

    // ---- the dashboard ----

    @Test
    void theDashboardHoldsTheConfiguredEntriesWithTheSameFiguresAsTheMetrics() throws Exception {
        LocalDate d0 = nextWindow();
        storeSerologyFixture(d0);
        storeDengueIgmFixture(d0);
        String period = period(d0, 14);

        JsonNode dashboard = dashboardOk(SEROLOGY_ENTRY, "serology", period);

        assertThat(dashboard.get("department").asString()).isEqualTo("serology");
        assertThat(dashboard.get("departmentName").asString()).isEqualTo("Serology");
        assertThat(dashboard.at("/range/firstDay").asString()).isEqualTo(d0.toString());
        assertThat(dashboard.at("/previousRange/lastDay").asString())
                .isEqualTo(d0.minusDays(1).toString());
        assertThat(dashboard.get("kpis")).hasSize(5);
        assertThat(dashboard.get("charts")).hasSize(4);
        JsonNode volume = entry(dashboard.get("kpis"), "results.volume", null);
        assertThat(volume.get("label").asString()).isEqualTo("Tests completed");
        assertThat(volume.get("compare").asBoolean()).isTrue();
        assertThat(volume.get("qc").isNull()).isTrue();
        // Every result counts in the department's volume, retired tests' too (S2.15): 8 + 4 against 2 + 1.
        assertThat(volume.at("/result/value/count").asLong()).isEqualTo(12);
        assertThat(volume.at("/result/change/percentChange").asDouble()).isEqualTo(300.0);
        // S2.15 (D60): the dengue KPIs and charts are dengue IgM, with their labels.
        JsonNode dengueVolume = entry(dashboard.get("kpis"), "results.volume", "dengue_igm");
        assertThat(dengueVolume.get("label").asString()).isEqualTo("Dengue IgM tests");
        assertThat(dengueVolume.at("/result/value/count").asLong()).isEqualTo(4);
        JsonNode positivity = entry(dashboard.get("kpis"), "results.positivity_rate", "dengue_igm");
        assertThat(positivity.get("label").asString()).isEqualTo("Dengue IgM positivity");
        assertThat(positivity.get("ci").asBoolean()).isTrue();
        assertThat(positivity.at("/result/value/rate/numerator").asLong()).isEqualTo(2);
        assertThat(positivity.at("/result/value/rate/denominator").asLong())
                .as("no exclusions: every reported result counts")
                .isEqualTo(4);
        assertThat(positivity.get("result"))
                .isEqualTo(metricOk(
                        SEROLOGY_ENTRY,
                        "results.positivity_rate",
                        "department=serology&test=dengue_igm&compare=previous&" + period));
        JsonNode qcStatus = entry(dashboard.get("kpis"), "qc.status", null);
        assertThat(qcStatus.get("result").isNull()).isTrue();
        assertThat(qcStatus.at("/qc/available").asBoolean()).isTrue();
        assertThat(qcStatus.at("/qc/state").asString()).isEqualTo("READY");
        assertThat(qcStatus.at("/qc/result/value/qcStatus/runs").asLong()).isZero();
        JsonNode weekly = entry(dashboard.get("charts"), "results.positivity_rate", "dengue_igm");
        assertThat(weekly.get("title").asString()).isEqualTo("Dengue IgM positivity by week");
        assertThat(weekly.get("type").asString()).isEqualTo("line");
        assertThat(weekly.get("groupBy").asString()).isEqualTo("week");
        assertThat(weekly.at("/result/series")).hasSize(2);
        assertThat(weekly.get("result"))
                .isEqualTo(metricOk(
                        SEROLOGY_ENTRY,
                        "results.positivity_rate",
                        "department=serology&test=dengue_igm&groupBy=week&" + period));
        JsonNode byRegion = entry(dashboard.get("charts"), "results.volume", "dengue_igm");
        assertThat(byRegion.get("title").asString()).isEqualTo("Dengue IgM tests by region");
        assertThat(point(byRegion.get("result"), "4").at("/value/count").asLong())
                .isEqualTo(3);
        assertThat(point(byRegion.get("result"), "2").at("/value/count").asLong())
                .isEqualTo(1);
        assertThat(dashboard.toString())
                .as("no dashboard entry names a retired test")
                .doesNotContain("\"test\":\"dengue_ns1\"")
                .doesNotContain("\"test\":\"hiv_screen\"");
        JsonNode byTest = entry(dashboard.get("charts"), "results.positivity_rate", null);
        assertThat(keys(byTest.get("result")))
                .as("historical rows keep their labels next to the current tests")
                .containsExactly("dengue_igm", "dengue_ns1", "hiv_elisa", "hiv_rapid", "hiv_screen", "syphilis_rpr");
        assertThat(point(byTest.get("result"), "dengue_ns1").get("label").asString())
                .isEqualTo("Dengue NS1 antigen");

        JsonNode haemChem = dashboardOk(HAEM_CHEM_ENTRY, "haem-chem", period);
        JsonNode violations = entry(haemChem.get("charts"), "qc.violations", null);
        assertThat(violations.at("/qc/available").asBoolean()).isTrue();
        assertThat(violations.at("/qc/result/groupBy").asString()).isEqualTo("test");
    }

    @Test
    void theDashboardDefaultsToTheLast30DaysAndAcceptsPresets() throws Exception {
        JsonNode defaults = dashboardOk(DIRECTOR, "serology", "");
        assertThat(defaults.at("/range/days").asLong()).isEqualTo(30);
        assertThat(defaults.at("/range/preset").asString()).isEqualTo("30d");

        JsonNode week = dashboardOk(DIRECTOR, "haem-chem", "range=7d");
        assertThat(week.at("/range/days").asLong()).isEqualTo(7);
        assertThat(week.at("/range/preset").asString()).isEqualTo("7d");
        assertThat(week.at("/previousRange/days").asLong()).isEqualTo(7);

        JsonNode metric = metricOk(DIRECTOR, "results.volume", "department=haem-chem&range=90d");
        assertThat(metric.at("/range/days").asLong()).isEqualTo(90);
    }

    // ---- errors ----

    @Test
    void anUnknownMetricIs404() throws Exception {
        MvcResult unknown = metric(SEROLOGY_HEAD, "qc.cv", "department=serology");

        assertThat(unknown.getResponse().getStatus()).isEqualTo(404);
        assertThat(unknown.getResponse().getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        assertThat(json(unknown).get("detail").asString()).isEqualTo(MetricQuery.METRIC_NOT_FOUND);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("invalidParameters")
    void invalidParametersAre400WithFieldErrors(String name, String metric, String query, String field)
            throws Exception {
        MvcResult invalid = metric(SEROLOGY_HEAD, metric, query);

        assertThat(invalid.getResponse().getStatus()).isEqualTo(400);
        assertThat(invalid.getResponse().getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        JsonNode errors = json(invalid).get("errors");
        assertThat(errors).isNotEmpty();
        List<String> fields = new ArrayList<>();
        errors.forEach(error -> fields.add(error.get("field").asString()));
        assertThat(fields).contains(field);
        assertThat(invalid.getResponse().getContentAsString())
                .as("never the submitted value")
                .doesNotContain("2026-02-30")
                .doesNotContain("not-a-lot");
    }

    static Stream<Arguments> invalidParameters() {
        return Stream.of(
                Arguments.of("no department", "results.volume", "range=7d", "department"),
                Arguments.of("unknown preset", "results.volume", "department=serology&range=5d", "range"),
                Arguments.of(
                        "preset with dates",
                        "results.volume",
                        "department=serology&range=7d&from=2026-11-01&to=2026-11-02",
                        "range"),
                Arguments.of("from without to", "results.volume", "department=serology&from=2026-11-01", "to"),
                Arguments.of("to without from", "results.volume", "department=serology&to=2026-11-01", "from"),
                Arguments.of(
                        "not a date", "results.volume", "department=serology&from=2026-02-30&to=2026-03-01", "from"),
                Arguments.of(
                        "to before from", "results.volume", "department=serology&from=2026-11-02&to=2026-11-01", "to"),
                Arguments.of(
                        "longer than 366 days",
                        "results.volume",
                        "department=serology&from=2025-01-01&to=2026-01-02",
                        "to"),
                Arguments.of(
                        "outside the supported years",
                        "results.volume",
                        "department=serology&from=1999-12-31&to=2000-01-02",
                        "from"),
                Arguments.of("unknown grouping", "results.volume", "department=serology&groupBy=month", "groupBy"),
                Arguments.of("QC by region", "qc.status", "department=serology&groupBy=region", "groupBy"),
                Arguments.of("precision grouped", "qc.precision", "department=serology&groupBy=test", "groupBy"),
                Arguments.of("unknown comparison", "results.volume", "department=serology&compare=last", "compare"),
                Arguments.of("QC compared", "qc.violations", "department=serology&compare=previous", "compare"),
                Arguments.of(
                        "lot on a results metric",
                        "results.volume",
                        "department=serology&lot=" + UUID.randomUUID(),
                        "lot"),
                Arguments.of("lot not an id", "qc.precision", "department=serology&lot=not-a-lot", "lot"));
    }

    @Test
    void invalidDashboardPeriodsAre400WithFieldErrors() throws Exception {
        MvcResult invalid = dashboard(SEROLOGY_HEAD, "serology", "from=2026-11-02&to=2026-11-01");

        assertThat(invalid.getResponse().getStatus()).isEqualTo(400);
        assertThat(json(invalid).at("/errors/0/field").asString()).isEqualTo("to");
        assertThat(dashboard(SEROLOGY_HEAD, "serology", "range=1y")
                        .getResponse()
                        .getStatus())
                .isEqualTo(400);
    }

    @Test
    void unknownForeignAndMisplacedNamesAre404() throws Exception {
        assertThat(status(SEROLOGY_ENTRY, "results.volume", "department=haem-chem"))
                .as("a department that is not yours")
                .isEqualTo(404);
        assertThat(status(SEROLOGY_ENTRY, "results.volume", "department=microbiology"))
                .as("no such department: the same answer")
                .isEqualTo(404);
        assertThat(status(SEROLOGY_ENTRY, "results.volume", "department=serology&test=glucose"))
                .as("a test of another department")
                .isEqualTo(404);
        assertThat(status(SEROLOGY_ENTRY, "results.volume", "department=serology&test=platelets"))
                .isEqualTo(404);
        assertThat(dashboard(SEROLOGY_ENTRY, "haem-chem", "").getResponse().getStatus())
                .isEqualTo(404);
        assertThat(dashboard(SEROLOGY_ENTRY, "microbiology", "").getResponse().getStatus())
                .isEqualTo(404);
    }

    @Test
    void dashboardReadIsNeededInTheDepartment() throws Exception {
        String qcOnly = testUser("qc.only.", Map.of(HAEM_CHEM, List.of(QC_READER_ROLE)));
        assertThat(status(qcOnly, "results.volume", "department=haem-chem"))
                .as("no DASHBOARD_READ anywhere")
                .isEqualTo(403);
        assertThat(dashboard(qcOnly, "haem-chem", "").getResponse().getStatus()).isEqualTo(403);

        String mixed =
                testUser("mixed.entry.", Map.of(SEROLOGY, List.of("DATA_ENTRY"), HAEM_CHEM, List.of(QC_READER_ROLE)));
        assertThat(status(mixed, "results.volume", "department=haem-chem"))
                .as("the department is visible, but without DASHBOARD_READ there")
                .isEqualTo(403);
        assertThat(dashboard(mixed, "haem-chem", "").getResponse().getStatus()).isEqualTo(403);
        assertThat(status(mixed, "results.volume", "department=serology")).isEqualTo(200);
        assertThat(status(ADMIN, "results.volume", "department=serology"))
                .as("Admin reads dashboards (read-only role, D36)")
                .isEqualTo(200);
    }

    /**
     * QC figures need QC_READ in the department (S2.10a review, privacy 1): with DASHBOARD_READ alone, the dashboard's
     * qc.* entries are typed unavailable sections ({@code NOT_PERMITTED}, no values) and its results figures are
     * unaffected, and a standalone qc.* metric is 403, before any readiness answer.
     */
    @Test
    void qcFiguresNeedQcReadInTheDepartment() throws Exception {
        LocalDate d0 = nextWindow();
        storeGlucoseFixture(d0);
        qcFixture(d0);
        String dashboardOnly = testRole("TEST_DASHBOARD_ONLY", "DASHBOARD_READ");
        String user = testUser("dash.noqc.", Map.of(HAEM_CHEM, List.of(dashboardOnly)));

        JsonNode dashboard = dashboardOk(user, "haem-chem", period(d0, 14));
        int qcEntries = 0;
        for (String list : List.of("kpis", "charts")) {
            for (JsonNode entry : dashboard.get(list)) {
                if (entry.get("metric").asString().startsWith("qc.")) {
                    qcEntries++;
                    assertThat(entry.at("/qc/available").asBoolean()).isFalse();
                    assertThat(entry.at("/qc/state").asString()).isEqualTo("NOT_PERMITTED");
                    assertThat(entry.at("/qc/result").isNull()).isTrue();
                }
            }
        }
        assertThat(qcEntries).isPositive();
        assertThat(entry(dashboard.get("kpis"), "results.volume", null)
                        .at("/result/value/count")
                        .asLong())
                .isEqualTo(5);
        for (String metric : List.of("qc.status", "qc.violations", "qc.precision")) {
            assertThat(status(user, metric, "department=haem-chem&" + period(d0, 14)))
                    .as(metric)
                    .isEqualTo(403);
        }
        qcReadiness.force(gy.gov.moh.nphrl.labplatform.qc.QcPreparationState.PREPARING);
        assertThat(status(user, "qc.status", "department=haem-chem"))
                .as("403 before the readiness answer")
                .isEqualTo(403);
        assertThat(dashboardOk(user, "haem-chem", period(d0, 14)).toString()).contains("NOT_PERMITTED");
        assertThat(status(HAEM_CHEM_ENTRY, "qc.status", "department=haem-chem&" + period(d0, 14)))
                .as("the seeded roles hold QC_READ with DASHBOARD_READ")
                .isEqualTo(503);
    }

    // ---- fixtures ----

    /**
     * Dengue NS1: 3 POS, 1 NEG, 1 EQV, 1 NEG over three days in regions 4 and 2; HIV screen: 1 REACTIVE, 1 NON_REACTIVE
     * in region 6; before the period: 2 Dengue NS1 NEG.
     */
    private void storeSerologyFixture(LocalDate d0) {
        store(
                qualitative(SEROLOGY, "dengue_ns1", at(d0, 9), "POS", 4),
                qualitative(SEROLOGY, "dengue_ns1", at(d0, 10), "POS", 4),
                qualitative(SEROLOGY, "dengue_ns1", at(d0, 11), "NEG", 4),
                qualitative(SEROLOGY, "dengue_ns1", at(d0.plusDays(1), 9), "EQV", 2),
                qualitative(SEROLOGY, "dengue_ns1", at(d0.plusDays(1), 10), "NEG", 2),
                qualitative(SEROLOGY, "dengue_ns1", at(d0.plusDays(8), 9), "POS", 4),
                qualitative(SEROLOGY, "hiv_screen", at(d0.plusDays(2), 9), "REACTIVE", 6),
                qualitative(SEROLOGY, "hiv_screen", at(d0.plusDays(2), 10), "NON_REACTIVE", 6),
                qualitative(SEROLOGY, "dengue_ns1", at(d0.minusDays(3), 9), "NEG", 4),
                qualitative(SEROLOGY, "dengue_ns1", at(d0.minusDays(3), 10), "NEG", 4));
    }

    /**
     * S2.15: Dengue IgM: POSITIVE and NEGATIVE on day 0 (region 4), POSITIVE on day 1 (region 2), NEGATIVE on day 8
     * (region 4); before the period: 1 NEGATIVE.
     */
    private void storeDengueIgmFixture(LocalDate d0) {
        store(
                qualitative(SEROLOGY, "dengue_igm", at(d0, 9), "POSITIVE", 4),
                qualitative(SEROLOGY, "dengue_igm", at(d0, 10), "NEGATIVE", 4),
                qualitative(SEROLOGY, "dengue_igm", at(d0.plusDays(1), 9), "POSITIVE", 2),
                qualitative(SEROLOGY, "dengue_igm", at(d0.plusDays(8), 9), "NEGATIVE", 4),
                qualitative(SEROLOGY, "dengue_igm", at(d0.minusDays(3), 9), "NEGATIVE", 4));
    }

    /**
     * S2.15 (D60): dengue IgM positivity is POSITIVE over every reported result (no exclusions), next to the retired
     * Dengue NS1, which keeps its own rule (its EQV left out); a period with only current tests' results shows no
     * retired test at all.
     */
    @Test
    void dengueIgmPositivityHasNoExclusionsAndRetiredTestsAppearOnlyWithTheirResults() throws Exception {
        LocalDate d0 = nextWindow();
        storeSerologyFixture(d0);
        storeDengueIgmFixture(d0);

        JsonNode byTest = metricOk(
                SEROLOGY_HEAD, "results.positivity_rate", "department=serology&groupBy=test&" + period(d0, 14));
        assertThat(point(byTest, "dengue_igm").at("/value/rate/numerator").asLong())
                .isEqualTo(2);
        assertThat(point(byTest, "dengue_igm").at("/value/rate/denominator").asLong())
                .isEqualTo(4);
        assertThat(point(byTest, "dengue_igm").get("label").asString()).isEqualTo("Dengue IgM ELISA");
        assertThat(point(byTest, "dengue_ns1").at("/value/rate/denominator").asLong())
                .as("the retired test keeps its rule: the EQV is left out")
                .isEqualTo(5);
        assertThat(byTest.at("/value/rate/numerator").asLong()).isEqualTo(4 + 2);
        assertThat(byTest.at("/value/rate/denominator").asLong()).isEqualTo(7 + 4);

        // Days 8-13 hold one Dengue NS1 POS and one dengue IgM NEGATIVE; days 2-7 only HIV screen results.
        JsonNode later = metricOk(
                SEROLOGY_HEAD,
                "results.positivity_rate",
                "department=serology&groupBy=test&from=" + d0.plusDays(8) + "&to=" + d0.plusDays(13));
        assertThat(keys(later)).containsExactly("dengue_igm", "dengue_ns1", "hiv_elisa", "hiv_rapid", "syphilis_rpr");
        JsonNode onlyIgm = metricOk(
                SEROLOGY_HEAD,
                "results.volume",
                "department=serology&groupBy=test&from=" + d0.minusDays(3) + "&to=" + d0.minusDays(3));
        assertThat(keys(onlyIgm))
                .as("the day before the period holds Dengue NS1 and dengue IgM results only")
                .containsExactly("dengue_igm", "dengue_ns1", "hiv_elisa", "hiv_rapid", "syphilis_rpr");
        JsonNode empty = metricOk(
                SEROLOGY_HEAD,
                "results.volume",
                "department=serology&groupBy=test&from=" + d0.plusDays(20) + "&to=" + d0.plusDays(21));
        assertThat(keys(empty))
                .as("without results, only the tests offered now")
                .containsExactly("dengue_igm", "hiv_elisa", "hiv_rapid", "syphilis_rpr");
        JsonNode retiredSelected = metricOk(
                SEROLOGY_HEAD,
                "results.volume",
                "department=serology&test=hiv_screen&groupBy=test&from=" + d0.plusDays(20) + "&to=" + d0.plusDays(21));
        assertThat(keys(retiredSelected))
                .as("a retired test named explicitly (an old link) is still answered")
                .containsExactly("hiv_screen");
    }

    /** Glucose: turnaround 60, 120 (day 0), 240, 600 minutes and one unreleased (day 1); 30 minutes before. */
    private void storeGlucoseFixture(LocalDate d0) {
        store(
                numeric(HAEM_CHEM, "glucose", at(d0, 8), at(d0, 9), "5.0"),
                numeric(HAEM_CHEM, "glucose", at(d0, 9), at(d0, 11), "7.5", "HIGH"),
                numeric(HAEM_CHEM, "glucose", at(d0.plusDays(1), 8), at(d0.plusDays(1), 12), "5.2"),
                numeric(
                        HAEM_CHEM,
                        "glucose",
                        at(d0.plusDays(1), 9),
                        at(d0.plusDays(1), 19),
                        "1.9",
                        "CRITICAL_LOW",
                        "LOW"),
                numeric(HAEM_CHEM, "glucose", at(d0.plusDays(1), 10), null, "5.1"),
                numeric(
                        HAEM_CHEM,
                        "glucose",
                        at(d0.minusDays(2), 8),
                        at(d0.minusDays(2), 8).plusSeconds(1800),
                        "5.0"));
    }

    record QcFixture(String test, UUID level1, UUID level2, List<UUID> runs) {}

    /**
     * A fresh Haem/Chem test with two levels (5.0 ± 0.15 and 15.0 ± 0.4) and four runs entered through the QC
     * service: day 0 accepted, day 1 WARNING (L1 z = +2.2), day 2 REJECTED (L1 z = +4.0: 1-2s, 1-3s, 2-2s), day 8
     * accepted.
     */
    QcFixture qcFixture(LocalDate d0) {
        String test = newNumericTest(HAEM_CHEM);
        UUID level1 = numericLot(HAEM_CHEM, test, 1, "MQC-L1", "5.0", "0.15", at(d0.minusDays(30), 0));
        UUID level2 = numericLot(HAEM_CHEM, test, 2, "MQC-L2", "15.0", "0.4", at(d0.minusDays(30), 0));
        String[][] values = {{"5.00", "15.0"}, {"5.33", "15.0"}, {"5.60", "15.0"}, {"4.95", "15.1"}};
        int[] days = {0, 1, 2, 8};
        List<UUID> runs = new ArrayList<>();
        for (int i = 0; i < days.length; i++) {
            LocalDate day = d0.plusDays(days[i]);
            QcWriteResult run = run(
                    HAEM_CHEM_ENTRY,
                    HAEM_CHEM,
                    test,
                    at(day, 8),
                    reading(level1, values[i][0], at(day, 8)),
                    reading(level2, values[i][1], at(day, 8).plusSeconds(60)));
            runs.add(run.runId());
        }
        return new QcFixture(test, level1, level2, runs);
    }

    private int status(String username, String metric, String query) throws Exception {
        return metric(username, metric, query).getResponse().getStatus();
    }

    private static void assertSeries(JsonNode series, long n, double mean, double sd, double cv) {
        assertThat(series.get("n").asLong()).isEqualTo(n);
        assertThat(series.get("excludedRejected").asLong())
                .as("no rejected run")
                .isZero();
        assertThat(series.get("mean").asDouble()).isCloseTo(mean, within(EXACT));
        assertThat(series.get("sd").asDouble()).isEqualTo(sd);
        assertThat(series.get("cvPercent").asDouble()).isEqualTo(cv);
    }

    private static List<UUID> lots(JsonNode series) {
        List<UUID> lots = new ArrayList<>();
        series.forEach(lot -> lots.add(UUID.fromString(lot.get("lotId").asString())));
        return lots;
    }

    static List<String> keys(JsonNode metric) {
        List<String> keys = new ArrayList<>();
        metric.get("series").forEach(point -> keys.add(point.get("key").asString()));
        return keys;
    }

    static JsonNode point(JsonNode metric, String key) {
        for (JsonNode point : metric.get("series")) {
            if (point.get("key").asString().equals(key)) {
                return point;
            }
        }
        throw new AssertionError("no point " + key + " in " + metric.get("series"));
    }
}
