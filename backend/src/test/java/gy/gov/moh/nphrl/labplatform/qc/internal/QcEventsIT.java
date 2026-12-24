package gy.gov.moh.nphrl.labplatform.qc.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import gy.gov.moh.nphrl.labplatform.SamplesAndResultsApiSupport;
import gy.gov.moh.nphrl.labplatform.SqlFixtures;
import gy.gov.moh.nphrl.labplatform.config.SeededDepartments;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.IdempotentCreates;
import gy.gov.moh.nphrl.labplatform.identity.OperationKind;
import gy.gov.moh.nphrl.labplatform.identity.Permission;
import gy.gov.moh.nphrl.labplatform.qc.QcCorrectiveActionRecorded;
import gy.gov.moh.nphrl.labplatform.qc.QcEventOrigin;
import gy.gov.moh.nphrl.labplatform.qc.QcMeasurementRecorded;
import gy.gov.moh.nphrl.labplatform.qc.QcRunRejectRulesAdded;
import gy.gov.moh.nphrl.labplatform.qc.QcRunReopened;
import gy.gov.moh.nphrl.labplatform.qc.internal.QcEvaluationService.NewReading;
import gy.gov.moh.nphrl.labplatform.qc.internal.QcEvaluationService.NewRun;
import gy.gov.moh.nphrl.labplatform.qc.internal.QcHistoryFixture.History;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Import;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The QC events (plan S2.3b) on PostgreSQL 17 with the whole application: each fires exactly once per discovery with a
 * UUIDv7 id, is audited synchronously under that id, says whether it came from new entry or stored history, and leaves
 * nothing behind when its transaction rolls back. Re-evaluation with no change and an idempotent replay publish
 * nothing.
 *
 * <p>The after-commit listeners of {@link QcEventRecorder} are test-only consumers: production has none until Stage 3
 * alerts, so the registry test here proves only what happens once such a consumer exists.
 */
@Import(QcEventRecorder.class)
class QcEventsIT extends SamplesAndResultsApiSupport {

    private static final Instant T = QcHistoryFixture.START;

    @Autowired
    private QcEvaluationService service;

    @Autowired
    private QcEventRecorder.Recorder recorder;

    @Autowired
    private IdempotentCreates idempotentCreates;

    @Autowired
    private TransactionTemplate transactions;

    @Autowired
    private ApplicationEventPublisher events;

    private History history;

    @BeforeEach
    void newHistory() {
        history = new QcHistoryFixture(jdbc, HAEM_CHEM, userId(ADMIN)).installTwoLevels();
        recorder.clear();
    }

    // ---- what fires, once per discovery ----

    @Test
    void everyNewReadingPublishesOneMeasurementEvent() {
        QcWriteResult created = createRun(T, reading(1, "0.1", T), reading(2, "0.2", T.plusSeconds(300)));
        // S2.6a: a run holds one reading per level, so the added reading is the missing level of a second run.
        Instant nextDay = T.plusSeconds(86_400);
        QcWriteResult second = createRun(nextDay, reading(1, "0.3", nextDay));
        QcWriteResult added = as(
                HAEM_CHEM_ENTRY, () -> service.addReading(second.runId(), reading(2, "0.4", nextDay.plusSeconds(300))));

        List<QcMeasurementRecorded> events = recorder.published(QcMeasurementRecorded.class);

        assertThat(events)
                .extracting(QcMeasurementRecorded::measurementId)
                .containsExactly(
                        created.readingIds().get(0),
                        created.readingIds().get(1),
                        second.readingIds().getFirst(),
                        added.readingIds().getFirst());
        assertThat(events)
                .extracting(QcMeasurementRecorded::runId)
                .containsExactly(created.runId(), created.runId(), second.runId(), second.runId());
        assertThat(events).allSatisfy(event -> {
            assertThat(event.departmentId()).isEqualTo(HAEM_CHEM);
            assertThat(event.testId()).isEqualTo(history.testId());
            assertThat(event.eventId().version()).isEqualTo(7);
        });
        assertThat(recorder.published()).hasSize(4);
    }

    @Test
    void aSecondRejectRuleFoundLaterIsASecondEventNamingOnlyTheNewRule() {
        QcWriteResult created = createRun(T, reading(1, "3.5", T));

        assertThat(recorder.published(QcRunRejectRulesAdded.class))
                .singleElement()
                .satisfies(event -> {
                    assertThat(event.runId()).isEqualTo(created.runId());
                    assertThat(event.departmentId()).isEqualTo(HAEM_CHEM);
                    assertThat(event.newRuleCodes()).containsExactly("1-3s");
                    assertThat(event.eventId().version()).isEqualTo(7);
                });

        as(HAEM_CHEM_ENTRY, () -> service.addReading(created.runId(), reading(2, "-2.5", T.plusSeconds(300))));

        assertThat(recorder.published(QcRunRejectRulesAdded.class))
                .extracting(QcRunRejectRulesAdded::newRuleCodes)
                .containsExactly(List.of("1-3s"), List.of("R-4s"));
    }

    /**
     * S3.13 U4a5, row 19 (D107): a limit run with two controls outside their kit limits announces KIT_LIMIT once, in
     * the Serology department; a later reading outside its limit adds no new rule and announces nothing.
     */
    @Test
    void aLimitRunAnnouncesKitLimitOnceAndALaterBreachOfTheSameRuleNothing() {
        UUID serology = SeededDepartments.SEROLOGY_ID;
        UUID test = new SqlFixtures(jdbc).qualitativeTest(serology, "qcevlim" + Long.toString(System.nanoTime(), 36));
        UUID ncMean = limitLot(serology, test, 1, "Negative control mean", "BELOW", "0.150");
        UUID highestNc = limitLot(serology, test, 2, "Highest negative control", "BELOW", "0.170");
        UUID agPc = limitLot(serology, test, 4, "Antigen positive control", "ABOVE", "0.900");

        QcWriteResult created = as(
                SEROLOGY_ENTRY,
                () -> service.createRun(new NewRun(
                        serology,
                        test,
                        T,
                        List.of(
                                NewReading.numeric(ncMean, new BigDecimal("0.163"), T),
                                NewReading.numeric(highestNc, new BigDecimal("0.188"), T)))));

        assertThat(recorder.published(QcRunRejectRulesAdded.class))
                .singleElement()
                .satisfies(event -> {
                    assertThat(event.runId()).isEqualTo(created.runId());
                    assertThat(event.departmentId()).isEqualTo(serology);
                    assertThat(event.newRuleCodes()).containsExactly("KIT_LIMIT");
                    assertThat(event.origin()).isEqualTo(QcEventOrigin.ENTRY);
                });
        recorder.clear();

        as(
                SEROLOGY_ENTRY,
                () -> service.addReading(created.runId(), NewReading.numeric(agPc, new BigDecimal("0.840"), T)));

        assertThat(recorder.published(QcRunRejectRulesAdded.class)).isEmpty();
        assertThat(recorder.published(QcMeasurementRecorded.class)).hasSize(1);
    }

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
                .param("lotNo", "EV-HIVE-" + id.toString().substring(0, 8))
                .param("side", side)
                .param("limit", new BigDecimal(limit))
                .param("validFrom", SqlFixtures.utc(T.minusSeconds(30L * 86_400)))
                .update();
        return id;
    }

    @Test
    void aWarningAloneAnnouncesNoRejectRule() {
        createRun(T, reading(1, "2.5", T));

        assertThat(recorder.published(QcRunRejectRulesAdded.class)).isEmpty();
    }

    @Test
    void reevaluationWithNoChangePublishesNothing() {
        createRun(T, reading(1, "3.5", T));
        recorder.clear();

        as(HAEM_CHEM_ENTRY, () -> service.reevaluate(HAEM_CHEM, history.testId()));

        assertThat(recorder.published()).isEmpty();
    }

    @Test
    void closingAReviewPublishesTheCorrectiveActionAndALaterRuleReopensIt() {
        UUID run = createRun(T, reading(1, "3.5", T)).runId();
        recorder.clear();

        UUID action = as(
                        HAEM_CHEM_HEAD,
                        () -> service.recordCorrectiveAction(run, "Recalibrated and re-ran the controls (test)."))
                .correctiveActionId();

        assertThat(recorder.published()).singleElement().isInstanceOfSatisfying(QcCorrectiveActionRecorded.class, e -> {
            assertThat(e.runId()).isEqualTo(run);
            assertThat(e.departmentId()).isEqualTo(HAEM_CHEM);
            assertThat(e.eventId().version()).isEqualTo(7);
            // Plan S2.6b: the event names the action recorded.
            assertThat(e.correctiveActionId()).isEqualTo(action);
        });
        assertThat(jdbc.sql("SELECT qc_run_id FROM qc_corrective_action WHERE id = :id")
                        .param("id", action)
                        .query(UUID.class)
                        .single())
                .isEqualTo(run);
        recorder.clear();

        as(HAEM_CHEM_ENTRY, () -> service.addReading(run, reading(2, "-2.5", T.plusSeconds(300))));

        assertThat(recorder.published(QcRunRejectRulesAdded.class))
                .extracting(QcRunRejectRulesAdded::newRuleCodes)
                .containsExactly(List.of("R-4s"));
        assertThat(recorder.published(QcRunReopened.class)).singleElement().satisfies(event -> {
            assertThat(event.runId()).isEqualTo(run);
            assertThat(event.eventId().version()).isEqualTo(7);
        });
    }

    @Test
    void aClosedRunWithNoNewRuleIsNotReopened() {
        UUID run = createRun(T, reading(1, "3.5", T)).runId();
        as(
                HAEM_CHEM_HEAD,
                () -> service.recordCorrectiveAction(run, "Recalibrated and re-ran the controls (test).")
                        .change());
        recorder.clear();

        as(HAEM_CHEM_ENTRY, () -> service.addReading(run, reading(2, "0.1", T.plusSeconds(300))));

        assertThat(recorder.published(QcRunReopened.class)).isEmpty();
        assertThat(recorder.published(QcRunRejectRulesAdded.class)).isEmpty();
    }

    // ---- idempotent replay ----

    @Test
    void anIdempotentReplayPublishesNothingNew() throws Exception {
        String key = issueKey(HAEM_CHEM_ENTRY, "result", SeededDepartments.HAEM_CHEM_CODE);
        IdempotentCreates.Request request = new IdempotentCreates.Request(UUID.fromString(key), "a".repeat(64));
        Supplier<IdempotentCreates.Created<StoredRun>> create =
                () -> transactions.execute(status -> idempotentCreates.create(
                        request,
                        OperationKind.RESULT,
                        () -> {
                            AccessContextHolder.requireDepartment(HAEM_CHEM, Permission.RESULT_ENTER);
                            return HAEM_CHEM;
                        },
                        () -> new StoredRun(service.createRun(
                                        new NewRun(HAEM_CHEM, history.testId(), T, List.of(reading(1, "3.5", T))))
                                .runId()),
                        StoredRun.class,
                        StoredRun::runId));

        IdempotentCreates.Created<StoredRun> first = as(HAEM_CHEM_ENTRY, create);
        List<Object> afterFirst = recorder.published();
        long auditRows = auditRowsOfRun(first.body().runId());

        IdempotentCreates.Created<StoredRun> replay = as(HAEM_CHEM_ENTRY, create);

        assertThat(replay.body()).isEqualTo(first.body());
        assertThat(afterFirst).hasSize(2);
        assertThat(recorder.published()).isEqualTo(afterFirst);
        assertThat(auditRowsOfRun(first.body().runId())).isEqualTo(auditRows);
    }

    /** The stored response of the replay test. */
    public record StoredRun(UUID runId) {}

    // ---- audit ----

    @Test
    void everyEventIsAuditedUnderItsOwnIdWithTheActor() {
        QcWriteResult created = createRun(T, reading(1, "3.5", T));
        as(
                HAEM_CHEM_HEAD,
                () -> service.recordCorrectiveAction(created.runId(), "Recalibrated and re-ran the controls (test).")
                        .change());
        as(HAEM_CHEM_ENTRY, () -> service.addReading(created.runId(), reading(2, "-2.5", T.plusSeconds(300))));

        List<Object> events = recorder.published();

        assertThat(events).hasSize(6);
        assertAudit(
                recorder.published(QcMeasurementRecorded.class).getFirst().eventId(),
                "QC_MEASUREMENT_RECORDED",
                "QC_MEASUREMENT",
                created.readingIds().getFirst(),
                HAEM_CHEM_ENTRY);
        assertAudit(
                recorder.published(QcRunRejectRulesAdded.class).getFirst().eventId(),
                "QC_RUN_REJECT_RULES_ADDED",
                "QC_RUN",
                created.runId(),
                HAEM_CHEM_ENTRY);
        assertAudit(
                recorder.published(QcCorrectiveActionRecorded.class).getFirst().eventId(),
                "QC_CORRECTIVE_ACTION_RECORDED",
                "QC_RUN",
                created.runId(),
                HAEM_CHEM_HEAD);
        QcCorrectiveActionRecorded closure =
                recorder.published(QcCorrectiveActionRecorded.class).getFirst();
        assertThat(jdbc.sql("SELECT diff ->> 'correctiveActionId' FROM audit_event WHERE event_id = :event")
                        .param("event", closure.eventId())
                        .query(String.class)
                        .single())
                .as("plan S2.6b: the audit row names the action (its id, never its text)")
                .isEqualTo(closure.correctiveActionId().toString());
        assertThat(jdbc.sql("SELECT diff::text FROM audit_event WHERE event_id = :event")
                        .param("event", closure.eventId())
                        .query(String.class)
                        .single())
                .doesNotContain("Recalibrated");
        assertAudit(
                recorder.published(QcRunReopened.class).getFirst().eventId(),
                "QC_RUN_REOPENED",
                "QC_RUN",
                created.runId(),
                HAEM_CHEM_ENTRY);
        assertThat(jdbc.sql("""
                        SELECT diff ->> 'newRuleCodes' FROM audit_event WHERE event_id = :event
                        """)
                        .param(
                                "event",
                                recorder.published(QcRunRejectRulesAdded.class)
                                        .getFirst()
                                        .eventId())
                        .query(String.class)
                        .single())
                .isEqualTo("[\"1-3s\"]");
    }

    @Test
    void anEventFromASystemTaskIsAuditedWithItsScopeAsTheSourceAndNoActor() {
        new QcHistoryFixture(jdbc, HAEM_CHEM, userId(ADMIN))
                .insertRaw(history, QcHistoryFixture.Plan.alternating(3).set(1, 1, "3.5"));

        AccessContextHolder.callInSystemScope("qc-events-test", () -> service.backfill(history.key()));

        QcRunRejectRulesAdded event =
                recorder.published(QcRunRejectRulesAdded.class).getFirst();
        Map<String, Object> row =
                jdbc.sql("""
                        SELECT actor_id, diff ->> 'source' AS source, diff ->> 'origin' AS origin
                          FROM audit_event WHERE event_id = :event
                        """).param("event", event.eventId()).query().singleRow();
        assertThat(row.get("actor_id")).isNull();
        assertThat(row.get("source")).isEqualTo("qc-events-test");
        assertThat(row.get("origin")).isEqualTo("BACKFILL");
    }

    @Test
    void anEventFromADepartmentTaskIsAuditedWithItsScopeAsTheSource() {
        new QcHistoryFixture(jdbc, HAEM_CHEM, userId(ADMIN))
                .insertRaw(history, QcHistoryFixture.Plan.alternating(3).set(1, 1, "3.5"));

        AccessContextHolder.callInDepartmentTask(
                HAEM_CHEM,
                "qc-events-task",
                Set.of(Permission.QC_ENTER),
                () -> service.reevaluate(HAEM_CHEM, history.testId()));

        QcRunRejectRulesAdded event =
                recorder.published(QcRunRejectRulesAdded.class).getFirst();
        assertThat(jdbc.sql("SELECT diff ->> 'source' FROM audit_event WHERE event_id = :event")
                        .param("event", event.eventId())
                        .query(String.class)
                        .single())
                .isEqualTo("qc-events-task");
    }

    @Test
    void anEventFromASignedInUserNamesTheActorAndNoSource() {
        createRun(T, reading(1, "3.5", T));

        QcRunRejectRulesAdded event =
                recorder.published(QcRunRejectRulesAdded.class).getFirst();
        Map<String, Object> row =
                jdbc.sql("""
                        SELECT actor_id, diff ->> 'source' AS source, diff ->> 'origin' AS origin
                          FROM audit_event WHERE event_id = :event
                        """).param("event", event.eventId()).query().singleRow();
        assertThat(row.get("actor_id")).isEqualTo(userId(HAEM_CHEM_ENTRY));
        assertThat(row.get("source")).isNull();
        assertThat(row.get("origin")).isEqualTo("ENTRY");
    }

    /** The audit log fails closed: a QC event published with no access scope is refused, and nothing is written. */
    @Test
    void anEventPublishedWithoutAScopeIsRefusedAndRollsBack() {
        UUID eventId = UUID.randomUUID();

        assertThatThrownBy(() -> transactions.executeWithoutResult(status -> events.publishEvent(
                        new QcRunReopened(eventId, HAEM_CHEM, UUID.randomUUID(), QcEventOrigin.BACKFILL))))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("No access scope");

        assertThat(jdbc.sql("SELECT count(*) FROM audit_event WHERE event_id = :event")
                        .param("event", eventId)
                        .query(Long.class)
                        .single())
                .isZero();
    }

    // ---- origin ----

    @Test
    void newlyEnteredReadingsAnnounceTheirFindingsAsEntry() {
        UUID run = createRun(T, reading(1, "3.5", T)).runId();
        as(
                HAEM_CHEM_HEAD,
                () -> service.recordCorrectiveAction(run, "Recalibrated and re-ran the controls (test).")
                        .change());

        as(HAEM_CHEM_ENTRY, () -> service.addReading(run, reading(2, "-2.5", T.plusSeconds(300))));

        assertThat(recorder.published(QcRunRejectRulesAdded.class))
                .hasSize(2)
                .allSatisfy(event -> assertThat(event.origin()).isEqualTo(QcEventOrigin.ENTRY));
        assertThat(recorder.published(QcRunReopened.class))
                .singleElement()
                .satisfies(event -> assertThat(event.origin()).isEqualTo(QcEventOrigin.ENTRY));
    }

    @Test
    void storedReadingsAnnounceTheirFindingsAsBackfill() {
        UUID run = createRun(T, reading(1, "3.5", T)).runId();
        as(
                HAEM_CHEM_HEAD,
                () -> service.recordCorrectiveAction(run, "Recalibrated and re-ran the controls (test).")
                        .change());
        new SqlFixtures(jdbc)
                .numericQcMeasurement(
                        HAEM_CHEM,
                        history.testId(),
                        run,
                        history.lot(2, 0).id(),
                        197.5,
                        T.plusSeconds(300),
                        userId(ADMIN));
        recorder.clear();

        AccessContextHolder.callInSystemScope("qc-events-test", () -> service.backfill(history.key()));

        assertThat(recorder.published(QcRunRejectRulesAdded.class))
                .singleElement()
                .satisfies(event -> {
                    assertThat(event.newRuleCodes()).containsExactly("R-4s");
                    assertThat(event.origin()).isEqualTo(QcEventOrigin.BACKFILL);
                });
        assertThat(recorder.published(QcRunReopened.class))
                .singleElement()
                .satisfies(event -> assertThat(event.origin()).isEqualTo(QcEventOrigin.BACKFILL));
    }

    @Test
    void aRolledBackWriteLeavesNoAuditRowAndNoPublication() {
        UUID run = as(
                        HAEM_CHEM_ENTRY,
                        () -> transactions.execute(status -> {
                            QcWriteResult created = service.createRun(
                                    new NewRun(HAEM_CHEM, history.testId(), T, List.of(reading(1, "3.5", T))));
                            status.setRollbackOnly();
                            return created;
                        }))
                .runId();

        List<Object> published = recorder.published();

        assertThat(published).hasSize(2);
        assertThat(recorder.committed()).isEmpty();
        assertThat(auditRowsOfRun(run)).isZero();
        for (Object event : published) {
            assertThat(publications(eventId(event))).isZero();
        }
    }

    // ---- registry and payloads ----

    /** With a transactional consumer present (test-only here, Stage 3 alerts later). */
    @Test
    void withATransactionalConsumerEveryEventIsTrackedAndItsPayloadHasNoPatientData() {
        QcWriteResult created = createRun(T, reading(1, "3.5", T));
        as(
                HAEM_CHEM_HEAD,
                () -> service.recordCorrectiveAction(created.runId(), "Recalibrated and re-ran the controls (test).")
                        .change());
        as(HAEM_CHEM_ENTRY, () -> service.addReading(created.runId(), reading(2, "-2.5", T.plusSeconds(300))));

        List<Object> events = recorder.published();

        assertThat(recorder.committed()).containsExactlyInAnyOrderElementsOf(events);
        assertThat(events)
                .extracting(Object::getClass)
                .contains(
                        QcMeasurementRecorded.class,
                        QcRunRejectRulesAdded.class,
                        QcRunReopened.class,
                        QcCorrectiveActionRecorded.class);
        for (Object event : events) {
            // Since S3.3 QcRunRejectRulesAdded also has the production alerts listener; this checks the recorder's.
            Map<String, Object> row = jdbc.sql("""
                            SELECT event_type, serialized_event, completion_date IS NOT NULL AS completed
                              FROM event_publication
                             WHERE strpos(serialized_event, :event) > 0 AND listener_id LIKE '%Recorder%'
                            """)
                    .param("event", eventId(event).toString())
                    .query()
                    .singleRow();
            assertThat(row.get("event_type")).isEqualTo(event.getClass().getName());
            assertThat(row.get("completed")).isEqualTo(true);
            String payload = (String) row.get("serialized_event");
            assertThat(payload)
                    .doesNotContainPattern("P-[2-9A-HJKMNP-Z]{6}")
                    .doesNotContainPattern("NPHRL-\\d{6}-\\d{4}")
                    .doesNotContainIgnoringCase("patient")
                    .doesNotContainIgnoringCase("accession");
        }
    }

    // ---- helpers ----

    private static UUID eventId(Object event) {
        return switch (event) {
            case QcMeasurementRecorded recorded -> recorded.eventId();
            case QcRunRejectRulesAdded added -> added.eventId();
            case QcRunReopened reopened -> reopened.eventId();
            case QcCorrectiveActionRecorded action -> action.eventId();
            default -> throw new IllegalArgumentException("not a QC event");
        };
    }

    private void assertAudit(UUID eventId, String action, String entityType, UUID entityId, String actor) {
        Map<String, Object> row = jdbc.sql("""
                        SELECT action, entity_type, entity_id, department_id, actor_id
                          FROM audit_event WHERE event_id = :event
                        """).param("event", eventId).query().singleRow();
        assertThat(row.get("action")).isEqualTo(action);
        assertThat(row.get("entity_type")).isEqualTo(entityType);
        assertThat(row.get("entity_id")).isEqualTo(entityId);
        assertThat(row.get("department_id")).isEqualTo(HAEM_CHEM);
        assertThat(row.get("actor_id")).isEqualTo(userId(actor));
    }

    private long auditRowsOfRun(UUID run) {
        return jdbc.sql("""
                        SELECT count(*) FROM audit_event
                         WHERE entity_id = :run OR diff ->> 'runId' = CAST(:run AS text)
                        """).param("run", run).query(Long.class).single();
    }

    private long publications(UUID eventId) {
        return jdbc.sql("SELECT count(*) FROM event_publication WHERE strpos(serialized_event, :event) > 0")
                .param("event", eventId.toString())
                .query(Long.class)
                .single();
    }

    private QcWriteResult createRun(Instant runAt, NewReading... readings) {
        return as(
                HAEM_CHEM_ENTRY,
                () -> service.createRun(new NewRun(HAEM_CHEM, history.testId(), runAt, List.of(readings))));
    }

    /** A reading of {@code level} at {@code z} SD (level 1 has mean 100, level 2 mean 200, SD 1). */
    private NewReading reading(int level, String z, Instant measuredAt) {
        return NewReading.numeric(
                history.lot(level, 0).id(), BigDecimal.valueOf(100L * level).add(new BigDecimal(z)), measuredAt);
    }

    private <R> R as(String username, Supplier<R> work) {
        try (AccessContextHolder.OpenScope scope = AccessContextHolder.openUserScope(accessContextOf(username))) {
            return work.get();
        }
    }
}
