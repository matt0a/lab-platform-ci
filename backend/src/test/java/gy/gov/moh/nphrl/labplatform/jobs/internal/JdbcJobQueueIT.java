package gy.gov.moh.nphrl.labplatform.jobs.internal;

import static gy.gov.moh.nphrl.labplatform.ConstraintAssertions.assertViolates;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

import gy.gov.moh.nphrl.labplatform.DepartmentIsolationIT;
import gy.gov.moh.nphrl.labplatform.config.SeededDepartments;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.Permission;
import gy.gov.moh.nphrl.labplatform.jobs.JobOutcome;
import gy.gov.moh.nphrl.labplatform.jobs.JobQueue;
import java.sql.Types;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.SqlParameterValue;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;

/**
 * The job table and scoped enqueue (main-application plan M2.4), in the shared isolation context and database.
 *
 * <ul>
 *   <li>Enqueue joins the caller's transaction: a rolled-back transaction leaves no job, and without a transaction it
 *       fails.
 *   <li>A repeated dedupe key adds one row; jobs without a key are never deduplicated.
 *   <li>Scope: a department task scope of exactly the job's department, or a user scope that can see it; another
 *       department, a system scope and no scope are refused, with nothing written.
 *   <li>The table: every CHECK constraint, the unique dedupe key and the department foreign key, by direct SQL.
 * </ul>
 *
 * <p>The table is department-owned but has no JPA entity and no endpoint: it is read and written only by the
 * allow-listed native SQL of {@code jobs.internal}, so its isolation is the enqueue's scope check (proven here) and the
 * dispatch scope of M2.6, not the department filter. Payloads are synthetic ids and codes only. Every row this class
 * writes has its own kind and is removed after each test.
 */
class JdbcJobQueueIT extends DepartmentIsolationIT {

    private static final String KIND = "jdbc-job-queue-it";
    private static final String REASON = "job-queue-test";
    private static final UUID MICRO = SeededDepartments.MICRO_ID;

    /** A payload as a producer would send it: a record id, a code and a time. Synthetic. */
    record TestPayload(UUID notificationId, String code, Instant at) {}

    @Autowired
    private JobQueue queue;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private JobsProperties jobsProperties;

    private TransactionTemplate transaction;

    @BeforeEach
    void transactionTemplate() {
        transaction = new TransactionTemplate(transactionManager);
    }

    @AfterEach
    void removeThisClassesJobs() {
        jdbc.sql("DELETE FROM job WHERE kind = :kind").param("kind", KIND).update();
    }

    // ---- enqueue: what is written ----

    @Test
    void aJobIsQueuedWithItsDepartmentKindPayloadAndKeyDueAtOnce() {
        TestPayload payload =
                new TestPayload(UUID.randomUUID(), "QC_RUN_REJECTED", Instant.parse("2026-11-16T14:30:00Z"));
        String key = key();
        // The context's queue clock (JobsTestClock since M2.8): fixed, so the enqueue writes exactly its instant,
        // truncated to microseconds as the queue truncates (plan Amendment 9, correction 6).
        Instant expected = jobsClock.now().truncatedTo(ChronoUnit.MICROS);

        Optional<UUID> id = inTask(SEROLOGY, () -> queue.enqueue(SEROLOGY, KIND, payload, key));

        assertThat(id).isPresent();
        assertThat(id.get().version()).as("UUIDv7").isEqualTo(7);
        Map<String, Object> row = jdbc.sql("""
                        SELECT id, department_id, kind, payload::text AS payload, dedupe_key, status, attempts,
                               run_after, lease_token, lease_expires_at, last_error, created_at, finished_at
                          FROM job WHERE dedupe_key = :key
                        """).param("key", key).query().singleRow();
        assertThat(row.get("id")).isEqualTo(id.get());
        assertThat(row.get("department_id")).isEqualTo(SEROLOGY);
        assertThat(row.get("kind")).isEqualTo(KIND);
        assertThat(row.get("dedupe_key")).isEqualTo(key);
        assertThat(row.get("status")).isEqualTo("QUEUED");
        assertThat(row.get("attempts")).isEqualTo(0);
        assertThat(row.get("lease_token")).isNull();
        assertThat(row.get("lease_expires_at")).isNull();
        assertThat(row.get("last_error")).isNull();
        assertThat(row.get("finished_at")).isNull();
        assertThat(instant(row.get("created_at"))).isEqualTo(expected);
        assertThat(instant(row.get("run_after"))).as("due at once").isEqualTo(expected);

        JsonNode stored = jsonMapper.readTree((String) row.get("payload"));
        assertThat(stored).isEqualTo(jsonMapper.readTree(jsonMapper.writeValueAsString(payload)));
        assertThat(stored.get("at").asString())
                .as("written by the application's mapper: ISO-8601 in UTC")
                .isEqualTo("2026-11-16T14:30:00Z");
        assertThat(stored.get("notificationId").asString())
                .isEqualTo(payload.notificationId().toString());
    }

    // ---- the caller's transaction ----

    @Test
    void aRolledBackTransactionLeavesNoJob() {
        String marked = key();
        AccessContextHolder.runInDepartmentTask(
                SEROLOGY,
                REASON,
                Set.of(Permission.ALERT_READ),
                () -> transaction.executeWithoutResult(status -> {
                    assertThat(queue.enqueue(SEROLOGY, KIND, payload(), marked)).isPresent();
                    assertThat(jobsWithKey(marked))
                            .as("visible inside its transaction")
                            .isOne();
                    status.setRollbackOnly();
                }));
        assertThat(jobsWithKey(marked)).isZero();

        String thrown = key();
        assertThatThrownBy(() -> AccessContextHolder.runInDepartmentTask(
                        SEROLOGY,
                        REASON,
                        Set.of(Permission.ALERT_READ),
                        () -> transaction.executeWithoutResult(s -> {
                            queue.enqueue(SEROLOGY, KIND, payload(), thrown);
                            throw new IllegalStateException("business change failed (test only)");
                        })))
                .hasMessage("business change failed (test only)");
        assertThat(jobsWithKey(thrown)).isZero();
    }

    @Test
    void enqueueOutsideATransactionFails() {
        String key = key();
        assertThatThrownBy(() -> AccessContextHolder.callInDepartmentTask(
                        SEROLOGY,
                        REASON,
                        Set.of(Permission.ALERT_READ),
                        () -> queue.enqueue(SEROLOGY, KIND, payload(), key)))
                .isInstanceOf(IllegalTransactionStateException.class);
        assertThat(jobsWithKey(key)).isZero();
    }

    // ---- the dedupe key ----

    @Test
    void aRepeatedDedupeKeyAddsOneRowAndKeepsTheFirstPayload() {
        String key = key();
        TestPayload first = payload();

        Optional<UUID> added = inTask(SEROLOGY, () -> queue.enqueue(SEROLOGY, KIND, first, key));
        Optional<UUID> again = inTask(SEROLOGY, () -> queue.enqueue(SEROLOGY, KIND, payload(), key));
        Optional<UUID> sameTransaction = inTask(SEROLOGY, () -> {
            Optional<UUID> one = queue.enqueue(SEROLOGY, KIND, payload(), key);
            Optional<UUID> two = queue.enqueue(SEROLOGY, KIND, payload(), key);
            assertThat(one).isEmpty();
            return two;
        });

        assertThat(added).isPresent();
        assertThat(again).isEmpty();
        assertThat(sameTransaction).isEmpty();
        assertThat(jobsWithKey(key)).isOne();
        String notification = jdbc.sql("SELECT payload ->> 'notificationId' FROM job WHERE dedupe_key = :key")
                .param("key", key)
                .query(String.class)
                .single();
        assertThat(notification).isEqualTo(first.notificationId().toString());
    }

    @Test
    void jobsWithoutAKeyAreNeverDeduplicated() {
        TestPayload payload = payload();
        Optional<UUID> one = inTask(SEROLOGY, () -> queue.enqueue(SEROLOGY, KIND, payload, null));
        Optional<UUID> two = inTask(SEROLOGY, () -> queue.enqueue(SEROLOGY, KIND, payload, null));

        assertThat(one).isPresent();
        assertThat(two).isPresent().isNotEqualTo(one);
        assertThat(jdbc.sql("SELECT count(*) FROM job WHERE payload ->> 'notificationId' = :id AND dedupe_key IS NULL")
                        .param("id", payload.notificationId().toString())
                        .query(Long.class)
                        .single())
                .isEqualTo(2L);
    }

    // ---- the scope ----

    @Test
    void anotherDepartmentThanTheTaskScopeIsRefused() {
        String key = key();
        assertThatThrownBy(() -> inTask(HAEM_CHEM, () -> queue.enqueue(SEROLOGY, KIND, payload(), key)))
                .isInstanceOf(AccessDeniedException.class)
                .hasMessage("Not permitted in this department.");
        assertThat(jobsWithKey(key)).isZero();

        assertThatThrownBy(() -> inTask(SEROLOGY, () -> queue.enqueue(MICRO, KIND, payload(), key)))
                .isInstanceOf(AccessDeniedException.class);
        assertThat(jobsWithKey(key)).isZero();
    }

    @Test
    void noScopeIsRefused() {
        String key = key();
        assertThat(AccessContextHolder.current()).isEmpty();
        assertThatThrownBy(() -> transaction.execute(s -> queue.enqueue(SEROLOGY, KIND, payload(), key)))
                .isInstanceOf(IllegalStateException.class)
                .isNotInstanceOf(IllegalTransactionStateException.class);
        assertThat(jobsWithKey(key)).isZero();
    }

    @Test
    void aSystemScopeIsRefused() {
        String key = key();
        assertThatThrownBy(() -> AccessContextHolder.callInSystemScope(
                        REASON, () -> transaction.execute(s -> queue.enqueue(SEROLOGY, KIND, payload(), key))))
                .isInstanceOf(AccessDeniedException.class)
                .hasMessage("Not permitted in this department.");
        assertThat(jobsWithKey(key)).isZero();
    }

    @Test
    void aUserScopeMayEnqueueOnlyInDepartmentsItCanSee() {
        String own = key();
        assertThat(asUser(SEROLOGY_HEAD, () -> queue.enqueue(SEROLOGY, KIND, payload(), own)))
                .isPresent();
        assertThat(jobsWithKey(own)).isOne();

        String other = key();
        assertThatThrownBy(() -> asUser(SEROLOGY_HEAD, () -> queue.enqueue(HAEM_CHEM, KIND, payload(), other)))
                .isInstanceOf(AccessDeniedException.class)
                .hasMessage("Not permitted in this department.");
        assertThat(jobsWithKey(other)).isZero();

        // A restricted department (Microbiology, D54): the Admin's all-departments grant does not cover it; the
        // Director's does.
        String restricted = key();
        assertThatThrownBy(() -> asUser(ADMIN, () -> queue.enqueue(MICRO, KIND, payload(), restricted)))
                .isInstanceOf(AccessDeniedException.class);
        assertThat(jobsWithKey(restricted)).isZero();
        assertThat(asUser(DIRECTOR, () -> queue.enqueue(MICRO, KIND, payload(), restricted)))
                .isPresent();
        assertThat(jobsWithKey(restricted)).isOne();
    }

    // ---- malformed arguments: refused before any SQL ----

    @Test
    void malformedKindsAreRefused() {
        String tooLong = "a".repeat(65);
        for (String kind : List.of(
                "",
                "Alert-email",
                "alert_email",
                "alert email",
                "-alert",
                "alert-",
                "alert--email",
                "1alert",
                "alert:email",
                tooLong)) {
            assertThatThrownBy(() -> inTask(SEROLOGY, () -> queue.enqueue(SEROLOGY, kind, payload(), null)))
                    .as("kind %s", kind)
                    .isInstanceOf(IllegalArgumentException.class);
        }
        assertThat(inTask(SEROLOGY, () -> queue.enqueue(SEROLOGY, KIND, payload(), null)))
                .as("a well-formed kind of the same shape is accepted")
                .isPresent();
    }

    @Test
    void malformedDedupeKeysAreRefusedWithoutEchoingThem() {
        for (String key : List.of("", "   ", "\t", "planted-key\nforged", "planted-key\u0000", "k".repeat(201))) {
            Throwable thrown =
                    catchThrowable(() -> inTask(SEROLOGY, () -> queue.enqueue(SEROLOGY, KIND, payload(), key)));
            assertThat(thrown).as("key of length %d", key.length()).isInstanceOf(IllegalArgumentException.class);
            assertThat(thrown.getMessage()).doesNotContain("planted-key");
        }
        assertThat(inTask(SEROLOGY, () -> queue.enqueue(SEROLOGY, KIND, payload(), "k".repeat(200))))
                .isPresent();
    }

    @Test
    void missingArgumentsAreRefused() {
        assertThatThrownBy(() -> inTask(SEROLOGY, () -> queue.enqueue(null, KIND, payload(), null)))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> inTask(SEROLOGY, () -> queue.enqueue(SEROLOGY, null, payload(), null)))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> inTask(SEROLOGY, () -> queue.enqueue(SEROLOGY, KIND, null, null)))
                .isInstanceOf(NullPointerException.class);
    }

    // ---- the table, by direct SQL ----

    @Test
    void theStatusIsOneOfFour() {
        for (String status : List.of("QUEUED", "DONE", "FAILED")) {
            assertThat(insert(Map.of(
                            "status", status, "finished_at", status.equals("QUEUED") ? nullTime() : value(now()))))
                    .as(status)
                    .isOne();
        }
        assertThat(insert(running())).isOne();
        assertViolates("job_status_check", () -> insert(Map.of("status", "PAUSED")));
        assertViolates("job_status_check", () -> insert(Map.of("status", "queued")));
    }

    @Test
    void runningRowsAndOnlyTheyHoldALease() {
        Map<String, Object> noToken = new HashMap<>(running());
        noToken.put("lease_token", nullUuid());
        assertViolates("job_lease_only_while_running_check", () -> insert(noToken));

        Map<String, Object> noExpiry = new HashMap<>(running());
        noExpiry.put("lease_expires_at", nullTime());
        assertViolates("job_lease_only_while_running_check", () -> insert(noExpiry));

        assertViolates("job_lease_only_while_running_check", () -> insert(Map.of("lease_token", UUID.randomUUID())));
        assertViolates("job_lease_only_while_running_check", () -> insert(Map.of("lease_expires_at", value(now()))));
        assertViolates(
                "job_lease_only_while_running_check",
                () -> insert(Map.of(
                        "status", "DONE",
                        "finished_at", value(now()),
                        "lease_token", UUID.randomUUID(),
                        "lease_expires_at", value(now()))));
    }

    @Test
    void doneAndFailedRowsAndOnlyTheyAreFinished() {
        assertViolates("job_finished_only_when_final_check", () -> insert(Map.of("status", "DONE")));
        assertViolates("job_finished_only_when_final_check", () -> insert(Map.of("status", "FAILED")));
        assertViolates("job_finished_only_when_final_check", () -> insert(Map.of("finished_at", value(now()))));
        Map<String, Object> finishedWhileRunning = new HashMap<>(running());
        finishedWhileRunning.put("finished_at", value(now()));
        assertViolates("job_finished_only_when_final_check", () -> insert(finishedWhileRunning));
    }

    @Test
    void attemptsAreNeverNegative() {
        assertThat(insert(Map.of("attempts", 5))).isOne();
        assertViolates("job_attempts_check", () -> insert(Map.of("attempts", -1)));
    }

    @Test
    void theKindIsAKebabCaseCode() {
        assertViolates("job_kind_check", () -> insert(Map.of("kind", "Alert-email")));
        assertViolates("job_kind_check", () -> insert(Map.of("kind", "alert email")));
        assertViolates("job_kind_check", () -> insert(Map.of("kind", "alert_email")));
        assertViolates("job_kind_check", () -> insert(Map.of("kind", "")));
        assertViolates("job_kind_check", () -> insert(Map.of("kind", "a".repeat(65))));
    }

    /**
     * Amendment 11, Change 1 (V37): the same key in two departments is two jobs, each claimed and completed on its own.
     * The queue used to claim is built here with a clock in the year 2000, so its claim takes only this test's rows.
     */
    @Test
    void theSameKeyInTwoDepartmentsIsTwoJobsEachClaimedAndCompletedOnItsOwn() {
        Instant past = Instant.parse("2000-01-04T08:00:00Z");
        JdbcJobQueue pastQueue = new JdbcJobQueue(jdbc, jsonMapper, transactionManager, () -> past, jobsProperties);
        String key = key();

        UUID serology = inTask(SEROLOGY, () -> pastQueue.enqueue(SEROLOGY, KIND, payload(), key))
                .orElseThrow();
        UUID haemChem = inTask(HAEM_CHEM, () -> pastQueue.enqueue(HAEM_CHEM, KIND, payload(), key))
                .orElseThrow();
        assertThat(inTask(SEROLOGY, () -> pastQueue.enqueue(SEROLOGY, KIND, payload(), key)))
                .as("repeated in the same department")
                .isEmpty();
        assertThat(jobsWithKey(key)).isEqualTo(2);
        assertThat(haemChem).isNotEqualTo(serology);

        List<ClaimedJob> first = pastQueue.claim(1);
        List<ClaimedJob> second = pastQueue.claim(1);
        assertThat(first).hasSize(1);
        assertThat(second).hasSize(1);
        assertThat(List.of(first.getFirst().id(), second.getFirst().id()))
                .containsExactlyInAnyOrder(serology, haemChem);
        assertThat(pastQueue.claim(10)).isEmpty();

        assertThat(pastQueue.complete(first.getFirst(), JobOutcome.done())).isTrue();
        assertThat(jdbc.sql("SELECT status FROM job WHERE id = :id")
                        .param("id", second.getFirst().id())
                        .query(String.class)
                        .single())
                .as("completing one leaves the other running")
                .isEqualTo("RUNNING");
        assertThat(pastQueue.complete(second.getFirst(), JobOutcome.done())).isTrue();
        assertThat(jdbc.sql("SELECT department_id || ' ' || status FROM job WHERE dedupe_key = :key ORDER BY 1")
                        .param("key", key)
                        .query(String.class)
                        .list())
                .containsExactlyInAnyOrder(SEROLOGY + " DONE", HAEM_CHEM + " DONE");
    }

    /** Amendment 11, Change 2 (V37): a DONE row has no last_error. */
    @Test
    void aDoneRowHasNoLastError() {
        assertViolates(
                "job_last_error_null_when_done_check",
                () -> insert(Map.of("status", "DONE", "finished_at", value(now()), "last_error", "SEND_FAILED")));
        assertThat(insert(Map.of("status", "FAILED", "finished_at", value(now()), "last_error", "SEND_FAILED")))
                .as("a FAILED row keeps its code")
                .isOne();
        assertThat(insert(Map.of("last_error", "SEND_FAILED")))
                .as("a QUEUED retry keeps its code")
                .isOne();
    }

    /**
     * Plan M2.5a (V37): a kind has at most 60 characters, so that the scope reason {@code "job-" + kind} fits 64. Both
     * the enqueue and the CHECK accept 60 and refuse 61. The two accepted rows have another kind than this class's, so
     * the test removes them itself.
     */
    @Test
    void aKindOfSixtyCharactersIsAcceptedAndOneOfSixtyOneRefused() {
        String sixty = KIND + "-" + "k".repeat(60 - KIND.length() - 1);
        String sixtyOne = sixty + "k";
        assertThat(sixty).hasSize(60);
        assertThat(sixtyOne).hasSize(61);
        List<UUID> accepted = new java.util.ArrayList<>();
        try {
            accepted.add(inTask(SEROLOGY, () -> queue.enqueue(SEROLOGY, sixty, payload(), null))
                    .orElseThrow());
            assertThatThrownBy(() -> inTask(SEROLOGY, () -> queue.enqueue(SEROLOGY, sixtyOne, payload(), null)))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage("kind must be a kebab-case code of at most 60 characters");

            UUID direct = UUID.randomUUID();
            assertThat(insert(Map.of("id", direct, "kind", sixty))).isOne();
            accepted.add(direct);
            assertViolates("job_kind_check", () -> insert(Map.of("kind", sixtyOne)));
            assertViolates("job_kind_check", () -> insert(Map.of("kind", "a".repeat(64))));
        } finally {
            for (UUID id : accepted) {
                jdbc.sql("DELETE FROM job WHERE id = :id").param("id", id).update();
            }
        }
        assertThat(jdbc.sql("SELECT count(*) FROM job WHERE kind IN (:sixty, :sixtyOne)")
                        .param("sixty", sixty)
                        .param("sixtyOne", sixtyOne)
                        .query(Long.class)
                        .single())
                .isZero();
    }

    /** Plan M2.5a (V37): {@code outcome_code} is an upper-case code, and only a {@code DONE} row may hold one. */
    @Test
    void anOutcomeCodeIsAnUpperCaseCodeOnADoneRowOnly() {
        assertThat(insert(Map.of("status", "DONE", "finished_at", value(now()), "outcome_code", "TEST_SKIPPED")))
                .isOne();
        assertThat(insert(Map.of("status", "DONE", "finished_at", value(now()))))
                .isOne();

        assertViolates("job_outcome_code_only_when_done_check", () -> insert(Map.of("outcome_code", "TEST_SKIPPED")));
        assertViolates(
                "job_outcome_code_only_when_done_check",
                () -> insert(Map.of("status", "FAILED", "finished_at", value(now()), "outcome_code", "TEST_SKIPPED")));
        Map<String, Object> running = new HashMap<>();
        running.put("status", "RUNNING");
        running.put("attempts", 1);
        running.put("lease_token", UUID.randomUUID());
        running.put("lease_expires_at", value(now().plusMinutes(5)));
        running.put("outcome_code", "TEST_SKIPPED");
        assertViolates("job_outcome_code_only_when_done_check", () -> insert(running));

        for (String malformed : List.of("test_skipped", "TEST SKIPPED", "TEST-SKIPPED", "_TEST", "", "T".repeat(65))) {
            assertViolates(
                    "job_outcome_code_check",
                    () -> insert(Map.of("status", "DONE", "finished_at", value(now()), "outcome_code", malformed)));
        }
    }

    @Test
    void thePayloadIsAJsonObject() {
        assertViolates("job_payload_object_check", () -> insert(Map.of("payload", "[1, 2]")));
        assertViolates("job_payload_object_check", () -> insert(Map.of("payload", "\"text\"")));
        assertViolates("job_payload_object_check", () -> insert(Map.of("payload", "null")));
    }

    @Test
    void theDedupeKeyIsUniqueAndWellFormed() {
        String key = key();
        assertThat(insert(Map.of("dedupe_key", key))).isOne();
        // V37 (Amendment 11, Change 1): unique within the department; the second row is in the same department.
        assertViolates(
                "job_department_dedupe_key_key", () -> insert(Map.of("department_id", SEROLOGY, "dedupe_key", key)));
        assertThat(insert(Map.of("department_id", HAEM_CHEM, "dedupe_key", key)))
                .as("the same key in another department is another job")
                .isOne();

        assertViolates("job_dedupe_key_check", () -> insert(Map.of("dedupe_key", "")));
        assertViolates("job_dedupe_key_check", () -> insert(Map.of("dedupe_key", "   ")));
        assertViolates("job_dedupe_key_check", () -> insert(Map.of("dedupe_key", "a\nb")));
        assertViolates("job_dedupe_key_check", () -> insert(Map.of("dedupe_key", "k".repeat(201))));
    }

    @Test
    void lastErrorHoldsAShortCodeOnly() {
        for (String code : List.of("NO_HANDLER", "LEASE_EXPIRED_AT_LIMIT", "IllegalStateException", "SEND.FAILED-2")) {
            assertThat(insert(Map.of("last_error", code))).as(code).isOne();
        }
        assertViolates(
                "job_last_error_code_check", () -> insert(Map.of("last_error", "Connection refused (test only)")));
        assertViolates("job_last_error_code_check", () -> insert(Map.of("last_error", "")));
        assertViolates("job_last_error_code_check", () -> insert(Map.of("last_error", "E".repeat(65))));
        assertViolates("job_last_error_code_check", () -> insert(Map.of("last_error", "_LEADING")));
    }

    @Test
    void everyJobBelongsToAnExistingDepartment() {
        assertViolates("job_department_fk", () -> insert(Map.of("department_id", UUID.randomUUID())));
        Throwable missing = catchThrowable(() -> insert(Map.of("department_id", nullUuid())));
        assertThat(missing).isInstanceOf(DataIntegrityViolationException.class);
        assertThat(missing).rootCause().hasMessageContaining("department_id");

        assertThat(jdbc.sql("""
                        SELECT is_nullable FROM information_schema.columns
                         WHERE table_schema = 'public' AND table_name = 'job' AND column_name = 'department_id'
                        """).query(String.class).single()).isEqualTo("NO");
        // A single-column FK department_id -> department(id), ON DELETE RESTRICT, as on every department-owned table.
        assertThat(jdbc.sql("""
                        SELECT count(*)
                          FROM pg_constraint c
                         WHERE c.contype = 'f' AND c.conrelid = CAST('job' AS regclass)
                           AND c.confrelid = CAST('department' AS regclass)
                           AND c.confdeltype = 'r'
                           AND c.conkey = ARRAY[(SELECT attnum FROM pg_attribute
                                                  WHERE attrelid = CAST('job' AS regclass)
                                                    AND attname = 'department_id')]
                        """).query(Integer.class).single()).isOne();
    }

    @Test
    void theTableHasThePlannedColumnsAndIndexes() {
        assertThat(jdbc.sql("""
                        SELECT column_name || ' ' || data_type || ' ' || is_nullable
                          FROM information_schema.columns
                         WHERE table_schema = 'public' AND table_name = 'job'
                         ORDER BY ordinal_position
                        """).query(String.class).list())
                .containsExactly(
                        "id uuid NO",
                        "department_id uuid NO",
                        "kind text NO",
                        "payload jsonb NO",
                        "dedupe_key text YES",
                        "status text NO",
                        "attempts integer NO",
                        "run_after timestamp with time zone NO",
                        "lease_token uuid YES",
                        "lease_expires_at timestamp with time zone YES",
                        "last_error text YES",
                        "created_at timestamp with time zone NO",
                        "finished_at timestamp with time zone YES",
                        // V37 (plan M2.5a).
                        "outcome_code text YES");
        assertThat(jdbc.sql("SELECT indexname || ': ' || indexdef FROM pg_indexes WHERE tablename = 'job'")
                        .query(String.class)
                        .list())
                .anySatisfy(index -> assertThat(index)
                        .startsWith("job_status_run_after_idx:")
                        .endsWith("(status, run_after)"))
                .anySatisfy(index -> assertThat(index)
                        .startsWith("job_status_lease_expires_at_idx:")
                        .endsWith("(status, lease_expires_at)"))
                .anySatisfy(index -> assertThat(index)
                        .startsWith("job_department_dedupe_key_key:")
                        .contains("UNIQUE")
                        .endsWith("(department_id, dedupe_key) WHERE (dedupe_key IS NOT NULL)"))
                .noneSatisfy(index -> assertThat(index).startsWith("job_dedupe_key_key:"))
                .anySatisfy(index ->
                        assertThat(index).startsWith("job_department_idx:").endsWith("(department_id)"));
    }

    // ---- helpers ----

    /** Runs {@code work} in a transaction inside a department task scope of {@code department}. */
    private <T> T inTask(UUID department, Supplier<T> work) {
        return AccessContextHolder.callInDepartmentTask(
                department, REASON, Set.of(Permission.ALERT_READ), () -> transaction.execute(s -> work.get()));
    }

    /** Runs {@code work} in a transaction inside the user scope a seeded login gets from its grants. */
    private <T> T asUser(String username, Supplier<T> work) {
        try (AccessContextHolder.OpenScope scope = AccessContextHolder.openUserScope(accessContextOf(username))) {
            return transaction.execute(s -> work.get());
        }
    }

    private static TestPayload payload() {
        return new TestPayload(UUID.randomUUID(), "TEST_ONLY", Instant.parse("2026-11-16T14:30:00Z"));
    }

    private static String key() {
        return KIND + "/" + UUID.randomUUID();
    }

    private long jobsWithKey(String key) {
        return jdbc.sql("SELECT count(*) FROM job WHERE dedupe_key = :key")
                .param("key", key)
                .query(Long.class)
                .single();
    }

    private static Instant instant(Object timestamp) {
        return switch (timestamp) {
            case OffsetDateTime offset -> offset.toInstant();
            case java.sql.Timestamp sql -> sql.toInstant();
            default -> throw new IllegalArgumentException("not a timestamp: " + timestamp.getClass());
        };
    }

    private static OffsetDateTime now() {
        return OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.MICROS);
    }

    private static SqlParameterValue value(OffsetDateTime time) {
        return new SqlParameterValue(Types.TIMESTAMP_WITH_TIMEZONE, time);
    }

    private static SqlParameterValue nullTime() {
        return new SqlParameterValue(Types.TIMESTAMP_WITH_TIMEZONE, null);
    }

    private static SqlParameterValue nullUuid() {
        return new SqlParameterValue(Types.OTHER, null);
    }

    /** The columns of a RUNNING row with a lease. */
    private static Map<String, Object> running() {
        return Map.of(
                "status",
                "RUNNING",
                "attempts",
                1,
                "lease_token",
                UUID.randomUUID(),
                "lease_expires_at",
                value(now().plusMinutes(5)));
    }

    /** Inserts one row of this class's kind: a valid QUEUED row of Serology, with {@code overrides} applied. */
    private int insert(Map<String, Object> overrides) {
        Map<String, Object> values = new HashMap<>();
        values.put("id", UUID.randomUUID());
        values.put("department_id", SEROLOGY);
        values.put("kind", KIND);
        values.put("payload", "{\"code\": \"TEST_ONLY\"}");
        values.put("dedupe_key", new SqlParameterValue(Types.VARCHAR, null));
        values.put("status", "QUEUED");
        values.put("attempts", 0);
        values.put("run_after", value(now()));
        values.put("lease_token", nullUuid());
        values.put("lease_expires_at", nullTime());
        values.put("last_error", new SqlParameterValue(Types.VARCHAR, null));
        values.put("created_at", value(now()));
        values.put("finished_at", nullTime());
        values.put("outcome_code", new SqlParameterValue(Types.VARCHAR, null));
        values.putAll(overrides);
        return jdbc.sql("""
                        INSERT INTO job (id, department_id, kind, payload, dedupe_key, status, attempts, run_after,
                                         lease_token, lease_expires_at, last_error, created_at, finished_at,
                                         outcome_code)
                        VALUES (:id, :department_id, :kind, CAST(:payload AS jsonb), :dedupe_key, :status, :attempts,
                                :run_after, :lease_token, :lease_expires_at, :last_error, :created_at, :finished_at,
                                :outcome_code)
                        """).params(values).update();
    }
}
