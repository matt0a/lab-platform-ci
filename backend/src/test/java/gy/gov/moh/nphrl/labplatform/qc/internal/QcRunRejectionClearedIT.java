package gy.gov.moh.nphrl.labplatform.qc.internal;

import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.SqlFixtures;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.Permission;
import gy.gov.moh.nphrl.labplatform.qc.QcEventOrigin;
import gy.gov.moh.nphrl.labplatform.qc.QcRunRejectionCleared;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

/**
 * {@link QcRunRejectionCleared} (plan S2.6a, deferred from the S2.3b privacy review), on PostgreSQL 17 with the whole
 * application. Trigger: a run's derived status goes from REJECTED to anything else, whatever its review state; the
 * review life cycle is unchanged (OPEN goes back to NONE, CLOSED stays CLOSED). Published through the shared evaluation
 * event path, audited like the other QC events (ids, statuses and origin only), {@code ENTRY} after a newly entered
 * reading and {@code BACKFILL} for stored history; nothing on an unchanged re-evaluation or an idempotent replay.
 *
 * <p>Numeric lots have SD 1 and mean 100 (level 1), so a value of 102.3 is z = +2.3.
 */
@Import(QcEventRecorder.class)
class QcRunRejectionClearedIT extends QcApiSupport {

    @Autowired
    private QcEventRecorder.Recorder recorder;

    @Autowired
    private QcEvaluationService service;

    private QcTest test;
    private UUID level1;

    @BeforeEach
    void newTest() {
        test = numericTest(HAEM_CHEM);
        level1 = numericLot(test, 1);
        recorder.clear();
    }

    /**
     * 2-2s across runs (z +2.3 then +2.4) rejects the later run; a reading entered between them (z 0) breaks the pair,
     * so the later run keeps only its 1-2s warning: REJECTED to WARNING, review OPEN back to NONE.
     */
    @Test
    void aNewReadingThatClearsAnOpenRejectionAnnouncesItWithOriginEntry() throws Exception {
        enterRun(HAEM_CHEM_ENTRY, test, day(0), List.of(reading(level1, 102.3)));
        JsonNode rejected = enterRun(HAEM_CHEM_ENTRY, test, day(2), List.of(reading(level1, 102.4)));
        assertThat(state(rejected)).isEqualTo("REJECTED/OPEN");
        assertThat(recorder.published(QcRunRejectionCleared.class))
                .as("becoming rejected is not a clearing")
                .isEmpty();

        enterRun(HAEM_CHEM_ENTRY, test, day(1), List.of(reading(level1, 100)));

        QcRunRejectionCleared event = single(recorder.published(QcRunRejectionCleared.class));
        assertThat(event.runId()).isEqualTo(id(rejected));
        assertThat(event.departmentId()).isEqualTo(HAEM_CHEM);
        assertThat(event.previousStatus()).isEqualTo("REJECTED");
        assertThat(event.newStatus()).isEqualTo("WARNING");
        assertThat(event.origin()).isEqualTo(QcEventOrigin.ENTRY);
        assertThat(event.eventId().version()).isEqualTo(7);
        assertThat(state(json(getAs(HAEM_CHEM_ENTRY, QC_RUNS + "/" + id(rejected)))))
                .isEqualTo("WARNING/NONE");

        Map<String, Object> audit = auditRow(event.eventId());
        assertThat(audit.get("action")).isEqualTo("QC_RUN_REJECTION_CLEARED");
        assertThat(audit.get("entity_type")).isEqualTo("QC_RUN");
        assertThat(audit.get("entity_id")).isEqualTo(id(rejected));
        assertThat(audit.get("department_id")).isEqualTo(HAEM_CHEM);
        assertThat(audit.get("actor_id")).isEqualTo(userId(HAEM_CHEM_ENTRY));
        JsonNode diff = jsonMapper.readTree((String) audit.get("diff"));
        assertThat(diff.propertyNames())
                .as("ids, statuses and origin only: no values, no patient data")
                .containsExactlyInAnyOrder("previousStatus", "newStatus", "origin");
        assertThat(diff.get("previousStatus").asString()).isEqualTo("REJECTED");
        assertThat(diff.get("newStatus").asString()).isEqualTo("WARNING");
        assertThat(diff.get("origin").asString()).isEqualTo("ENTRY");
    }

    /**
     * 4-1s (four readings above +1 SD) rejects the fourth run, whose review is then closed by a corrective action; a
     * reading entered before it (z -0.5) breaks the sequence: REJECTED to ACCEPTED, review stays CLOSED.
     */
    @Test
    void aClearedRejectionWithAClosedReviewIsAnnouncedAndTheReviewStaysClosed() throws Exception {
        JsonNode fourth = null;
        for (int day = 0; day < 4; day++) {
            fourth = enterRun(HAEM_CHEM_ENTRY, test, day(day), List.of(reading(level1, 101.5)));
        }
        assertThat(state(fourth)).isEqualTo("REJECTED/OPEN");
        UUID run = id(fourth);
        as(
                HAEM_CHEM_HEAD,
                () -> service.recordCorrectiveAction(run, "Recalibrated and re-ran the controls (test).")
                        .change());
        assertThat(state(json(getAs(HAEM_CHEM_ENTRY, QC_RUNS + "/" + run)))).isEqualTo("REJECTED/CLOSED");
        recorder.clear();

        enterRun(HAEM_CHEM_ENTRY, test, day(2).plus(12, ChronoUnit.HOURS), List.of(reading(level1, 99.5)));

        QcRunRejectionCleared event = single(recorder.published(QcRunRejectionCleared.class));
        assertThat(event.runId()).isEqualTo(run);
        assertThat(event.newStatus()).isEqualTo("ACCEPTED");
        assertThat(event.origin()).isEqualTo(QcEventOrigin.ENTRY);
        assertThat(state(json(getAs(HAEM_CHEM_ENTRY, QC_RUNS + "/" + run)))).isEqualTo("ACCEPTED/CLOSED");
        assertThat(auditRow(event.eventId()).get("action")).isEqualTo("QC_RUN_REJECTION_CLEARED");
    }

    /** A stored reading that clears a rejection when the history is re-evaluated: origin BACKFILL, no actor. */
    @Test
    void storedHistoryThatClearsARejectionIsAnnouncedWithOriginBackfill() throws Exception {
        enterRun(HAEM_CHEM_ENTRY, test, day(0), List.of(reading(level1, 102.3)));
        JsonNode rejected = enterRun(HAEM_CHEM_ENTRY, test, day(2), List.of(reading(level1, 102.4)));
        SqlFixtures fixtures = new SqlFixtures(jdbc);
        UUID between = fixtures.qcRun(HAEM_CHEM, test.id(), day(1));
        fixtures.numericQcMeasurement(HAEM_CHEM, test.id(), between, level1, 100, day(1), userId(ADMIN));
        recorder.clear();

        AccessContextHolder.callInDepartmentTask(
                HAEM_CHEM,
                "qc-cleared-test",
                Set.of(Permission.QC_ENTER),
                () -> service.reevaluate(HAEM_CHEM, test.id()));

        QcRunRejectionCleared event = single(recorder.published(QcRunRejectionCleared.class));
        assertThat(event.runId()).isEqualTo(id(rejected));
        assertThat(event.newStatus()).isEqualTo("WARNING");
        assertThat(event.origin()).isEqualTo(QcEventOrigin.BACKFILL);
        Map<String, Object> audit = auditRow(event.eventId());
        assertThat(audit.get("actor_id")).isNull();
        JsonNode diff = jsonMapper.readTree((String) audit.get("diff"));
        assertThat(diff.propertyNames()).containsExactlyInAnyOrder("previousStatus", "newStatus", "origin", "source");
        assertThat(diff.get("origin").asString()).isEqualTo("BACKFILL");
        assertThat(diff.get("source").asString()).isEqualTo("qc-cleared-test");
    }

    @Test
    void anUnchangedReevaluationAndAReplayAnnounceNothing() throws Exception {
        enterRun(HAEM_CHEM_ENTRY, test, day(0), List.of(reading(level1, 102.3)));
        enterRun(HAEM_CHEM_ENTRY, test, day(2), List.of(reading(level1, 102.4)));
        Map<String, Object> clearing = runBody(test, day(1), List.of(reading(level1, 100)));
        String token = tokenFor(HAEM_CHEM_ENTRY);
        String key = issueKeyWithToken(token, QC_KIND, test.department());
        MvcResult first = postWithTokenAndKey(token, QC_RUNS, clearing, key);
        assertThat(first.getResponse().getStatus()).isEqualTo(201);
        assertThat(recorder.published(QcRunRejectionCleared.class)).hasSize(1);
        long clearedRows = clearedAuditRows();
        recorder.clear();

        AccessContextHolder.callInDepartmentTask(
                HAEM_CHEM,
                "qc-cleared-test",
                Set.of(Permission.QC_ENTER),
                () -> service.reevaluate(HAEM_CHEM, test.id()));
        MvcResult replay = postWithTokenAndKey(token, QC_RUNS, clearing, key);

        assertThat(replay.getResponse().getStatus()).isEqualTo(201);
        assertThat(replay.getResponse().getContentAsString())
                .isEqualTo(first.getResponse().getContentAsString());
        assertThat(recorder.published()).isEmpty();
        assertThat(clearedAuditRows()).isEqualTo(clearedRows);
    }

    // ---- helpers ----

    private static Instant day(int day) {
        return T.plus(day, ChronoUnit.DAYS);
    }

    private static String state(JsonNode run) {
        return run.get("status").asString() + "/" + run.get("reviewState").asString();
    }

    private static <E> E single(List<E> events) {
        assertThat(events).hasSize(1);
        return events.getFirst();
    }

    private Map<String, Object> auditRow(UUID eventId) {
        return jdbc.sql("""
                        SELECT action, entity_type, entity_id, department_id, actor_id, CAST(diff AS text) AS diff
                          FROM audit_event WHERE event_id = :event
                        """).param("event", eventId).query().singleRow();
    }

    private long clearedAuditRows() {
        return jdbc.sql("""
                        SELECT count(*) FROM audit_event
                         WHERE action = 'QC_RUN_REJECTION_CLEARED'
                           AND entity_id IN (SELECT id FROM qc_run WHERE test_definition_id = :test)
                        """).param("test", test.id()).query(Long.class).single();
    }

    private <R> R as(String username, Supplier<R> work) {
        try (AccessContextHolder.OpenScope scope = AccessContextHolder.openUserScope(accessContextOf(username))) {
            return work.get();
        }
    }
}
