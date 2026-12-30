package gy.gov.moh.nphrl.labplatform.qc.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import gy.gov.moh.nphrl.labplatform.SqlFixtures;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.Permission;
import gy.gov.moh.nphrl.labplatform.qc.QcPostEvaluationHook;
import gy.gov.moh.nphrl.labplatform.qc.QcPreparationState;
import gy.gov.moh.nphrl.labplatform.qc.QcPreparingException;
import gy.gov.moh.nphrl.labplatform.qc.QcReadiness;
import gy.gov.moh.nphrl.labplatform.qc.QcSyntheticCorrectiveActions;
import java.time.Duration;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

/**
 * The post-evaluation phase as a committed, versioned fact (plan S2.6b, Codex review round 3), in a context of its own
 * with a test hook at version 1, as with the synthetic seed. A QC read answers only from a snapshot that shows the
 * test's backfill checkpoint at the current post-evaluation version. An evaluation through the API, which never runs
 * the hooks or writes that version, can therefore not make a snapshot look complete: when the backfill unit's hook has
 * failed (its retry delay), an API evaluation commits the rejected run as OPEN, and a read takes its snapshot then,
 * that read is refused (503) even after the unit, with its corrective action, commits and QC becomes READY. A fresh
 * read shows the run CLOSED with the action. Covered for the run, the runs list and the Levey-Jennings data.
 */
@Import(QcPostEvaluationPhaseIT.PhaseHook.class)
class QcPostEvaluationPhaseIT extends QcApiSupport {

    private static final String TEXT = "Re-ran the controls with a fresh vial (synthetic, test only).";

    /** A version-1 hook: fails its next unit or records an action on day 0 of the armed test. */
    @TestConfiguration(proxyBeanMethods = false)
    static class PhaseHook {

        static final AtomicReference<UUID> FAIL_NEXT = new AtomicReference<>();
        static final AtomicReference<UUID> CLOSE_DAY_0 = new AtomicReference<>();
        static final AtomicReference<UUID> RECORDED_BY = new AtomicReference<>();

        @Bean
        QcPostEvaluationHook versionOneHook() {
            return new QcPostEvaluationHook() {

                @Override
                public int version() {
                    return 1;
                }

                @Override
                public void afterEvaluated(
                        UUID departmentId, UUID testDefinitionId, QcSyntheticCorrectiveActions actions) {
                    if (FAIL_NEXT.compareAndSet(testDefinitionId, null)) {
                        throw new IllegalStateException("injected failure in the post-evaluation phase (test only)");
                    }
                    if (testDefinitionId.equals(CLOSE_DAY_0.get())) {
                        actions.recordOnOpenSyntheticRuns(departmentId, testDefinitionId, 0, RECORDED_BY.get(), TEXT);
                    }
                }
            };
        }
    }

    @Autowired
    private QcEntryService entry;

    @Autowired
    private QcReviewService review;

    @Autowired
    private QcEvaluationService evaluation;

    @Autowired
    private QcReadinessSwitch.Switch readiness;

    @Autowired
    private QcBackfill backfill;

    @AfterEach
    void restore() {
        entry.beforeReadinessCheckForTests(null);
        review.beforeReadinessCheckForTests(null);
        readiness.release();
        PhaseHook.FAIL_NEXT.set(null);
        PhaseHook.CLOSE_DAY_0.set(null);
    }

    @Test
    void getQcRunRefusesASnapshotTakenAfterAnApiEvaluationBeforeThePhase() throws Exception {
        Planted planted = apiEvaluatedAheadOfThePhase();

        MvcResult read = readWhileThePhaseCommits(QC_RUNS + "/" + planted.run(), false, planted);

        assertRefused(read);
        JsonNode fresh = json(getAs(HAEM_CHEM_ENTRY, QC_RUNS + "/" + planted.run()));
        assertThat(fresh.get("status").asString() + "/"
                        + fresh.get("reviewState").asString())
                .isEqualTo("REJECTED/CLOSED");
    }

    @Test
    void listQcRunsRefusesASnapshotTakenAfterAnApiEvaluationBeforeThePhase() throws Exception {
        Planted planted = apiEvaluatedAheadOfThePhase();
        String path = QC_RUNS + "?department=haem-chem&test=" + planted.test().code();

        MvcResult read = readWhileThePhaseCommits(path, false, planted);

        assertRefused(read);
        assertThat(json(getAs(HAEM_CHEM_ENTRY, path)).at("/items/0/reviewState").asString())
                .isEqualTo("CLOSED");
    }

    @Test
    void leveyJenningsRefusesASnapshotTakenAfterAnApiEvaluationBeforeThePhase() throws Exception {
        Planted planted = apiEvaluatedAheadOfThePhase();
        String path = "/api/v1/qc/levey-jennings?lot=" + planted.lot();

        MvcResult read = readWhileThePhaseCommits(path, true, planted);

        assertRefused(read);
        JsonNode point = json(getAs(HAEM_CHEM_ENTRY, path)).at("/points/0");
        assertThat(point.get("reviewState").asString()).isEqualTo("CLOSED");
        assertThat(point.at("/correctiveActions/0/action").asString()).isEqualTo(TEXT);
    }

    /** A test with a checkpoint at the current version is served; an API entry never writes the version. */
    @Test
    void anApiEntryNeverWritesThePostEvaluationVersion() throws Exception {
        QcTest test = numericTest(HAEM_CHEM);
        UUID level1 = numericLot(test, 1);
        UUID run = id(enterRun(HAEM_CHEM_ENTRY, test, T, java.util.List.of(reading(level1, 101))));

        assertThat(getAs(HAEM_CHEM_ENTRY, QC_RUNS + "/" + run).getResponse().getStatus())
                .as("entered and evaluated through the API, but its post-evaluation phase never ran")
                .isEqualTo(503);
        assertThat(count("SELECT count(*) FROM qc_backfill_progress WHERE test_definition_id = :id", test.id()))
                .isZero();

        unit(test);

        assertThat(count(
                        "SELECT post_evaluation_version FROM qc_backfill_progress WHERE test_definition_id = :id",
                        test.id()))
                .isOne();
        assertThat(getAs(HAEM_CHEM_ENTRY, QC_RUNS + "/" + run).getResponse().getStatus())
                .isEqualTo(200);
        addReading(HAEM_CHEM_ENTRY, test, run, reading(numericLot(test, 2), 200));
        assertThat(getAs(HAEM_CHEM_ENTRY, QC_RUNS + "/" + run).getResponse().getStatus())
                .as("a later entry keeps the test's completed phase")
                .isEqualTo(200);
    }

    // ---- helpers ----

    private record Planted(QcTest test, UUID lot, UUID run) {}

    /**
     * A raw run breaking 1-3s; its backfill unit fails in the hook (the unit rolls back: the backfill's retry delay);
     * then an evaluation through the API commits it as REJECTED with an OPEN review, with no phase.
     */
    private Planted apiEvaluatedAheadOfThePhase() {
        await().atMost(Duration.ofSeconds(120)).until(() -> backfill.state() == QcPreparationState.READY);
        QcTest test = numericTest(HAEM_CHEM);
        UUID level1 = numericLot(test, 1);
        SqlFixtures fixtures = new SqlFixtures(jdbc);
        UUID run = fixtures.qcRun(HAEM_CHEM, test.id(), T);
        fixtures.numericQcMeasurement(HAEM_CHEM, test.id(), run, level1, 104, T, userId(ADMIN));

        PhaseHook.FAIL_NEXT.set(test.id());
        assertThat(org.assertj.core.api.Assertions.catchThrowable(() -> unit(test)))
                .as("the hook failed, so the unit rolled back")
                .isNotNull();
        AccessContextHolder.callInDepartmentTask(
                HAEM_CHEM,
                "qc-api-evaluation-test",
                Set.of(Permission.QC_ENTER),
                () -> evaluation.reevaluate(HAEM_CHEM, test.id()));
        assertThat(count("SELECT count(*) FROM qc_measurement WHERE qc_run_id = :id AND evaluated_at IS NULL", run))
                .as("every reading is evaluated now")
                .isZero();
        assertThat(jdbc.sql("SELECT status || '/' || review_state FROM qc_run WHERE id = :id")
                        .param("id", run)
                        .query(String.class)
                        .single())
                .isEqualTo("REJECTED/OPEN");
        return new Planted(test, level1, run);
    }

    /**
     * While QC reads as PREPARING, GETs {@code path} on another thread and pauses it just before its readiness check
     * (its snapshot is taken by then: evaluated, the run OPEN, no phase); meanwhile the backfill unit commits with the
     * hook closing the run, and QC becomes READY; then lets the GET finish.
     */
    private MvcResult readWhileThePhaseCommits(String path, boolean chart, Planted planted) throws Exception {
        readiness.force(QcPreparationState.PREPARING);
        CountDownLatch atCheck = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicBoolean once = new AtomicBoolean();
        Runnable pause = () -> {
            if (once.compareAndSet(false, true)) {
                atCheck.countDown();
                try {
                    release.await(30, TimeUnit.SECONDS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
            }
        };
        if (chart) {
            review.beforeReadinessCheckForTests(pause);
        } else {
            entry.beforeReadinessCheckForTests(pause);
        }
        String token = tokenFor(HAEM_CHEM_ENTRY);
        ExecutorService threads = Executors.newSingleThreadExecutor();
        try {
            Future<MvcResult> read = threads.submit(() -> getWithToken(token, path));
            assertThat(atCheck.await(30, TimeUnit.SECONDS)).isTrue();

            PhaseHook.RECORDED_BY.set(userId(HAEM_CHEM_HEAD));
            PhaseHook.CLOSE_DAY_0.set(planted.test().id());
            unit(planted.test());
            readiness.release();
            assertThat(backfill.state()).isEqualTo(QcPreparationState.READY);
            release.countDown();

            return read.get(30, TimeUnit.SECONDS);
        } finally {
            release.countDown();
            threads.shutdownNow();
        }
    }

    /** The backfill unit of {@code test}: evaluation, hooks and checkpoint in one transaction. */
    private void unit(QcTest test) {
        AccessContextHolder.callInSystemScope(
                "qc-phase-test", () -> evaluation.backfill(new QcTestKey(test.departmentId(), test.id())));
    }

    private void assertRefused(MvcResult read) throws Exception {
        assertThat(read.getResponse().getStatus())
                .as(read.getResponse().getContentAsString())
                .isEqualTo(503);
        assertThat(read.getResponse().getHeader(HttpHeaders.RETRY_AFTER))
                .isEqualTo(Long.toString(QcReadiness.RETRY_AFTER.toSeconds()));
        assertThat(json(read).get("title").asString()).isEqualTo(QcPreparingException.TITLE);
        assertThat(read.getResponse().getContentAsString()).doesNotContain("OPEN");
    }

    private long count(String sql, UUID id) {
        return jdbc.sql(sql).param("id", id).query(Long.class).single();
    }
}
