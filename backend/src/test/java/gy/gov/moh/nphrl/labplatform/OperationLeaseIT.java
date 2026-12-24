package gy.gov.moh.nphrl.labplatform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

/**
 * The operation lease (main-application plan M1.5a, Amendment 4, D158), written before the implementation: a key's
 * lease starts when it is issued, the window holding the save renews it with {@code POST
 * /api/v1/operations/{key}/heartbeat} while the operation is ISSUED, and the operation shows {@code active} while the
 * lease has not lapsed. Every lease time is the database's ({@code clock_timestamp()}); the tests move a lease with SQL
 * relative to that clock and never sleep.
 *
 * <ul>
 *   <li>Issue starts a lease of 20 s; a lapsed lease reads inactive on get and list; a heartbeat renews a lapsed lease
 *       and never shortens a later one; a resolved operation is never renewed and never active.
 *   <li>The heartbeat locks only the lease row: it lands while another connection holds the operation row, and a
 *       heartbeat that waited for the lease row renews nothing if the operation was resolved meanwhile.
 *   <li>The table: no lease row reads inactive; the foreign keys pin a lease to its operation's user and department;
 *       a NOT NULL {@code department_id} referencing {@code department}.
 *   <li>Isolation: another user's key and a revoked create permission answer the fixed 404 with nothing changed (and
 *       the heartbeat works again once the permission is restored); a login with no create permission gets 403.
 * </ul>
 *
 * <p>M1.5b, the conditional abandon ({@code POST /api/v1/operations/{key}/abandon?ifInactive=true}): an ISSUED operation
 * whose lease is active is left ISSUED; otherwise the abandon is today's. It locks the operation row (waiting for a
 * create), then the lease row, then compares in a statement of its own. Both orders of a renewal and a conditional
 * abandon are made deterministic with a second connection; a create that holds the row is waited for, also when it
 * rolls back; a renewal committed just before the old expiry is seen; the refused values, and isolation as for the
 * heartbeat.
 */
class OperationLeaseIT extends SamplesAndResultsApiSupport {

    /** The statement a heartbeat (or, from M1.5b, a conditional abandon) waits on while another holds the lease row. */
    private static final String LEASE_ROW_LOCK = "%operation_lease%FOR UPDATE%";

    private static final Duration WAIT = Duration.ofSeconds(30);

    // ---- the lease and `active` ----

    @Test
    void issueStartsALeaseOfTwentySecondsAndAnswersActive() throws Exception {
        MvcResult issued = issueWithToken(tokenFor(SEROLOGY_ENTRY), "sample", "serology");

        assertThat(issued.getResponse().getStatus()).isEqualTo(201);
        JsonNode operation = json(issued);
        String key = operation.get("key").asString();
        assertThat(operation.get("active").isBoolean()).isTrue();
        assertThat(operation.get("active").booleanValue()).isTrue();
        assertThat(secondsLeft(key)).isGreaterThan(15.0).isLessThanOrEqualTo(20.0);
        assertThat(jdbc.sql("""
                        SELECT lease.user_id = op.user_id AND lease.department_id = op.department_id
                          FROM operation_lease lease JOIN operation op ON op.id = lease.operation_id
                         WHERE lease.operation_id = :id
                        """)
                        .param("id", UUID.fromString(key))
                        .query(Boolean.class)
                        .single())
                .as("the lease carries its operation's user and department")
                .isTrue();
    }

    @Test
    void aLapsedLeaseIsInactiveOnGetAndListAndALaterOneActive() throws Exception {
        String token = tokenFor(SEROLOGY_ENTRY);
        String key = issueKeyWithToken(token, "sample", "serology");

        setLease(key, "clock_timestamp() - interval '1 millisecond'");
        JsonNode lapsedGet = json(getWithToken(token, OPERATIONS + "/" + key));
        JsonNode lapsedListed = listed(token, key);
        setLease(key, "clock_timestamp() + interval '1 hour'");
        JsonNode laterGet = json(getWithToken(token, OPERATIONS + "/" + key));
        JsonNode laterListed = listed(token, key);

        assertThat(lapsedGet.get("status").asString()).isEqualTo("ISSUED");
        assertThat(lapsedGet.get("active").booleanValue()).isFalse();
        assertThat(lapsedListed.get("active").booleanValue()).isFalse();
        assertThat(laterGet.get("active").booleanValue()).isTrue();
        assertThat(laterListed.get("active").booleanValue()).isTrue();
    }

    @Test
    void aHeartbeatRenewsALapsedLeaseAndNeverShortensALaterOne() throws Exception {
        String token = tokenFor(SEROLOGY_ENTRY);
        String key = issueKeyWithToken(token, "sample", "serology");
        setLease(key, "clock_timestamp() - interval '1 millisecond'");

        MvcResult renewed = operationAction(token, key, "heartbeat");

        assertThat(renewed.getResponse().getStatus()).isEqualTo(204);
        assertThat(renewed.getResponse().getContentAsString()).isEmpty();
        assertThat(secondsLeft(key)).isGreaterThan(15.0).isLessThanOrEqualTo(20.0);
        assertThat(json(getWithToken(token, OPERATIONS + "/" + key))
                        .get("active")
                        .booleanValue())
                .isTrue();

        setLease(key, "clock_timestamp() + interval '1 hour'");
        OffsetDateTime later = leaseUntil(key);

        assertThat(operationAction(token, key, "heartbeat").getResponse().getStatus())
                .isEqualTo(204);
        assertThat(leaseUntil(key)).as("never shortened").isEqualTo(later);
        assertThat(operationStatus(key)).isEqualTo("ISSUED");
    }

    @Test
    void aHeartbeatOnACompletedOrAbandonedOperationChangesNothing() throws Exception {
        String token = tokenFor(SEROLOGY_ENTRY);
        String completed = issueKeyWithToken(token, "sample", "serology");
        assertThat(postWithTokenAndKey(token, SAMPLES, sampleBody("serology"), completed)
                        .getResponse()
                        .getStatus())
                .isEqualTo(201);
        String abandoned = issueKeyWithToken(token, "result", "serology");
        assertThat(operationAction(token, abandoned, "abandon").getResponse().getStatus())
                .isEqualTo(200);

        for (String key : List.of(completed, abandoned)) {
            // Lapsed, so a renewal would show.
            setLease(key, "clock_timestamp() - interval '1 millisecond'");
            OffsetDateTime before = leaseUntil(key);
            String status = operationStatus(key);

            MvcResult heartbeat = operationAction(token, key, "heartbeat");

            assertThat(heartbeat.getResponse().getStatus()).as(status).isEqualTo(204);
            assertThat(leaseUntil(key)).as(status).isEqualTo(before);
            assertThat(operationStatus(key)).isEqualTo(status);
            assertThat(json(getWithToken(token, OPERATIONS + "/" + key))
                            .get("active")
                            .booleanValue())
                    .as(status)
                    .isFalse();
        }
        // An active lease does not make a resolved operation active either.
        setLease(completed, "clock_timestamp() + interval '1 hour'");
        assertThat(json(getWithToken(token, OPERATIONS + "/" + completed))
                        .get("active")
                        .booleanValue())
                .isFalse();
    }

    // ---- locks ----

    /**
     * A create holds the operation row for its whole transaction; the heartbeat must still land meanwhile. Another
     * connection holds {@code SELECT ... FOR UPDATE} on the operation row; the heartbeat completes (a bounded wait)
     * and renews the lease while the row is still held.
     */
    @Test
    void aHeartbeatCompletesAndRenewsWhileAnotherConnectionHoldsTheOperationRow() throws Exception {
        String token = tokenFor(SEROLOGY_ENTRY);
        String key = issueKeyWithToken(token, "sample", "serology");
        setLease(key, "clock_timestamp() - interval '1 millisecond'");

        ExecutorService threads = Executors.newSingleThreadExecutor();
        try (Connection holder = holdLock("SELECT id FROM operation WHERE id = ? FOR UPDATE", UUID.fromString(key))) {
            try {
                Future<MvcResult> heartbeat = threads.submit(() -> operationAction(token, key, "heartbeat"));

                assertThat(heartbeat
                                .get(WAIT.toSeconds(), TimeUnit.SECONDS)
                                .getResponse()
                                .getStatus())
                        .isEqualTo(204);
                assertThat(operationRowIsHeld(key))
                        .as("the operation row is still held")
                        .isTrue();
                assertThat(secondsLeft(key)).isGreaterThan(15.0).isLessThanOrEqualTo(20.0);
            } finally {
                holder.rollback();
            }
        } finally {
            threads.shutdownNow();
        }
        assertThat(operationStatus(key)).isEqualTo("ISSUED");
    }

    /**
     * The heartbeat's first statement locks the lease row, and only that: while another connection holds the lease
     * row, the heartbeat waits on a statement of {@code operation_lease}, which the tests' operation-row pattern does
     * not match. Once the holder commits, the heartbeat renews.
     */
    @Test
    void aHeartbeatWaitsOnlyForTheLeaseRowAndThenRenews() throws Exception {
        String token = tokenFor(SEROLOGY_ENTRY);
        String key = issueKeyWithToken(token, "sample", "serology");

        ExecutorService threads = Executors.newSingleThreadExecutor();
        try (Connection holder =
                holdLock("SELECT operation_id FROM operation_lease WHERE operation_id = ? FOR UPDATE", uuid(key))) {
            run(
                    holder,
                    "UPDATE operation_lease SET active_until = clock_timestamp() - interval '1 millisecond'"
                            + " WHERE operation_id = ?",
                    uuid(key));
            Future<MvcResult> heartbeat = threads.submit(() -> operationAction(token, key, "heartbeat"));
            LockWaits.awaitBlockedBy(jdbc, holder, LEASE_ROW_LOCK, 1, WAIT);

            assertThat(LockWaits.blockedBy(jdbc, LockWaits.backendPid(holder), OPERATION_ROW_LOCK))
                    .as("the heartbeat's lease lock is not a statement of the operation row")
                    .isZero();
            assertThat(heartbeat.isDone())
                    .as("the heartbeat waits for the lease row")
                    .isFalse();
            holder.commit();

            assertThat(heartbeat
                            .get(WAIT.toSeconds(), TimeUnit.SECONDS)
                            .getResponse()
                            .getStatus())
                    .isEqualTo(204);
        } finally {
            threads.shutdownNow();
        }
        assertThat(secondsLeft(key)).isGreaterThan(15.0).isLessThanOrEqualTo(20.0);
    }

    /**
     * Round 2, finding 1: the heartbeat checks the status in a statement of its own after it holds the lease row. A
     * heartbeat that read the operation as ISSUED and then waited for the lease row while the operation was resolved
     * renews nothing.
     */
    @Test
    void aHeartbeatThatWaitedWhileTheOperationWasResolvedRenewsNothing() throws Exception {
        String token = tokenFor(SEROLOGY_ENTRY);
        String key = issueKeyWithToken(token, "sample", "serology");

        ExecutorService threads = Executors.newSingleThreadExecutor();
        try (Connection holder =
                holdLock("SELECT operation_id FROM operation_lease WHERE operation_id = ? FOR UPDATE", uuid(key))) {
            Future<MvcResult> heartbeat = threads.submit(() -> operationAction(token, key, "heartbeat"));
            LockWaits.awaitBlockedBy(jdbc, holder, LEASE_ROW_LOCK, 1, WAIT);
            run(
                    holder,
                    "UPDATE operation_lease SET active_until = clock_timestamp() - interval '1 millisecond'"
                            + " WHERE operation_id = ?",
                    uuid(key));
            run(
                    holder,
                    "UPDATE operation SET status = 'ABANDONED', resolved_at = greatest(clock_timestamp(), issued_at)"
                            + " WHERE id = ?",
                    uuid(key));
            holder.commit();

            assertThat(heartbeat
                            .get(WAIT.toSeconds(), TimeUnit.SECONDS)
                            .getResponse()
                            .getStatus())
                    .isEqualTo(204);
        } finally {
            threads.shutdownNow();
        }
        assertThat(secondsLeft(key)).as("not renewed").isLessThan(0.0);
        assertThat(operationStatus(key)).isEqualTo("ABANDONED");
    }

    // ---- the table ----

    /** An operation issued before V35 (inserted with SQL here) has no lease row: inactive, and a heartbeat adds none. */
    @Test
    void anOperationWithoutALeaseRowReadsInactive() throws Exception {
        String token = tokenFor(SEROLOGY_ENTRY);
        UUID id = insertIssuedOperation(userId(SEROLOGY_ENTRY), SEROLOGY);
        String key = id.toString();

        JsonNode got = json(getWithToken(token, OPERATIONS + "/" + key));
        JsonNode listed = listed(token, key);
        MvcResult heartbeat = operationAction(token, key, "heartbeat");

        assertThat(got.get("status").asString()).isEqualTo("ISSUED");
        assertThat(got.get("active").booleanValue()).isFalse();
        assertThat(listed.get("active").booleanValue()).isFalse();
        assertThat(heartbeat.getResponse().getStatus()).isEqualTo(204);
        assertThat(leaseRows(key)).as("a heartbeat starts no lease").isZero();
        assertThat(json(getWithToken(token, OPERATIONS + "/" + key))
                        .get("active")
                        .booleanValue())
                .isFalse();
    }

    @Test
    void theForeignKeysPinALeaseToItsOperationsUserAndDepartment() {
        UUID owner = userId(SEROLOGY_ENTRY);
        UUID id = insertIssuedOperation(owner, SEROLOGY);

        assertThatThrownBy(() -> insertLease(id, userId(SEROLOGY_HEAD), SEROLOGY))
                .as("another user")
                .hasMessageContaining("operation_lease_operation_fk");
        assertThatThrownBy(() -> insertLease(id, owner, HAEM_CHEM))
                .as("another department")
                .hasMessageContaining("operation_lease_operation_fk");
        assertThatThrownBy(() -> insertLease(UUID.randomUUID(), owner, SEROLOGY))
                .as("no such operation")
                .hasMessageContaining("operation_lease_operation_fk");
        assertThat(leaseRows(id.toString())).isZero();

        insertLease(id, owner, SEROLOGY);
        assertThat(leaseRows(id.toString())).isEqualTo(1);
        assertThatThrownBy(() -> jdbc.sql("DELETE FROM operation WHERE id = :id")
                        .param("id", id)
                        .update())
                .as("an operation with a lease is not deleted")
                .hasMessageContaining("operation_lease_operation_fk");
    }

    /** The check {@code AccessioningResultsQcSchemaIT} makes of every department-owned table, for the lease table. */
    @Test
    void theLeaseTableHasANotNullDepartmentIdReferencingDepartment() {
        String nullable = jdbc.sql("""
                        SELECT is_nullable FROM information_schema.columns
                         WHERE table_schema = 'public' AND table_name = 'operation_lease'
                           AND column_name = 'department_id'
                        """).query(String.class).single();
        assertThat(nullable).isEqualTo("NO");

        // A single-column FK department_id -> department(id), as on every department-owned table.
        Integer fks = jdbc.sql("""
                        SELECT count(*)
                          FROM pg_constraint c
                         WHERE c.contype = 'f' AND c.conrelid = CAST('operation_lease' AS regclass)
                           AND c.confrelid = CAST('department' AS regclass)
                           AND c.conkey = ARRAY[(SELECT attnum FROM pg_attribute
                                                  WHERE attrelid = CAST('operation_lease' AS regclass)
                                                    AND attname = 'department_id')]
                        """).query(Integer.class).single();
        assertThat(fks).isEqualTo(1);

        List<String> columns = jdbc.sql("""
                        SELECT column_name || ' ' || data_type || ' ' || is_nullable
                          FROM information_schema.columns
                         WHERE table_schema = 'public' AND table_name = 'operation_lease'
                         ORDER BY ordinal_position
                        """).query(String.class).list();
        assertThat(columns)
                .as("ids and a time only: no identifier and no payload")
                .containsExactly(
                        "operation_id uuid NO",
                        "user_id uuid NO",
                        "department_id uuid NO",
                        "active_until timestamp with time zone NO");
    }

    // ---- isolation ----

    @Test
    void anotherUsersKeyAnswersTheFixed404AndChangesNothing() throws Exception {
        String key = issueKey(SEROLOGY_ENTRY, "sample", "serology");
        setLease(key, "clock_timestamp() - interval '1 millisecond'");
        OffsetDateTime before = leaseUntil(key);

        MvcResult unknown =
                operationAction(tokenFor(SEROLOGY_HEAD), UUID.randomUUID().toString(), "heartbeat");
        MvcResult malformed = operationAction(tokenFor(SEROLOGY_HEAD), "not-a-key", "heartbeat");
        List<MvcResult> refused = new ArrayList<>();
        for (String other : List.of(SEROLOGY_HEAD, HAEM_CHEM_ENTRY, HAEM_CHEM_HEAD)) {
            refused.add(operationAction(tokenFor(other), key, "heartbeat"));
        }

        for (MvcResult result : refused) {
            assertThat(result.getResponse().getStatus()).isEqualTo(404);
            assertThat(result.getResponse().getContentType()).startsWith("application/problem+json");
            assertThat(withoutInstance(result)).isEqualTo(withoutInstance(unknown));
        }
        assertThat(unknown.getResponse().getStatus()).isEqualTo(404);
        assertThat(withoutInstance(malformed)).isEqualTo(withoutInstance(unknown));
        assertThat(leaseUntil(key)).as("nothing changed").isEqualTo(before);
        assertThat(operationStatus(key)).isEqualTo("ISSUED");
    }

    @Test
    void aRevokedCreatePermissionInAVisibleDepartmentAnswers404UntilRestored() throws Exception {
        // Data entry in Haem/Chem too, so the gate (a create permission somewhere) still lets the user through.
        String username = testUser(
                "lease.entry",
                Map.of(SEROLOGY, List.of("DATA_ENTRY", QC_READER_ROLE), HAEM_CHEM, List.of("DATA_ENTRY")));
        String token = login(username, SEED_PASSWORD);
        String key = issueKeyWithToken(token, "sample", "serology");
        setLease(key, "clock_timestamp() - interval '1 millisecond'");
        OffsetDateTime before = leaseUntil(key);
        MvcResult unknown = operationAction(token, UUID.randomUUID().toString(), "heartbeat");

        revoke(username, SEROLOGY, "DATA_ENTRY");

        assertThat(json(getWithToken(token, "/api/v1/me")).get("departments"))
                .as("Serology is still visible")
                .anySatisfy(department ->
                        assertThat(department.get("code").asString()).isEqualTo("serology"));
        MvcResult hidden = operationAction(token, key, "heartbeat");
        assertThat(hidden.getResponse().getStatus()).isEqualTo(404);
        assertThat(withoutInstance(hidden)).isEqualTo(withoutInstance(unknown));
        assertThat(leaseUntil(key)).as("nothing changed").isEqualTo(before);
        assertThat(operationStatus(key)).isEqualTo("ISSUED");

        grant(username, SEROLOGY, "DATA_ENTRY");

        assertThat(operationAction(token, key, "heartbeat").getResponse().getStatus())
                .isEqualTo(204);
        assertThat(secondsLeft(key)).isGreaterThan(15.0).isLessThanOrEqualTo(20.0);
        assertThat(json(getWithToken(token, OPERATIONS + "/" + key))
                        .get("active")
                        .booleanValue())
                .isTrue();
    }

    @Test
    void loginsWithoutAnyCreatePermissionAreRefusedByTheGate() throws Exception {
        String key = issueKey(SEROLOGY_ENTRY, "sample", "serology");
        setLease(key, "clock_timestamp() - interval '1 millisecond'");
        OffsetDateTime before = leaseUntil(key);

        for (String user : List.of(DIRECTOR, ADMIN)) {
            String token = tokenFor(user);
            for (String target : List.of(key, UUID.randomUUID().toString())) {
                MvcResult refused = operationAction(token, target, "heartbeat");
                assertThat(refused.getResponse().getStatus()).as(user).isEqualTo(403);
                assertThat(refused.getResponse().getContentType()).startsWith("application/problem+json");
            }
        }
        assertThat(leaseUntil(key)).as("nothing changed").isEqualTo(before);
        assertThat(operationStatus(key)).isEqualTo("ISSUED");
    }

    // ---- the conditional abandon (M1.5b) ----

    @Autowired
    private CreateHooks.Hook hook;

    @AfterEach
    void disarm() {
        hook.disarm();
    }

    @Test
    void aConditionalAbandonOfAnActiveLeaseAnswersIssuedAndChangesNothing() throws Exception {
        String token = tokenFor(SEROLOGY_ENTRY);
        String key = issueKeyWithToken(token, "sample", "serology");
        OffsetDateTime before = leaseUntil(key);

        MvcResult answered = conditionalAbandon(token, key);

        assertThat(answered.getResponse().getStatus()).isEqualTo(200);
        JsonNode operation = json(answered);
        assertThat(operation.get("key").asString()).isEqualTo(key);
        assertThat(operation.get("status").asString()).isEqualTo("ISSUED");
        assertThat(operation.get("active").booleanValue()).isTrue();
        assertThat(operation.get("resolvedAt").isNull()).isTrue();
        assertThat(operationStatus(key)).as("still ISSUED in the database").isEqualTo("ISSUED");
        assertThat(leaseUntil(key)).isEqualTo(before);
        assertThat(postWithTokenAndKey(token, SAMPLES, sampleBody("serology"), key)
                        .getResponse()
                        .getStatus())
                .as("the save can still complete")
                .isEqualTo(201);
    }

    @Test
    void aConditionalAbandonOfALapsedLeaseAbandonsAndALaterCreateIsRefused() throws Exception {
        String token = tokenFor(SEROLOGY_ENTRY);
        String key = issueKeyWithToken(token, "sample", "serology");
        setLease(key, "clock_timestamp() - interval '1 millisecond'");

        JsonNode abandoned = json(conditionalAbandon(token, key));
        RowCounts before = counts();
        MvcResult late = postWithTokenAndKey(token, SAMPLES, sampleBody("serology"), key);

        assertThat(abandoned.get("status").asString()).isEqualTo("ABANDONED");
        assertThat(abandoned.get("active").booleanValue()).isFalse();
        assertThat(abandoned.get("resolvedAt").isNull()).isFalse();
        assertThat(operationStatus(key)).isEqualTo("ABANDONED");
        assertThat(late.getResponse().getStatus()).isEqualTo(409);
        assertThat(json(late).get("title").asString()).isEqualTo("Save cancelled");
        assertThat(json(late).get("detail").asString())
                .isEqualTo(
                        "This save was cancelled from another window, so nothing was saved. Check it was not entered again there, then save it.");
        assertThat(counts()).as("the late create wrote nothing").isEqualTo(before);
    }

    /** An operation issued before V35 has no lease row: the conditional abandon abandons it, as before. */
    @Test
    void aConditionalAbandonOfAnOperationWithoutALeaseRowAbandonsIt() throws Exception {
        UUID id = insertIssuedOperation(userId(SEROLOGY_ENTRY), SEROLOGY);

        JsonNode abandoned = json(conditionalAbandon(tokenFor(SEROLOGY_ENTRY), id.toString()));

        assertThat(abandoned.get("status").asString()).isEqualTo("ABANDONED");
        assertThat(operationStatus(id.toString())).isEqualTo("ABANDONED");
        assertThat(leaseRows(id.toString())).isZero();
    }

    @Test
    void aConditionalAbandonLeavesACompletedOrAbandonedOperationAsItIs() throws Exception {
        String token = tokenFor(SEROLOGY_ENTRY);
        String completed = issueKeyWithToken(token, "sample", "serology");
        assertThat(postWithTokenAndKey(token, SAMPLES, sampleBody("serology"), completed)
                        .getResponse()
                        .getStatus())
                .isEqualTo(201);
        String abandoned = issueKeyWithToken(token, "result", "serology");
        assertThat(operationAction(token, abandoned, "abandon").getResponse().getStatus())
                .isEqualTo(200);
        for (String key : List.of(completed, abandoned)) {
            setLease(key, "clock_timestamp() + interval '1 hour'");
        }

        JsonNode completedAnswer = json(conditionalAbandon(token, completed));
        JsonNode abandonedAnswer = json(conditionalAbandon(token, abandoned));

        assertThat(completedAnswer.get("status").asString()).isEqualTo("COMPLETED");
        assertThat(completedAnswer.get("statusCode").asInt()).isEqualTo(201);
        assertThat(completedAnswer.get("active").booleanValue()).isFalse();
        assertThat(abandonedAnswer.get("status").asString()).isEqualTo("ABANDONED");
        assertThat(operationStatus(completed)).isEqualTo("COMPLETED");
        assertThat(operationStatus(abandoned)).isEqualTo("ABANDONED");
    }

    /** The cap: the unconditional abandon of a save still being tried abandons it, as today. */
    @Test
    void theUnconditionalAbandonOfAnActiveLeaseAbandons() throws Exception {
        String token = tokenFor(SEROLOGY_ENTRY);
        String key = issueKeyWithToken(token, "sample", "serology");
        setLease(key, "clock_timestamp() + interval '1 hour'");

        JsonNode abandoned = json(operationAction(token, key, "abandon"));

        assertThat(abandoned.get("status").asString()).isEqualTo("ABANDONED");
        assertThat(abandoned.get("active").booleanValue()).isFalse();
        assertThat(operationStatus(key)).isEqualTo("ABANDONED");
    }

    @Test
    void anyOtherValueOfIfInactiveIsAFieldErrorAndChangesNothing() throws Exception {
        String token = tokenFor(SEROLOGY_ENTRY);
        String key = issueKeyWithToken(token, "sample", "serology");
        // Lapsed, so an accepted call would abandon it.
        setLease(key, "clock_timestamp() - interval '1 millisecond'");
        OffsetDateTime before = leaseUntil(key);

        for (String value : List.of("false", "yes", "")) {
            MvcResult refused = operationAction(token, key, "abandon?ifInactive=" + value);

            assertThat(refused.getResponse().getStatus()).as(value).isEqualTo(400);
            assertThat(refused.getResponse().getContentType()).startsWith("application/problem+json");
            assertThat(json(refused).get("errors")).as(value).hasSize(1);
            assertThat(json(refused).at("/errors/0/field").asString()).isEqualTo("ifInactive");
            assertThat(json(refused).at("/errors/0/message").asString()).isEqualTo("must be true");
        }
        assertThat(operationStatus(key)).as("nothing changed").isEqualTo("ISSUED");
        assertThat(leaseUntil(key)).isEqualTo(before);
    }

    /** While a create holds the operation row, the conditional abandon waits for it and answers COMPLETED. */
    @Test
    void whileACreateHoldsTheRowTheConditionalAbandonWaitsAndAnswersCompleted() throws Exception {
        assertAConditionalAbandonBlockedByACreateAnswersCompleted(null);
    }

    /**
     * Round 1, finding 4: a conditional abandon blocked by a create waits on the operation row for as long as the create
     * holds it, whatever the lease says (here lapsed before the create started), and answers COMPLETED.
     */
    @Test
    void aConditionalAbandonBlockedByACreateWaitsWhateverTheLeaseAndAnswersCompleted() throws Exception {
        assertAConditionalAbandonBlockedByACreateAnswersCompleted("clock_timestamp() - interval '1 millisecond'");
    }

    /** A create holds the row and then rolls back; a heartbeat renewed the lease during the hold: ISSUED. */
    @Test
    void aCreateThatRollsBackAfterAHeartbeatDuringItsHoldLeavesTheOperationIssued() throws Exception {
        JsonNode answer = conditionalAbandonAfterARolledBackCreate(true);

        assertThat(answer.get("status").asString()).isEqualTo("ISSUED");
        assertThat(answer.get("active").booleanValue()).isTrue();
    }

    /** A create holds the row and then rolls back; the lease lapsed with no heartbeat: ABANDONED. */
    @Test
    void aCreateThatRollsBackWithALapsedLeaseAndNoHeartbeatIsAbandoned() throws Exception {
        JsonNode answer = conditionalAbandonAfterARolledBackCreate(false);

        assertThat(answer.get("status").asString()).isEqualTo("ABANDONED");
    }

    /**
     * Round 1, finding 1, the first order: a heartbeat is held open on the lease row (locked and renewed, not yet
     * committed). The conditional abandon locks the operation row, then waits on the lease row; once the heartbeat
     * commits, it sees the renewal and answers ISSUED.
     */
    @Test
    void aHeartbeatHeldOpenOnTheLeaseRowMakesTheConditionalAbandonWaitAndThenAnswerIssued() throws Exception {
        String token = tokenFor(SEROLOGY_ENTRY);
        String key = issueKeyWithToken(token, "sample", "serology");
        setLease(key, "clock_timestamp() - interval '1 millisecond'");

        ExecutorService threads = Executors.newSingleThreadExecutor();
        try (Connection heartbeat =
                holdLock("SELECT operation_id FROM operation_lease WHERE operation_id = ? FOR UPDATE", uuid(key))) {
            run(
                    heartbeat,
                    "UPDATE operation_lease SET active_until = GREATEST(active_until, clock_timestamp()"
                            + " + interval '20 seconds') WHERE operation_id = ?",
                    uuid(key));
            Future<MvcResult> abandon = threads.submit(() -> conditionalAbandon(token, key));
            LockWaits.awaitBlockedBy(jdbc, heartbeat, LEASE_ROW_LOCK, 1, WAIT);

            assertThat(abandon.isDone())
                    .as("the abandon waits for the lease row")
                    .isFalse();
            assertThat(operationRowIsHeld(key))
                    .as("lock order: the abandon already holds the operation row")
                    .isTrue();
            heartbeat.commit();

            MvcResult answered = abandon.get(WAIT.toSeconds(), TimeUnit.SECONDS);
            assertThat(answered.getResponse().getStatus()).isEqualTo(200);
            assertThat(json(answered).get("status").asString()).isEqualTo("ISSUED");
            assertThat(json(answered).get("active").booleanValue()).isTrue();
        } finally {
            threads.shutdownNow();
        }
        assertThat(operationStatus(key)).isEqualTo("ISSUED");
    }

    /**
     * Round 1, finding 1 and round 2, finding 1, the other order: a conditional abandon is held open after its lease
     * lock (operation row and lease row locked, the operation set ABANDONED, not yet committed). A heartbeat through
     * the real endpoint waits on the lease row; once the abandon commits, it answers 204 and renews nothing.
     */
    @Test
    void aConditionalAbandonHeldOpenMakesARealHeartbeatWaitAndRenewNothing() throws Exception {
        String token = tokenFor(SEROLOGY_ENTRY);
        String key = issueKeyWithToken(token, "sample", "serology");
        setLease(key, "clock_timestamp() - interval '1 millisecond'");
        OffsetDateTime before = leaseUntil(key);

        ExecutorService threads = Executors.newSingleThreadExecutor();
        try (Connection abandon = holdLock("SELECT id FROM operation WHERE id = ? FOR UPDATE", uuid(key))) {
            lockOneRow(
                    abandon, "SELECT operation_id FROM operation_lease WHERE operation_id = ? FOR UPDATE", uuid(key));
            run(
                    abandon,
                    "UPDATE operation SET status = 'ABANDONED', resolved_at = greatest(clock_timestamp(), issued_at)"
                            + " WHERE id = ?",
                    uuid(key));
            Future<MvcResult> heartbeat = threads.submit(() -> operationAction(token, key, "heartbeat"));
            LockWaits.awaitBlockedBy(jdbc, abandon, LEASE_ROW_LOCK, 1, WAIT);

            assertThat(heartbeat.isDone())
                    .as("the heartbeat waits for the lease row")
                    .isFalse();
            abandon.commit();

            assertThat(heartbeat
                            .get(WAIT.toSeconds(), TimeUnit.SECONDS)
                            .getResponse()
                            .getStatus())
                    .isEqualTo(204);
        } finally {
            threads.shutdownNow();
        }
        assertThat(leaseUntil(key)).as("not renewed").isEqualTo(before);
        assertThat(operationStatus(key)).isEqualTo("ABANDONED");
    }

    /** A heartbeat through the endpoint completes, and renews, while a real create holds the operation row. */
    @Test
    void aRealHeartbeatLandsWhileARealCreateHoldsTheOperationRow() throws Exception {
        String token = tokenFor(SEROLOGY_ENTRY);
        String key = issueKeyWithToken(token, "sample", "serology");
        setLease(key, "clock_timestamp() - interval '1 millisecond'");
        CountDownLatch createInside = new CountDownLatch(1);
        CountDownLatch releaseCreate = new CountDownLatch(1);
        hook.armOnce(event -> {
            createInside.countDown();
            awaitLatch(releaseCreate);
        });

        ExecutorService threads = Executors.newFixedThreadPool(2);
        try {
            Future<MvcResult> create =
                    threads.submit(() -> postWithTokenAndKey(token, SAMPLES, sampleBody("serology"), key));
            assertThat(createInside.await(WAIT.toSeconds(), TimeUnit.SECONDS)).isTrue();
            Future<MvcResult> heartbeat = threads.submit(() -> operationAction(token, key, "heartbeat"));

            assertThat(heartbeat
                            .get(WAIT.toSeconds(), TimeUnit.SECONDS)
                            .getResponse()
                            .getStatus())
                    .isEqualTo(204);
            assertThat(create.isDone()).as("the create still holds the row").isFalse();
            assertThat(secondsLeft(key)).isGreaterThan(15.0).isLessThanOrEqualTo(20.0);
            releaseCreate.countDown();

            assertThat(create.get(WAIT.toSeconds(), TimeUnit.SECONDS)
                            .getResponse()
                            .getStatus())
                    .isEqualTo(201);
        } finally {
            releaseCreate.countDown();
            threads.shutdownNow();
        }
        assertThat(operationStatus(key)).isEqualTo("COMPLETED");
    }

    /**
     * Round 1, finding 1: renewal across the expiry boundary. The lease ends half a second from now; a heartbeat commits
     * before that; the conditional abandon runs after the old end has passed (polled on the database's clock) and
     * answers ISSUED.
     */
    @Test
    void aRenewalCommittedBeforeTheOldExpiryIsSeenByALaterConditionalAbandon() throws Exception {
        String token = tokenFor(SEROLOGY_ENTRY);
        String key = issueKeyWithToken(token, "sample", "serology");
        setLease(key, "clock_timestamp() + interval '500 milliseconds'");
        OffsetDateTime oldEnd = leaseUntil(key);

        assertThat(operationAction(token, key, "heartbeat").getResponse().getStatus())
                .isEqualTo(204);
        assertThat(jdbc.sql("SELECT active_until - interval '20 seconds' < :oldEnd FROM operation_lease"
                                + " WHERE operation_id = :id")
                        .param("oldEnd", oldEnd)
                        .param("id", uuid(key))
                        .query(Boolean.class)
                        .single())
                .as("the heartbeat landed before the old end")
                .isTrue();
        Awaitility.await()
                .atMost(Duration.ofSeconds(5))
                .pollInterval(Duration.ofMillis(10))
                .until(() -> jdbc.sql("SELECT clock_timestamp() > :oldEnd")
                        .param("oldEnd", oldEnd)
                        .query(Boolean.class)
                        .single());

        JsonNode answered = json(conditionalAbandon(token, key));

        assertThat(answered.get("status").asString()).isEqualTo("ISSUED");
        assertThat(answered.get("active").booleanValue()).isTrue();
        assertThat(operationStatus(key)).isEqualTo("ISSUED");
    }

    @Test
    void aConditionalAbandonOfAnotherUsersKeyAnswersTheFixed404AndChangesNothing() throws Exception {
        String key = issueKey(SEROLOGY_ENTRY, "sample", "serology");
        // Lapsed, so an accepted call would abandon it.
        setLease(key, "clock_timestamp() - interval '1 millisecond'");
        OffsetDateTime before = leaseUntil(key);
        MvcResult unknown =
                conditionalAbandon(tokenFor(SEROLOGY_HEAD), UUID.randomUUID().toString());

        for (String other : List.of(SEROLOGY_HEAD, HAEM_CHEM_ENTRY)) {
            MvcResult refused = conditionalAbandon(tokenFor(other), key);
            assertThat(refused.getResponse().getStatus()).as(other).isEqualTo(404);
            assertThat(withoutInstance(refused)).isEqualTo(withoutInstance(unknown));
        }
        assertThat(operationStatus(key)).as("nothing changed").isEqualTo("ISSUED");
        assertThat(leaseUntil(key)).isEqualTo(before);
    }

    @Test
    void aConditionalAbandonAfterARevokedCreatePermissionAnswers404UntilRestored() throws Exception {
        // Data entry in Haem/Chem too, so the gate (a create permission somewhere) still lets the user through.
        String username = testUser(
                "lease.abandon",
                Map.of(SEROLOGY, List.of("DATA_ENTRY", QC_READER_ROLE), HAEM_CHEM, List.of("DATA_ENTRY")));
        String token = login(username, SEED_PASSWORD);
        String key = issueKeyWithToken(token, "sample", "serology");
        setLease(key, "clock_timestamp() - interval '1 millisecond'");
        OffsetDateTime before = leaseUntil(key);
        MvcResult unknown = conditionalAbandon(token, UUID.randomUUID().toString());

        revoke(username, SEROLOGY, "DATA_ENTRY");
        MvcResult hidden = conditionalAbandon(token, key);

        assertThat(hidden.getResponse().getStatus()).isEqualTo(404);
        assertThat(withoutInstance(hidden)).isEqualTo(withoutInstance(unknown));
        assertThat(operationStatus(key)).as("nothing changed").isEqualTo("ISSUED");
        assertThat(leaseUntil(key)).isEqualTo(before);

        grant(username, SEROLOGY, "DATA_ENTRY");

        assertThat(json(conditionalAbandon(token, key)).get("status").asString())
                .isEqualTo("ABANDONED");
    }

    @Test
    void aConditionalAbandonByLoginsWithoutAnyCreatePermissionIsRefusedByTheGate() throws Exception {
        String key = issueKey(SEROLOGY_ENTRY, "sample", "serology");
        setLease(key, "clock_timestamp() - interval '1 millisecond'");

        for (String user : List.of(DIRECTOR, ADMIN)) {
            MvcResult refused = conditionalAbandon(tokenFor(user), key);
            assertThat(refused.getResponse().getStatus()).as(user).isEqualTo(403);
            assertThat(refused.getResponse().getContentType()).startsWith("application/problem+json");
        }
        assertThat(operationStatus(key)).as("nothing changed").isEqualTo("ISSUED");
    }

    /**
     * A create of a fresh key holds the operation row (paused in its transaction); a conditional abandon is sent and
     * waits on the row; the create commits; the abandon answers COMPLETED with the created record.
     *
     * @param leaseBeforeTheCreate an SQL expression for the lease's end set before the create starts, or null
     */
    private void assertAConditionalAbandonBlockedByACreateAnswersCompleted(String leaseBeforeTheCreate)
            throws Exception {
        String token = tokenFor(SEROLOGY_ENTRY);
        String key = issueKeyWithToken(token, "sample", "serology");
        if (leaseBeforeTheCreate != null) {
            setLease(key, leaseBeforeTheCreate);
        }
        CountDownLatch createInside = new CountDownLatch(1);
        CountDownLatch releaseCreate = new CountDownLatch(1);
        hook.armOnce(event -> {
            createInside.countDown();
            awaitLatch(releaseCreate);
        });

        ExecutorService threads = Executors.newFixedThreadPool(2);
        try {
            Future<MvcResult> create =
                    threads.submit(() -> postWithTokenAndKey(token, SAMPLES, sampleBody("serology"), key));
            assertThat(createInside.await(WAIT.toSeconds(), TimeUnit.SECONDS)).isTrue();
            Future<MvcResult> abandon = threads.submit(() -> conditionalAbandon(token, key));
            awaitBlockedOn(OPERATION_ROW_LOCK);
            assertThat(abandon.isDone()).as("the abandon waits for the create").isFalse();
            releaseCreate.countDown();

            MvcResult created = create.get(WAIT.toSeconds(), TimeUnit.SECONDS);
            MvcResult answered = abandon.get(WAIT.toSeconds(), TimeUnit.SECONDS);

            assertThat(created.getResponse().getStatus()).isEqualTo(201);
            assertThat(answered.getResponse().getStatus()).isEqualTo(200);
            assertThat(json(answered).get("status").asString()).isEqualTo("COMPLETED");
            assertThat(json(answered).at("/resource/id").asString())
                    .isEqualTo(json(created).get("id").asString());
        } finally {
            releaseCreate.countDown();
            threads.shutdownNow();
        }
        assertThat(operationStatus(key)).isEqualTo("COMPLETED");
    }

    /**
     * A create holds the operation row and then fails (the hook throws), so it rolls back. Meanwhile the lease is set
     * lapsed and a conditional abandon waits on the row; with {@code heartbeat}, a heartbeat through the endpoint
     * renews the lease during the hold. Returns the abandon's answer once the create has rolled back.
     */
    private JsonNode conditionalAbandonAfterARolledBackCreate(boolean heartbeat) throws Exception {
        String token = tokenFor(SEROLOGY_ENTRY);
        String key = issueKeyWithToken(token, "sample", "serology");
        CountDownLatch createInside = new CountDownLatch(1);
        CountDownLatch releaseCreate = new CountDownLatch(1);
        hook.armOnce(event -> {
            createInside.countDown();
            awaitLatch(releaseCreate);
            throw new IllegalStateException("injected failure after the writes (test only)");
        });
        RowCounts before = counts();

        ExecutorService threads = Executors.newFixedThreadPool(3);
        JsonNode answer;
        try {
            Future<MvcResult> create =
                    threads.submit(() -> postWithTokenAndKey(token, SAMPLES, sampleBody("serology"), key));
            assertThat(createInside.await(WAIT.toSeconds(), TimeUnit.SECONDS)).isTrue();
            setLease(key, "clock_timestamp() - interval '1 millisecond'");
            Future<MvcResult> abandon = threads.submit(() -> conditionalAbandon(token, key));
            awaitBlockedOn(OPERATION_ROW_LOCK);
            if (heartbeat) {
                assertThat(threads.submit(() -> operationAction(token, key, "heartbeat"))
                                .get(WAIT.toSeconds(), TimeUnit.SECONDS)
                                .getResponse()
                                .getStatus())
                        .as("the heartbeat lands during the hold")
                        .isEqualTo(204);
            }
            assertThat(abandon.isDone()).as("the abandon waits for the create").isFalse();
            releaseCreate.countDown();

            assertThatThrownBy(() -> create.get(WAIT.toSeconds(), TimeUnit.SECONDS))
                    .as("the create failed")
                    .isInstanceOf(ExecutionException.class);
            MvcResult answered = abandon.get(WAIT.toSeconds(), TimeUnit.SECONDS);
            assertThat(answered.getResponse().getStatus()).isEqualTo(200);
            answer = json(answered);
        } finally {
            releaseCreate.countDown();
            threads.shutdownNow();
        }
        assertThat(counts()).as("the create rolled back").isEqualTo(before);
        assertThat(operationStatus(key)).isEqualTo(answer.get("status").asString());
        return answer;
    }

    private MvcResult conditionalAbandon(String token, String key) throws Exception {
        return operationAction(token, key, "abandon?ifInactive=true");
    }

    /** Runs a {@code SELECT ... FOR UPDATE} of exactly one row on the holder's open transaction. */
    private static void lockOneRow(Connection connection, String sql, Object parameter) throws java.sql.SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setObject(1, parameter);
            try (java.sql.ResultSet rows = statement.executeQuery()) {
                assertThat(rows.next()).as(sql).isTrue();
            }
        }
    }

    private static void awaitLatch(CountDownLatch latch) {
        try {
            latch.await(30, TimeUnit.SECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    // ---- helpers ----

    @Autowired
    private DataSource dataSource;

    /** True if another transaction holds the operation row (a NOWAIT lock attempt fails); always rolled back. */
    private boolean operationRowIsHeld(String key) throws java.sql.SQLException {
        try (Connection probe = dataSource.getConnection()) {
            probe.setAutoCommit(false);
            try (PreparedStatement statement =
                    probe.prepareStatement("SELECT id FROM operation WHERE id = ? FOR UPDATE NOWAIT")) {
                statement.setObject(1, uuid(key));
                statement.executeQuery().close();
                return false;
            } catch (java.sql.SQLException lockNotAvailable) {
                if ("55P03".equals(lockNotAvailable.getSQLState())) {
                    return true;
                }
                throw lockNotAvailable;
            } finally {
                probe.rollback();
            }
        }
    }

    private static UUID uuid(String key) {
        return UUID.fromString(key);
    }

    /** Sets the lease's end to {@code expression}, an SQL expression on the database's clock. */
    private void setLease(String key, String expression) {
        assertThat(jdbc.sql("UPDATE operation_lease SET active_until = " + expression + " WHERE operation_id = :id")
                        .param("id", uuid(key))
                        .update())
                .isEqualTo(1);
    }

    private OffsetDateTime leaseUntil(String key) {
        return jdbc.sql("SELECT active_until FROM operation_lease WHERE operation_id = :id")
                .param("id", uuid(key))
                .query(OffsetDateTime.class)
                .single();
    }

    /** Seconds from the database's clock now to the lease's end (negative once lapsed). */
    private double secondsLeft(String key) {
        return jdbc.sql("""
                        SELECT CAST(extract(epoch FROM active_until - clock_timestamp()) AS double precision)
                          FROM operation_lease WHERE operation_id = :id
                        """).param("id", uuid(key)).query(Double.class).single();
    }

    private long leaseRows(String key) {
        return jdbc.sql("SELECT count(*) FROM operation_lease WHERE operation_id = :id")
                .param("id", uuid(key))
                .query(Long.class)
                .single();
    }

    /** An ISSUED sample operation written with SQL, without a lease row (as one issued before V35). */
    private UUID insertIssuedOperation(UUID user, UUID department) {
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO operation (id, user_id, department_id, kind, status, issued_at)
                        VALUES (:id, :user, :department, 'SAMPLE', 'ISSUED', clock_timestamp())
                        """)
                .param("id", id)
                .param("user", user)
                .param("department", department)
                .update();
        return id;
    }

    private void insertLease(UUID operation, UUID user, UUID department) {
        jdbc.sql("""
                        INSERT INTO operation_lease (operation_id, user_id, department_id, active_until)
                        VALUES (:operation, :user, :department, clock_timestamp() + interval '20 seconds')
                        """)
                .param("operation", operation)
                .param("user", user)
                .param("department", department)
                .update();
    }

    /** The caller's listed operation {@code key} in Serology. */
    private JsonNode listed(String token, String key) throws Exception {
        MvcResult result = getWithToken(token, OPERATIONS + "?department=serology&unacknowledged=true");
        assertThat(result.getResponse().getStatus()).isEqualTo(200);
        for (JsonNode operation : json(result)) {
            if (operation.get("key").asString().equals(key)) {
                return operation;
            }
        }
        throw new AssertionError("not listed");
    }

    /** Runs one statement of exactly one row on the holder's open transaction. */
    private static void run(Connection connection, String sql, Object parameter) throws java.sql.SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setObject(1, parameter);
            assertThat(statement.executeUpdate()).as(sql).isEqualTo(1);
        }
    }
}
