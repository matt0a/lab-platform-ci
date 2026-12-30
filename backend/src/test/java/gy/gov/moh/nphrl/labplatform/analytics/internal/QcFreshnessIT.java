package gy.gov.moh.nphrl.labplatform.analytics.internal;

import static gy.gov.moh.nphrl.labplatform.analytics.internal.MetricsApiSupport.NewResult.qualitative;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;

import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.qc.internal.QcWriteResult;
import java.time.LocalDate;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

/**
 * QC freshness (plan S2.5): QC entry, a re-evaluation that changes a run's status and a corrective-action closure (no
 * result writes, so no rollup version changes) are each visible on the very next metric, dashboard and hub (S2.10a)
 * request, also
 * when a request was in flight across the change. The in-flight request is held with latches right after its QC SQL
 * has read the old state (a spy on {@link QcMetricsJdbc}, no hook in production code), the change commits, the held
 * request completes with the old figures, and the next requests must show the new ones: nothing may have kept the old
 * figures (D29: QC metrics are never cached).
 */
class QcFreshnessIT extends MetricsApiSupport {

    private ExecutorService threads;

    @BeforeEach
    void startThreads() {
        threads = Executors.newFixedThreadPool(2);
    }

    @AfterEach
    void stopThreads() {
        threads.shutdownNow();
    }

    @Test
    void qcEntryIsVisibleOnTheNextRequestsAfterAnOverlappingOne() throws Exception {
        LocalDate d0 = nextWindow();
        Fixture fixture = fixture(d0);
        String query = query(fixture, d0);

        JsonNode overlapping = overlapping(
                () -> metricOk(HAEM_CHEM_HEAD, "qc.status", query),
                () -> run(
                        HAEM_CHEM_ENTRY,
                        HAEM_CHEM,
                        fixture.test(),
                        at(d0.plusDays(1), 8),
                        reading(fixture.lot(), "5.6", at(d0.plusDays(1), 8))));

        assertThat(runs(overlapping, "runs"))
                .as("the held request read the old state")
                .isEqualTo(1);
        assertThat(runs(metricOk(HAEM_CHEM_HEAD, "qc.status", query), "runs")).isEqualTo(2);
        assertThat(runs(metricOk(HAEM_CHEM_HEAD, "qc.status", query), "rejected"))
                .isEqualTo(1);
        assertThat(dashboardRejected(d0)).isEqualTo(1);
    }

    @Test
    void aReEvaluationThatChangesARunsStatusIsVisibleOnTheNextRequests() throws Exception {
        LocalDate d0 = nextWindow();
        Fixture fixture = fixture(d0);
        QcWriteResult warning = run(
                HAEM_CHEM_ENTRY,
                HAEM_CHEM,
                fixture.test(),
                at(d0.plusDays(1), 8),
                reading(fixture.lot(), "5.33", at(d0.plusDays(1), 8)));
        String query = query(fixture, d0);
        assertThat(runs(metricOk(HAEM_CHEM_HEAD, "qc.status", query), "warning"))
                .isEqualTo(1);
        // A corrected value (as a data fix would make), then the re-evaluation that takes the run out of WARNING.
        jdbc.sql("UPDATE qc_measurement SET value_numeric = 5.0 WHERE id = :id")
                .param("id", warning.readingIds().getFirst())
                .update();

        JsonNode overlapping = overlapping(() -> dashboardOk(HAEM_CHEM_HEAD, "haem-chem", period(d0, 14)), () -> {
            reevaluate(HAEM_CHEM_HEAD, HAEM_CHEM, fixture.test());
            return null;
        });

        assertThat(entry(overlapping.get("kpis"), "qc.status", null)
                        .at("/qc/result/value/qcStatus/warning")
                        .asLong())
                .as("the held dashboard read the old state")
                .isEqualTo(1);
        JsonNode next = metricOk(HAEM_CHEM_HEAD, "qc.status", query);
        assertThat(runs(next, "warning")).isZero();
        assertThat(runs(next, "accepted")).isEqualTo(2);
        assertThat(entry(
                                dashboardOk(HAEM_CHEM_HEAD, "haem-chem", period(d0, 14))
                                        .get("kpis"),
                                "qc.status",
                                null)
                        .at("/qc/result/value/qcStatus/warning")
                        .asLong())
                .isZero();
    }

    @Test
    void aCorrectiveActionClosureIsVisibleOnTheNextRequests() throws Exception {
        LocalDate d0 = nextWindow();
        Fixture fixture = fixture(d0);
        QcWriteResult rejected = run(
                HAEM_CHEM_ENTRY,
                HAEM_CHEM,
                fixture.test(),
                at(d0.plusDays(1), 8),
                reading(fixture.lot(), "5.6", at(d0.plusDays(1), 8)));
        String query = query(fixture, d0);
        assertThat(runs(metricOk(HAEM_CHEM_HEAD, "qc.status", query), "reviewOpen"))
                .isEqualTo(1);

        JsonNode overlapping = overlapping(
                () -> metricOk(HAEM_CHEM_HEAD, "qc.status", query),
                () -> closeReview(HAEM_CHEM_HEAD, rejected.runId()));

        assertThat(runs(overlapping, "reviewOpen")).isEqualTo(1);
        JsonNode next = metricOk(HAEM_CHEM_HEAD, "qc.status", query);
        assertThat(runs(next, "reviewOpen")).isZero();
        assertThat(runs(next, "reviewClosed")).isEqualTo(1);
        assertThat(runs(next, "rejected"))
                .as("closing a review does not change the derived status")
                .isEqualTo(1);
        JsonNode dashboard = dashboardOk(DIRECTOR, "haem-chem", period(d0, 14));
        assertThat(entry(dashboard.get("kpis"), "qc.status", null)
                        .at("/qc/result/value/qcStatus/reviewClosed")
                        .asLong())
                .isEqualTo(1);
    }

    // ---- the Director hub (S2.10a): the hub request S2.5 could only name ----

    @Test
    void qcEntryIsVisibleOnTheNextHubRequestAfterAnOverlappingOne() throws Exception {
        LocalDate d0 = nextWindow();
        Fixture fixture = fixture(d0);

        JsonNode held = overlapping(
                () -> hubQc(d0),
                () -> run(
                        HAEM_CHEM_ENTRY,
                        HAEM_CHEM,
                        fixture.test(),
                        at(d0.plusDays(1), 8),
                        reading(fixture.lot(), "5.6", at(d0.plusDays(1), 8))));

        assertThat(held.at("/runs/runs").asLong())
                .as("the held hub read the old state")
                .isEqualTo(1);
        assertThat(held.get("lastViolation").isNull())
                .as("one snapshot: the held hub's last violation is of the same old state")
                .isTrue();
        JsonNode next = hubQc(d0);
        assertThat(next.at("/runs/runs").asLong()).isEqualTo(2);
        assertThat(next.get("openRejectedRuns").asLong()).isEqualTo(1);
        assertThat(next.at("/lastViolation/rules").toString()).contains("1-3s");
    }

    @Test
    void aReEvaluationThatChangesARunsStatusIsVisibleOnTheNextHubRequest() throws Exception {
        LocalDate d0 = nextWindow();
        Fixture fixture = fixture(d0);
        QcWriteResult warning = run(
                HAEM_CHEM_ENTRY,
                HAEM_CHEM,
                fixture.test(),
                at(d0.plusDays(1), 8),
                reading(fixture.lot(), "5.33", at(d0.plusDays(1), 8)));
        assertThat(hubQc(d0).at("/runs/warning").asLong()).isEqualTo(1);
        jdbc.sql("UPDATE qc_measurement SET value_numeric = 5.0 WHERE id = :id")
                .param("id", warning.readingIds().getFirst())
                .update();

        JsonNode held = overlapping(() -> hubQc(d0), () -> {
            reevaluate(HAEM_CHEM_HEAD, HAEM_CHEM, fixture.test());
            return null;
        });

        assertThat(held.at("/runs/warning").asLong())
                .as("the held hub read the old state")
                .isEqualTo(1);
        assertThat(held.at("/lastViolation/rules").toString()).contains("1-2s");
        JsonNode next = hubQc(d0);
        assertThat(next.at("/runs/warning").asLong()).isZero();
        assertThat(next.at("/runs/accepted").asLong()).isEqualTo(2);
        assertThat(next.get("lastViolation").isNull())
                .as("no reading of the period is flagged any more")
                .isTrue();
    }

    @Test
    void aCorrectiveActionClosureIsVisibleOnTheNextHubRequest() throws Exception {
        LocalDate d0 = nextWindow();
        Fixture fixture = fixture(d0);
        QcWriteResult rejected = run(
                HAEM_CHEM_ENTRY,
                HAEM_CHEM,
                fixture.test(),
                at(d0.plusDays(1), 8),
                reading(fixture.lot(), "5.6", at(d0.plusDays(1), 8)));
        assertThat(hubQc(d0).get("openRejectedRuns").asLong()).isEqualTo(1);

        JsonNode held = overlapping(() -> hubQc(d0), () -> closeReview(HAEM_CHEM_HEAD, rejected.runId()));

        assertThat(held.get("openRejectedRuns").asLong()).isEqualTo(1);
        JsonNode next = hubQc(d0);
        assertThat(next.get("openRejectedRuns").asLong()).isZero();
        assertThat(next.at("/runs/reviewClosed").asLong()).isEqualTo(1);
        assertThat(next.at("/runs/rejected").asLong())
                .as("closing a review does not change the derived status")
                .isEqualTo(1);
    }

    /**
     * S2.10a review (Codex round 1, BLOCKING): over a preset period, whose figures the metric cache stores, a hub held
     * after its snapshot began must not take a figure from the cache that another request stored meanwhile. Here a save
     * whose rollup recompute has not run yet (raw rows change, the rollup version does not) commits while the hub is
     * held, and a Director dashboard request loads and stores the turnaround time with that save under the unchanged
     * version. The held hub must still answer its own snapshot's turnaround time.
     */
    @Test
    void aHubOverAPresetPeriodTakesEveryFigureFromItsOwnSnapshotNotFromTheCache() throws Exception {
        LocalDate today = LocalDate.now(GUYANA);
        LocalDate yesterday = today.minusDays(1);
        // A new rollup version for Serology first, so no entry stored by an earlier test can answer.
        store(qualitative(SEROLOGY, "dengue_ns1", at(yesterday, 9), "POS", 4));
        String sameDays = "department=serology&from=" + today.minusDays(6) + "&to=" + today;
        long before = metricOk(DIRECTOR, "results.tat_median", sameDays)
                .at("/value/duration/n")
                .asLong();

        JsonNode held = overlapping(() -> hubOk("range=7d"), () -> {
            store(false, qualitative(SEROLOGY, "dengue_ns1", at(yesterday, 10), "NEG", 4));
            dashboardOk(DIRECTOR, "serology", "range=7d");
            return null;
        });

        try {
            assertThat(HubIT.department(held, "serology")
                            .at("/turnaroundMedian/value/duration/n")
                            .asLong())
                    .as("the held hub's own snapshot, not the figures stored in the cache while it was held")
                    .isEqualTo(before);
            assertThat(HubIT.department(hubOk("range=7d"), "serology")
                            .at("/turnaroundMedian/value/duration/n")
                            .asLong())
                    .as("the next hub sees the save")
                    .isEqualTo(before + 1);
        } finally {
            AccessContextHolder.runInSystemScope(
                    "metrics-test", () -> rollups.recompute(SEROLOGY, testId(SEROLOGY, "dengue_ns1"), yesterday));
        }
    }

    private JsonNode hubOk(String query) throws Exception {
        MvcResult result = getAs(DIRECTOR, HubIT.HUB + "?" + query);
        assertThat(result.getResponse().getStatus())
                .as(result.getResponse().getContentAsString())
                .isEqualTo(200);
        return json(result);
    }

    /** The Haem/Chem QC section of the Director's hub over the fixture's 14 days. */
    private JsonNode hubQc(LocalDate d0) throws Exception {
        MvcResult result = getAs(DIRECTOR, HubIT.HUB + "?" + period(d0, 14));
        assertThat(result.getResponse().getStatus())
                .as(result.getResponse().getContentAsString())
                .isEqualTo(200);
        JsonNode qc = HubIT.department(json(result), "haem-chem").get("qc");
        assertThat(qc.get("available").asBoolean()).isTrue();
        return qc;
    }

    /**
     * Runs {@code request} on another thread, holds it right after its QC status SQL has read, runs {@code change}
     * (which commits), releases the request and returns its answer.
     */
    private <T> T overlapping(Callable<T> request, Callable<?> change) throws Exception {
        CountDownLatch read = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicBoolean first = new AtomicBoolean(true);
        doAnswer(invocation -> {
                    Object counts = invocation.callRealMethod();
                    if (first.getAndSet(false)) {
                        read.countDown();
                        assertThat(release.await(60, TimeUnit.SECONDS)).isTrue();
                    }
                    return counts;
                })
                .when(qcMetricsJdbc)
                .runStatus(any(), any(), any(), any(), any());
        Future<T> held = threads.submit(request);
        assertThat(read.await(60, TimeUnit.SECONDS))
                .as("the request reached the QC SQL")
                .isTrue();
        try {
            change.call();
        } finally {
            release.countDown();
        }
        return held.get(60, TimeUnit.SECONDS);
    }

    record Fixture(String test, UUID lot) {}

    /** A fresh Haem/Chem test with one level (5.0 ± 0.15) and one accepted run on day 0. */
    private Fixture fixture(LocalDate d0) {
        String test = newNumericTest(HAEM_CHEM);
        UUID lot = numericLot(HAEM_CHEM, test, 1, "FRS-L1", "5.0", "0.15", at(d0.minusDays(30), 0));
        run(HAEM_CHEM_ENTRY, HAEM_CHEM, test, at(d0, 8), reading(lot, "5.0", at(d0, 8)));
        return new Fixture(test, lot);
    }

    private static String query(Fixture fixture, LocalDate d0) {
        return "department=haem-chem&test=" + fixture.test() + "&" + period(d0, 14);
    }

    private long dashboardRejected(LocalDate d0) throws Exception {
        JsonNode dashboard = dashboardOk(HAEM_CHEM_ENTRY, "haem-chem", period(d0, 14));
        return entry(dashboard.get("kpis"), "qc.status", null)
                .at("/qc/result/value/qcStatus/rejected")
                .asLong();
    }

    private static long runs(JsonNode metric, String field) {
        return metric.at("/value/qcStatus/" + field).asLong();
    }
}
