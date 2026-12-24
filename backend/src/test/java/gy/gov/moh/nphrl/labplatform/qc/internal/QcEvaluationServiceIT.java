package gy.gov.moh.nphrl.labplatform.qc.internal;

import static gy.gov.moh.nphrl.labplatform.LockWaits.advisoryWaiters;
import static gy.gov.moh.nphrl.labplatform.LockWaits.awaitBlocked;
import static gy.gov.moh.nphrl.labplatform.LockWaits.awaitBlockedBy;
import static gy.gov.moh.nphrl.labplatform.LockWaits.backendPid;
import static gy.gov.moh.nphrl.labplatform.SqlFixtures.utc;
import static gy.gov.moh.nphrl.labplatform.qc.internal.QcRunRowLocks.bumpRunVersion;
import static gy.gov.moh.nphrl.labplatform.qc.internal.QcRunRowLocks.bumpRunVersionAndHoldIt;
import static gy.gov.moh.nphrl.labplatform.qc.internal.QcRunRowLocks.openTransaction;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import gy.gov.moh.nphrl.labplatform.DepartmentIsolationIT;
import gy.gov.moh.nphrl.labplatform.SqlFixtures;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.Permission;
import gy.gov.moh.nphrl.labplatform.qc.internal.QcEvaluationService.NewReading;
import gy.gov.moh.nphrl.labplatform.qc.internal.QcEvaluationService.NewRun;
import gy.gov.moh.nphrl.labplatform.qc.internal.evaluation.QcEvaluator;
import gy.gov.moh.nphrl.labplatform.shared.Problems.FieldError;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.http.ProblemDetail;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.ErrorResponseException;

/**
 * Serialised QC evaluation and the run review life cycle (plan S2.3a) on PostgreSQL 17 with the whole application:
 * the per-test advisory lock under concurrent entry (ordered with the lock queue and latches), complete-history
 * re-evaluation including late and out-of-order readings, every review transition, closure racing evaluation, the
 * stale-version retry, and the department filter, permissions, scopes and write guard.
 *
 * <p>Each test creates its own test definition and lots with plain SQL, so tests never see each other's QC history.
 * Lot targets are chosen so values read as z-scores: level 1 has mean 100 and SD 1, level 2 mean 200 and SD 1.
 */
@ExtendWith(OutputCaptureExtension.class)
class QcEvaluationServiceIT extends DepartmentIsolationIT {

    private static final Instant T = Instant.parse("2026-10-01T12:00:00Z");
    private static final Duration WAIT = Duration.ofSeconds(30);

    /** The seed's lock expression (SeedJdbc.lockQcTest), byte for byte: the service must queue behind it. */
    private static final String SEED_LOCK_SQL = """
            SELECT pg_advisory_xact_lock(
                hashtextextended('qc:' || CAST(:department AS text) || ':' || CAST(:test AS text), 0))
            """;

    @Autowired
    private QcEvaluationService service;

    @Autowired
    private DataSource dataSource;

    @Autowired
    private TransactionTemplate transactions;

    private ExecutorService threads;

    /** Checks that run once every worker of the test has really ended (see {@link #stopThreads}). */
    private final List<SqlStep> afterWorkersEnded = new ArrayList<>();

    @BeforeEach
    void startThreads() {
        threads = Executors.newFixedThreadPool(4);
    }

    /**
     * Waits, bounded, for every worker to END, in every outcome: a test's holders are released before this runs (its
     * try-with-resources has closed them), so a worker that was waiting on one goes on and finishes. A worker still
     * running after {@link #WAIT} fails the test loudly: interrupting it would not end a PostgreSQL statement, and a
     * cancelled {@code Future} says nothing about its thread. Only then do the test's own after-checks run.
     */
    @AfterEach
    void stopThreads() throws Exception {
        threads.shutdown();
        if (!threads.awaitTermination(WAIT.toSeconds(), TimeUnit.SECONDS)) {
            threads.shutdownNow();
            boolean endedAfterInterrupt = threads.awaitTermination(5, TimeUnit.SECONDS);
            throw new AssertionError("a worker of the test was still running " + WAIT.toSeconds()
                    + " s after it (ended once interrupted: " + endedAfterInterrupt + ")");
        }
        for (SqlStep check : afterWorkersEnded) {
            check.run();
        }
    }

    // ---- concurrency under the per-test lock ----

    @Nested
    class ConcurrentEntry {

        /**
         * Two runs, each with one level-1 reading above +2 SD, entered concurrently: both wait behind the lock, then
         * commit in a chosen order. Whatever the order, the later reading (by measured_at) carries 2-2s.
         */
        @ParameterizedTest(name = "later reading committed first: {0}")
        @ValueSource(booleans = {true, false})
        void twoSameLevelReadingsInDifferentRunsGive22sOnTheLaterOne(boolean laterFirst) throws Exception {
            UUID test = newTest(HAEM_CHEM);
            UUID level1 = numericLot(HAEM_CHEM, test, 1);
            NewRun earlier = run(HAEM_CHEM, test, T, NewReading.numeric(level1, z(1, "2.5"), T));
            NewRun later = run(
                    HAEM_CHEM,
                    test,
                    T.plusSeconds(86_400),
                    NewReading.numeric(level1, z(1, "2.5"), T.plusSeconds(86_400)));

            List<QcWriteResult> results = inLockOrder(
                    HAEM_CHEM,
                    test,
                    as(HAEM_CHEM_ENTRY, () -> service.createRun(laterFirst ? later : earlier)),
                    as(HAEM_CHEM_ENTRY, () -> service.createRun(laterFirst ? earlier : later)));
            QcWriteResult earlierResult = laterFirst ? results.get(1) : results.get(0);
            QcWriteResult laterResult = laterFirst ? results.get(0) : results.get(1);

            assertThat(violations(laterResult.readingIds().getFirst())).containsExactlyInAnyOrder("1-2s", "2-2s");
            assertThat(violations(earlierResult.readingIds().getFirst())).containsExactly("1-2s");
            assertThat(runState(laterResult.runId())).isEqualTo("REJECTED/OPEN");
            assertThat(runState(earlierResult.runId())).isEqualTo("WARNING/NONE");
        }

        /** The same pair released together by a latch, with no imposed order: the result is the same. */
        @RepeatedTest(3)
        void latchReleasedReadingsGiveTheSameResult() throws Exception {
            UUID test = newTest(HAEM_CHEM);
            UUID level1 = numericLot(HAEM_CHEM, test, 1);
            NewRun earlier = run(HAEM_CHEM, test, T, NewReading.numeric(level1, z(1, "2.5"), T));
            NewRun later = run(
                    HAEM_CHEM,
                    test,
                    T.plusSeconds(86_400),
                    NewReading.numeric(level1, z(1, "2.5"), T.plusSeconds(86_400)));
            CountDownLatch go = new CountDownLatch(1);

            Future<QcWriteResult> a = threads.submit(() -> {
                go.await();
                return as(HAEM_CHEM_ENTRY, () -> service.createRun(earlier)).get();
            });
            Future<QcWriteResult> b = threads.submit(() -> {
                go.await();
                return as(HAEM_CHEM_ENTRY, () -> service.createRun(later)).get();
            });
            go.countDown();
            QcWriteResult earlierResult = a.get(WAIT.toSeconds(), TimeUnit.SECONDS);
            QcWriteResult laterResult = b.get(WAIT.toSeconds(), TimeUnit.SECONDS);

            assertThat(violations(laterResult.readingIds().getFirst())).containsExactlyInAnyOrder("1-2s", "2-2s");
            assertThat(violations(earlierResult.readingIds().getFirst())).containsExactly("1-2s");
            assertThat(runState(laterResult.runId())).isEqualTo("REJECTED/OPEN");
            assertThat(runState(earlierResult.runId())).isEqualTo("WARNING/NONE");
        }

        /**
         * L1 and L2 of one run added concurrently, in either commit order: the within-run rule lands on the later
         * reading (L2, measured 5 minutes after L1) and the run is rejected.
         */
        @ParameterizedTest(name = "L1 z {0}, L2 z {1} -> {2} (L2 committed first: {3})")
        @CsvSource({"2.5,  2.5, 2-2s, false", "2.5,  2.5, 2-2s, true", "2.5, -2.5, R-4s, false", "2.5, -2.5, R-4s, true"
        })
        void l1AndL2OfOneRunGiveTheWithinRunRule(String z1, String z2, String rule, boolean l2First) throws Exception {
            UUID test = newTest(HAEM_CHEM);
            UUID level1 = numericLot(HAEM_CHEM, test, 1);
            UUID level2 = numericLot(HAEM_CHEM, test, 2);
            UUID run = new SqlFixtures(jdbc).qcRun(HAEM_CHEM, test, T);
            NewReading l1 = NewReading.numeric(level1, z(1, z1), T);
            NewReading l2 = NewReading.numeric(level2, z(2, z2), T.plusSeconds(300));

            List<QcWriteResult> results = inLockOrder(
                    HAEM_CHEM,
                    test,
                    as(HAEM_CHEM_ENTRY, () -> service.addReading(run, l2First ? l2 : l1)),
                    as(HAEM_CHEM_ENTRY, () -> service.addReading(run, l2First ? l1 : l2)));
            UUID l1Id = (l2First ? results.get(1) : results.get(0)).readingIds().getFirst();
            UUID l2Id = (l2First ? results.get(0) : results.get(1)).readingIds().getFirst();

            assertThat(violations(l2Id)).containsExactlyInAnyOrder("1-2s", rule);
            assertThat(violations(l1Id)).containsExactly("1-2s");
            assertThat(runState(run)).isEqualTo("REJECTED/OPEN");
        }
    }

    // ---- late and out-of-order readings ----

    @Nested
    class OutOfOrderEntry {

        @Test
        void anL1MeasuredBeforeL2ButEnteredAfterItPutsTheRuleOnL2() {
            UUID test = newTest(HAEM_CHEM);
            UUID level1 = numericLot(HAEM_CHEM, test, 1);
            UUID level2 = numericLot(HAEM_CHEM, test, 2);
            QcWriteResult first = as(
                            HAEM_CHEM_ENTRY,
                            () -> service.createRun(run(
                                    HAEM_CHEM, test, T, NewReading.numeric(level2, z(2, "2.5"), T.plusSeconds(300)))))
                    .get();
            UUID l2 = first.readingIds().getFirst();
            assertThat(violations(l2)).containsExactly("1-2s");
            assertThat(runState(first.runId())).isEqualTo("WARNING/NONE");
            long l2Version = version("qc_measurement", l2);

            QcWriteResult second = as(
                            HAEM_CHEM_ENTRY,
                            () -> service.addReading(first.runId(), NewReading.numeric(level1, z(1, "2.5"), T)))
                    .get();
            UUID l1 = second.readingIds().getFirst();

            assertThat(violations(l2)).containsExactlyInAnyOrder("1-2s", "2-2s");
            assertThat(violations(l1)).containsExactly("1-2s");
            assertThat(version("qc_measurement", l2)).isEqualTo(l2Version + 1);
            assertThat(second.evaluation().changedReadingIds()).containsExactly(l1, l2);
            assertThat(runState(first.runId())).isEqualTo("REJECTED/OPEN");
            assertThat(second.evaluation().run(first.runId()).orElseThrow())
                    .extracting(QcRunChange::transition, QcRunChange::rejectRulesAdded)
                    .containsExactly(QcReviewTransition.OPENED, Set.of(QcViolation.RULE_2_2S));
        }

        @Test
        void anL1MeasuredAfterL2TakesTheRuleItselfAndL2IsNotRewritten() {
            UUID test = newTest(HAEM_CHEM);
            UUID level1 = numericLot(HAEM_CHEM, test, 1);
            UUID level2 = numericLot(HAEM_CHEM, test, 2);
            QcWriteResult first = as(
                            HAEM_CHEM_ENTRY,
                            () -> service.createRun(
                                    run(HAEM_CHEM, test, T, NewReading.numeric(level2, z(2, "-2.5"), T))))
                    .get();
            UUID l2 = first.readingIds().getFirst();
            long l2Version = version("qc_measurement", l2);

            QcWriteResult second = as(
                            HAEM_CHEM_ENTRY,
                            () -> service.addReading(
                                    first.runId(), NewReading.numeric(level1, z(1, "2.5"), T.plusSeconds(600))))
                    .get();
            UUID l1 = second.readingIds().getFirst();

            assertThat(violations(l1)).containsExactlyInAnyOrder("1-2s", "R-4s");
            assertThat(violations(l2)).containsExactly("1-2s");
            assertThat(version("qc_measurement", l2)).isEqualTo(l2Version);
            assertThat(second.evaluation().changedReadingIds()).containsExactly(l1);
            assertThat(runState(first.runId())).isEqualTo("REJECTED/OPEN");
        }

        @Test
        void reevaluatingAnUnchangedHistoryWritesNothing() {
            UUID test = newTest(HAEM_CHEM);
            UUID level1 = numericLot(HAEM_CHEM, test, 1);
            QcWriteResult created = as(
                            HAEM_CHEM_ENTRY,
                            () -> service.createRun(
                                    run(HAEM_CHEM, test, T, NewReading.numeric(level1, z(1, "3.5"), T))))
                    .get();
            UUID reading = created.readingIds().getFirst();
            long readingVersion = version("qc_measurement", reading);
            long runVersion = version("qc_run", created.runId());

            QcEvaluationOutcome again = as(HAEM_CHEM_ENTRY, () -> service.reevaluate(HAEM_CHEM, test))
                    .get();

            assertThat(again.readingsEvaluated()).isEqualTo(1);
            assertThat(again.changedReadingIds()).isEmpty();
            assertThat(again.runChanges()).isEmpty();
            assertThat(version("qc_measurement", reading)).isEqualTo(readingVersion);
            assertThat(version("qc_run", created.runId())).isEqualTo(runVersion);
        }
    }

    // ---- timestamps at database precision ----

    /**
     * PostgreSQL stores microseconds. A reading evaluated with finer precision than it is stored with would be ordered
     * differently once reloaded, so re-evaluating with no new data would move rules, statuses and reviews.
     */
    @Nested
    class TimestampPrecision {

        private final Instant sixHundredNanos = T.plusNanos(600);
        private final Instant nineHundredNanos = T.plusNanos(900);

        @Test
        void successiveReadingsOfOneLevelWithinAMicrosecondKeepTheirEvaluationOnReevaluation() {
            UUID test = newTest(HAEM_CHEM);
            UUID level1 = numericLot(HAEM_CHEM, test, 1);
            QcWriteResult a = as(
                            HAEM_CHEM_ENTRY,
                            () -> service.createRun(run(
                                    HAEM_CHEM,
                                    test,
                                    sixHundredNanos,
                                    NewReading.numeric(level1, z(1, "2.5"), sixHundredNanos))))
                    .get();
            QcWriteResult b = as(
                            HAEM_CHEM_ENTRY,
                            () -> service.createRun(run(
                                    HAEM_CHEM,
                                    test,
                                    nineHundredNanos,
                                    NewReading.numeric(level1, z(1, "2.5"), nineHundredNanos))))
                    .get();
            UUID readingA = a.readingIds().getFirst();
            UUID readingB = b.readingIds().getFirst();

            assertReevaluationChangesNothing(test);

            // Both are stored at the same microsecond, so the id decides: the later id completes the 2-2s pair.
            assertThat(measuredAt(readingA)).isEqualTo(T);
            assertThat(measuredAt(readingB)).isEqualTo(T);
            boolean aFirst = QcEvaluator.ID_ORDER.compare(readingA, readingB) < 0;
            assertThat(violations(aFirst ? readingB : readingA)).containsExactlyInAnyOrder("1-2s", "2-2s");
            assertThat(violations(aFirst ? readingA : readingB)).containsExactly("1-2s");
            assertThat(runState((aFirst ? b : a).runId())).isEqualTo("REJECTED/OPEN");
            assertThat(runState((aFirst ? a : b).runId())).isEqualTo("WARNING/NONE");
        }

        @Test
        void twoLevelsOfOneRunWithinAMicrosecondKeepTheirEvaluationOnReevaluation() {
            UUID test = newTest(HAEM_CHEM);
            UUID level1 = numericLot(HAEM_CHEM, test, 1);
            UUID level2 = numericLot(HAEM_CHEM, test, 2);
            QcWriteResult first = as(
                            HAEM_CHEM_ENTRY,
                            () -> service.createRun(run(
                                    HAEM_CHEM,
                                    test,
                                    sixHundredNanos,
                                    NewReading.numeric(level1, z(1, "2.5"), sixHundredNanos))))
                    .get();
            QcWriteResult second = as(
                            HAEM_CHEM_ENTRY,
                            () -> service.addReading(
                                    first.runId(), NewReading.numeric(level2, z(2, "2.5"), nineHundredNanos)))
                    .get();
            UUID l1 = first.readingIds().getFirst();
            UUID l2 = second.readingIds().getFirst();

            assertReevaluationChangesNothing(test);

            boolean l1First = QcEvaluator.ID_ORDER.compare(l1, l2) < 0;
            assertThat(violations(l1First ? l2 : l1)).containsExactlyInAnyOrder("1-2s", "2-2s");
            assertThat(violations(l1First ? l1 : l2)).containsExactly("1-2s");
            assertThat(runState(first.runId())).isEqualTo("REJECTED/OPEN");
        }

        @Test
        void aRunTimeFinerThanAMicrosecondIsTruncatedToTheMicrosecond() {
            UUID test = newTest(HAEM_CHEM);
            UUID level1 = numericLot(HAEM_CHEM, test, 1);

            UUID run = as(
                            HAEM_CHEM_ENTRY,
                            () -> service.createRun(run(
                                    HAEM_CHEM,
                                    test,
                                    nineHundredNanos,
                                    NewReading.numeric(level1, z(1, "3.5"), nineHundredNanos))))
                    .get()
                    .runId();

            assertThat(jdbc.sql("SELECT run_at FROM qc_run WHERE id = :id")
                            .param("id", run)
                            .query(java.time.OffsetDateTime.class)
                            .single()
                            .toInstant())
                    .isEqualTo(T);
            assertReevaluationChangesNothing(test);
        }

        /** A new transaction re-reads the stored history: no evaluation, status, review or version may move. */
        private void assertReevaluationChangesNothing(UUID test) {
            String before = storedEvaluation(test);

            QcEvaluationOutcome again = as(HAEM_CHEM_ENTRY, () -> service.reevaluate(HAEM_CHEM, test))
                    .get();

            assertThat(again.changedReadingIds()).isEmpty();
            assertThat(again.runChanges()).isEmpty();
            assertThat(storedEvaluation(test)).isEqualTo(before);
        }

        private Instant measuredAt(UUID readingId) {
            return jdbc.sql("SELECT measured_at FROM qc_measurement WHERE id = :id")
                    .param("id", readingId)
                    .query(java.time.OffsetDateTime.class)
                    .single()
                    .toInstant();
        }

        /** Every evaluation, status, review and version of the test's readings and runs, as one comparable text. */
        private String storedEvaluation(UUID test) {
            return jdbc.sql("""
                            SELECT coalesce((SELECT string_agg(concat_ws('|', id, z_score, violations, evaluated_at,
                                                               version), ';' ORDER BY id)
                                               FROM qc_measurement WHERE test_definition_id = :test), '')
                                   || '#'
                                   || coalesce((SELECT string_agg(concat_ws('|', id, status, review_state,
                                                                  review_changed_at, version), ';' ORDER BY id)
                                                  FROM qc_run WHERE test_definition_id = :test), '')
                            """).param("test", test).query(String.class).single();
        }
    }

    // ---- review life cycle ----

    @Nested
    class ReviewLifeCycle {

        @Test
        void aRejectedRunOpensItsReview() {
            UUID test = newTest(HAEM_CHEM);
            UUID level1 = numericLot(HAEM_CHEM, test, 1);

            QcWriteResult result = as(
                            HAEM_CHEM_ENTRY,
                            () -> service.createRun(
                                    run(HAEM_CHEM, test, T, NewReading.numeric(level1, z(1, "3.5"), T))))
                    .get();

            assertThat(violations(result.readingIds().getFirst())).containsExactlyInAnyOrder("1-2s", "1-3s");
            assertThat(runState(result.runId())).isEqualTo("REJECTED/OPEN");
            assertThat(reviewChangedAt(result.runId())).isNotNull();
            assertThat(result.evaluation().run(result.runId()).orElseThrow())
                    .isEqualTo(new QcRunChange(
                            result.runId(),
                            QcRunStatus.ACCEPTED,
                            QcRunStatus.REJECTED,
                            QcReviewState.NONE,
                            QcReviewState.OPEN,
                            QcReviewTransition.OPENED,
                            Set.of(QcViolation.RULE_1_3S)));
        }

        @Test
        void openThenCloseThenReopenedByALaterRuleKeepingTheHistory() {
            UUID test = newTest(HAEM_CHEM);
            UUID level1 = numericLot(HAEM_CHEM, test, 1);
            UUID level2 = numericLot(HAEM_CHEM, test, 2);
            QcWriteResult created = as(
                            HAEM_CHEM_ENTRY,
                            () -> service.createRun(
                                    run(HAEM_CHEM, test, T, NewReading.numeric(level1, z(1, "3.5"), T))))
                    .get();
            UUID run = created.runId();
            assertThat(runState(run)).isEqualTo("REJECTED/OPEN");

            QcRunChange closed = as(
                            HAEM_CHEM_HEAD,
                            () -> service.recordCorrectiveAction(run, "Recalibrated and re-ran the controls (test).")
                                    .change())
                    .get();
            assertThat(closed.transition()).isEqualTo(QcReviewTransition.CLOSED);
            assertThat(runState(run)).isEqualTo("REJECTED/CLOSED");
            Instant closedAt = reviewChangedAt(run);

            QcWriteResult later = as(
                            HAEM_CHEM_ENTRY,
                            () -> service.addReading(run, NewReading.numeric(level2, z(2, "-2.5"), T.plusSeconds(300))))
                    .get();

            assertThat(runState(run)).isEqualTo("REJECTED/OPEN");
            assertThat(later.evaluation().reopenedRunIds()).containsExactly(run);
            assertThat(later.evaluation().run(run).orElseThrow())
                    .extracting(QcRunChange::previousReview, QcRunChange::transition, QcRunChange::rejectRulesAdded)
                    .containsExactly(QcReviewState.CLOSED, QcReviewTransition.REOPENED, Set.of(QcViolation.RULE_R_4S));
            assertThat(reviewChangedAt(run)).isAfter(closedAt);
            // The earlier finding is kept alongside the new one.
            assertThat(violations(created.readingIds().getFirst())).containsExactlyInAnyOrder("1-2s", "1-3s");
            assertThat(violations(later.readingIds().getFirst())).containsExactlyInAnyOrder("1-2s", "R-4s");
        }

        @Test
        void aClosedRunWithoutANewRuleStaysClosedAndIsNotWritten() {
            UUID test = newTest(HAEM_CHEM);
            UUID level1 = numericLot(HAEM_CHEM, test, 1);
            UUID run = as(
                            HAEM_CHEM_ENTRY,
                            () -> service.createRun(
                                    run(HAEM_CHEM, test, T, NewReading.numeric(level1, z(1, "3.5"), T))))
                    .get()
                    .runId();
            as(
                            HAEM_CHEM_HEAD,
                            () -> service.recordCorrectiveAction(run, "Recalibrated and re-ran the controls (test).")
                                    .change())
                    .get();
            long closedVersion = version("qc_run", run);

            QcWriteResult next = as(
                            HAEM_CHEM_ENTRY,
                            () -> service.createRun(run(
                                    HAEM_CHEM,
                                    test,
                                    T.plusSeconds(86_400),
                                    NewReading.numeric(level1, z(1, "0.4"), T.plusSeconds(86_400)))))
                    .get();

            assertThat(runState(run)).isEqualTo("REJECTED/CLOSED");
            assertThat(version("qc_run", run)).isEqualTo(closedVersion);
            assertThat(next.evaluation().run(run)).isEmpty();
        }

        /**
         * A late reading between two +2.5 SD readings breaks their 2-2s: the later run is no longer rejected. While
         * OPEN its review returns to NONE; while CLOSED it stays CLOSED.
         */
        @ParameterizedTest(name = "closed before the late reading: {0}")
        @ValueSource(booleans = {false, true})
        void aRunThatStopsBeingRejected(boolean closedFirst) {
            UUID test = newTest(HAEM_CHEM);
            UUID level1 = numericLot(HAEM_CHEM, test, 1);
            as(
                            HAEM_CHEM_ENTRY,
                            () -> service.createRun(
                                    run(HAEM_CHEM, test, T, NewReading.numeric(level1, z(1, "2.5"), T))))
                    .get();
            Instant day3 = T.plusSeconds(2 * 86_400);
            UUID rejected = as(
                            HAEM_CHEM_ENTRY,
                            () -> service.createRun(
                                    run(HAEM_CHEM, test, day3, NewReading.numeric(level1, z(1, "2.5"), day3))))
                    .get()
                    .runId();
            assertThat(runState(rejected)).isEqualTo("REJECTED/OPEN");
            if (closedFirst) {
                as(
                                HAEM_CHEM_HEAD,
                                () -> service.recordCorrectiveAction(
                                                rejected, "Recalibrated and re-ran the controls (test).")
                                        .change())
                        .get();
            }

            Instant day2 = T.plusSeconds(86_400);
            QcWriteResult late = as(
                            HAEM_CHEM_ENTRY,
                            () -> service.createRun(
                                    run(HAEM_CHEM, test, day2, NewReading.numeric(level1, z(1, "0.1"), day2))))
                    .get();

            QcRunChange change = late.evaluation().run(rejected).orElseThrow();
            assertThat(change.status()).isEqualTo(QcRunStatus.WARNING);
            if (closedFirst) {
                assertThat(runState(rejected)).isEqualTo("WARNING/CLOSED");
                assertThat(change.transition()).isEqualTo(QcReviewTransition.UNCHANGED);
            } else {
                assertThat(runState(rejected)).isEqualTo("WARNING/NONE");
                assertThat(change.transition()).isEqualTo(QcReviewTransition.CLEARED);
            }
        }

        @Test
        void aKitControlMismatchOpensTheReview() {
            UUID test = newTest(SEROLOGY);
            UUID positive = kitLot(SEROLOGY, test, "Positive control", "POS");
            UUID negative = kitLot(SEROLOGY, test, "Negative control", "NEG");

            QcWriteResult result = as(
                            SEROLOGY_ENTRY,
                            () -> service.createRun(run(
                                    SEROLOGY,
                                    test,
                                    T,
                                    NewReading.categorical(positive, "NEG", T),
                                    NewReading.categorical(negative, "NEG", T))))
                    .get();

            assertThat(violations(result.readingIds().get(0))).containsExactly("KIT_CONTROL_MISMATCH");
            assertThat(violations(result.readingIds().get(1))).isEmpty();
            assertThat(runState(result.runId())).isEqualTo("REJECTED/OPEN");
        }

        /**
         * S3.13 U4a5, row 18 (D107): the HIV Ag/Ab ELISA's four limit controls with the antigen positive control on its
         * limit (0.900, above 0.900 required) save a REJECTED run with KIT_LIMIT on level 4 only, no z-scores, and an
         * open review; a run with every control inside its limit is ACCEPTED with no review.
         */
        @Test
        void anAntigenPositiveControlOnItsKitLimitRejectsTheRunAndOpensTheReview() {
            UUID test = newTest(SEROLOGY);
            UUID ncMean = limitLot(SEROLOGY, test, 1, "Negative control mean", "BELOW", "0.150");
            UUID highestNc = limitLot(SEROLOGY, test, 2, "Highest negative control", "BELOW", "0.170");
            UUID abPc = limitLot(SEROLOGY, test, 3, "Antibody positive control", "ABOVE", "0.900");
            UUID agPc = limitLot(SEROLOGY, test, 4, "Antigen positive control", "ABOVE", "0.900");

            QcWriteResult valid = as(
                            SEROLOGY_ENTRY,
                            () -> service.createRun(run(
                                    SEROLOGY,
                                    test,
                                    T,
                                    NewReading.numeric(ncMean, new BigDecimal("0.149"), T),
                                    NewReading.numeric(highestNc, new BigDecimal("0.169"), T),
                                    NewReading.numeric(abPc, new BigDecimal("0.901"), T),
                                    NewReading.numeric(agPc, new BigDecimal("0.901"), T))))
                    .get();
            Instant next = T.plus(1, java.time.temporal.ChronoUnit.DAYS);
            QcWriteResult rejected = as(
                            SEROLOGY_ENTRY,
                            () -> service.createRun(run(
                                    SEROLOGY,
                                    test,
                                    next,
                                    NewReading.numeric(ncMean, new BigDecimal("0.065"), next),
                                    NewReading.numeric(highestNc, new BigDecimal("0.080"), next),
                                    NewReading.numeric(abPc, new BigDecimal("2.100"), next),
                                    NewReading.numeric(agPc, new BigDecimal("0.900"), next))))
                    .get();

            assertThat(runState(valid.runId())).isEqualTo("ACCEPTED/NONE");
            assertThat(valid.readingIds())
                    .allSatisfy(reading -> assertThat(violations(reading)).isEmpty());
            assertThat(runState(rejected.runId())).isEqualTo("REJECTED/OPEN");
            assertThat(violations(rejected.readingIds().get(3))).containsExactly("KIT_LIMIT");
            for (int i = 0; i < 3; i++) {
                assertThat(violations(rejected.readingIds().get(i)))
                        .as("level %d", i + 1)
                        .isEmpty();
            }
            assertThat(jdbc.sql("""
                            SELECT count(*) FROM qc_measurement
                             WHERE test_definition_id = :test
                               AND (z_score IS NOT NULL OR evaluated_at IS NULL OR control_type <> 'LIMIT')
                            """).param("test", test).query(Long.class).single())
                    .as("every reading is an evaluated limit reading without a z-score")
                    .isZero();
        }

        @Test
        void closingARunWhoseReviewIsNotOpenIs409AndChangesNothing() {
            UUID test = newTest(HAEM_CHEM);
            UUID level1 = numericLot(HAEM_CHEM, test, 1);
            UUID accepted = as(
                            HAEM_CHEM_ENTRY,
                            () -> service.createRun(
                                    run(HAEM_CHEM, test, T, NewReading.numeric(level1, z(1, "0.3"), T))))
                    .get()
                    .runId();
            Instant day2 = T.plusSeconds(86_400);
            UUID rejected = as(
                            HAEM_CHEM_ENTRY,
                            () -> service.createRun(
                                    run(HAEM_CHEM, test, day2, NewReading.numeric(level1, z(1, "-3.2"), day2))))
                    .get()
                    .runId();
            as(
                            HAEM_CHEM_HEAD,
                            () -> service.recordCorrectiveAction(
                                            rejected, "Recalibrated and re-ran the controls (test).")
                                    .change())
                    .get();
            long acceptedVersion = version("qc_run", accepted);
            long closedVersion = version("qc_run", rejected);

            assertThatThrownBy(() -> as(
                                    HAEM_CHEM_HEAD,
                                    () -> service.recordCorrectiveAction(
                                                    accepted, "Recalibrated and re-ran the controls (test).")
                                            .change())
                            .get())
                    .satisfies(thrown -> assertProblem(thrown, 409, QcEvaluationService.NOT_OPEN_TITLE));
            assertThatThrownBy(() -> as(
                                    HAEM_CHEM_HEAD,
                                    () -> service.recordCorrectiveAction(
                                                    rejected, "Recalibrated and re-ran the controls (test).")
                                            .change())
                            .get())
                    .satisfies(thrown -> assertProblem(thrown, 409, QcEvaluationService.NOT_OPEN_TITLE));

            assertThat(runState(accepted)).isEqualTo("ACCEPTED/NONE");
            assertThat(runState(rejected)).isEqualTo("REJECTED/CLOSED");
            assertThat(version("qc_run", accepted)).isEqualTo(acceptedVersion);
            assertThat(version("qc_run", rejected)).isEqualTo(closedVersion);
        }

        /**
         * Closing the review and an evaluation that adds a new reject rule to the same run, queued on the lock in a
         * chosen order: the outcome is fixed by that order. Close first, then the new rule reopens the run; the new
         * rule first (review still OPEN), then the close stands.
         */
        @ParameterizedTest(name = "close first: {0}")
        @ValueSource(booleans = {true, false})
        void closureRacingEvaluationIsDeterministic(boolean closeFirst) throws Exception {
            UUID test = newTest(HAEM_CHEM);
            UUID level1 = numericLot(HAEM_CHEM, test, 1);
            UUID level2 = numericLot(HAEM_CHEM, test, 2);
            UUID run = as(
                            HAEM_CHEM_ENTRY,
                            () -> service.createRun(
                                    run(HAEM_CHEM, test, T, NewReading.numeric(level1, z(1, "3.5"), T))))
                    .get()
                    .runId();
            Supplier<Object> close = as(
                    HAEM_CHEM_HEAD,
                    () -> service.recordCorrectiveAction(run, "Recalibrated and re-ran the controls (test).")
                            .change());
            Supplier<Object> evaluate = as(
                    HAEM_CHEM_ENTRY,
                    () -> service.addReading(run, NewReading.numeric(level2, z(2, "-2.5"), T.plusSeconds(300))));

            List<Object> results =
                    inLockOrder(HAEM_CHEM, test, closeFirst ? close : evaluate, closeFirst ? evaluate : close);

            QcWriteResult evaluated = (QcWriteResult) (closeFirst ? results.get(1) : results.get(0));
            QcRunChange change = evaluated.evaluation().run(run).orElseThrow();
            assertThat(change.rejectRulesAdded()).containsExactly(QcViolation.RULE_R_4S);
            if (closeFirst) {
                assertThat(change.transition()).isEqualTo(QcReviewTransition.REOPENED);
                assertThat(runState(run)).isEqualTo("REJECTED/OPEN");
            } else {
                assertThat(change.transition()).isEqualTo(QcReviewTransition.UNCHANGED);
                assertThat(((QcRunChange) results.get(1)).transition()).isEqualTo(QcReviewTransition.CLOSED);
                assertThat(runState(run)).isEqualTo("REJECTED/CLOSED");
            }
        }
    }

    // ---- optimistic locking ----

    /**
     * A writer that bypasses the QC lock (here: a raw UPDATE of the run's version) makes the service's write stale.
     * The interfering transaction holds the run's row lock until the service's UPDATE waits on it, then commits, so
     * the service's {@code WHERE version = ?} matches no row.
     */
    @Nested
    class StaleVersions {

        @Test
        void aStaleVersionIsRetriedOnce(CapturedOutput output) throws Exception {
            RawHistory raw = rawRejectedHistory();

            try (Connection interferer = bumpRunVersionAndHoldIt(dataSource, raw.runId())) {
                Future<QcEvaluationOutcome> evaluation =
                        threads.submit(() -> as(HAEM_CHEM_ENTRY, () -> service.reevaluate(HAEM_CHEM, raw.testId()))
                                .get());
                awaitBlockedBy(jdbc, interferer, WAIT);
                interferer.commit();

                QcEvaluationOutcome outcome = evaluation.get(WAIT.toSeconds(), TimeUnit.SECONDS);
                assertThat(outcome.changedReadingIds()).containsExactly(raw.readingId());
            }

            assertThat(violations(raw.readingId())).containsExactlyInAnyOrder("1-2s", "1-3s");
            assertThat(runState(raw.runId())).isEqualTo("REJECTED/OPEN");
            assertThat(version("qc_run", raw.runId())).isEqualTo(2); // the interferer's update, then the retry's
            assertThat(output.getOut()).containsOnlyOnce("QC write met a stale version; retrying it once");
            assertThat(output.getOut()).doesNotContain("stale version again");
        }

        /**
         * The retry meets a second stale version: 409, and nothing written. Each attempt is paused AFTER it has read the
         * run and BEFORE it writes it, and only then is the run's version changed under it, so no two sessions ever
         * contend for anything (code review of the shared run, round 2; as
         * {@code QcRunsApiIT.aSecondStaleVersionIs409AndWritesNothing} pauses its retry).
         *
         * <p><b>The pause</b> is a row lock the test holds on the reading. An attempt takes the per-test QC lock, reads
         * the readings and the runs, evaluates in memory, then writes in one flush: the reading first, then the run with
         * its version check. So an attempt that waits on the reading's row with its {@code update qc_measurement} has
         * read the run and not written it; the test waits for exactly that statement. If the flush wrote the run first,
         * the version change would wait on the attempt, and the test fails at that wait instead of passing.
         *
         * <p><b>The limits</b> belong to the database (code review of the shared run, round 3). The version changes and
         * the retry's pause run on the test's own thread under a {@code lock_timeout} local to their transaction
         * ({@link #STEP_LIMIT}); a timeout fails the test naming the step, and the statement is over when it does. The
         * gate's wait for the QC lock has the same kind of limit ({@link #WAIT}). The evaluation is the one worker that
         * must be a thread: when the test ends, in any outcome, its holders are closed first, and
         * {@link #stopThreads} waits for the evaluation to end before checking that the run's and the reading's rows
         * and the per-test QC lock are free and that nobody waits for that lock.
         *
         * <p><b>The gate</b> hands the retry to the test in true order. A session queued on a row lock must still wake
         * up to take the row once its holder has gone, and a newcomer that finds the row free does not wait for it; a
         * session queued on an advisory lock is given the lock by the releasing session itself. So the retry is held at
         * the per-test QC lock (QcTestLock: transaction-scoped, taken by every attempt before its read) by a gate queued
         * there behind the first attempt, while the retry's pause takes the reading's row with nobody else asking. Do
         * not simplify the gate away: the hand-over of an advisory lock to its first waiter is done by PostgreSQL's lock
         * manager, while a row whose last locker has aborted is free for any newcomer, so a pause queued on the row alone
         * could lose the row to the retry.
         *
         * <ol>
         *   <li>The first attempt waits at the first pause; the run's version changes (the first stale version).
         *   <li>The gate asks for the per-test QC lock and queues behind the first attempt.
         *   <li>The first pause is let go: the first attempt writes, meets the stale run and rolls back; the gate is given
         *       the QC lock; the retry queues behind the gate, before its read.
         *   <li>The retry's pause takes the reading's row: nobody else asks for it.
         *   <li>The gate is let go: the retry reads, evaluates and waits at the retry's pause; the run's version changes
         *       again (the second stale version).
         *   <li>The retry's pause is let go: the retry meets the stale run, and the answer is 409.
         * </ol>
         */
        @Test
        void aSecondStaleVersionIs409AndNothingIsWritten(CapturedOutput output) throws Exception {
            RawHistory raw = rawRejectedHistory();
            afterWorkersEnded.add(() -> assertNothingLeftOn(raw));

            // Resources close in reverse: on a failure the first pause, then the gate, then the retry's pause are let
            // go.
            try (Connection retryPause = openTransaction(dataSource);
                    Connection gate = openTransaction(dataSource);
                    Connection firstPause = holdReadingRow(dataSource, raw.readingId())) {
                Future<QcEvaluationOutcome> evaluation =
                        threads.submit(() -> as(HAEM_CHEM_ENTRY, () -> service.reevaluate(HAEM_CHEM, raw.testId()))
                                .get());
                // 1. The first attempt holds the QC lock, has read the run and waits to write its reading.
                awaitBlockedBy(jdbc, firstPause, UPDATE_READING, 1, WAIT);
                changeRunVersionNow(raw.runId());

                // 2. The gate queues on the QC lock behind the first attempt; its wait ends after WAIT at the latest.
                int gatePid = backendPid(gate);
                limitLockWaits(gate, WAIT);
                Future<?> gateTaken = threads.submit(() -> {
                    takeQcLock(gate, raw.testId());
                    return null;
                });
                awaitBlocked(jdbc, gatePid, WAIT);

                // 3. The first attempt writes, meets the stale run and rolls back; the gate is given the QC lock; the
                // retry queues behind the gate before its read.
                firstPause.commit();
                gateTaken.get(WAIT.toSeconds(), TimeUnit.SECONDS);
                awaitBlockedBy(jdbc, gate, QC_LOCK, 1, WAIT);
                assertThat(output.getOut())
                        .as("the first attempt met the stale version and the retry began")
                        .containsOnlyOnce("QC write met a stale version; retrying it once");

                // 4. The retry's pause takes the reading's row: nobody else asks for it now.
                lockReadingRowNow(retryPause, raw.readingId());

                // 5. The retry reads (one version on), evaluates and waits to write its reading.
                gate.commit();
                awaitBlockedBy(jdbc, retryPause, UPDATE_READING, 1, WAIT);
                changeRunVersionNow(raw.runId());

                // 6. The retry writes, meets the stale run again: 409.
                retryPause.commit();
                assertThatThrownBy(() -> evaluation.get(WAIT.toSeconds(), TimeUnit.SECONDS))
                        .satisfies(thrown -> assertProblem(thrown, 409, QcEvaluationService.STALE_TITLE));
            }

            assertThat(output.getOut()).containsOnlyOnce("QC write met a stale version again; answered 409");
            assertThat(evaluatedAt(raw.readingId())).isNull();
            assertThat(runState(raw.runId())).isEqualTo("ACCEPTED/NONE");
            assertThat(version("qc_run", raw.runId()))
                    .as("the two version changes only")
                    .isEqualTo(2);
        }

        /** Inside the caller's transaction (S2.6a, S2.6b) that transaction is lost: 409 at once, never a retry. */
        @Test
        void aStaleVersionInsideTheCallersTransactionIs409WithoutARetry(CapturedOutput output) throws Exception {
            RawHistory raw = rawRejectedHistory();

            try (Connection interferer = bumpRunVersionAndHoldIt(dataSource, raw.runId())) {
                Future<QcEvaluationOutcome> evaluation = threads.submit(() -> as(
                                HAEM_CHEM_ENTRY,
                                () -> transactions.execute(status -> service.reevaluate(HAEM_CHEM, raw.testId())))
                        .get());
                awaitBlockedBy(jdbc, interferer, WAIT);
                interferer.commit();

                assertThatThrownBy(() -> evaluation.get(WAIT.toSeconds(), TimeUnit.SECONDS))
                        .satisfies(thrown -> assertProblem(thrown, 409, QcEvaluationService.STALE_TITLE));
            }

            assertThat(output.getOut()).doesNotContain("retrying it once");
            assertThat(evaluatedAt(raw.readingId())).isNull();
            assertThat(runState(raw.runId())).isEqualTo("ACCEPTED/NONE");
            assertThat(version("qc_run", raw.runId())).isEqualTo(1); // the interferer only
        }

        /** A write joined to the caller's transaction commits or rolls back with it. */
        @Test
        void aWriteInsideTheCallersTransactionRollsBackWithIt() {
            UUID test = newTest(HAEM_CHEM);
            UUID level1 = numericLot(HAEM_CHEM, test, 1);
            UUID run = as(
                            HAEM_CHEM_ENTRY,
                            () -> service.createRun(
                                    run(HAEM_CHEM, test, T, NewReading.numeric(level1, z(1, "3.5"), T))))
                    .get()
                    .runId();

            as(
                            HAEM_CHEM_HEAD,
                            () -> transactions.execute(status -> {
                                QcRunChange closed = service.recordCorrectiveAction(
                                                run, "Recalibrated and re-ran the controls (test).")
                                        .change();
                                status.setRollbackOnly();
                                return closed;
                            }))
                    .get();

            assertThat(runState(run)).isEqualTo("REJECTED/OPEN");
        }
    }

    // ---- department filter, permissions, scopes and write guard ----

    @Nested
    class Scoping {

        @Test
        void creatingARunNeedsQcEnterInTheDepartment() {
            UUID test = newTest(HAEM_CHEM);
            UUID level1 = numericLot(HAEM_CHEM, test, 1);
            NewRun request = run(HAEM_CHEM, test, T, NewReading.numeric(level1, z(1, "0"), T));

            for (String user : List.of(SEROLOGY_ENTRY, SEROLOGY_HEAD, DIRECTOR, ADMIN)) {
                assertThatThrownBy(
                                () -> as(user, () -> service.createRun(request)).get())
                        .as(user)
                        .isInstanceOf(AccessDeniedException.class);
            }
            assertThat(runsOf(test)).isZero();
        }

        @Test
        void recordingReadingsNeedsASignedInUser() {
            UUID test = newTest(HAEM_CHEM);
            UUID level1 = numericLot(HAEM_CHEM, test, 1);
            NewRun request = run(HAEM_CHEM, test, T, NewReading.numeric(level1, z(1, "0"), T));

            assertThatThrownBy(() -> AccessContextHolder.callInDepartmentTask(
                            HAEM_CHEM, "qc-test", Set.of(Permission.QC_ENTER), () -> service.createRun(request)))
                    .isInstanceOf(AccessDeniedException.class);
            assertThatThrownBy(() -> service.createRun(request))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("No access scope");
            assertThat(runsOf(test)).isZero();
        }

        @Test
        void anotherDepartmentsRunIsNotFoundAndNotChanged() {
            UUID test = newTest(HAEM_CHEM);
            UUID level1 = numericLot(HAEM_CHEM, test, 1);
            UUID level2 = numericLot(HAEM_CHEM, test, 2);
            UUID run = as(
                            HAEM_CHEM_ENTRY,
                            () -> service.createRun(
                                    run(HAEM_CHEM, test, T, NewReading.numeric(level1, z(1, "3.5"), T))))
                    .get()
                    .runId();
            long version = version("qc_run", run);

            assertThatThrownBy(() -> as(
                                    SEROLOGY_ENTRY,
                                    () -> service.addReading(run, NewReading.numeric(level2, z(2, "0"), T)))
                            .get())
                    .satisfies(thrown -> assertProblem(thrown, 404, null));
            assertThatThrownBy(() -> as(
                                    SEROLOGY_HEAD,
                                    () -> service.recordCorrectiveAction(
                                                    run, "Recalibrated and re-ran the controls (test).")
                                            .change())
                            .get())
                    .satisfies(thrown -> assertProblem(thrown, 404, null));
            assertThatThrownBy(() -> as(
                                    HAEM_CHEM_ENTRY,
                                    () -> service.recordCorrectiveAction(
                                                    run, "Recalibrated and re-ran the controls (test).")
                                            .change())
                            .get())
                    .as("data entry has no QC_CORRECTIVE_ACTION")
                    .isInstanceOf(AccessDeniedException.class);
            assertThatThrownBy(() -> as(
                                    DIRECTOR,
                                    () -> service.recordCorrectiveAction(
                                                    run, "Recalibrated and re-ran the controls (test).")
                                            .change())
                            .get())
                    .isInstanceOf(AccessDeniedException.class);

            assertThat(readingsOf(test)).isOne();
            assertThat(runState(run)).isEqualTo("REJECTED/OPEN");
            assertThat(version("qc_run", run)).isEqualTo(version);
        }

        @Test
        void aLotOfAnotherTestOrDepartmentOrAWrongValueIs400AndWritesNothing() {
            UUID test = newTest(HAEM_CHEM);
            UUID level1 = numericLot(HAEM_CHEM, test, 1);
            // S2.6a: one reading per level and run, so the wrong-kind value is given for the other level.
            UUID level2 = numericLot(HAEM_CHEM, test, 2);
            UUID otherTestLot = numericLot(HAEM_CHEM, newTest(HAEM_CHEM), 1);
            UUID serologyLot = kitLot(SEROLOGY, newTest(SEROLOGY), "Positive control", "POS");

            assertThatThrownBy(() -> as(
                                    HAEM_CHEM_ENTRY,
                                    () -> service.createRun(run(
                                            HAEM_CHEM,
                                            test,
                                            T,
                                            NewReading.numeric(level1, z(1, "0"), T),
                                            NewReading.numeric(otherTestLot, z(1, "0"), T),
                                            NewReading.categorical(serologyLot, "POS", T),
                                            NewReading.categorical(level2, "POS", T))))
                            .get())
                    .satisfies(thrown ->
                            assertFieldErrors(thrown, "readings[1].lotId", "readings[2].lotId", "readings[3].value"));
            assertThatThrownBy(() -> as(HAEM_CHEM_ENTRY, () -> service.createRun(run(HAEM_CHEM, test, T)))
                            .get())
                    .satisfies(thrown -> assertFieldErrors(thrown, "readings"));

            assertThat(runsOf(test)).isZero();
            assertThat(readingsOf(test)).isZero();
        }

        @Test
        void reevaluationRunsInADepartmentTaskScopeOfItsOwnDepartmentOnly() {
            RawHistory raw = rawRejectedHistory();

            assertThatThrownBy(() -> AccessContextHolder.callInDepartmentTask(
                            SEROLOGY,
                            "qc-test",
                            Set.of(Permission.QC_ENTER),
                            () -> service.reevaluate(HAEM_CHEM, raw.testId())))
                    .isInstanceOf(AccessDeniedException.class);
            assertThatThrownBy(() -> AccessContextHolder.callInDepartmentTask(
                            HAEM_CHEM,
                            "qc-test",
                            Set.of(Permission.QC_READ),
                            () -> service.reevaluate(HAEM_CHEM, raw.testId())))
                    .isInstanceOf(AccessDeniedException.class);
            assertThat(evaluatedAt(raw.readingId())).isNull();

            QcEvaluationOutcome outcome = AccessContextHolder.callInDepartmentTask(
                    HAEM_CHEM,
                    "qc-test",
                    Set.of(Permission.QC_ENTER),
                    () -> service.reevaluate(HAEM_CHEM, raw.testId()));

            assertThat(outcome.changedReadingIds()).containsExactly(raw.readingId());
            assertThat(runState(raw.runId())).isEqualTo("REJECTED/OPEN");
        }

        /**
         * Naming another department's test under one's own department finds nothing (filter and the department
         * condition): nothing of the other department is evaluated or written.
         */
        @Test
        void reevaluatingAnotherDepartmentsTestUnderOwnDepartmentTouchesNothing() {
            DepartmentRows serology = departmentRows(SEROLOGY);
            long version = version("qc_measurement", serology.qcMeasurementId());

            QcEvaluationOutcome outcome = as(
                            HAEM_CHEM_ENTRY, () -> service.reevaluate(HAEM_CHEM, serology.testDefinitionId()))
                    .get();

            assertThat(outcome.readingsEvaluated()).isZero();
            assertThat(outcome.changedReadingIds()).isEmpty();
            assertThat(evaluatedAt(serology.qcMeasurementId())).isNull();
            assertThat(version("qc_measurement", serology.qcMeasurementId())).isEqualTo(version);
        }

        @Test
        void theServiceQueuesBehindTheSeedsLockExpression() throws Exception {
            UUID test = newTest(HAEM_CHEM);
            UUID level1 = numericLot(HAEM_CHEM, test, 1);

            try (Connection holder = holdSeedLock(HAEM_CHEM, test)) {
                Future<QcWriteResult> create = threads.submit(() -> as(
                                HAEM_CHEM_ENTRY,
                                () -> service.createRun(
                                        run(HAEM_CHEM, test, T, NewReading.numeric(level1, z(1, "0"), T))))
                        .get());
                awaitQcLockWaiters(HAEM_CHEM, test, 1);
                assertThat(create.isDone()).isFalse();
                assertThat(runsOf(test)).isZero();
                holder.commit();
                assertThat(create.get(WAIT.toSeconds(), TimeUnit.SECONDS).readingIds())
                        .hasSize(1);
            }
            assertThat(runsOf(test)).isOne();
        }
    }

    // ---- fixtures and helpers ----

    /** One rejected-looking reading (z = +3.5) and its run, written raw (unevaluated, run ACCEPTED) by plain SQL. */
    private RawHistory rawRejectedHistory() {
        UUID test = newTest(HAEM_CHEM);
        UUID level1 = numericLot(HAEM_CHEM, test, 1);
        SqlFixtures fixtures = new SqlFixtures(jdbc);
        UUID run = fixtures.qcRun(HAEM_CHEM, test, T);
        UUID reading = fixtures.numericQcMeasurement(HAEM_CHEM, test, run, level1, 103.5, T, userId(ADMIN));
        return new RawHistory(test, run, reading);
    }

    private record RawHistory(UUID testId, UUID runId, UUID readingId) {}

    /** The statement an attempt waits in when the test's pause holds the reading's row ({@code LockWaits} pattern). */
    private static final String UPDATE_READING = "%update qc_measurement%";

    /** The statement an attempt waits in when the gate holds the per-test QC lock ({@code QcTestLock}). */
    private static final String QC_LOCK = "%pg_advisory_xact_lock%";

    /** A connection with an open transaction that holds the reading's row lock until it commits or closes. */
    private static Connection holdReadingRow(DataSource dataSource, UUID readingId) throws SQLException {
        Connection connection = openTransaction(dataSource);
        try {
            lockReadingRow(connection, readingId);
        } catch (SQLException | RuntimeException failure) {
            connection.close();
            throw failure;
        }
        return connection;
    }

    /** Locks the reading's row in the connection's open transaction (waits while another session holds it). */
    private static void lockReadingRow(Connection connection, UUID readingId) throws SQLException {
        try (PreparedStatement lock =
                connection.prepareStatement("SELECT id FROM qc_measurement WHERE id = ? FOR UPDATE")) {
            lock.setObject(1, readingId);
            lock.executeQuery().close();
        }
    }

    /**
     * Takes the per-test QC lock of the test (Haem/Chem) in the connection's open transaction, with
     * {@code QcTestLock}'s byte-identical key; waits while another transaction holds it.
     */
    private static void takeQcLock(Connection connection, UUID testId) throws SQLException {
        try (PreparedStatement lock = connection.prepareStatement(
                "SELECT pg_advisory_xact_lock(hashtextextended('qc:' || CAST(? AS text) || ':' || CAST(? AS text), 0))")) {
            lock.setObject(1, HAEM_CHEM);
            lock.setObject(2, testId);
            lock.executeQuery().close();
        }
    }

    /** How long a step that nobody may contend for may wait for a lock (the database's {@code lock_timeout}). */
    private static final Duration STEP_LIMIT = Duration.ofSeconds(10);

    /** PostgreSQL's SQLSTATEs for a lock wait or a statement ended by its time limit. */
    private static final Set<String> TIMED_OUT = Set.of("55P03", "57014");

    /**
     * Locks the reading's row now, on the test's thread, in the connection's open transaction; nobody else may hold
     * it at this point, so the wait is limited to {@link #STEP_LIMIT} by the database.
     */
    private static void lockReadingRowNow(Connection connection, UUID readingId) throws SQLException {
        limitLockWaits(connection, STEP_LIMIT);
        failOnTimeout(() -> lockReadingRow(connection, readingId), "the retry's pause waited for the reading's row");
    }

    /**
     * Changes the run's version in a transaction of its own on the test's thread, committed at once. Its wait is
     * limited to {@link #STEP_LIMIT} by the database: an attempt that had already written the run would hold its row,
     * and the change would then wait; the test fails here, the statement over, instead of passing.
     */
    private void changeRunVersionNow(UUID runId) throws SQLException {
        try (Connection connection = openTransaction(dataSource)) {
            boolean committed = false;
            try {
                limitLockWaits(connection, STEP_LIMIT);
                failOnTimeout(
                        () -> bumpRunVersion(connection, runId),
                        "the run's version change waited: an attempt had written the run before its pause");
                connection.commit();
                committed = true;
            } finally {
                if (!committed) {
                    connection.rollback();
                }
            }
        }
    }

    /**
     * Limits, for the rest of the connection's open transaction, how long one statement may wait for a lock
     * ({@code lock_timeout}, local to the transaction: nothing of it is left on the pooled connection afterwards).
     */
    private static void limitLockWaits(Connection connection, Duration limit) throws SQLException {
        try (PreparedStatement set = connection.prepareStatement("SELECT set_config('lock_timeout', ?, true)")) {
            set.setString(1, limit.toMillis() + "ms");
            set.executeQuery().close();
        }
    }

    /** Runs {@code step}; a lock wait or statement ended by its time limit fails the test with {@code failure}. */
    private static void failOnTimeout(SqlStep step, String failure) throws SQLException {
        try {
            step.run();
        } catch (SQLException thrown) {
            if (TIMED_OUT.contains(thrown.getSQLState())) {
                throw new AssertionError(failure, thrown);
            }
            throw thrown;
        }
    }

    /**
     * Nothing of the test is left once its workers have ended: nobody waits for the test's per-test QC lock, and a
     * probe takes that lock ({@code pg_try_advisory_xact_lock}) and the run's and the reading's rows, then rolls back.
     * An attempt still open (it holds the QC lock from its start), a gate, a pause or a version change still holding
     * what it took, or a session still queued, fails the test. The probe waits up to 5 s for a row, so a short lock by
     * an unrelated listener does not count.
     */
    private void assertNothingLeftOn(RawHistory raw) throws SQLException {
        assertThat(advisoryWaiters(jdbc, "qc:" + HAEM_CHEM + ":" + raw.testId()))
                .as("sessions still waiting for the test's QC lock after the test")
                .isZero();
        try (Connection probe = openTransaction(dataSource)) {
            try {
                try (PreparedStatement lock =
                        probe.prepareStatement("SELECT pg_try_advisory_xact_lock(hashtextextended("
                                + "'qc:' || CAST(? AS text) || ':' || CAST(? AS text), 0))")) {
                    lock.setObject(1, HAEM_CHEM);
                    lock.setObject(2, raw.testId());
                    try (ResultSet taken = lock.executeQuery()) {
                        taken.next();
                        assertThat(taken.getBoolean(1))
                                .as("the test's QC lock was still held after the test")
                                .isTrue();
                    }
                }
                limitLockWaits(probe, Duration.ofSeconds(5));
                failOnTimeout(
                        () -> lockRow(probe, "SELECT id FROM qc_run WHERE id = ? FOR UPDATE", raw.runId()),
                        "the run's row was still locked after the test");
                failOnTimeout(
                        () -> lockReadingRow(probe, raw.readingId()),
                        "the reading's row was still locked after the test");
            } finally {
                probe.rollback();
            }
        }
    }

    private static void lockRow(Connection connection, String sql, UUID id) throws SQLException {
        try (PreparedStatement lock = connection.prepareStatement(sql)) {
            lock.setObject(1, id);
            lock.executeQuery().close();
        }
    }

    /** A JDBC step (a step limited by the database, or a check run after the workers have ended). */
    @FunctionalInterface
    private interface SqlStep {
        void run() throws SQLException;
    }

    private UUID newTest(UUID departmentId) {
        String code = "qcsvc" + Long.toString(System.nanoTime(), 36);
        return departmentId.equals(SEROLOGY)
                ? new SqlFixtures(jdbc).qualitativeTest(departmentId, code)
                : new SqlFixtures(jdbc).numericTest(departmentId, code, "mmol/L");
    }

    /** A numeric lot of {@code level}: target mean 100 x level, SD 1 (so a value is its z-score plus the mean). */
    private UUID numericLot(UUID departmentId, UUID test, int level) {
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO qc_lot (id, department_id, test_definition_id, control_type, level, lot_no,
                                            target_mean, target_sd, valid_from)
                        VALUES (:id, :department, :test, 'NUMERIC', :level, :lotNo, :mean, 1, :validFrom)
                        """)
                .param("id", id)
                .param("department", departmentId)
                .param("test", test)
                .param("level", level)
                .param("lotNo", "SVC-L" + level + "-" + id.toString().substring(0, 8))
                .param("mean", BigDecimal.valueOf(100L * level))
                .param("validFrom", utc(T.minusSeconds(30L * 86_400)))
                .update();
        return id;
    }

    private UUID kitLot(UUID departmentId, UUID test, String controlName, String expected) {
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO qc_lot (id, department_id, test_definition_id, control_type, control_name, lot_no,
                                            expected_value, valid_from)
                        VALUES (:id, :department, :test, 'CATEGORICAL', :name, :lotNo, :expected, :validFrom)
                        """)
                .param("id", id)
                .param("department", departmentId)
                .param("test", test)
                .param("name", controlName)
                .param("lotNo", "SVC-KIT-" + id.toString().substring(0, 8))
                .param("expected", expected)
                .param("validFrom", utc(T.minusSeconds(30L * 86_400)))
                .update();
        return id;
    }

    /** A limit lot (S3.13 U4a, D107) of {@code level}, {@code side} {@code BELOW} or {@code ABOVE} its {@code limit}. */
    private UUID limitLot(UUID departmentId, UUID test, int level, String name, String side, String limit) {
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO qc_lot (id, department_id, test_definition_id, control_type, level, control_name,
                                            lot_no, limit_side, limit_value, valid_from)
                        VALUES (:id, :department, :test, 'LIMIT', :level, :name, :lotNo, :side, :limit, :validFrom)
                        """)
                .param("id", id)
                .param("department", departmentId)
                .param("test", test)
                .param("level", level)
                .param("name", name)
                .param("lotNo", "SVC-HIVE-" + id.toString().substring(0, 8))
                .param("side", side)
                .param("limit", new BigDecimal(limit))
                .param("validFrom", utc(T.minusSeconds(30L * 86_400)))
                .update();
        return id;
    }

    /** The value of a level-{@code level} control at {@code z} SD (see {@link #numericLot}). */
    private static BigDecimal z(int level, String z) {
        return BigDecimal.valueOf(100L * level).add(new BigDecimal(z));
    }

    private static NewRun run(UUID departmentId, UUID test, Instant runAt, NewReading... readings) {
        return new NewRun(departmentId, test, runAt, List.of(readings));
    }

    /** {@code work} run in {@code username}'s user scope, opened and closed on the calling thread. */
    private <R> Supplier<R> as(String username, Supplier<R> work) {
        return () -> {
            try (AccessContextHolder.OpenScope scope = AccessContextHolder.openUserScope(accessContextOf(username))) {
                return work.get();
            }
        };
    }

    /**
     * Runs {@code first} and {@code second} on their own threads, queued on the test's QC lock in that order behind
     * a holder of the seed's lock expression, then releases the holder: the lock grants them in queue order.
     */
    private <R> List<R> inLockOrder(UUID departmentId, UUID test, Supplier<R> first, Supplier<R> second)
            throws Exception {
        try (Connection holder = holdSeedLock(departmentId, test)) {
            Future<R> a = threads.submit(first::get);
            awaitQcLockWaiters(departmentId, test, 1);
            Future<R> b = threads.submit(second::get);
            awaitQcLockWaiters(departmentId, test, 2);
            holder.commit();
            return List.of(a.get(WAIT.toSeconds(), TimeUnit.SECONDS), b.get(WAIT.toSeconds(), TimeUnit.SECONDS));
        }
    }

    private Connection holdSeedLock(UUID departmentId, UUID test) throws SQLException {
        Connection connection = dataSource.getConnection();
        connection.setAutoCommit(false);
        String sql = SEED_LOCK_SQL.replace(":department", "CAST(? AS uuid)").replace(":test", "CAST(? AS uuid)");
        try (PreparedStatement lock = connection.prepareStatement(sql)) {
            lock.setObject(1, departmentId);
            lock.setObject(2, test);
            lock.execute();
        }
        return connection;
    }

    /** Transactions waiting for the per-test QC lock of {@code departmentId} and {@code test}. */
    private void awaitQcLockWaiters(UUID departmentId, UUID test, long count) {
        await().atMost(WAIT)
                .until(() -> jdbc.sql("""
                                SELECT count(*) FROM pg_locks
                                 WHERE locktype = 'advisory' AND NOT granted AND objsubid = 1
                                   AND ((classid::bigint << 32) | objid::bigint) = hashtextextended(
                                       'qc:' || CAST(:department AS text) || ':' || CAST(:test AS text), 0)
                                """)
                                .param("department", departmentId)
                                .param("test", test)
                                .query(Long.class)
                                .single()
                        == count);
    }

    private Set<String> violations(UUID readingId) {
        String joined = jdbc.sql("SELECT array_to_string(violations, ',') FROM qc_measurement WHERE id = :id")
                .param("id", readingId)
                .query(String.class)
                .single();
        return joined.isEmpty() ? Set.of() : Arrays.stream(joined.split(",")).collect(Collectors.toSet());
    }

    private Instant evaluatedAt(UUID readingId) {
        return jdbc.sql("SELECT evaluated_at FROM qc_measurement WHERE id = :id")
                .param("id", readingId)
                .query(java.time.OffsetDateTime.class)
                .optional()
                .map(java.time.OffsetDateTime::toInstant)
                .orElse(null);
    }

    /** {@code status/review_state} of a run, e.g. {@code REJECTED/OPEN}. */
    private String runState(UUID runId) {
        return jdbc.sql("SELECT status || '/' || review_state FROM qc_run WHERE id = :id")
                .param("id", runId)
                .query(String.class)
                .single();
    }

    private Instant reviewChangedAt(UUID runId) {
        return jdbc.sql("SELECT review_changed_at FROM qc_run WHERE id = :id")
                .param("id", runId)
                .query(java.time.OffsetDateTime.class)
                .single()
                .toInstant();
    }

    private long version(String table, UUID id) {
        return jdbc.sql("SELECT version FROM " + table + " WHERE id = :id")
                .param("id", id)
                .query(Long.class)
                .single();
    }

    private long runsOf(UUID test) {
        return jdbc.sql("SELECT count(*) FROM qc_run WHERE test_definition_id = :test")
                .param("test", test)
                .query(Long.class)
                .single();
    }

    private long readingsOf(UUID test) {
        return jdbc.sql("SELECT count(*) FROM qc_measurement WHERE test_definition_id = :test")
                .param("test", test)
                .query(Long.class)
                .single();
    }

    private static void assertProblem(Throwable thrown, int status, String title) {
        Throwable cause = thrown;
        while (!(cause instanceof ErrorResponseException) && cause.getCause() != null) {
            cause = cause.getCause();
        }
        assertThat(cause)
                .as("expected a Problem Details answer, got %s", NestedExceptionUtils.getMostSpecificCause(thrown))
                .isInstanceOf(ErrorResponseException.class);
        ProblemDetail problem = ((ErrorResponseException) cause).getBody();
        assertThat(problem.getStatus()).isEqualTo(status);
        if (title != null) {
            assertThat(problem.getTitle()).isEqualTo(title);
        }
    }

    @SuppressWarnings("unchecked")
    private static void assertFieldErrors(Throwable thrown, String... fields) {
        assertProblem(thrown, 400, null);
        ProblemDetail problem = ((ErrorResponseException) thrown).getBody();
        List<FieldError> errors = (List<FieldError>) problem.getProperties().get("errors");
        assertThat(errors).extracting(FieldError::field).containsExactlyInAnyOrder(fields);
    }
}
