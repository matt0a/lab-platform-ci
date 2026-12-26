package gy.gov.moh.nphrl.labplatform;

import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.accessioning.AccessionNumbers;
import gy.gov.moh.nphrl.labplatform.shared.RecordBusyException;
import java.sql.Connection;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MvcResult;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;

/**
 * Plan S2.13 (D49): every database lock wait of a sample registration or a result entry is bounded by
 * {@code labplatform.entry.lock-timeout}, set transaction-locally before the operation row is locked and kept for the
 * whole transaction. A lock held beyond the limit by another connection is answered 503 {@code record-busy}
 * (distinct problem type, fixed texts, {@code Retry-After}, no identifiers) in about the limit; that transaction is
 * rolled back completely (no patient, sample, result, audit row, idempotency claim or counter change, the operation
 * still ISSUED) and the key still works afterwards. Operation state committed by another transaction is kept: a
 * retry that times out while the first attempt commits ends Saved after recovery, with exactly one record.
 *
 * <p>Its own context with a 1-second entry limit and a longer QC limit, so QC entry is shown to keep its own limit
 * ({@code QcEntryLockTimeoutIT} has the opposite settings). Locks are held by connections of the test's own, so no
 * production code has a test hook except the create event listener of {@link CreateHooks}. Each test runs under a hard
 * limit: an unbounded wait fails the test from outside instead of hanging the build.
 */
@TestPropertySource(properties = {"labplatform.entry.lock-timeout=PT1S", "labplatform.qc.lock-timeout=PT8S"})
@Timeout(value = 120, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class EntryLockTimeoutIT extends SamplesAndResultsApiSupport {

    /** Generous against the 1-second limit, far below "waits until the holder lets go". */
    private static final Duration ANSWERED_WITHIN = Duration.ofSeconds(15);

    private static final Map<String, Object> HIV = Map.of("result", "NEGATIVE", "kit_lot", "HIVR-2611");

    private static final String HOLD_OPERATION = "SELECT id FROM operation WHERE id = ? FOR UPDATE";

    /** An uncommitted claim of the same (user, key): the create's own claim waits on the unique index. */
    private static final String HOLD_CLAIM = """
            INSERT INTO idempotency_record (id, department_id, user_id, idem_key, request_fingerprint, state, created_at)
            VALUES (?, ?, ?, ?, repeat('0', 64), 'IN_PROGRESS', now())
            """;

    private static final String HOLD_DAY = "SELECT day FROM accession_counter WHERE day = ? FOR UPDATE";

    /** An uncommitted patient with the code: the create's {@code ON CONFLICT DO NOTHING} insert waits for it. */
    private static final String HOLD_PATIENT = """
            INSERT INTO patient (id, patient_code, sex, age_band, region, created_at)
            VALUES (?, ?, 'F', '25-34', 4, now())
            """;

    @Autowired
    private CreateHooks.Hook hook;

    @Autowired
    private ScriptedPatientCodes codes;

    @Autowired
    private PostgreSQLContainer postgres;

    private ExecutorService threads;

    @BeforeEach
    void startThreads() {
        threads = Executors.newFixedThreadPool(2);
    }

    @AfterEach
    void stopThreads() {
        hook.disarm();
        codes.clear();
        threads.shutdownNow();
    }

    // ---- sample registration ----

    @Test
    void sampleRegistrationWithItsOperationRowHeldIs503AndRollsBack() throws Exception {
        Entry entry = sample(HAEM_CHEM_ENTRY, "haem-chem");

        assertBusyAndRolledBack(entry, () -> holdLock(HOLD_OPERATION, UUID.fromString(entry.key())));
    }

    @Test
    void sampleRegistrationWithItsIdempotencyClaimHeldIs503AndRollsBack() throws Exception {
        Entry entry = sample(HAEM_CHEM_ENTRY, "haem-chem");

        assertBusyAndRolledBack(
                entry,
                () -> holdLock(
                        HOLD_CLAIM,
                        UUID.randomUUID(),
                        HAEM_CHEM,
                        userId(HAEM_CHEM_ENTRY),
                        UUID.fromString(entry.key())));
    }

    @Test
    void aGeneratedAccessionNumberWithTheDayLockHeldIs503AndLeavesTheCounterAlone() throws Exception {
        Entry entry = sample(HAEM_CHEM_ENTRY, "haem-chem");
        LocalDate day =
                AccessionNumbers.guyanaDay(Instant.parse((String) entry.body().get("receivedAt")));
        ensureCounterRow(day);
        int counter = counterOf(day);

        assertBusyAndRolledBack(
                entry,
                () -> holdLock(HOLD_DAY, day),
                () -> assertThat(counterOf(day))
                        .as("the day's counter is unchanged by the timed-out request")
                        .isEqualTo(counter));
        assertThat(counterOf(day)).as("the retry generated a number").isGreaterThan(counter);
    }

    @Test
    void aSuppliedAccessionNumberWithTheDayLockHeldIs503AndRollsBack() throws Exception {
        Entry entry = sample(HAEM_CHEM_ENTRY, "haem-chem");
        String accession = randomAccession();
        entry.body().put("accessionNo", accession);
        LocalDate day = AccessionNumbers.dayOf(accession).orElseThrow();
        ensureCounterRow(day);

        assertBusyAndRolledBack(entry, () -> holdLock(HOLD_DAY, day));
        assertThat(jdbc.sql("SELECT count(*) FROM sample WHERE accession_no = :no")
                        .param("no", accession)
                        .query(Long.class)
                        .single())
                .as("registered once, by the retry")
                .isEqualTo(1);
    }

    /** A JdbcClient statement times out ({@code INSERT ... ON CONFLICT DO NOTHING}); the logs name no identifier. */
    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void aSuppliedPatientCodeBeingInsertedElsewhereIs503AndRollsBack(CapturedOutput output) throws Exception {
        Entry entry = sample(HAEM_CHEM_ENTRY, "haem-chem");
        String code = (String) entry.body().get("patientCode");

        assertBusyAndRolledBack(entry, () -> holdLock(HOLD_PATIENT, UUID.randomUUID(), code));
        assertLogsNameNoIdentifier(output, code);
    }

    @Test
    void aGeneratedPatientCodeBeingInsertedElsewhereIs503AndRollsBack() throws Exception {
        Entry entry = sample(HAEM_CHEM_ENTRY, "haem-chem");
        entry.body().remove("patientCode");
        String code = randomPatientCode();
        // The first try of the timed-out request gets the held code; the retry gets a fresh one.
        codes.script(List.of(code));

        assertBusyAndRolledBack(entry, () -> holdLock(HOLD_PATIENT, UUID.randomUUID(), code));
    }

    // ---- result entry ----

    @Test
    void resultEntryWithItsOperationRowHeldIs503AndRollsBack() throws Exception {
        Entry entry = result();

        assertBusyAndRolledBack(entry, () -> holdLock(HOLD_OPERATION, UUID.fromString(entry.key())));
    }

    @Test
    void resultEntryWithItsIdempotencyClaimHeldIs503AndRollsBack() throws Exception {
        Entry entry = result();

        assertBusyAndRolledBack(
                entry,
                () -> holdLock(
                        HOLD_CLAIM, UUID.randomUUID(), SEROLOGY, userId(SEROLOGY_ENTRY), UUID.fromString(entry.key())));
    }

    /**
     * After the operation row and the claim are held: the result insert's foreign-key check on its sample waits. The
     * statement is flushed by Hibernate, so this is also the Hibernate case of the log check: no identifier.
     */
    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void resultEntryWithItsSampleRowHeldIs503AndRollsBack(CapturedOutput output) throws Exception {
        Entry entry = result();
        String accession = (String) entry.body().get("accessionNo");
        UUID sampleId = jdbc.sql("SELECT id FROM sample WHERE accession_no = :no")
                .param("no", accession)
                .query(UUID.class)
                .single();
        String patientCode = jdbc.sql("SELECT p.patient_code FROM patient p JOIN sample s ON s.patient_id = p.id"
                        + " WHERE s.id = :id")
                .param("id", sampleId)
                .query(String.class)
                .single();

        assertBusyAndRolledBack(entry, () -> holdLock("SELECT id FROM sample WHERE id = ? FOR UPDATE", sampleId));
        assertThat(output.getAll())
                .as("Hibernate's error line was captured, so the check below looks at it")
                .contains("55P03");
        assertLogsNameNoIdentifier(output, accession, patientCode);
    }

    /**
     * A lock wait after the domain writes (the result and its audit row are written, then the create's listener
     * waits on a lock another connection holds) rolls everything back and is 503.
     */
    @Test
    void aLockWaitAfterTheDomainWritesRollsEverythingBack() throws Exception {
        Entry entry = result();
        long lockKey = 0x5213_0001L;
        hook.armOnce(event -> jdbc.sql("SELECT pg_advisory_xact_lock(:key)")
                .param("key", lockKey)
                .query(rows -> {}));

        assertBusyAndRolledBack(entry, () -> holdLock("SELECT pg_advisory_xact_lock(?)", lockKey));
    }

    // ---- outcomes ----

    /** A first attempt that timed out wrote nothing: recovery (abandon) finds it ISSUED and ends it ABANDONED. */
    @Test
    void aFirstAttemptTimeoutEndsNotSavedAfterRecovery() throws Exception {
        Entry entry = sample(HAEM_CHEM_ENTRY, "haem-chem");
        RowCounts before = counts();

        MvcResult busy;
        try (Connection holder = holdLock(HOLD_OPERATION, UUID.fromString(entry.key()))) {
            busy = within(() -> send(entry));
            holder.rollback();
        }
        assertRecordBusy(busy, entry);

        MvcResult recovered = operationAction(entry.token(), entry.key(), "abandon");
        assertThat(recovered.getResponse().getStatus()).isEqualTo(200);
        assertThat(json(recovered).get("status").asString()).isEqualTo("ABANDONED");
        assertThat(operationAction(entry.token(), entry.key(), "ack")
                        .getResponse()
                        .getStatus())
                .isEqualTo(200);
        assertThat(counts()).isEqualTo(before);
        assertThat(send(entry).getResponse().getStatus())
                .as("the cancelled key never saves later")
                .isEqualTo(409);
        assertThat(counts()).isEqualTo(before);
    }

    /**
     * The first attempt is inside its transaction (its response will be lost) while a retry with the same key waits
     * for the operation row and times out: 503 for the retry only. The first attempt then commits, and recovery
     * (abandon) finds the operation COMPLETED with the record: Saved, exactly one record.
     */
    @Test
    void aRetryThatTimesOutWhileTheFirstAttemptCommitsEndsSavedWithOneRecord() throws Exception {
        Entry entry = sample(HAEM_CHEM_ENTRY, "haem-chem");
        RowCounts before = counts();
        CountDownLatch firstInside = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        hook.armOnce(event -> {
            firstInside.countDown();
            try {
                releaseFirst.await(60, TimeUnit.SECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        });

        MvcResult first;
        try {
            Future<MvcResult> firstAttempt = threads.submit(() -> send(entry));
            assertThat(firstInside.await(30, TimeUnit.SECONDS)).isTrue();
            MvcResult retry = within(() -> send(entry));
            assertRecordBusy(retry, entry);
            releaseFirst.countDown();
            first = firstAttempt.get(ANSWERED_WITHIN.toSeconds(), TimeUnit.SECONDS);
        } finally {
            releaseFirst.countDown();
        }
        assertThat(first.getResponse().getStatus())
                .as("the first attempt committed (its answer is the one that was lost)")
                .isEqualTo(201);
        String sampleId = json(first).get("id").asString();

        MvcResult recovered = operationAction(entry.token(), entry.key(), "abandon");
        assertThat(recovered.getResponse().getStatus()).isEqualTo(200);
        JsonNode operation = json(recovered);
        assertThat(operation.get("status").asString()).isEqualTo("COMPLETED");
        assertThat(operation.at("/resource/id").asString()).isEqualTo(sampleId);
        assertThat(getWithToken(entry.token(), SAMPLES + "/" + sampleId)
                        .getResponse()
                        .getStatus())
                .isEqualTo(200);
        assertThat(operationAction(entry.token(), entry.key(), "ack")
                        .getResponse()
                        .getStatus())
                .isEqualTo(200);
        assertThat(counts().samples()).as("exactly one record").isEqualTo(before.samples() + 1);
        MvcResult replay = send(entry);
        assertThat(replay.getResponse().getStatus()).isEqualTo(201);
        assertThat(json(replay)).isEqualTo(json(first));
        assertThat(counts().samples()).isEqualTo(before.samples() + 1);
        assertLockTimeoutNotKeptOnPooledConnections();
    }

    // ---- limits are independent ----

    /** QC entry keeps its own limit: with the entry limit at 1 second and the QC one at 8, a QC run waits and saves. */
    @Test
    void qcEntryKeepsItsOwnLimitNotTheEntryLimit() throws Exception {
        String testCode = "s213qc" + Long.toString(System.nanoTime(), 36);
        SqlFixtures fixtures = new SqlFixtures(jdbc);
        UUID test = fixtures.numericTest(HAEM_CHEM, testCode, "mmol/L");
        UUID lot = fixtures.numericQcLot(
                HAEM_CHEM,
                test,
                "QC-S213-" + Long.toString(System.nanoTime(), 36),
                Instant.parse("2026-09-01T00:00:00Z"));
        String token = tokenFor(HAEM_CHEM_ENTRY);
        String key = issueKeyWithToken(token, "qc_run", "haem-chem");
        Map<String, Object> body = Map.of(
                "department",
                "haem-chem",
                "testCode",
                testCode,
                "runAt",
                "2026-10-01T12:00:00Z",
                "readings",
                List.of(Map.of("lotId", lot.toString(), "value", 5.1)));

        Future<MvcResult> run;
        try (Connection holder = holdLock(HOLD_OPERATION, UUID.fromString(key))) {
            run = threads.submit(() -> postWithTokenAndKey(token, "/api/v1/qc/runs", body, key));
            awaitBlockedOn(OPERATION_ROW_LOCK);
            Thread.sleep(3_000);
            holder.rollback();
        }
        MvcResult saved = run.get(ANSWERED_WITHIN.toSeconds(), TimeUnit.SECONDS);

        assertThat(saved.getResponse().getStatus())
                .as(
                        "waited past the 1-second entry limit: %s",
                        saved.getResponse().getContentAsString())
                .isEqualTo(201);
        settle(token, key);
    }

    // ---- helpers ----

    /** One save: who sends it, the issued key and the body. */
    private record Entry(String token, String path, String key, Map<String, Object> body) {}

    @FunctionalInterface
    private interface Holder {
        Connection hold() throws Exception;
    }

    private Entry sample(String username, String department) throws Exception {
        String token = tokenFor(username);
        return new Entry(token, SAMPLES, issueKeyWithToken(token, "sample", department), sampleBody(department));
    }

    /** A result entry for a freshly registered Serology sample. */
    private Entry result() throws Exception {
        String accession = newAccession(SEROLOGY_ENTRY, "serology");
        String token = tokenFor(SEROLOGY_ENTRY);
        return new Entry(
                token,
                RESULTS,
                issueKeyWithToken(token, "result", "serology"),
                new java.util.LinkedHashMap<>(resultBody("serology", accession, "hiv_rapid", 1, HIV)));
    }

    private MvcResult send(Entry entry) throws Exception {
        return postWithTokenAndKey(entry.token(), entry.path(), entry.body(), entry.key());
    }

    /** Runs {@code request} on another thread and returns its answer, failing if it takes longer than a bounded wait. */
    private MvcResult within(Callable<MvcResult> request) throws Exception {
        long started = System.nanoTime();
        MvcResult answered = threads.submit(request).get(ANSWERED_WITHIN.toSeconds(), TimeUnit.SECONDS);
        assertThat(Duration.ofNanos(System.nanoTime() - started))
                .as("answered in about the 1-second limit")
                .isGreaterThanOrEqualTo(Duration.ofMillis(900));
        return answered;
    }

    /**
     * Holds a lock with {@code holder}, sends the entry (503 within a bounded wait), lets go, then checks that the
     * transaction left nothing behind, that no pooled connection kept the limit, and that the same key now saves.
     */
    private void assertBusyAndRolledBack(Entry entry, Holder holder) throws Exception {
        assertBusyAndRolledBack(entry, holder, () -> {});
    }

    /** As above, with {@code afterRollback} checked between the 503 and the retry. */
    private void assertBusyAndRolledBack(Entry entry, Holder holder, Runnable afterRollback) throws Exception {
        RowCounts before = counts();

        MvcResult busy;
        try (Connection held = holder.hold()) {
            busy = within(() -> send(entry));
            held.rollback();
        }

        assertRecordBusy(busy, entry);
        assertThat(counts()).as("nothing of the timed-out transaction is kept").isEqualTo(before);
        afterRollback.run();
        assertThat(operationStatus(entry.key())).isEqualTo("ISSUED");
        assertThat(jdbc.sql("SELECT count(*) FROM idempotency_record WHERE idem_key = :key")
                        .param("key", UUID.fromString(entry.key()))
                        .query(Long.class)
                        .single())
                .as("the claim was rolled back")
                .isZero();
        assertLockTimeoutNotKeptOnPooledConnections();

        MvcResult retry = send(entry);
        assertThat(retry.getResponse().getStatus())
                .as("the key still works: %s", retry.getResponse().getContentAsString())
                .isEqualTo(201);
        settle(entry.token(), entry.key());
    }

    /** 503 record-busy: distinct type, fixed texts, Retry-After, and no identifier of the request in the body. */
    private void assertRecordBusy(MvcResult busy, Entry entry) throws Exception {
        assertThat(busy.getResponse().getStatus())
                .as(busy.getResponse().getContentAsString())
                .isEqualTo(503);
        assertThat(busy.getResponse().getContentType()).startsWith("application/problem+json");
        JsonNode problem = json(busy);
        assertThat(problem.get("type").asString()).isEqualTo(RecordBusyException.TYPE.toString());
        assertThat(problem.get("title").asString()).isEqualTo(RecordBusyException.TITLE);
        assertThat(problem.get("detail").asString()).isEqualTo(RecordBusyException.DETAIL);
        assertThat(problem.get("status").asInt()).isEqualTo(503);
        assertThat(busy.getResponse().getHeader(HttpHeaders.RETRY_AFTER))
                .isEqualTo(Long.toString(RecordBusyException.RETRY_AFTER.toSeconds()));
        String text = busy.getResponse().getContentAsString();
        for (Object value : entry.body().values()) {
            if (value instanceof String identifier && identifier.matches("P-.*|NPHRL-.*")) {
                assertThat(text).doesNotContain(identifier);
            }
        }
        assertThat(text).doesNotContain(entry.key()).doesNotContain("55P03").doesNotContain("lock timeout");
    }

    /**
     * S2.13 privacy review: the application's output during a timed-out entry has the fixed {@code record-busy} line
     * and none of the request's identifiers, nor the server's position details ({@code Where:}, {@code tuple (}). The
     * database server's own log (terse, shared by every test) has none of the identifiers either: no bind values.
     */
    private void assertLogsNameNoIdentifier(CapturedOutput output, String... identifiers) {
        String application = output.getAll();
        assertThat(application).contains("record-busy").doesNotContain("Where:").doesNotContain("tuple (");
        String server = postgres.getLogs();
        assertThat(server).as("the server logged the timeout").contains("canceling statement due to lock timeout");
        for (String identifier : identifiers) {
            assertThat(application).as("application output").doesNotContain(identifier);
            assertThat(server).as("database server log").doesNotContain(identifier);
        }
    }

    private void ensureCounterRow(LocalDate day) {
        jdbc.sql("INSERT INTO accession_counter (day, last_number) VALUES (:day, 0) ON CONFLICT (day) DO NOTHING")
                .param("day", day)
                .update();
    }

    private int counterOf(LocalDate day) {
        return jdbc.sql("SELECT last_number FROM accession_counter WHERE day = :day")
                .param("day", day)
                .query(Integer.class)
                .single();
    }
}
