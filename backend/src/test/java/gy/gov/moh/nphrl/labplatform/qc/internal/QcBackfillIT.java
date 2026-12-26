package gy.gov.moh.nphrl.labplatform.qc.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import gy.gov.moh.nphrl.labplatform.DepartmentIsolationIT;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.Permission;
import gy.gov.moh.nphrl.labplatform.qc.QcMeasurementRecorded;
import gy.gov.moh.nphrl.labplatform.qc.QcPreparingException;
import gy.gov.moh.nphrl.labplatform.qc.QcReadiness;
import gy.gov.moh.nphrl.labplatform.qc.QcRunReopened;
import gy.gov.moh.nphrl.labplatform.qc.internal.QcHistoryFixture.History;
import gy.gov.moh.nphrl.labplatform.qc.internal.QcHistoryFixture.Plan;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

/**
 * One unit of the QC backfill (plan S2.3b) on PostgreSQL 17 with the whole application: idempotence, equivalence with
 * entering the same readings one by one in time order, the large-lot fixture, the checkpoint rules and scoping. Passes
 * across real application starts, interruption and the staggered lot changes are in {@code QcBackfillStartupIT}.
 */
@Import({QcEventRecorder.class, QcBackfillIT.ProbeConfiguration.class})
class QcBackfillIT extends DepartmentIsolationIT {

    /** A stand-in for the QC read endpoints of steps S2.6a and S2.6b. */
    @TestConfiguration(proxyBeanMethods = false)
    @Import(ProbeConfiguration.QcResultsProbe.class)
    static class ProbeConfiguration {

        @RestController
        static class QcResultsProbe {

            private final QcReadiness readiness;

            QcResultsProbe(QcReadiness readiness) {
                this.readiness = readiness;
            }

            @GetMapping("/api/v1/test-only/qc-results")
            Map<String, String> results() {
                readiness.requireReady();
                return Map.of("status", "ready");
            }
        }
    }

    @Autowired
    private QcBackfill backfill;

    @Autowired
    private QcEvaluationService service;

    @Autowired
    private QcBackfillProgressRepository progress;

    @Autowired
    private QcEventRecorder.Recorder recorder;

    @Autowired
    private TransactionTemplate transactions;

    @Autowired
    private DataSource dataSource;

    private QcHistoryFixture fixture;

    @BeforeEach
    void newFixture() {
        fixture = new QcHistoryFixture(jdbc, HAEM_CHEM, userId(ADMIN));
        recorder.clear();
    }

    // ---- idempotence and the checkpoint ----

    @Test
    void backfillTwiceGivesIdenticalRowsAndVersions() {
        History history = fixture.installTwoLevels();
        fixture.insertRaw(history, patterns());

        QcEvaluationOutcome first = backfill(history);
        String rows = fixture.storedRows(history.testId());
        Object completedAt = completedAt(history);
        int eventsAfterFirst = recorder.published().size();

        QcEvaluationOutcome second = backfill(history);

        assertThat(first.changedReadingIds()).hasSize(80);
        assertThat(second.readingsEvaluated()).isEqualTo(80);
        assertThat(second.changedReadingIds()).isEmpty();
        assertThat(second.runChanges()).isEmpty();
        assertThat(fixture.storedRows(history.testId())).isEqualTo(rows);
        assertThat(completedAt(history)).isEqualTo(completedAt);
        assertThat(recorder.published()).hasSize(eventsAfterFirst);
    }

    @Test
    void aFinishedTestIsNoLongerPendingAndDeletingItsCheckpointForcesAnUnchangedRewalk() {
        History history = fixture.installTwoLevels();
        fixture.insertRaw(history, patterns());
        assertThat(pending()).contains(history.key());

        backfill(history);
        assertThat(pending()).doesNotContain(history.key());
        String rows = fixture.storedRows(history.testId());
        int events = recorder.published().size();

        jdbc.sql("DELETE FROM qc_backfill_progress WHERE test_definition_id = :test")
                .param("test", history.testId())
                .update();
        assertThat(pending()).contains(history.key());

        QcEvaluationOutcome rewalk = backfill(history);

        assertThat(rewalk.changedReadingIds()).isEmpty();
        assertThat(pending()).doesNotContain(history.key());
        assertThat(fixture.storedRows(history.testId())).isEqualTo(rows);
        assertThat(recorder.published()).hasSize(events);
    }

    @Test
    void aTestWithoutReadingsIsNeverPendingAndNeverMarked() {
        History history = fixture.installTwoLevels();

        assertThat(pending()).doesNotContain(history.key());
        QcEvaluationOutcome outcome = backfill(history);

        assertThat(outcome.readingsEvaluated()).isZero();
        assertThat(checkpoints(history)).isZero();
    }

    /** The checkpoint is written with the evaluation: if it cannot be written, the evaluation is rolled back too. */
    @Test
    void aFailedCheckpointRollsTheEvaluationBack() throws SQLException {
        History history = fixture.installTwoLevels();
        fixture.insertRaw(history, patterns());
        String raw = fixture.storedRows(history.testId());
        try {
            execute("""
                    CREATE FUNCTION qc_backfill_test_fail() RETURNS trigger LANGUAGE plpgsql AS $$
                    BEGIN RAISE EXCEPTION 'injected checkpoint failure'; END $$
                    """);
            execute("""
                    CREATE TRIGGER qc_backfill_test_fail BEFORE INSERT ON qc_backfill_progress FOR EACH ROW
                    WHEN (NEW.test_definition_id = '%s') EXECUTE FUNCTION qc_backfill_test_fail()
                    """.formatted(history.testId()));

            assertThatThrownBy(() -> backfill(history)).isInstanceOf(RuntimeException.class);

            assertThat(fixture.storedRows(history.testId())).isEqualTo(raw);
            assertThat(checkpoints(history)).isZero();
            assertThat(recorder.committed()).isEmpty();
        } finally {
            execute("DROP TRIGGER IF EXISTS qc_backfill_test_fail ON qc_backfill_progress");
            execute("DROP FUNCTION IF EXISTS qc_backfill_test_fail()");
        }

        backfill(history);

        assertThat(checkpoints(history)).isOne();
        assertThat(fixture.rejectRulesByDay(history.testId())).isEqualTo(expectedPatterns());
    }

    // ---- equivalence with chronological entry ----

    @Test
    void backfillGivesTheSameResultAsChronologicalEntry() {
        Plan plan = patterns();
        History backfilled = fixture.installTwoLevels();
        fixture.insertRaw(backfilled, plan);
        History entered = fixture.installTwoLevels();

        backfill(backfilled);
        Map<Integer, Set<String>> announcedByBackfill =
                recorder.rejectRulesAnnounced(fixture.runDays(backfilled.testId()));
        assertThat(recorder.published(QcMeasurementRecorded.class)).isEmpty();
        as(HAEM_CHEM_ENTRY, () -> {
            fixture.enterChronologically(service, entered, plan);
            return null;
        });

        assertThat(fixture.rejectRulesByDay(backfilled.testId())).isEqualTo(expectedPatterns());
        assertThat(fixture.evaluation(backfilled.testId())).isEqualTo(fixture.evaluation(entered.testId()));
        assertThat(announcedByBackfill)
                .isEqualTo(expectedPatterns())
                .isEqualTo(recorder.rejectRulesAnnounced(fixture.runDays(entered.testId())));
    }

    // ---- the large-lot fixture ----

    /**
     * Over 500 readings in each lot, with patterns placed where a 500-reading batch edge would have fallen: reading 500
     * of the whole stream is on day 250 and reading 500 of each lot on day 500. Level 2 of day 10 is the late reading.
     * A backfill of the complete history, and a backfill followed by the late insert, both equal a full chronological
     * entry in their evaluations, run statuses and announced reject rules.
     */
    @Test
    void theLargeLotFixtureEqualsAFullChronologicalEvaluation() {
        Plan complete = Plan.alternating(520)
                // 10x on level 2 across the stream's reading 500, with a within-run 2-2s in the same place.
                .range(245, 254, 2, "0.6")
                .set(255, 2, "-0.5")
                .set(250, 1, "2.5")
                .set(250, 2, "2.5")
                // 10x on level 1 across the lot's reading 500, with an R-4s in the same place.
                .range(495, 504, 1, "0.6")
                .set(505, 1, "-0.5")
                .set(500, 1, "2.5")
                .set(500, 2, "-2.5")
                // The late reading completes a 2-2s with the next day.
                .set(10, 2, "2.5")
                .set(11, 2, "2.5");
        Map<Integer, Set<String>> expected = Map.of(
                11, Set.of("2-2s"),
                250, Set.of("2-2s"),
                254, Set.of("10x"),
                500, Set.of("R-4s"),
                504, Set.of("10x"));

        History wholeBackfill = fixture.installTwoLevels();
        fixture.insertRaw(wholeBackfill, complete);
        History lateInsert = fixture.installTwoLevels();
        fixture.insertRaw(lateInsert, complete.without(10, 2));
        History chronological = fixture.installTwoLevels();

        backfill(wholeBackfill);
        backfill(lateInsert);
        assertThat(fixture.rejectRulesByDay(lateInsert.testId())).doesNotContainKey(11);
        UUID runOfDay10 = runOfDay(lateInsert, 10);
        as(
                HAEM_CHEM_ENTRY,
                () -> service.addReading(runOfDay10, QcHistoryFixture.newReading(lateInsert, complete.reading(10, 2))));
        as(HAEM_CHEM_ENTRY, () -> {
            fixture.enterChronologically(service, chronological, complete);
            return null;
        });

        assertThat(readingsOfLot(wholeBackfill, 1)).isEqualTo(520);
        Map<String, String> reference = fixture.evaluation(chronological.testId());
        assertThat(fixture.rejectRulesByDay(chronological.testId())).isEqualTo(expected);
        assertThat(fixture.evaluation(wholeBackfill.testId())).isEqualTo(reference);
        assertThat(fixture.evaluation(lateInsert.testId())).isEqualTo(reference);
        assertThat(recorder.rejectRulesAnnounced(fixture.runDays(chronological.testId())))
                .isEqualTo(expected);
        assertThat(recorder.rejectRulesAnnounced(fixture.runDays(wholeBackfill.testId())))
                .isEqualTo(expected);
        assertThat(recorder.rejectRulesAnnounced(fixture.runDays(lateInsert.testId())))
                .isEqualTo(expected);
        assertThat(recorder.published(QcRunReopened.class)).isEmpty();
        assertThat(recorder.published(QcMeasurementRecorded.class))
                .as("one per reading entered through the service: the late reading and the chronological entry")
                .hasSize(1 + complete.readings().size());
    }

    // ---- readiness ----

    /** While the readings are being replaced, QC reads answer 503 and readiness is down; liveness never is. */
    @Test
    void whileThePreparationRunsQcReadsAnswer503AndOnlyReadinessIsDown() throws Exception {
        awaitReady();
        assertThat(probe().getResponse().getStatus()).isEqualTo(200);
        assertThat(healthStatus("readiness")).isEqualTo(200);

        backfill.bulkLoadStarted();
        try {
            MvcResult preparing = probe();

            assertThat(preparing.getResponse().getStatus()).isEqualTo(503);
            assertThat(preparing.getResponse().getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
            assertThat(preparing.getResponse().getHeader(HttpHeaders.RETRY_AFTER))
                    .isEqualTo(Long.toString(QcReadiness.RETRY_AFTER.toSeconds()));
            JsonNode problem = json(preparing);
            assertThat(problem.get("title").asString()).isEqualTo(QcPreparingException.TITLE);
            assertThat(problem.get("detail").asString()).isEqualTo(QcPreparingException.DETAIL);
            assertThat(problem.get("instance").asString())
                    .as("never the request path")
                    .isEqualTo("/");
            assertThat(healthStatus("readiness")).isEqualTo(503);
            assertThat(healthStatus("liveness")).isEqualTo(200);
        } finally {
            backfill.bulkLoadFinished();
        }

        awaitReady();
        assertThat(probe().getResponse().getStatus()).isEqualTo(200);
        assertThat(healthStatus("readiness")).isEqualTo(200);
    }

    // ---- scoping ----

    @Test
    void theBackfillOfATestNeedsQcEnterInItsDepartment() {
        History history = fixture.installTwoLevels();
        fixture.insertRaw(history, patterns());
        String raw = fixture.storedRows(history.testId());

        assertThatThrownBy(() -> AccessContextHolder.callInDepartmentTask(
                        SEROLOGY,
                        "qc-backfill-test",
                        Set.of(Permission.QC_ENTER),
                        () -> service.backfill(history.key())))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> AccessContextHolder.callInDepartmentTask(
                        HAEM_CHEM,
                        "qc-backfill-test",
                        Set.of(Permission.QC_READ),
                        () -> service.backfill(history.key())))
                .isInstanceOf(AccessDeniedException.class);

        assertThat(fixture.storedRows(history.testId())).isEqualTo(raw);
        assertThat(checkpoints(history)).isZero();
    }

    @Test
    void checkpointsAndPendingTestsAreVisibleOnlyInTheirOwnDepartment() {
        History finished = fixture.installTwoLevels();
        fixture.insertRaw(finished, patterns());
        History waiting = fixture.installTwoLevels();
        fixture.insertRaw(waiting, patterns());
        backfill(finished);

        Optional<QcBackfillProgress> seenBySerology =
                as(SEROLOGY_ENTRY, () -> transactions.execute(status -> progress.findById(finished.testId())));
        Optional<QcBackfillProgress> seenByHaemChem =
                as(HAEM_CHEM_ENTRY, () -> transactions.execute(status -> progress.findById(finished.testId())));

        assertThat(seenBySerology).isEmpty();
        assertThat(seenByHaemChem).isPresent();
        assertThat(as(SEROLOGY_ENTRY, service::pendingBackfillTests)).doesNotContain(waiting.key());
        assertThat(as(HAEM_CHEM_ENTRY, service::pendingBackfillTests)).contains(waiting.key());
    }

    // ---- fixtures and helpers ----

    private void awaitReady() {
        await().atMost(Duration.ofSeconds(60)).until(backfill::isReady);
    }

    private MvcResult probe() throws Exception {
        return getAs(HAEM_CHEM_ENTRY, "/api/v1/test-only/qc-results");
    }

    private int healthStatus(String group) throws Exception {
        return mockMvc.perform(get("/actuator/health/" + group))
                .andReturn()
                .getResponse()
                .getStatus();
    }

    /** 40 days with one of each rule the two levels can break, at known places. */
    private static Plan patterns() {
        return Plan.alternating(40)
                .set(5, 1, "3.5") // 1-3s
                .set(12, 2, "-2.4")
                .set(13, 2, "-2.4") // 2-2s across runs
                .set(20, 1, "2.5")
                .set(20, 2, "-2.5") // R-4s
                .range(25, 28, 1, "1.5"); // 4-1s on the fourth
    }

    private static Map<Integer, Set<String>> expectedPatterns() {
        return Map.of(5, Set.of("1-3s"), 13, Set.of("2-2s"), 20, Set.of("R-4s"), 28, Set.of("4-1s"));
    }

    private QcEvaluationOutcome backfill(History history) {
        return AccessContextHolder.callInSystemScope("qc-backfill-test", () -> service.backfill(history.key()));
    }

    private java.util.List<QcTestKey> pending() {
        return AccessContextHolder.callInSystemScope("qc-backfill-test", service::pendingBackfillTests);
    }

    private long checkpoints(History history) {
        return jdbc.sql("SELECT count(*) FROM qc_backfill_progress WHERE test_definition_id = :test")
                .param("test", history.testId())
                .query(Long.class)
                .single();
    }

    private Object completedAt(History history) {
        return jdbc.sql("SELECT completed_at FROM qc_backfill_progress WHERE test_definition_id = :test")
                .param("test", history.testId())
                .query()
                .singleValue();
    }

    private UUID runOfDay(History history, int day) {
        return fixture.runDays(history.testId()).entrySet().stream()
                .filter(entry -> entry.getValue() == day)
                .map(Map.Entry::getKey)
                .findFirst()
                .orElseThrow();
    }

    private long readingsOfLot(History history, int level) {
        return jdbc.sql("SELECT count(*) FROM qc_measurement WHERE qc_lot_id = :lot")
                .param("lot", history.lot(level, 0).id())
                .query(Long.class)
                .single();
    }

    /** Runs test-only DDL on a connection of its own (plain JDBC: the text holds dollar quoting). */
    private void execute(String sql) throws SQLException {
        try (Connection connection = dataSource.getConnection();
                Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    private <R> R as(String username, Supplier<R> work) {
        try (AccessContextHolder.OpenScope scope = AccessContextHolder.openUserScope(accessContextOf(username))) {
            return work.get();
        }
    }
}
