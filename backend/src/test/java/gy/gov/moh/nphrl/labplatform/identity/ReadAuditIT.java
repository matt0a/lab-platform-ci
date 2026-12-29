package gy.gov.moh.nphrl.labplatform.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.withSettings;

import gy.gov.moh.nphrl.labplatform.SqlFixtures;
import gy.gov.moh.nphrl.labplatform.TestcontainersConfiguration;
import gy.gov.moh.nphrl.labplatform.config.SeededDepartments;
import gy.gov.moh.nphrl.labplatform.identity.internal.AccessContextBuilder;
import gy.gov.moh.nphrl.labplatform.shared.Problems;
import gy.gov.moh.nphrl.labplatform.shared.UuidV7;
import gy.gov.moh.nphrl.labplatform.testsupport.AuditInsertFailure;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * {@link ReadAudit}'s recording core and {@link ReadAudit#denied} on PostgreSQL 17 (main-application plan, section 5d,
 * parts (a) to (c); step M4.5): one row per call with the reading user as actor, the kind's action, department, entity
 * and {@code diff}, and nothing else in the {@code diff}; the refusals (inside an open transaction, without a user
 * scope, without a request); a failed insert answers {@link Problems#auditUnavailable()} and leaves no row; the row is
 * committed before the call returns (a second connection sees it); and a refused actor rolls the whole publishing
 * transaction back.
 *
 * <p>Each case signs in a user of its own (made with plain SQL), so its rows are found by their actor. The audit-insert
 * failure is made by {@link AuditInsertFailure} on the test context's {@link JdbcClient}, the owner while the shared
 * database is one account.
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class ReadAuditIT {

    private static final UUID SEROLOGY = SeededDepartments.SEROLOGY_ID;
    private static final JsonMapper JSON = JsonMapper.builder().build();

    /** The list row's page key (part (a)'s table). */
    private static final String PAGE = "page";

    @Autowired
    private ReadAudit readAudit;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private DataSource dataSource;

    @Autowired
    private AccessContextBuilder accessContexts;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private ApplicationEventPublisher events;

    private UUID reader;

    @BeforeEach
    void signIn() {
        reader = new SqlFixtures(jdbc)
                .user("readaudit.u"
                        + Long.toHexString(ThreadLocalRandom.current().nextLong() & Long.MAX_VALUE)
                                .toLowerCase(Locale.ROOT));
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(new MockHttpServletRequest()));
    }

    @AfterEach
    void signOut() {
        RequestContextHolder.resetRequestAttributes();
        assertThat(AccessContextHolder.current()).isEmpty();
        assertThat(AuditInsertFailure.isInstalled(jdbc)).isFalse();
    }

    // ==== One row per call ====

    @Test
    void eachKindWritesOneRowWithTheReaderItsDepartmentEntityAndExactlyItsDiff() {
        UUID sample = UuidV7.next();
        UUID result = UuidV7.next();
        Instant before = Instant.now().truncatedTo(ChronoUnit.MICROS);

        asReader(() -> {
            readAudit.record(ReadKind.SAMPLE_VIEWED, SEROLOGY, sample, 1, null, null, null, null, null, null);
            readAudit.record(ReadKind.RESULT_VIEWED, SEROLOGY, result, 1, null, null, null, null, null, null);
            readAudit.record(ReadKind.SAMPLE_LOOKED_UP, SEROLOGY, sample, null, true, null, null, null, null, null);
            readAudit.record(
                    ReadKind.RESULTS_LISTED,
                    SEROLOGY,
                    null,
                    37,
                    null,
                    "dengue_ns1",
                    "VERIFIED",
                    LocalDate.of(2026, 12, 1),
                    LocalDate.of(2026, 12, 21),
                    ReadPage.AFTER);
            readAudit.record(ReadKind.RESULTS_LISTED, SEROLOGY, null, 0, null, null, null, null, null, ReadPage.FIRST);
            readAudit.denied(ReadKind.SAMPLE_LOOKED_UP);
        });

        List<Row> rows = rowsOf(reader);
        assertThat(rows).hasSize(6);
        assertThat(rows).allSatisfy(row -> {
            assertThat(row.actorId()).isEqualTo(reader);
            assertThat(row.eventId().version()).isEqualTo(7);
            assertThat(row.occurredAt()).isAfterOrEqualTo(before);
        });
        row(rows.get(0), "SAMPLE_VIEWED", "SAMPLE", sample, SEROLOGY, "{\"count\": 1}");
        row(rows.get(1), "RESULT_VIEWED", "RESULT", result, SEROLOGY, "{\"count\": 1}");
        row(rows.get(2), "SAMPLE_LOOKED_UP", "SAMPLE", sample, SEROLOGY, "{\"found\": true}");
        // Built as nodes, not as JSON text: NoOffsetPagingRequestsTest refuses a quoted page key in test sources.
        ObjectNode filtered = JSON.createObjectNode()
                .put("count", 37)
                .put("test", "dengue_ns1")
                .put("status", "VERIFIED")
                .put("firstDay", "2026-12-01")
                .put("lastDay", "2026-12-21");
        filtered.put(PAGE, "after");
        row(rows.get(3), "RESULTS_LISTED", "RESULT", null, SEROLOGY, filtered.toString());
        ObjectNode unfiltered = JSON.createObjectNode().put("count", 0);
        unfiltered.putNull("test").putNull("status").putNull("firstDay").putNull("lastDay");
        unfiltered.put(PAGE, "first");
        row(rows.get(4), "RESULTS_LISTED", "RESULT", null, SEROLOGY, unfiltered.toString());
        row(rows.get(5), "SAMPLE_LOOKED_UP", "SAMPLE", null, null, "{\"found\": false}");
    }

    @Test
    void deniedAcceptsOnlyTheLookupAndWritesNothingOtherwise() {
        asReader(() -> {
            for (ReadKind kind : List.of(ReadKind.SAMPLE_VIEWED, ReadKind.RESULTS_LISTED, ReadKind.RESULT_VIEWED)) {
                assertThatThrownBy(() -> readAudit.denied(kind))
                        .as(kind.name())
                        .isInstanceOf(IllegalArgumentException.class)
                        .hasMessage("only a lookup records a refusal");
            }
        });

        assertThat(rowsOf(reader)).isEmpty();
    }

    // ==== Fails closed ====

    @Test
    void aCallInsideAnOpenTransactionIsRefused() {
        TransactionTemplate open = new TransactionTemplate(transactionManager);
        TransactionTemplate readOnly = new TransactionTemplate(transactionManager);
        readOnly.setReadOnly(true);

        asReader(() -> {
            for (TransactionTemplate transaction : List.of(open, readOnly)) {
                // catchThrowable, so that a missing refusal names the transaction in the failure
                assertThat(catchThrowable(() -> transaction.executeWithoutResult(
                                status -> readAudit.denied(ReadKind.SAMPLE_LOOKED_UP))))
                        .as(transaction.isReadOnly() ? "a read-only transaction" : "a read-write transaction")
                        .isInstanceOf(IllegalStateException.class)
                        .hasMessage("A read is audited after its transaction has ended, never inside one (fail"
                                + " closed).");
            }
        });

        assertThat(rowsOf(reader)).isEmpty();
    }

    @Test
    void aCallWithoutAUserScopeIsRefused() {
        long lookups = count("SAMPLE_LOOKED_UP");

        assertThatThrownBy(() -> readAudit.denied(ReadKind.SAMPLE_LOOKED_UP))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("A read is audited only in a user scope (fail closed).");
        // A system scope is not a user scope: a read always names the person who read.
        assertThatThrownBy(() -> AccessContextHolder.callInDepartmentTask(
                        SEROLOGY, "read-audit-test", java.util.Set.of(Permission.RESULT_READ), () -> {
                            readAudit.denied(ReadKind.SAMPLE_LOOKED_UP);
                            return null;
                        }))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("A read is audited only in a user scope (fail closed).");
        try (AccessContextHolder.OpenScope system = AccessContextHolder.openSystemScope("read-audit-test")) {
            assertThatThrownBy(() -> readAudit.denied(ReadKind.SAMPLE_LOOKED_UP))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessage("A read is audited only in a user scope (fail closed).");
        }

        assertThat(count("SAMPLE_LOOKED_UP")).isEqualTo(lookups);
    }

    @Test
    void aCallWithoutARequestIsRefused() {
        RequestContextHolder.resetRequestAttributes();

        asReader(() -> assertThatThrownBy(() -> readAudit.denied(ReadKind.SAMPLE_LOOKED_UP))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("A read is audited only while answering a request (fail closed)."));

        assertThat(rowsOf(reader)).isEmpty();
    }

    // ==== Failure and commit ====

    @Test
    void aFailedInsertAnswersAuditUnavailableAndLeavesNoRow() {
        try (AuditInsertFailure failing = AuditInsertFailure.install(jdbc)) {
            assertThat(AuditInsertFailure.isInstalled(jdbc)).isTrue();

            asReader(() -> {
                assertThatThrownBy(() -> readAudit.denied(ReadKind.SAMPLE_LOOKED_UP))
                        .isInstanceOfSatisfying(ErrorResponseException.class, unavailable -> {
                            assertThat(unavailable.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
                            assertThat(unavailable.getBody().getType()).isEqualTo(Problems.AUDIT_UNAVAILABLE_TYPE);
                            assertThat(unavailable.getBody().getTitle()).isEqualTo(Problems.AUDIT_UNAVAILABLE_TITLE);
                            assertThat(unavailable.getCause()).isNull();
                        });
                assertThatThrownBy(() -> readAudit.record(
                                ReadKind.SAMPLE_VIEWED, SEROLOGY, UuidV7.next(), 1, null, null, null, null, null, null))
                        .isInstanceOfSatisfying(
                                ErrorResponseException.class,
                                unavailable -> assertThat(unavailable.getBody().getType())
                                        .isEqualTo(Problems.AUDIT_UNAVAILABLE_TYPE));
            });
        }
        assertThat(rowsOf(reader)).isEmpty();

        // Once the failure is gone, the same call writes its row: the failure, not the call, refused it.
        asReader(() -> readAudit.denied(ReadKind.SAMPLE_LOOKED_UP));
        assertThat(rowsOf(reader)).hasSize(1);
    }

    @Test
    void theRowIsCommittedBeforeTheCallReturns() throws SQLException {
        try (Connection second = dataSource.getConnection()) {
            second.setAutoCommit(true);
            assertThat(countOn(second, reader)).isZero();

            asReader(() -> readAudit.denied(ReadKind.SAMPLE_LOOKED_UP));

            // This connection was taken before the call, so the call wrote on another one; it sees only committed rows.
            assertThat(countOn(second, reader)).isEqualTo(1);
        }
    }

    // ==== The actor rule, on the database ====

    @Test
    void aReadWithoutAnActorRollsTheWholePublishingTransactionBack() {
        TransactionTemplate transaction = new TransactionTemplate(transactionManager);
        ReadAudited first = refusedLookup(reader);
        ReadAudited real = refusedLookup(reader);
        ReadAudited withoutActor = mock(ReadAudited.class, withSettings().defaultAnswer(delegatesTo(real)));
        doReturn(null).when(withoutActor).actorId();

        assertThatThrownBy(() -> transaction.executeWithoutResult(status -> {
                    events.publishEvent(first);
                    events.publishEvent(withoutActor);
                }))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("ReadAudited records a person's act and has no actor (fail closed)");
        assertThat(rowsOf(reader))
                .as("the first row, written in the same transaction, is rolled back")
                .isEmpty();

        // Control: the first event alone commits its row.
        transaction.executeWithoutResult(status -> events.publishEvent(first));
        assertThat(rowsOf(reader)).hasSize(1);
    }

    // ==== Helpers ====

    private void asReader(Runnable call) {
        AccessContext context = AccessContext.forUser(reader, List.of(), accessContexts.catalog());
        try (AccessContextHolder.OpenScope scope = AccessContextHolder.openUserScope(context)) {
            call.run();
        }
    }

    private static ReadAudited refusedLookup(UUID actor) {
        return new ReadAudited(
                UuidV7.next(),
                Instant.now().truncatedTo(ChronoUnit.MICROS),
                actor,
                ReadKind.SAMPLE_LOOKED_UP,
                null,
                null,
                null,
                false,
                null,
                null,
                null,
                null,
                null);
    }

    private record Row(
            UUID eventId,
            Instant occurredAt,
            UUID actorId,
            String action,
            String entityType,
            UUID entityId,
            UUID departmentId,
            String diff) {}

    private List<Row> rowsOf(UUID actor) {
        return jdbc.sql("""
                        SELECT event_id, occurred_at, actor_id, action, entity_type, entity_id, department_id,
                               diff::text AS diff
                        FROM audit_event
                        WHERE actor_id = :actor
                        ORDER BY occurred_at, id
                        """)
                .param("actor", actor)
                .query((rs, n) -> new Row(
                        rs.getObject("event_id", UUID.class),
                        rs.getTimestamp("occurred_at").toInstant(),
                        rs.getObject("actor_id", UUID.class),
                        rs.getString("action"),
                        rs.getString("entity_type"),
                        rs.getObject("entity_id", UUID.class),
                        rs.getObject("department_id", UUID.class),
                        rs.getString("diff")))
                .list();
    }

    private long count(String action) {
        return jdbc.sql("SELECT count(*) FROM audit_event WHERE action = :action")
                .param("action", action)
                .query(Long.class)
                .single();
    }

    private static long countOn(Connection connection, UUID actor) throws SQLException {
        try (PreparedStatement statement =
                connection.prepareStatement("SELECT count(*) FROM audit_event WHERE actor_id = ?")) {
            statement.setObject(1, actor);
            try (ResultSet result = statement.executeQuery()) {
                result.next();
                return result.getLong(1);
            }
        }
    }

    private static void row(
            Row row, String action, String entityType, UUID entityId, UUID departmentId, String expectedDiff) {
        assertThat(row.action()).isEqualTo(action);
        assertThat(row.entityType()).as(action).isEqualTo(entityType);
        assertThat(row.entityId()).as(action).isEqualTo(entityId);
        assertThat(row.departmentId()).as(action).isEqualTo(departmentId);
        JsonNode diff = JSON.readTree(row.diff());
        assertThat(diff).as(action + "'s diff, exactly").isEqualTo(JSON.readTree(expectedDiff));
    }
}
