package gy.gov.moh.nphrl.labplatform.audit.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import gy.gov.moh.nphrl.labplatform.TestcontainersConfiguration;
import gy.gov.moh.nphrl.labplatform.config.SeededDepartments;
import gy.gov.moh.nphrl.labplatform.identity.AccessContext;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.DepartmentCatalog;
import gy.gov.moh.nphrl.labplatform.identity.Permission;
import gy.gov.moh.nphrl.labplatform.shared.RetentionPurged;
import gy.gov.moh.nphrl.labplatform.shared.RetentionSource;
import gy.gov.moh.nphrl.labplatform.shared.UuidV7;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.EnumSet;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code AuditLog.on(RetentionPurged)} on PostgreSQL 17 (main-application plan, section 5d, part (g); step M4.16a), in the
 * shared context: the event published in a transaction writes one {@code RETENTION_PURGED} row in it, with no actor, no
 * department, no entity, entity type {@code RETENTION} and a {@code diff} of exactly {@code target}, {@code cutoff},
 * {@code rows} and {@code source} ({@code retention}, or {@code jobs} for the purge of finished background jobs); the row
 * rolls back with its transaction; and outside a transaction the listener refuses ({@code Propagation.MANDATORY}), so a
 * purge can never be recorded apart from its deletion.
 *
 * <p>Each case's rows are found by their event ids (UUIDv7, made here), since audit rows cannot be deleted.
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class RetentionPurgedAuditIT {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    /** A cutoff with microseconds, as the job truncates it. */
    private static final Instant CUTOFF = Instant.parse("2026-03-01T02:00:00.123456Z");

    private static final Instant OCCURRED = Instant.parse("2026-03-08T02:00:00Z");

    @Autowired
    private ApplicationEventPublisher events;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Test
    void eachOriginWritesOneSystemRowWithExactlyItsFourKeys() {
        for (RetentionSource origin : RetentionSource.values()) {
            UUID eventId = UuidV7.next();

            new TransactionTemplate(transactionManager)
                    .executeWithoutResult(status -> events.publishEvent(
                            new RetentionPurged(eventId, OCCURRED, "planted-target", CUTOFF, 42L, origin)));

            List<Row> rows = rowsOf(eventId);
            assertThat(rows).as(origin.name()).hasSize(1);
            Row row = rows.getFirst();
            assertThat(row.action()).isEqualTo("RETENTION_PURGED");
            assertThat(row.entityType()).isEqualTo("RETENTION");
            assertThat(row.entityId()).isNull();
            assertThat(row.actorId()).as("a system event: no actor").isNull();
            assertThat(row.departmentId()).isNull();
            assertThat(row.occurredAt()).isEqualTo(OCCURRED);
            JsonNode diff = JSON.readTree(row.diff());
            assertThat(diff.propertyNames()).containsExactlyInAnyOrder("target", "cutoff", "rows", "source");
            assertThat(diff.get("target").asString()).isEqualTo("planted-target");
            assertThat(diff.get("cutoff").asString())
                    .as("UTC text with six fractional digits, as the purge function writes its own")
                    .isEqualTo("2026-03-01T02:00:00.123456Z");
            assertThat(diff.get("rows").asLong()).isEqualTo(42L);
            assertThat(diff.get("source").asString()).isEqualTo(origin.code());
        }
    }

    @Test
    void theRowRollsBackWithItsTransaction() {
        UUID eventId = UuidV7.next();

        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            events.publishEvent(
                    new RetentionPurged(eventId, OCCURRED, "planted-target", CUTOFF, 0L, RetentionSource.RETENTION));
            assertThat(rowsOf(eventId)).as("written in the transaction").hasSize(1);
            status.setRollbackOnly();
        });

        assertThat(rowsOf(eventId)).as("rolled back with the purge").isEmpty();
    }

    @Test
    void outsideATransactionTheListenerRefusesAndWritesNothing() {
        UUID eventId = UuidV7.next();

        assertThatThrownBy(() -> events.publishEvent(
                        new RetentionPurged(eventId, OCCURRED, "planted-target", CUTOFF, 0L, RetentionSource.JOBS)))
                .isInstanceOf(IllegalTransactionStateException.class);
        assertThat(rowsOf(eventId)).isEmpty();
    }

    /**
     * The listener's own line (privacy review of unit M4-C1c, note 7): published inside a user's scope, even in a
     * transaction, the event is refused and writes nothing. The publishers' own refusals are not on this path (the test
     * publishes the event itself), so this case holds the listener's line alone.
     */
    @Test
    void insideAUsersScopeTheListenerRefusesAndWritesNothing() {
        UUID eventId = UuidV7.next();
        AccessContext user = AccessContext.forUser(
                UUID.randomUUID(),
                List.of(AccessContext.Grant.inDepartment(
                        SeededDepartments.HAEM_CHEM_ID, EnumSet.of(Permission.RESULT_READ))),
                DepartmentCatalog.unrestricted(List.of(SeededDepartments.HAEM_CHEM_ID)));

        try (AccessContextHolder.OpenScope scope = AccessContextHolder.openUserScope(user)) {
            assertThatThrownBy(() -> new TransactionTemplate(transactionManager)
                            .executeWithoutResult(status -> events.publishEvent(new RetentionPurged(
                                    eventId, OCCURRED, "planted-target", CUTOFF, 0L, RetentionSource.RETENTION))))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessage(AuditLog.RETENTION_IN_A_USER_SCOPE);
        }
        assertThat(rowsOf(eventId)).isEmpty();
    }

    record Row(
            String action,
            String entityType,
            UUID entityId,
            UUID actorId,
            UUID departmentId,
            Instant occurredAt,
            String diff) {}

    private List<Row> rowsOf(UUID eventId) {
        return jdbc.sql("""
                        SELECT action, entity_type, entity_id, actor_id, department_id, occurred_at, diff::text AS diff
                          FROM audit_event
                         WHERE event_id = :eventId
                        """)
                .param("eventId", eventId)
                .query((result, rowNumber) -> new Row(
                        result.getString("action"),
                        result.getString("entity_type"),
                        result.getObject("entity_id", UUID.class),
                        result.getObject("actor_id", UUID.class),
                        result.getObject("department_id", UUID.class),
                        result.getObject("occurred_at", OffsetDateTime.class).toInstant(),
                        result.getString("diff")))
                .list();
    }
}
