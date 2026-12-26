package gy.gov.moh.nphrl.labplatform.audit.internal;

import static gy.gov.moh.nphrl.labplatform.ConstraintAssertions.assertViolates;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import gy.gov.moh.nphrl.labplatform.SqlFixtures;
import gy.gov.moh.nphrl.labplatform.TestcontainersConfiguration;
import gy.gov.moh.nphrl.labplatform.config.SeededDepartments;
import gy.gov.moh.nphrl.labplatform.identity.DepartmentFilter;
import jakarta.persistence.EntityManager;
import java.lang.reflect.Method;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Repository slice tests for the audit module on PostgreSQL 17 (V5): insert and reload, the unique
 * {@code event_id} that makes redelivered events harmless, the absence of any update or delete path in code, and
 * the absence of cascading foreign keys in the database. Each test rolls back.
 */
@DataJpaTest
@Import(TestcontainersConfiguration.class)
class AuditEventRepositoryIT {

    private static final UUID SEROLOGY = SeededDepartments.SEROLOGY_ID;
    private static final Instant AT = Instant.parse("2026-11-16T15:10:00Z");
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final JsonNode DIFF = JSON.readTree("""
            {"status": "ENTERED", "interpretation": {"before": null, "after": "POS"}, "flags": []}
            """);

    @Autowired
    private AuditEventRepository auditEvents;

    @Autowired
    private EntityManager entityManager;

    @Autowired
    private JdbcClient jdbc;

    private UUID actor;

    @BeforeEach
    void fixtures() {
        actor = new SqlFixtures(jdbc).user("serology.entry");
    }

    @Test
    void auditEventIsSavedWithAUuidV7AndReloadedByEventId() {
        UUID eventId = UUID.randomUUID();
        UUID resultId = UUID.randomUUID();
        AuditEvent saved = auditEvents.saveAndFlush(
                new AuditEvent(eventId, AT, actor, "RESULT_RECORDED", "RESULT", resultId, SEROLOGY, DIFF));
        entityManager.clear();

        AuditEvent reloaded = auditEvents.findByEventId(eventId).orElseThrow();
        assertThat(reloaded.getId()).isEqualTo(saved.getId());
        assertThat(reloaded.getId().version()).isEqualTo(7);
        assertThat(reloaded.getOccurredAt()).isEqualTo(AT);
        assertThat(reloaded.getActorId()).isEqualTo(actor);
        assertThat(reloaded.getAction()).isEqualTo("RESULT_RECORDED");
        assertThat(reloaded.getEntityType()).isEqualTo("RESULT");
        assertThat(reloaded.getEntityId()).isEqualTo(resultId);
        assertThat(reloaded.getDepartmentId()).isEqualTo(SEROLOGY);
        assertThat(reloaded.getDiff()).isEqualTo(DIFF);
        assertThat(auditEvents.findById(saved.getId())).isPresent();
    }

    @Test
    void systemActionsOutsideADepartmentHaveNoActorEntityOrDepartment() {
        AuditEvent saved = auditEvents.saveAndFlush(new AuditEvent(
                UUID.randomUUID(), AT, null, "SEED_LOADED", "SEED_BATCH", null, null, JSON.readTree("{}")));
        entityManager.clear();

        AuditEvent reloaded = auditEvents.findById(saved.getId()).orElseThrow();
        assertThat(reloaded.getActorId()).isNull();
        assertThat(reloaded.getEntityId()).isNull();
        assertThat(reloaded.getDepartmentId()).isNull();
    }

    @Test
    void auditLogIsListedNewestFirst() {
        auditEvents.save(audit(AT.minusSeconds(60)));
        auditEvents.save(audit(AT));
        auditEvents.save(audit(AT.minusSeconds(120)));
        entityManager.flush();
        entityManager.clear();

        assertThat(auditEvents.findAllByOrderByOccurredAtDesc(PageRequest.of(0, 10)))
                .extracting(AuditEvent::getOccurredAt)
                .containsExactly(AT, AT.minusSeconds(60), AT.minusSeconds(120));
        assertThat(auditEvents.count()).isEqualTo(3);
    }

    private static final Instant OPEN_FROM = AuditEventService.OPEN_FROM;
    private static final Instant OPEN_TO = AuditEventService.OPEN_TO;

    /**
     * S3.5: the four audit page queries; each applies its filters only, the range is half-open {@code [from, to)}.
     * Main-application plan M3.7 (erratum F2): the two queries without a department filter list only the rows of the
     * visible departments and the rows of no department; a row of a department not in {@code visible} (here
     * Microbiology, seeded) is absent, while the row of no department stays. Unit M3-U3, review 1, finding 1: the same
     * eight queries leave out a row of no department whose actor is in {@code withheld} (here a fixture user, the row a
     * {@code RESULT_RECORDED} between the others so every listing, keyset read and count below would show it), while
     * the system row of no department stays; with only the sentinel in {@code withheld} the row is listed (the
     * positive control: the predicate, not the range, hides it).
     */
    @Test
    void pageQueriesApplyOnlyTheGivenFilters() {
        UUID haemChem = SeededDepartments.HAEM_CHEM_ID;
        Set<UUID> visible = Set.of(haemChem, SEROLOGY, DepartmentFilter.NO_DEPARTMENT);
        UUID withheldActor = new SqlFixtures(jdbc).user("sealed.only.fixture");
        Set<UUID> withheld = AuditEventService.withheldActors(Set.of(withheldActor));
        AuditEvent withheldRow = auditEvents.save(new AuditEvent(
                UUID.randomUUID(), AT.minusSeconds(150), withheldActor, "RESULT_RECORDED", "SAMPLE", null, null, DIFF));
        AuditEvent serologyResult = auditEvents.save(audit(AT));
        AuditEvent haemChemResult = auditEvents.save(new AuditEvent(
                UUID.randomUUID(), AT.minusSeconds(60), actor, "RESULT_RECORDED", "RESULT", null, haemChem, DIFF));
        AuditEvent serologyExport = auditEvents.save(new AuditEvent(
                UUID.randomUUID(), AT.minusSeconds(120), actor, "EXPORT_CREATED", "EXPORT", null, SEROLOGY, DIFF));
        AuditEvent noDepartment = auditEvents.save(new AuditEvent(
                UUID.randomUUID(), AT.minusSeconds(180), null, "SEED_LOADED", "SEED_BATCH", null, null, DIFF));
        AuditEvent notVisible = auditEvents.save(new AuditEvent(
                UUID.randomUUID(),
                AT.minusSeconds(90),
                actor,
                "RESULT_RECORDED",
                "RESULT",
                null,
                SeededDepartments.MICRO_ID,
                DIFF));
        entityManager.flush();
        entityManager.clear();
        PageRequest newestFirst = PageRequest.of(
                0,
                10,
                org.springframework.data.domain.Sort.by(
                        org.springframework.data.domain.Sort.Order.desc("occurredAt"),
                        org.springframework.data.domain.Sort.Order.desc("id")));

        assertThat(auditEvents.findPage(OPEN_FROM, OPEN_TO, visible, withheld, newestFirst))
                .extracting(AuditEvent::getId)
                .containsExactly(
                        serologyResult.getId(), haemChemResult.getId(), serologyExport.getId(), noDepartment.getId())
                .doesNotContain(notVisible.getId());
        // A page smaller than the rows, so Spring Data runs the count query derived from findPage's @Query.
        assertThat(auditEvents
                        .findPage(OPEN_FROM, OPEN_TO, visible, withheld, PageRequest.of(0, 2, newestFirst.getSort()))
                        .getTotalElements())
                .as("the count follows the same predicate")
                .isEqualTo(4);
        assertThat(auditEvents.findPageWithAction(
                        "RESULT_RECORDED", OPEN_FROM, OPEN_TO, visible, withheld, newestFirst))
                .extracting(AuditEvent::getId)
                .containsExactly(serologyResult.getId(), haemChemResult.getId());
        assertThat(auditEvents.findPage(AT.minusSeconds(120), AT, visible, withheld, newestFirst))
                .as("from inclusive, to exclusive")
                .extracting(AuditEvent::getId)
                .containsExactly(haemChemResult.getId(), serologyExport.getId());
        assertThat(auditEvents.findPageInDepartment(SeededDepartments.MICRO_ID, OPEN_FROM, OPEN_TO, newestFirst))
                .as("positive control: the row not listed above is in the table")
                .extracting(AuditEvent::getId)
                .containsExactly(notVisible.getId());

        // M3.7 (erratum F2's fallback): the written-out keyset reads and counts apply the same predicate; "after" reads
        // newest first, "before" oldest first (nearest the position first).
        PageRequest firstRows = PageRequest.of(0, 10);
        assertThat(auditEvents.findPageAfter(
                        OPEN_FROM, OPEN_TO, visible, withheld, AT.plusSeconds(1), UUID.randomUUID(), firstRows))
                .extracting(AuditEvent::getId)
                .containsExactly(
                        serologyResult.getId(), haemChemResult.getId(), serologyExport.getId(), noDepartment.getId());
        assertThat(auditEvents.findPageBefore(
                        OPEN_FROM, OPEN_TO, visible, withheld, AT.minusSeconds(181), UUID.randomUUID(), firstRows))
                .extracting(AuditEvent::getId)
                .containsExactly(
                        noDepartment.getId(), serologyExport.getId(), haemChemResult.getId(), serologyResult.getId());
        assertThat(auditEvents.findPageWithActionAfter(
                        "RESULT_RECORDED",
                        OPEN_FROM,
                        OPEN_TO,
                        visible,
                        withheld,
                        AT.plusSeconds(1),
                        UUID.randomUUID(),
                        firstRows))
                .extracting(AuditEvent::getId)
                .containsExactly(serologyResult.getId(), haemChemResult.getId());
        assertThat(auditEvents.findPageWithActionBefore(
                        "RESULT_RECORDED",
                        OPEN_FROM,
                        OPEN_TO,
                        visible,
                        withheld,
                        AT.minusSeconds(181),
                        UUID.randomUUID(),
                        firstRows))
                .extracting(AuditEvent::getId)
                .containsExactly(haemChemResult.getId(), serologyResult.getId());
        // The positive control of the withheld-actor predicate: with only the sentinel withheld, the row is listed
        // (between the export and the seed row) and counted, with and without the action filter.
        Set<UUID> noneWithheld = AuditEventService.withheldActors(Set.of());
        assertThat(auditEvents.findPage(OPEN_FROM, OPEN_TO, visible, noneWithheld, newestFirst))
                .extracting(AuditEvent::getId)
                .containsExactly(
                        serologyResult.getId(),
                        haemChemResult.getId(),
                        serologyExport.getId(),
                        withheldRow.getId(),
                        noDepartment.getId());
        assertThat(auditEvents.countPageWithAction("RESULT_RECORDED", OPEN_FROM, OPEN_TO, visible, noneWithheld))
                .isEqualTo(3);
        assertThat(auditEvents.countPage(OPEN_FROM, OPEN_TO, visible, withheld)).isEqualTo(4);
        assertThat(auditEvents.countPageWithAction("RESULT_RECORDED", OPEN_FROM, OPEN_TO, visible, withheld))
                .isEqualTo(2);
        assertThat(auditEvents.findPageInDepartment(SEROLOGY, OPEN_FROM, OPEN_TO, newestFirst))
                .extracting(AuditEvent::getId)
                .containsExactly(serologyResult.getId(), serologyExport.getId());
        assertThat(auditEvents
                        .findPageInDepartmentWithAction(
                                SEROLOGY, "EXPORT_CREATED", AT.minusSeconds(120), OPEN_TO, newestFirst)
                        .getTotalElements())
                .isOne();
        assertThat(auditEvents.findPageInDepartmentWithAction(
                        haemChem, "EXPORT_CREATED", OPEN_FROM, OPEN_TO, newestFirst))
                .isEmpty();
    }

    /**
     * Unit M3-U4, review 1, privacy finding 1 (decision D329): each of the eight queries without a department filter
     * leaves out the session reaper's end (a {@code USER_SESSION} {@code SIGNED_OUT} row with no actor and no
     * department) of a session whose {@code SIGNED_IN} row names a withheld user, and keeps the reaper's end of a
     * visible user's session, a system row of another kind and a reaped end whose sign-in row is not in the table.
     * Positive control: with only the sentinel withheld, the hidden end (and the withheld user's sign-in) are listed and
     * counted.
     */
    @Test
    void theReapersEndOfAWithheldUsersSessionIsLeftOutByEveryQueryWithoutADepartment() {
        Set<UUID> visible = Set.of(SeededDepartments.HAEM_CHEM_ID, SEROLOGY, DepartmentFilter.NO_DEPARTMENT);
        UUID withheldActor = new SqlFixtures(jdbc).user("sealed.only.session");
        Set<UUID> withheld = AuditEventService.withheldActors(Set.of(withheldActor));
        UUID hiddenSession = UUID.randomUUID();
        UUID visibleSession = UUID.randomUUID();
        JsonNode reaper = JSON.readTree("{\"reason\": \"IDLE\", \"source\": \"session-reaper\"}");
        AuditEvent hiddenEnd = auditEvents.save(session(AT, null, "SIGNED_OUT", hiddenSession, reaper));
        AuditEvent visibleEnd =
                auditEvents.save(session(AT.minusSeconds(30), null, "SIGNED_OUT", visibleSession, reaper));
        AuditEvent hiddenStart = auditEvents.save(session(
                AT.minusSeconds(60),
                withheldActor,
                "SIGNED_IN",
                hiddenSession,
                JSON.readTree("{\"method\": \"LOCAL\"}")));
        AuditEvent seed = auditEvents.save(new AuditEvent(
                UUID.randomUUID(), AT.minusSeconds(90), null, "SEED_LOADED", "SEED_BATCH", null, null, DIFF));
        AuditEvent visibleStart = auditEvents.save(session(
                AT.minusSeconds(120), actor, "SIGNED_IN", visibleSession, JSON.readTree("{\"method\": \"LOCAL\"}")));
        AuditEvent orphanEnd =
                auditEvents.save(session(AT.minusSeconds(150), null, "SIGNED_OUT", UUID.randomUUID(), reaper));
        entityManager.flush();
        entityManager.clear();
        PageRequest newestFirst = PageRequest.of(
                0,
                10,
                org.springframework.data.domain.Sort.by(
                        org.springframework.data.domain.Sort.Order.desc("occurredAt"),
                        org.springframework.data.domain.Sort.Order.desc("id")));
        PageRequest firstRows = PageRequest.of(0, 10);
        UUID[] shown = {visibleEnd.getId(), seed.getId(), visibleStart.getId(), orphanEnd.getId()};
        UUID[] shownOldestFirst = {orphanEnd.getId(), visibleStart.getId(), seed.getId(), visibleEnd.getId()};

        assertThat(auditEvents.findPage(OPEN_FROM, OPEN_TO, visible, withheld, newestFirst))
                .extracting(AuditEvent::getId)
                .containsExactly(shown);
        assertThat(auditEvents
                        .findPage(OPEN_FROM, OPEN_TO, visible, withheld, PageRequest.of(0, 2, newestFirst.getSort()))
                        .getTotalElements())
                .as("findPage's derived count")
                .isEqualTo(4);
        assertThat(auditEvents.findPageWithAction("SIGNED_OUT", OPEN_FROM, OPEN_TO, visible, withheld, newestFirst))
                .extracting(AuditEvent::getId)
                .containsExactly(visibleEnd.getId(), orphanEnd.getId());
        assertThat(auditEvents.findPageAfter(
                        OPEN_FROM, OPEN_TO, visible, withheld, AT.plusSeconds(1), UUID.randomUUID(), firstRows))
                .extracting(AuditEvent::getId)
                .containsExactly(shown);
        assertThat(auditEvents.findPageBefore(
                        OPEN_FROM, OPEN_TO, visible, withheld, AT.minusSeconds(151), UUID.randomUUID(), firstRows))
                .extracting(AuditEvent::getId)
                .containsExactly(shownOldestFirst);
        assertThat(auditEvents.findPageWithActionAfter(
                        "SIGNED_OUT",
                        OPEN_FROM,
                        OPEN_TO,
                        visible,
                        withheld,
                        AT.plusSeconds(1),
                        UUID.randomUUID(),
                        firstRows))
                .extracting(AuditEvent::getId)
                .containsExactly(visibleEnd.getId(), orphanEnd.getId());
        assertThat(auditEvents.findPageWithActionBefore(
                        "SIGNED_OUT",
                        OPEN_FROM,
                        OPEN_TO,
                        visible,
                        withheld,
                        AT.minusSeconds(151),
                        UUID.randomUUID(),
                        firstRows))
                .extracting(AuditEvent::getId)
                .containsExactly(orphanEnd.getId(), visibleEnd.getId());
        assertThat(auditEvents.countPage(OPEN_FROM, OPEN_TO, visible, withheld)).isEqualTo(4);
        assertThat(auditEvents.countPageWithAction("SIGNED_OUT", OPEN_FROM, OPEN_TO, visible, withheld))
                .isEqualTo(2);

        // The positive control: with only the sentinel withheld, the hidden end and its sign-in are listed and counted.
        Set<UUID> noneWithheld = AuditEventService.withheldActors(Set.of());
        assertThat(auditEvents.findPage(OPEN_FROM, OPEN_TO, visible, noneWithheld, newestFirst))
                .extracting(AuditEvent::getId)
                .containsExactly(
                        hiddenEnd.getId(),
                        visibleEnd.getId(),
                        hiddenStart.getId(),
                        seed.getId(),
                        visibleStart.getId(),
                        orphanEnd.getId());
        assertThat(auditEvents.countPageWithAction("SIGNED_OUT", OPEN_FROM, OPEN_TO, visible, noneWithheld))
                .isEqualTo(3);
    }

    /**
     * The index of the withheld-session condition (migration {@code add_audit_event_session_sign_in_index}, decision
     * D329), read from the catalogue: on {@code (actor_id, entity_id)}, in that order, partial to exactly the
     * {@code SIGNED_IN} rows of {@code USER_SESSION} (the conditions the queries' subquery states, so the planner may
     * use it), valid, and commented.
     */
    @Test
    void theSessionSignInIndexIsOnActorAndEntityForSessionSignInsOnly() {
        record IndexRow(String columns, String predicate, boolean valid, String comment) {}
        List<IndexRow> found = jdbc.sql("""
                        SELECT (SELECT string_agg(a.attname, ',' ORDER BY k.ord)
                                  FROM unnest(i.indkey) WITH ORDINALITY AS k(attnum, ord)
                                  JOIN pg_attribute a ON a.attrelid = i.indrelid AND a.attnum = k.attnum) AS columns,
                               pg_get_expr(i.indpred, i.indrelid) AS predicate,
                               i.indisvalid AS valid,
                               obj_description(i.indexrelid, 'pg_class') AS comment
                          FROM pg_index i
                          JOIN pg_class c ON c.oid = i.indexrelid
                         WHERE i.indrelid = 'audit_event'::regclass AND c.relname = 'audit_event_session_sign_in_actor_idx'
                        """)
                .query((rs, n) -> new IndexRow(
                        rs.getString("columns"),
                        rs.getString("predicate"),
                        rs.getBoolean("valid"),
                        rs.getString("comment")))
                .list();

        assertThat(found).singleElement().satisfies(index -> {
            assertThat(index.columns()).isEqualTo("actor_id,entity_id");
            assertThat(index.predicate())
                    .isEqualTo("((entity_type = 'USER_SESSION'::text) AND (action = 'SIGNED_IN'::text))");
            assertThat(index.valid()).isTrue();
            assertThat(index.comment()).contains("D329").contains("Ids only");
        });
    }

    /** A session audit row of no department ({@code USER_SESSION}, the lifetime's id as entity id). */
    private static AuditEvent session(Instant at, UUID actorId, String action, UUID sessionId, JsonNode diff) {
        return new AuditEvent(UUID.randomUUID(), at, actorId, action, "USER_SESSION", sessionId, null, diff);
    }

    @Test
    void duplicateEventIdIsRejected() {
        UUID eventId = UUID.randomUUID();
        auditEvents.saveAndFlush(
                new AuditEvent(eventId, AT, actor, "RESULT_RECORDED", "RESULT", UUID.randomUUID(), SEROLOGY, DIFF));

        assertViolates(
                "audit_event_event_id_key",
                () -> auditEvents.saveAndFlush(new AuditEvent(
                        eventId, AT, actor, "RESULT_RECORDED", "RESULT", UUID.randomUUID(), SEROLOGY, DIFF)));
    }

    @Test
    void redeliveredEventInsertsNothingWithOnConflictDoNothing() {
        UUID eventId = UUID.randomUUID();

        int first = insertIfAbsent(eventId);
        int second = insertIfAbsent(eventId);

        assertThat(first).isEqualTo(1);
        assertThat(second).isZero();
        assertThat(auditEvents.count()).isEqualTo(1);
    }

    @Test
    void savedAuditEventIsNeverUpdatedEvenIfManagedStateChanges() throws Exception {
        AuditEvent managed = auditEvents.saveAndFlush(audit(AT));

        // Bypass the (absent) mutators and change the managed entity's mapped state directly: it must never reach
        // the database (@Immutable and updatable = false on every column).
        java.lang.reflect.Field action = AuditEvent.class.getDeclaredField("action");
        action.setAccessible(true);
        action.set(managed, "TAMPERED");
        auditEvents.save(managed);
        entityManager.flush();
        entityManager.clear();

        assertThat(auditEvents.findById(managed.getId()).orElseThrow().getAction())
                .isEqualTo("RESULT_RECORDED");
    }

    @Test
    void repositoryHasNoDeleteOrUpdatePath() {
        List<String> methods = Arrays.stream(AuditEventRepository.class.getMethods())
                .map(Method::getName)
                .toList();

        assertThat(methods)
                .containsExactlyInAnyOrder(
                        "save",
                        "saveAndFlush",
                        "findById",
                        "findByEventId",
                        "findAllByOrderByOccurredAtDesc",
                        "findPage",
                        "findPageWithAction",
                        "findPageInDepartment",
                        "findPageInDepartmentWithAction",
                        // M1.12: the keyset pages of the same four filters, and their counts (reads only). The two
                        // without a department filter are written out after and before a position, with their counts,
                        // and carry the visible departments (M3.7, erratum F2's fallback).
                        "findPageAfter",
                        "findPageBefore",
                        "findPageWithActionAfter",
                        "findPageWithActionBefore",
                        "findByDepartmentIdAndOccurredAtGreaterThanEqualAndOccurredAtLessThan",
                        "findByDepartmentIdAndActionAndOccurredAtGreaterThanEqualAndOccurredAtLessThan",
                        "countPage",
                        "countPageWithAction",
                        "countByDepartmentIdAndOccurredAtGreaterThanEqualAndOccurredAtLessThan",
                        "countByDepartmentIdAndActionAndOccurredAtGreaterThanEqualAndOccurredAtLessThan",
                        "count");
        assertThat(AuditEvent.class.getDeclaredMethods())
                .extracting(Method::getName)
                .noneMatch(name -> name.startsWith("set") || name.startsWith("update") || name.startsWith("change"));
    }

    /**
     * Never relax this (the privacy review of unit M4-C1a, round 2, note 8): a cascading foreign key action (ON DELETE
     * or ON UPDATE CASCADE, SET NULL or SET DEFAULT) runs as the owner of the table that holds the key, and any role
     * can switch {@code labplatform.audit_purge} on, so the serving login could delete a department or a user and the
     * cascade would pass the append-only trigger. The audit log's append-only migration says the same in its header.
     */
    @Test
    void auditForeignKeysNeverCascade() {
        // confdeltype / confupdtype: a = no action, r = restrict, c = cascade, n = set null, d = set default.
        List<String> actions = jdbc.sql("""
                        SELECT conname || ':' || confdeltype::text || confupdtype::text
                          FROM pg_constraint
                         WHERE conrelid = 'audit_event'::regclass AND contype = 'f'
                         ORDER BY conname
                        """).query(String.class).list();

        assertThat(actions).containsExactly("audit_event_actor_fk:ra", "audit_event_department_fk:ra");
    }

    @Test
    void auditOfAnUnknownActorIsRejected() {
        assertViolates(
                "audit_event_actor_fk",
                () -> auditEvents.saveAndFlush(new AuditEvent(
                        UUID.randomUUID(), AT, UUID.randomUUID(), "RESULT_RECORDED", "RESULT", null, null, DIFF)));
    }

    @Test
    void actionMustBeUpperSnakeCase() {
        assertViolates(
                "audit_event_action_format_check",
                () -> jdbc.sql("""
                                INSERT INTO audit_event (id, event_id, occurred_at, action, entity_type)
                                VALUES (:id, :eventId, now(), 'result recorded', 'RESULT')
                                """)
                        .param("id", UUID.randomUUID())
                        .param("eventId", UUID.randomUUID())
                        .update());
    }

    @Test
    void diffMustBeAJsonObject() {
        assertViolates(
                "audit_event_diff_object_check",
                () -> jdbc.sql("""
                                INSERT INTO audit_event (id, event_id, occurred_at, action, entity_type, diff)
                                VALUES (:id, :eventId, now(), 'RESULT_RECORDED', 'RESULT', '"text"'::jsonb)
                                """)
                        .param("id", UUID.randomUUID())
                        .param("eventId", UUID.randomUUID())
                        .update());
    }

    @Test
    void constructorRejectsInvalidValues() {
        assertThatThrownBy(() -> new AuditEvent(UUID.randomUUID(), AT, null, "recorded", "RESULT", null, null, DIFF))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AuditEvent(
                        UUID.randomUUID(), AT, null, "RESULT_RECORDED", "RESULT", null, null, JSON.readTree("[]")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AuditEvent(null, AT, null, "RESULT_RECORDED", "RESULT", null, null, DIFF))
                .isInstanceOf(NullPointerException.class);
    }

    private AuditEvent audit(Instant at) {
        return new AuditEvent(
                UUID.randomUUID(), at, actor, "RESULT_RECORDED", "RESULT", UUID.randomUUID(), SEROLOGY, DIFF);
    }

    private int insertIfAbsent(UUID eventId) {
        return jdbc.sql("""
                        INSERT INTO audit_event (id, event_id, occurred_at, actor_id, action, entity_type, entity_id,
                                                 department_id, diff)
                        VALUES (:id, :eventId, now(), :actor, 'RESULT_RECORDED', 'RESULT', :entity, :department,
                                '{}'::jsonb)
                        ON CONFLICT (event_id) DO NOTHING
                        """)
                .param("id", UUID.randomUUID())
                .param("eventId", eventId)
                .param("actor", actor)
                .param("entity", UUID.randomUUID())
                .param("department", SEROLOGY)
                .update();
    }
}
