package gy.gov.moh.nphrl.labplatform.analytics.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;

import gy.gov.moh.nphrl.labplatform.SqlFixtures;
import gy.gov.moh.nphrl.labplatform.analytics.Descriptive;
import gy.gov.moh.nphrl.labplatform.qc.QcPreparingException;
import gy.gov.moh.nphrl.labplatform.qc.QcReadiness;
import gy.gov.moh.nphrl.labplatform.qc.internal.QcWriteResult;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

/**
 * {@code qc.precision} leaves out rejected runs (plan S2.5b, decision D47): n, mean, sample SD and CV% come from the
 * readings whose run is not REJECTED, with the run's derived status read in the same snapshot as the whole-test
 * evaluation check, and each series reports how many readings it left out ({@code excludedRejected}). Exclusion is
 * per whole run: a rejected run's unflagged readings are left out too. The Levey-Jennings data still holds every
 * reading, so for every series {@code n + excludedRejected} equals the readings the chart shows for the lot and period.
 *
 * <p>Fixtures: fresh Haem/Chem tests in windows of their own; level 1 targets 5.0 ± 0.15, level 2 15.0 ± 0.4 (so
 * 5.60 and 16.6 are z = +4, a 1-3s rejection).
 */
class QcPrecisionRejectedRunsIT extends MetricsApiSupport {

    private static final double EXACT = 1e-9;
    private static final String LEVEY_JENNINGS = "/api/v1/qc/levey-jennings";

    /**
     * A rejected two-level run whose level-2 reading is unflagged: both of its readings are left out, one from each
     * level's series, so each series reports {@code excludedRejected = 1} (two readings overall).
     */
    @Test
    void aRejectedRunIsLeftOutWholeOneReadingFromEachLevelsSeries() throws Exception {
        LocalDate d0 = nextWindow();
        TwoLevels fixture = twoLevels(d0);
        UUID rejected = run(fixture, d0.plusDays(2), "5.60", "15.0").runId();
        run(fixture, d0, "5.00", "15.0");
        run(fixture, d0.plusDays(1), "5.10", "15.2");
        run(fixture, d0.plusDays(3), "4.90", "14.8");

        JsonNode series = precision(fixture.test(), d0, null);

        assertThat(series).hasSize(2);
        JsonNode level1 = series.get(0);
        assertThat(level1.get("lotId").asString()).isEqualTo(fixture.level1().toString());
        // 5.00, 5.10, 4.90: mean 5.0, squared deviations 0.02, s = sqrt(0.02 / 2) = 0.1, CV 2%.
        assertStatistics(level1, 3, 1, 5.0, 0.1, 2.0);
        JsonNode level2 = series.get(1);
        assertThat(level2.get("lotId").asString()).isEqualTo(fixture.level2().toString());
        // 15.0, 15.2, 14.8: mean 15.0, squared deviations 0.08, s = 0.2, CV 1.333...%.
        assertStatistics(level2, 3, 1, 15.0, 0.2, 0.2 / 15.0 * 100);

        JsonNode chart2 = leveyJennings(fixture.level2(), d0);
        JsonNode unflagged = pointOfRun(chart2, rejected);
        assertThat(unflagged.get("violations"))
                .as("the level-2 reading itself broke no rule")
                .isEmpty();
        assertThat(unflagged.get("runStatus").asString()).isEqualTo("REJECTED");
        assertMatchesTheChart(level1, leveyJennings(fixture.level1(), d0));
        assertMatchesTheChart(level2, chart2);
    }

    @Test
    void aLotWhoseRunsAreAllRejectedHasNoStatisticsAndTheFullCount() throws Exception {
        LocalDate d0 = nextWindow();
        String test = newNumericTest(HAEM_CHEM);
        UUID lot = numericLot(HAEM_CHEM, test, 1, "REJ-L1", "5.0", "0.15", at(d0.minusDays(30), 0));
        for (int day = 0; day < 3; day++) {
            String value = List.of("5.60", "5.65", "5.70").get(day);
            run(
                    HAEM_CHEM_ENTRY,
                    HAEM_CHEM,
                    test,
                    at(d0.plusDays(day), 8),
                    reading(lot, value, at(d0.plusDays(day), 8)));
        }

        for (UUID requested : new UUID[] {null, lot}) {
            JsonNode series = precision(test, d0, requested);
            assertThat(series).as("lot %s", requested).hasSize(1);
            JsonNode only = series.get(0);
            assertThat(only.get("n").asLong()).isZero();
            assertThat(only.get("excludedRejected").asLong()).isEqualTo(3);
            assertThat(only.get("mean").isNull()).as("n = 0: suppressed").isTrue();
            assertThat(only.get("sd").isNull()).isTrue();
            assertThat(only.get("cvPercent").isNull()).isTrue();
            assertMatchesTheChart(only, leveyJennings(lot, d0));
        }
    }

    /**
     * Closing a rejected run's review (a corrective action) does not bring its readings back: the run is still
     * REJECTED. When a reading added to it later breaks a new reject rule (R-4s), the review reopens, and the run,
     * with the new reading, stays out.
     */
    @Test
    void closingOrReopeningARejectedRunsReviewNeverBringsItsReadingsBack() throws Exception {
        LocalDate d0 = nextWindow();
        TwoLevels fixture = twoLevels(d0);
        run(fixture, d0, "5.00", "15.0");
        run(fixture, d0.plusDays(1), "5.10", "15.2");
        UUID rejected = run(
                        HAEM_CHEM_ENTRY,
                        HAEM_CHEM,
                        fixture.test(),
                        at(d0.plusDays(2), 8),
                        reading(fixture.level1(), "5.60", at(d0.plusDays(2), 8)))
                .runId();
        run(fixture, d0.plusDays(3), "4.90", "14.8");
        JsonNode before = precision(fixture.test(), d0, null);
        assertStatistics(before.get(0), 3, 1, 5.0, 0.1, 2.0);
        assertStatistics(before.get(1), 3, 0, 15.0, 0.2, 0.2 / 15.0 * 100);

        closeReview(HAEM_CHEM_HEAD, rejected);

        assertThat(pointOfRun(leveyJennings(fixture.level1(), d0), rejected)
                        .get("reviewState")
                        .asString())
                .isEqualTo("CLOSED");
        JsonNode closed = precision(fixture.test(), d0, null);
        assertThat(closed).as("unchanged by the closure").isEqualTo(before);

        // Level 2 at z = -3.5 in the same run: 1-3s and, with level 1 at +4, R-4s, which the run did not have.
        as(
                HAEM_CHEM_ENTRY,
                () -> qcService.addReading(
                        rejected,
                        reading(fixture.level2(), "13.6", at(d0.plusDays(2), 8).plusSeconds(60))));

        JsonNode chart1 = leveyJennings(fixture.level1(), d0);
        assertThat(pointOfRun(chart1, rejected).get("reviewState").asString()).isEqualTo("OPEN");
        JsonNode reopened = precision(fixture.test(), d0, null);
        assertStatistics(reopened.get(0), 3, 1, 5.0, 0.1, 2.0);
        assertStatistics(reopened.get(1), 3, 1, 15.0, 0.2, 0.2 / 15.0 * 100);
        assertMatchesTheChart(reopened.get(0), chart1);
        assertMatchesTheChart(reopened.get(1), leveyJennings(fixture.level2(), d0));
    }

    /**
     * A reading entered later but measured earlier breaks the 2-2s pair that rejected a run: on the very next request
     * (QC metrics are never cached, D29) the run is back in the statistics.
     */
    @Test
    void aLaterReadingThatClearsARejectionBringsTheRunBackOnTheNextRequest() throws Exception {
        LocalDate d0 = nextWindow();
        String test = newNumericTest(HAEM_CHEM);
        UUID lot = numericLot(HAEM_CHEM, test, 1, "CLR-L1", "5.0", "0.15", at(d0.minusDays(30), 0));
        run(HAEM_CHEM_ENTRY, HAEM_CHEM, test, at(d0.plusDays(1), 8), reading(lot, "5.345", at(d0.plusDays(1), 8)));
        UUID pair = run(
                        HAEM_CHEM_ENTRY,
                        HAEM_CHEM,
                        test,
                        at(d0.plusDays(3), 8),
                        reading(lot, "5.36", at(d0.plusDays(3), 8)))
                .runId();
        assertThat(pointOfRun(leveyJennings(lot, d0), pair).get("runStatus").asString())
                .as("+2.3 then +2.4 SD: 2-2s")
                .isEqualTo("REJECTED");
        JsonNode before = precision(test, d0, lot).get(0);
        assertThat(before.get("n").asLong()).isEqualTo(1);
        assertThat(before.get("excludedRejected").asLong()).isEqualTo(1);
        assertThat(before.get("mean").asDouble()).isCloseTo(5.345, within(EXACT));

        run(HAEM_CHEM_ENTRY, HAEM_CHEM, test, at(d0.plusDays(2), 8), reading(lot, "5.0", at(d0.plusDays(2), 8)));

        JsonNode chart = leveyJennings(lot, d0);
        assertThat(pointOfRun(chart, pair).get("runStatus").asString())
                .as("the pair is broken: 1-2s only")
                .isEqualTo("WARNING");
        JsonNode after = precision(test, d0, lot).get(0);
        double mean = (5.345 + 5.0 + 5.36) / 3;
        double sd = Math.sqrt((Math.pow(5.345 - mean, 2) + Math.pow(5.0 - mean, 2) + Math.pow(5.36 - mean, 2)) / 2);
        assertStatistics(after, 3, 0, mean, sd, sd / mean * 100);
        assertMatchesTheChart(after, chart);
    }

    /** A reading entered later but measured earlier completes a 2-2s pair on an earlier run, which leaves at once. */
    @Test
    void aLaterReadingThatNewlyRejectsAnEarlierRunTakesItOutOnTheNextRequest() throws Exception {
        LocalDate d0 = nextWindow();
        String test = newNumericTest(HAEM_CHEM);
        UUID lot = numericLot(HAEM_CHEM, test, 1, "NEW-L1", "5.0", "0.15", at(d0.minusDays(30), 0));
        UUID earlier = run(
                        HAEM_CHEM_ENTRY,
                        HAEM_CHEM,
                        test,
                        at(d0.plusDays(1), 8),
                        reading(lot, "5.345", at(d0.plusDays(1), 8)))
                .runId();
        run(HAEM_CHEM_ENTRY, HAEM_CHEM, test, at(d0.plusDays(3), 8), reading(lot, "5.0", at(d0.plusDays(3), 8)));
        JsonNode before = precision(test, d0, lot).get(0);
        assertThat(before.get("n").asLong()).isEqualTo(2);
        assertThat(before.get("excludedRejected").asLong()).isZero();

        run(HAEM_CHEM_ENTRY, HAEM_CHEM, test, at(d0, 8), reading(lot, "5.33", at(d0, 8)));

        JsonNode chart = leveyJennings(lot, d0);
        assertThat(pointOfRun(chart, earlier).get("runStatus").asString())
                .as("+2.2 then +2.3 SD: 2-2s on the earlier run")
                .isEqualTo("REJECTED");
        JsonNode after = precision(test, d0, lot).get(0);
        // 5.33 and 5.0 remain: mean 5.165, s = 0.33 / sqrt(2).
        assertStatistics(after, 2, 1, 5.165, 0.33 / Math.sqrt(2), 0.33 / Math.sqrt(2) / 5.165 * 100);
        assertMatchesTheChart(after, chart);
    }

    /**
     * Level 1 changes lot on day 5 and level 2 on day 8, so four series, never pooled. The rejected run of day 6 holds
     * level 1's new lot and level 2's old lot, and leaves one reading of each; the rejected run of day 2 holds both
     * old lots.
     */
    @Test
    void staggeredLotChangesKeepEverySeriesSeparate() throws Exception {
        LocalDate d0 = nextWindow();
        String test = newNumericTest(HAEM_CHEM);
        UUID a = numericLot(HAEM_CHEM, test, 1, "STG-L1-A", "5.0", "0.15", at(d0.minusDays(30), 0));
        UUID c = numericLot(HAEM_CHEM, test, 2, "STG-L2-C", "15.0", "0.4", at(d0.minusDays(30), 0));
        endLot(a, at(d0.plusDays(5), 0));
        endLot(c, at(d0.plusDays(8), 0));
        UUID b = numericLot(HAEM_CHEM, test, 1, "STG-L1-B", "5.2", "0.15", at(d0.plusDays(5), 0));
        UUID d = numericLot(HAEM_CHEM, test, 2, "STG-L2-D", "15.5", "0.4", at(d0.plusDays(8), 0));
        for (int day = 0; day < 12; day++) {
            UUID level1 = day < 5 ? a : b;
            UUID level2 = day < 8 ? c : d;
            String value1 = day == 6 ? "5.80" : day < 5 ? "5.0" : "5.2";
            String value2 = day == 2 ? "16.6" : day < 8 ? "15.0" : "15.5";
            Instant runAt = at(d0.plusDays(day), 8);
            run(
                    HAEM_CHEM_ENTRY,
                    HAEM_CHEM,
                    test,
                    runAt,
                    reading(level1, value1, runAt),
                    reading(level2, value2, runAt.plusSeconds(60)));
        }

        JsonNode series = precision(test, d0, null);

        assertThat(lotIds(series)).containsExactly(a, b, c, d);
        assertStatistics(series.get(0), 4, 1, 5.0, 0.0, 0.0);
        assertStatistics(series.get(1), 6, 1, 5.2, 0.0, 0.0);
        assertStatistics(series.get(2), 6, 2, 15.0, 0.0, 0.0);
        assertStatistics(series.get(3), 4, 0, 15.5, 0.0, 0.0);
        for (int i = 0; i < 4; i++) {
            UUID lot = lotIds(series).get(i);
            assertMatchesTheChart(series.get(i), leveyJennings(lot, d0));
            assertThat(precision(test, d0, lot)).as("the lot alone").containsExactly(series.get(i));
        }
    }

    /**
     * The whole-test evaluation check comes before the filter: an earlier run outside the requested lot and before the
     * window, stored unevaluated (as a seed leaves it for the backfill), would turn the window's WARNING run into a
     * REJECTED one (2-2s on level 2). Until it is evaluated, every precision request answers 503, never statistics
     * filtered on the stale status; afterwards the run is left out.
     */
    @Test
    void anUnevaluatedEarlierSiblingRunOutsideTheLotAndWindowAnswers503() throws Exception {
        LocalDate d0 = nextWindow();
        TwoLevels fixture = twoLevels(d0);
        UUID later = run(fixture, d0.plusDays(1), "5.0", "16.0").runId();
        assertThat(pointOfRun(leveyJennings(fixture.level1(), d0), later)
                        .get("runStatus")
                        .asString())
                .isEqualTo("WARNING");
        assertThat(precision(fixture.test(), d0, fixture.level1())
                        .get(0)
                        .get("n")
                        .asLong())
                .isEqualTo(1);

        try {
            rawEarlierSibling(fixture, d0);

            assertPreparing(metric(HAEM_CHEM_HEAD, "qc.precision", query(fixture.test(), d0, fixture.level1())));
            assertPreparing(metric(HAEM_CHEM_HEAD, "qc.precision", query(fixture.test(), d0, null)));
            assertPreparing(metric(HAEM_CHEM_HEAD, "qc.precision", "department=haem-chem&" + period(d0, 14)));

            // Privacy review of S2.5b: the pending Haem/Chem reading reveals nothing to another department. Isolation
            // comes first (404, the same answer as for an unknown lot or department, never the 503), and Serology's
            // own precision is unaffected.
            MvcResult foreignLot = metric(
                    SEROLOGY_HEAD,
                    "qc.precision",
                    "department=serology&" + period(d0, 14) + "&lot=" + fixture.level1());
            assertThat(foreignLot.getResponse().getStatus())
                    .as(
                            "a Haem/Chem lot asked for in Serology: %s",
                            foreignLot.getResponse().getContentAsString())
                    .isEqualTo(404);
            MvcResult foreignDepartment = metric(SEROLOGY_HEAD, "qc.precision", query(fixture.test(), d0, null));
            assertThat(foreignDepartment.getResponse().getStatus())
                    .as(
                            "Haem/Chem asked for by Serology: %s",
                            foreignDepartment.getResponse().getContentAsString())
                    .isEqualTo(404);
            JsonNode serology = metricOk(SEROLOGY_HEAD, "qc.precision", "department=serology&" + period(d0, 14));
            assertThat(serology.at("/value/qcPrecision").isArray())
                    .as("Serology's own precision answers 200")
                    .isTrue();
        } finally {
            reevaluate(HAEM_CHEM_HEAD, HAEM_CHEM, fixture.test());
        }

        assertThat(pointOfRun(leveyJennings(fixture.level1(), d0), later)
                        .get("runStatus")
                        .asString())
                .isEqualTo("REJECTED");
        JsonNode level1 = precision(fixture.test(), d0, fixture.level1()).get(0);
        assertThat(level1.get("n").asLong()).isZero();
        assertThat(level1.get("excludedRejected").asLong()).isEqualTo(1);
    }

    /**
     * The race itself: a request has passed the readiness flag (QC READY) and checked its lot when an earlier sibling
     * run is stored unevaluated; the statistics statement, whose snapshot sees it, answers 503.
     */
    @Test
    void aSiblingStoredUnevaluatedAfterTheReadinessFlagPassedStillAnswers503() throws Exception {
        LocalDate d0 = nextWindow();
        TwoLevels fixture = twoLevels(d0);
        run(fixture, d0.plusDays(1), "5.0", "16.0");
        CountDownLatch checked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicBoolean first = new AtomicBoolean(true);
        doAnswer(invocation -> {
                    Object found = invocation.callRealMethod();
                    if (first.getAndSet(false)) {
                        checked.countDown();
                        assertThat(release.await(60, TimeUnit.SECONDS)).isTrue();
                    }
                    return found;
                })
                .when(qcMetricsJdbc)
                .isNumericLot(any(), any(), any());
        ExecutorService threads = Executors.newSingleThreadExecutor();
        try {
            Future<MvcResult> held = threads.submit(
                    () -> metric(HAEM_CHEM_HEAD, "qc.precision", query(fixture.test(), d0, fixture.level1())));
            assertThat(checked.await(60, TimeUnit.SECONDS))
                    .as("the request passed the readiness flag and checked its lot")
                    .isTrue();
            rawEarlierSibling(fixture, d0);
            release.countDown();

            assertPreparing(held.get(60, TimeUnit.SECONDS));
        } finally {
            release.countDown();
            threads.shutdownNow();
            reevaluate(HAEM_CHEM_HEAD, HAEM_CHEM, fixture.test());
        }
        assertThat(precision(fixture.test(), d0, fixture.level1())
                        .get(0)
                        .get("excludedRejected")
                        .asLong())
                .isEqualTo(1);
    }

    // ---- fixtures ----

    record TwoLevels(String test, UUID level1, UUID level2) {}

    private TwoLevels twoLevels(LocalDate d0) {
        String test = newNumericTest(HAEM_CHEM);
        UUID level1 = numericLot(HAEM_CHEM, test, 1, "PRJ-L1", "5.0", "0.15", at(d0.minusDays(30), 0));
        UUID level2 = numericLot(HAEM_CHEM, test, 2, "PRJ-L2", "15.0", "0.4", at(d0.minusDays(30), 0));
        return new TwoLevels(test, level1, level2);
    }

    /** A two-level run at 08:00 on {@code day} (level 2 a minute later). */
    private QcWriteResult run(TwoLevels fixture, LocalDate day, String level1, String level2) {
        Instant runAt = at(day, 8);
        return run(
                HAEM_CHEM_ENTRY,
                HAEM_CHEM,
                fixture.test(),
                runAt,
                reading(fixture.level1(), level1, runAt),
                reading(fixture.level2(), level2, runAt.plusSeconds(60)));
    }

    /** An earlier run (3 days before the window) holding only an unevaluated level-2 reading at z = +2.3. */
    private void rawEarlierSibling(TwoLevels fixture, LocalDate d0) {
        SqlFixtures fixtures = new SqlFixtures(jdbc);
        UUID test = testId(HAEM_CHEM, fixture.test());
        Instant runAt = at(d0.minusDays(3), 8);
        UUID earlier = fixtures.qcRun(HAEM_CHEM, test, runAt);
        fixtures.numericQcMeasurement(HAEM_CHEM, test, earlier, fixture.level2(), 15.92, runAt, userId(ADMIN));
    }

    private void endLot(UUID lot, Instant validTo) {
        jdbc.sql("UPDATE qc_lot SET valid_to = :to WHERE id = :id")
                .param("to", SqlFixtures.utc(validTo))
                .param("id", lot)
                .update();
    }

    // ---- requests and assertions ----

    private static String query(String test, LocalDate d0, UUID lot) {
        return "department=haem-chem&test=" + test + "&" + period(d0, 14) + (lot == null ? "" : "&lot=" + lot);
    }

    /** The precision series of the test (or the lot) over the 14 days from {@code d0}. */
    private JsonNode precision(String test, LocalDate d0, UUID lot) throws Exception {
        return metricOk(HAEM_CHEM_HEAD, "qc.precision", query(test, d0, lot)).at("/value/qcPrecision");
    }

    /** The Levey-Jennings data of the lot over the same 14 days (readings measured in the period). */
    private JsonNode leveyJennings(UUID lot, LocalDate d0) throws Exception {
        MvcResult result = getAs(
                HAEM_CHEM_HEAD,
                LEVEY_JENNINGS + "?lot=" + lot + "&from=" + at(d0, 0) + "&to=" + at(d0.plusDays(14), 0));
        assertThat(result.getResponse().getStatus())
                .as(result.getResponse().getContentAsString())
                .isEqualTo(200);
        return json(result);
    }

    private static JsonNode pointOfRun(JsonNode chart, UUID run) {
        for (JsonNode point : chart.get("points")) {
            if (point.get("runId").asString().equals(run.toString())) {
                return point;
            }
        }
        throw new AssertionError("no reading of run " + run);
    }

    /**
     * The count invariant against the unchanged Levey-Jennings data: the chart shows every reading of the lot,
     * {@code n + excludedRejected} of them, of which exactly {@code excludedRejected} belong to rejected runs, and the
     * others give the series' statistics.
     */
    private static void assertMatchesTheChart(JsonNode series, JsonNode chart) {
        JsonNode points = chart.get("points");
        long n = series.get("n").asLong();
        long excluded = series.get("excludedRejected").asLong();
        assertThat(chart.at("/lot/id").asString()).isEqualTo(series.get("lotId").asString());
        assertThat((long) points.size())
                .as("n + excludedRejected = the readings charted")
                .isEqualTo(n + excluded);
        List<BigDecimal> kept = new ArrayList<>();
        long rejected = 0;
        for (JsonNode point : points) {
            if (point.get("runStatus").asString().equals("REJECTED")) {
                rejected++;
            } else {
                kept.add(point.get("value").decimalValue());
            }
        }
        assertThat(rejected).as("the readings of rejected runs").isEqualTo(excluded);
        Descriptive expected = Descriptive.of(kept);
        assertThat(n).isEqualTo(expected.n());
        assertThat(nullable(series, "mean")).isEqualTo(expected.mean());
        assertThat(nullable(series, "sd")).isEqualTo(expected.sd());
        assertThat(nullable(series, "cvPercent")).isEqualTo(expected.cvPercent());
    }

    private static Double nullable(JsonNode series, String field) {
        JsonNode value = series.get(field);
        return value.isNull() ? null : value.asDouble();
    }

    private static void assertStatistics(JsonNode series, long n, long excluded, double mean, double sd, double cv) {
        assertThat(series.get("n").asLong()).as("n").isEqualTo(n);
        assertThat(series.get("excludedRejected").asLong())
                .as("excludedRejected")
                .isEqualTo(excluded);
        assertThat(series.get("mean").asDouble()).as("mean").isCloseTo(mean, within(EXACT));
        assertThat(series.get("sd").asDouble()).as("sd").isCloseTo(sd, within(EXACT));
        assertThat(series.get("cvPercent").asDouble()).as("cvPercent").isCloseTo(cv, within(EXACT));
    }

    private static List<UUID> lotIds(JsonNode series) {
        List<UUID> ids = new ArrayList<>();
        series.forEach(lot -> ids.add(UUID.fromString(lot.get("lotId").asString())));
        return ids;
    }

    private void assertPreparing(MvcResult read) throws Exception {
        assertThat(read.getResponse().getStatus())
                .as(read.getResponse().getContentAsString())
                .isEqualTo(503);
        assertThat(read.getResponse().getHeader(HttpHeaders.RETRY_AFTER))
                .isEqualTo(Long.toString(QcReadiness.RETRY_AFTER.toSeconds()));
        assertThat(json(read).get("title").asString()).isEqualTo(QcPreparingException.TITLE);
        assertThat(read.getResponse().getContentAsString()).doesNotContain("excludedRejected");
    }
}
