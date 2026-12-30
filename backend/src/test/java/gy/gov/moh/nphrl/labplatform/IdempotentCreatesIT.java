package gy.gov.moh.nphrl.labplatform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

/**
 * Idempotent creates (plan step S1.8b, D26: zero lost or duplicated records), written before the implementation, and
 * kept with server-issued operation keys (S1.13b): every create needs an {@code Idempotency-Key} issued to the caller
 * by {@code POST /api/v1/operations}; the operation row is locked, the key claimed, the domain rows and the audit row
 * written, the response stored and the operation completed, all in one transaction.
 *
 * <ul>
 *   <li>Two concurrent requests with the same key: the second waits for the first (on the operation row), then gets
 *       the stored response. One row, one audit event, identical responses.
 *   <li>A commit whose response was lost, then a retry with the same key: the stored response, no new row, no new
 *       audit event.
 *   <li>The same key with a different body, path or department: 409, nothing written.
 *   <li>A replay after the caller lost access to the record's department: 404, nothing of the stored response.
 *   <li>Keys belong to their user: another user's key is 404 (403 first when that user cannot create in the
 *       department), nothing written; the owner's record is unaffected.
 *   <li>A failure after the domain row and the audit row were written leaves no domain, audit or idempotency row,
 *       and the operation stays ISSUED, so a retry with the same key creates normally.
 *   <li>A missing, malformed or never-issued key is a 400 field error.
 * </ul>
 *
 * The restart case is {@code IdempotencyRestartIT} (its own database); the operations endpoints, abandon races and
 * the lock order are in {@code OperationsIT}.
 */
class IdempotentCreatesIT extends SamplesAndResultsApiSupport {

    private static final Map<String, Object> HIV = Map.of("result", "NEGATIVE", "kit_lot", "HIVR-2611");

    @Autowired
    private CreateHooks.Hook hook;

    @AfterEach
    void disarm() {
        hook.disarm();
    }

    // ---- concurrency ----

    @Test
    void twoConcurrentSampleRegistrationsWithTheSameKeyCreateOneSample() throws Exception {
        Map<String, Object> body = sampleBody("serology");
        String token = tokenFor(SEROLOGY_ENTRY);
        String key = issueKeyWithToken(token, "sample", "serology");
        RowCounts before = counts();

        List<MvcResult> results = concurrently(token, SAMPLES, body, key);

        assertThat(results)
                .allSatisfy(result -> assertThat(result.getResponse().getStatus())
                        .as(result.getResponse().getContentAsString())
                        .isEqualTo(201));
        assertThat(json(results.get(0))).isEqualTo(json(results.get(1)));
        assertThat(counts())
                .isEqualTo(new RowCounts(
                        before.patients() + 1,
                        before.samples() + 1,
                        before.results(),
                        before.auditEvents() + 1,
                        before.idempotencyRecords() + 1));
    }

    @Test
    void twoConcurrentResultEntriesWithTheSameKeyCreateOneResult() throws Exception {
        String accession = newAccession(SEROLOGY_ENTRY, "serology");
        Map<String, Object> body = resultBody("serology", accession, "hiv_rapid", 1, HIV);
        String token = tokenFor(SEROLOGY_ENTRY);
        String key = issueKeyWithToken(token, "result", "serology");
        RowCounts before = counts();

        List<MvcResult> results = concurrently(token, RESULTS, body, key);

        assertThat(results)
                .allSatisfy(result -> assertThat(result.getResponse().getStatus())
                        .as(result.getResponse().getContentAsString())
                        .isEqualTo(201));
        assertThat(json(results.get(0))).isEqualTo(json(results.get(1)));
        assertThat(counts())
                .isEqualTo(new RowCounts(
                        before.patients(),
                        before.samples(),
                        before.results() + 1,
                        before.auditEvents() + 1,
                        before.idempotencyRecords() + 1));
    }

    @Test
    void aSameKeyRequestWaitingOnAFirstThatRollsBackProceedsNormally() throws Exception {
        Map<String, Object> body = sampleBody("serology");
        String token = tokenFor(SEROLOGY_ENTRY);
        String key = issueKeyWithToken(token, "sample", "serology");
        RowCounts before = counts();

        List<Outcome> outcomes = race(token, SAMPLES, body, key, token, SAMPLES, body, key, OPERATION_ROW_LOCK, true);

        assertThat(outcomes.get(0).failure())
                .as("the first request failed and rolled back")
                .isNotNull();
        MvcResult second = outcomes.get(1).result();
        assertThat(second.getResponse().getStatus())
                .as(second.getResponse().getContentAsString())
                .isEqualTo(201);
        assertThat(counts())
                .isEqualTo(new RowCounts(
                        before.patients() + 1,
                        before.samples() + 1,
                        before.results(),
                        before.auditEvents() + 1,
                        before.idempotencyRecords() + 1));
        assertThat(json(postWithTokenAndKey(token, SAMPLES, body, key)))
                .as("the second request's outcome is now the key's stored response")
                .isEqualTo(json(second));
    }

    // ---- races between different keys reach the unique constraints ----
    // A user holds one unresolved key per department and kind (S1.13b), so the two keys belong to two users of the
    // department (the data entry login and the lab head).

    @Test
    void aConcurrentDuplicateResultWithAnotherKeyIsAConflictAndWritesNothing() throws Exception {
        String accession = newAccession(SEROLOGY_ENTRY, "serology");
        Map<String, Object> body = resultBody("serology", accession, "hiv_rapid", 1, HIV);
        String token = tokenFor(SEROLOGY_ENTRY);
        String otherToken = tokenFor(SEROLOGY_HEAD);
        RowCounts before = counts();

        List<Outcome> outcomes = race(
                token,
                RESULTS,
                body,
                issueKeyWithToken(token, "result", "serology"),
                otherToken,
                RESULTS,
                body,
                issueKeyWithToken(otherToken, "result", "serology"),
                "%insert into result %",
                false);

        assertThat(outcomes.get(0).result().getResponse().getStatus()).isEqualTo(201);
        MvcResult second = outcomes.get(1).result();
        assertThat(second.getResponse().getStatus())
                .as(second.getResponse().getContentAsString())
                .isEqualTo(409);
        assertThat(json(second).get("title").asString()).isEqualTo("Result already recorded");
        assertThat(counts())
                .isEqualTo(new RowCounts(
                        before.patients(),
                        before.samples(),
                        before.results() + 1,
                        before.auditEvents() + 1,
                        before.idempotencyRecords() + 1));
    }

    @Test
    void aRacingDuplicateAccessionNumberIsAConflictAndWritesNothing() throws Exception {
        String accession = randomAccession();
        Map<String, Object> first = sampleBody("serology");
        first.put("accessionNo", accession);
        Map<String, Object> second = sampleBody("serology");
        second.put("accessionNo", accession);
        String token = tokenFor(SEROLOGY_ENTRY);
        String otherToken = tokenFor(SEROLOGY_HEAD);
        RowCounts before = counts();

        List<Outcome> outcomes = race(
                token,
                SAMPLES,
                first,
                issueKeyWithToken(token, "sample", "serology"),
                otherToken,
                SAMPLES,
                second,
                issueKeyWithToken(otherToken, "sample", "serology"),
                "%INSERT INTO accession_counter%",
                false);

        assertThat(outcomes.get(0).result().getResponse().getStatus()).isEqualTo(201);
        MvcResult loser = outcomes.get(1).result();
        assertThat(loser.getResponse().getStatus())
                .as(loser.getResponse().getContentAsString())
                .isEqualTo(409);
        assertThat(json(loser).get("title").asString()).isEqualTo("Accession number already registered");
        assertThat(counts())
                .isEqualTo(new RowCounts(
                        before.patients() + 1,
                        before.samples() + 1,
                        before.results(),
                        before.auditEvents() + 1,
                        before.idempotencyRecords() + 1));
    }

    // ---- lost response, then retry ----

    @Test
    void aReplayAnswersWithTheStoredStatus() throws Exception {
        Map<String, Object> body = sampleBody("serology");
        String key = issueKey(SEROLOGY_ENTRY, "sample", "serology");
        MvcResult original = postWithKey(SEROLOGY_ENTRY, SAMPLES, body, key);
        jdbc.sql("UPDATE idempotency_record SET status_code = 200 WHERE idem_key = :key")
                .param("key", UUID.fromString(key))
                .update();

        MvcResult replay = postWithKey(SEROLOGY_ENTRY, SAMPLES, body, key);

        assertThat(replay.getResponse().getStatus()).isEqualTo(200);
        assertThat(json(replay)).isEqualTo(json(original));
    }

    @Test
    void aRetryAfterALostResponseReturnsTheStoredResponseAndWritesNothing() throws Exception {
        Map<String, Object> sample = sampleBody("haem-chem");
        String sampleKey = issueKey(HAEM_CHEM_ENTRY, "sample", "haem-chem");
        MvcResult first = postWithKey(HAEM_CHEM_ENTRY, SAMPLES, sample, sampleKey);
        assertThat(first.getResponse().getStatus()).isEqualTo(201);
        String accession = json(first).get("accessionNo").asString();
        Map<String, Object> result = resultBody("haem-chem", accession, "glucose", 1, Map.of("value", 6.10));
        String resultKey = issueKey(HAEM_CHEM_ENTRY, "result", "haem-chem");
        MvcResult firstResult = postWithKey(HAEM_CHEM_ENTRY, RESULTS, result, resultKey);
        assertThat(firstResult.getResponse().getStatus()).isEqualTo(201);
        RowCounts before = counts();

        MvcResult sampleRetry = postWithKey(HAEM_CHEM_ENTRY, SAMPLES, sample, sampleKey);
        MvcResult resultRetry = postWithKey(HAEM_CHEM_ENTRY, RESULTS, result, resultKey);

        assertThat(sampleRetry.getResponse().getStatus()).isEqualTo(201);
        assertThat(json(sampleRetry)).isEqualTo(json(first));
        assertThat(resultRetry.getResponse().getStatus()).isEqualTo(201);
        assertThat(json(resultRetry)).isEqualTo(json(firstResult));
        assertThat(resultRetry.getResponse().getContentAsString())
                .as("the stored decimal keeps its exact form")
                .isEqualTo(firstResult.getResponse().getContentAsString());
        assertThat(counts()).isEqualTo(before);
    }

    /**
     * S3b.13 U1d (acceptance row 6): a culture whose isolates carry susceptibility results, retried after a lost
     * response with the same key, returns the stored response and writes no second set of isolates or letters.
     */
    @Test
    void aRetriedCultureWithSusceptibilityResultsWritesOneSetOfLetters() throws Exception {
        String accession = microAccession("micro.entry");
        Map<String, Object> first = isolate("ESCHERICHIA_COLI", true, List.of("ESBL"));
        first.put("susceptibility", Map.of("AMP", "R", "CXM", "R", "IPM", "S"));
        Map<String, Object> second = isolate("PSEUDOMONAS_AERUGINOSA", false, null);
        second.put("susceptibility", Map.of("CAZ", "I"));
        Map<String, Object> body = cultureBody(accession, culture("URINE", first, second));
        String key = issueKey("micro.entry", "result", "micro");
        long lettersBefore = letters();
        long isolatesBefore = isolates();

        MvcResult saved = postWithKey("micro.entry", RESULTS, body, key);
        assertThat(saved.getResponse().getStatus())
                .as(saved.getResponse().getContentAsString())
                .isEqualTo(201);
        RowCounts before = counts();
        MvcResult retry = postWithKey("micro.entry", RESULTS, body, key);

        assertThat(retry.getResponse().getStatus()).isEqualTo(201);
        assertThat(json(retry)).isEqualTo(json(saved));
        assertThat(counts()).isEqualTo(before);
        assertThat(isolates()).isEqualTo(isolatesBefore + 2);
        assertThat(letters()).as("one set of letters").isEqualTo(lettersBefore + 4);
    }

    /** Every susceptibility result (stage 7, M7.6: of the new tables). */
    private long letters() {
        return jdbc.sql("SELECT count(*) FROM ast_result").query(Long.class).single();
    }

    private long isolates() {
        return jdbc.sql("SELECT count(*) FROM result_isolate").query(Long.class).single();
    }

    /**
     * A duplicate accession number with a fresh key is refused (S1.8 acceptance); the original key still gets the
     * original response.
     */
    @Test
    void aDuplicateAccessionWithAFreshKeyIsAConflictWhileTheOriginalKeyReplays() throws Exception {
        Map<String, Object> body = sampleBody("serology");
        body.put("accessionNo", randomAccession());
        String key = issueKey(SEROLOGY_ENTRY, "sample", "serology");
        MvcResult original = postWithKey(SEROLOGY_ENTRY, SAMPLES, body, key);
        // The outcome was shown (acknowledged), so a fresh key can be issued for the next save.
        assertThat(operationAction(tokenFor(SEROLOGY_ENTRY), key, "ack")
                        .getResponse()
                        .getStatus())
                .isEqualTo(200);
        RowCounts before = counts();

        MvcResult freshKey = postAs(SEROLOGY_ENTRY, SAMPLES, body);
        MvcResult originalKey = postWithKey(SEROLOGY_ENTRY, SAMPLES, body, key);

        assertThat(freshKey.getResponse().getStatus()).isEqualTo(409);
        assertThat(originalKey.getResponse().getStatus()).isEqualTo(201);
        assertThat(json(originalKey)).isEqualTo(json(original));
        assertThat(counts()).isEqualTo(before);
    }

    // ---- key reuse for a different request ----

    @Test
    void theSameKeyWithADifferentBodyPathOrDepartmentIsAConflictAndWritesNothing() throws Exception {
        Map<String, Object> body = sampleBody("serology");
        String key = issueKey(SEROLOGY_ENTRY, "sample", "serology");
        assertThat(postWithKey(SEROLOGY_ENTRY, SAMPLES, body, key).getResponse().getStatus())
                .isEqualTo(201);
        RowCounts before = counts();

        Map<String, Object> otherBody = sampleBody("serology");
        Map<String, Object> otherDepartment = new java.util.LinkedHashMap<>(body);
        otherDepartment.put("department", "haem-chem");
        MvcResult differentBody = postWithKey(SEROLOGY_ENTRY, SAMPLES, otherBody, key);
        MvcResult differentDepartment = postWithKey(SEROLOGY_ENTRY, SAMPLES, otherDepartment, key);
        MvcResult differentPath = postWithKey(
                SEROLOGY_ENTRY, RESULTS, resultBody("serology", randomAccession(), "hiv_rapid", 1, HIV), key);

        for (MvcResult result : List.of(differentBody, differentDepartment, differentPath)) {
            assertThat(result.getResponse().getStatus())
                    .as(result.getResponse().getContentAsString())
                    .isEqualTo(409);
            assertThat(result.getResponse().getContentType()).startsWith("application/problem+json");
            assertThat(result.getResponse().getContentAsString()).doesNotContain("NPHRL-");
        }
        assertThat(counts()).isEqualTo(before);
    }

    // ---- access re-checked on replay ----

    @Test
    void aReplayAfterTheDepartmentAccessWasRevokedIsNotFoundAndReturnsNothingStored() throws Exception {
        String username =
                testUser("twodept.entry", Map.of(SEROLOGY, List.of("DATA_ENTRY"), HAEM_CHEM, List.of("DATA_ENTRY")));
        String token = login(username, SEED_PASSWORD);
        Map<String, Object> body = sampleBody("serology");
        String key = issueKeyWithToken(token, "sample", "serology");
        MvcResult original = postWithTokenAndKey(token, SAMPLES, body, key);
        assertThat(original.getResponse().getStatus()).isEqualTo(201);
        String accession = json(original).get("accessionNo").asString();
        RowCounts before = counts();

        revoke(username, SEROLOGY, "DATA_ENTRY");
        MvcResult replay = postWithTokenAndKey(token, SAMPLES, body, key);

        assertThat(replay.getResponse().getStatus()).isEqualTo(404);
        assertThat(replay.getResponse().getContentType()).startsWith("application/problem+json");
        assertThat(replay.getResponse().getContentAsString())
                .doesNotContain(accession)
                .doesNotContain((String) body.get("patientCode"))
                .doesNotContain("serology");

        revoke(username, HAEM_CHEM, "DATA_ENTRY");
        MvcResult noAccessLeft = postWithTokenAndKey(token, SAMPLES, body, key);
        assertThat(noAccessLeft.getResponse().getStatus())
                .as("no permission left anywhere: the coarse gate refuses before the replay check")
                .isEqualTo(403);
        assertThat(noAccessLeft.getResponse().getContentAsString()).doesNotContain(accession);
        assertThat(counts()).isEqualTo(before);
    }

    @Test
    void anotherUserCannotReplayOrProbeAKey() throws Exception {
        Map<String, Object> body = sampleBody("serology");
        String key = issueKey(SEROLOGY_ENTRY, "sample", "serology");
        MvcResult original = postWithKey(SEROLOGY_ENTRY, SAMPLES, body, key);
        String accession = json(original).get("accessionNo").asString();
        RowCounts before = counts();

        MvcResult otherDepartment = postWithKey(HAEM_CHEM_ENTRY, SAMPLES, body, key);
        MvcResult otherDepartmentOwnBody = postWithKey(HAEM_CHEM_ENTRY, SAMPLES, sampleBody("haem-chem"), key);
        MvcResult sameDepartment = postWithKey(SEROLOGY_HEAD, SAMPLES, body, key);

        assertThat(otherDepartment.getResponse().getStatus())
                .as("a department the user cannot create in: the endpoint's own 403")
                .isEqualTo(403);
        assertThat(otherDepartmentOwnBody.getResponse().getStatus())
                .as("someone else's key")
                .isEqualTo(404);
        assertThat(sameDepartment.getResponse().getStatus())
                .as("someone else's key, even in the same department")
                .isEqualTo(404);
        assertThat(withoutInstance(otherDepartmentOwnBody)).isEqualTo(withoutInstance(sameDepartment));
        for (MvcResult refused : List.of(otherDepartment, otherDepartmentOwnBody, sameDepartment)) {
            assertThat(refused.getResponse().getContentAsString())
                    .doesNotContain(accession)
                    .doesNotContain((String) body.get("patientCode"));
        }
        assertThat(counts()).isEqualTo(before);
        assertThat(json(postWithKey(SEROLOGY_ENTRY, SAMPLES, body, key)))
                .as("the first user's record is unaffected")
                .isEqualTo(json(original));
    }

    // ---- failure after the writes ----

    @Test
    void aFailureAfterTheDomainAndAuditRowsWereWrittenLeavesNoRows() throws Exception {
        Map<String, Object> body = sampleBody("haem-chem");
        String key = issueKey(HAEM_CHEM_ENTRY, "sample", "haem-chem");
        List<Long> seenInsideTheTransaction = new ArrayList<>();
        hook.armOnce(event -> {
            UUID sampleId = ((gy.gov.moh.nphrl.labplatform.accessioning.SampleRegistered) event).sampleId();
            seenInsideTheTransaction.add(jdbc.sql("SELECT count(*) FROM sample WHERE id = :id")
                    .param("id", sampleId)
                    .query(Long.class)
                    .single());
            seenInsideTheTransaction.add(jdbc.sql("SELECT count(*) FROM audit_event WHERE entity_id = :id")
                    .param("id", sampleId)
                    .query(Long.class)
                    .single());
            throw new IllegalStateException("injected failure after the writes (test only)");
        });
        RowCounts before = counts();

        Throwable failure = catchThrowable(() -> postWithKey(HAEM_CHEM_ENTRY, SAMPLES, body, key));

        assertThat(failure).isNotNull();
        assertThat(seenInsideTheTransaction)
                .as("the sample and its audit row existed in the transaction")
                .containsExactly(1L, 1L);
        assertThat(counts()).isEqualTo(before);
        assertThat(jdbc.sql("SELECT count(*) FROM idempotency_record WHERE idem_key = :key")
                        .param("key", UUID.fromString(key))
                        .query(Long.class)
                        .single())
                .isZero();
        assertThat(jdbc.sql("SELECT status FROM operation WHERE id = :key")
                        .param("key", UUID.fromString(key))
                        .query(String.class)
                        .single())
                .as("the operation rolled back with the rest: still ISSUED")
                .isEqualTo("ISSUED");

        MvcResult retry = postWithKey(HAEM_CHEM_ENTRY, SAMPLES, body, key);
        assertThat(retry.getResponse().getStatus())
                .as("the key was never claimed, so the retry is a normal create")
                .isEqualTo(201);
    }

    @Test
    void aFailedResultEntryLeavesNoRows() throws Exception {
        String accession = newAccession(SEROLOGY_ENTRY, "serology");
        hook.armOnce(event -> {
            throw new IllegalStateException("injected failure after the writes (test only)");
        });
        RowCounts before = counts();

        Throwable failure = catchThrowable(
                () -> postAs(SEROLOGY_ENTRY, RESULTS, resultBody("serology", accession, "hiv_rapid", 1, HIV)));

        assertThat(failure).isNotNull();
        assertThat(counts()).isEqualTo(before);
    }

    // ---- the header ----

    @Test
    void aMissingMalformedOrNeverIssuedKeyIsAFieldErrorAndWritesNothing() throws Exception {
        RowCounts before = counts();

        for (String key : new String[] {
            null,
            "",
            "not-a-uuid",
            "SENTINEL-" + UUID.randomUUID(),
            UUID.randomUUID().toString()
        }) {
            for (String path : List.of(SAMPLES, RESULTS)) {
                Object body = path.equals(SAMPLES)
                        ? sampleBody("serology")
                        : resultBody("serology", randomAccession(), "hiv_rapid", 1, HIV);
                MvcResult result = postWithKey(SEROLOGY_ENTRY, path, body, key);

                assertThat(result.getResponse().getStatus())
                        .as(path + " " + key)
                        .isEqualTo(400);
                JsonNode errors = json(result).get("errors");
                assertThat(errors).hasSize(1);
                assertThat(errors.get(0).get("field").asString()).isEqualTo(IDEMPOTENCY_KEY);
                assertThat(result.getResponse().getContentAsString()).doesNotContain("SENTINEL");
            }
        }
        assertThat(counts()).isEqualTo(before);
    }

    // ---- helpers ----

    /**
     * Sends the same request twice with the same key: the first pauses inside its transaction (after its writes)
     * until the second is waiting on the key's operation row (lock 1 of the create's lock order), then both finish.
     */
    private List<MvcResult> concurrently(String token, String path, Object body, String key) throws Exception {
        List<Outcome> outcomes = race(token, path, body, key, token, path, body, key, OPERATION_ROW_LOCK, false);
        return List.of(outcomes.get(0).result(), outcomes.get(1).result());
    }

    /** One request of a race: its result, or what MockMvc threw (an unhandled exception in the request). */
    private record Outcome(MvcResult result, Throwable failure) {}

    /**
     * Two requests forced to overlap: the first pauses inside its transaction after its domain and audit writes
     * until the second is blocked on a lock in a statement matching {@code waitingOn} (an SQL {@code LIKE} pattern);
     * then the first finishes (or throws, when {@code failFirst}) and the second continues.
     */
    private List<Outcome> race(
            String token,
            String firstPath,
            Object firstBody,
            String firstKey,
            String secondToken,
            String secondPath,
            Object secondBody,
            String secondKey,
            String waitingOn,
            boolean failFirst)
            throws Exception {
        CountDownLatch firstInside = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        hook.armOnce(event -> {
            firstInside.countDown();
            try {
                releaseFirst.await(30, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            if (failFirst) {
                throw new IllegalStateException("injected failure of the first request (test only)");
            }
        });
        ExecutorService threads = Executors.newFixedThreadPool(2);
        try {
            Future<Outcome> first = threads.submit(() -> send(token, firstPath, firstBody, firstKey));
            assertThat(firstInside.await(30, TimeUnit.SECONDS)).isTrue();
            Future<Outcome> second = threads.submit(() -> send(secondToken, secondPath, secondBody, secondKey));
            awaitBlockedOn(waitingOn);
            releaseFirst.countDown();
            return List.of(first.get(60, TimeUnit.SECONDS), second.get(60, TimeUnit.SECONDS));
        } finally {
            releaseFirst.countDown();
            threads.shutdownNow();
        }
    }

    private Outcome send(String token, String path, Object body, String key) {
        try {
            return new Outcome(postWithTokenAndKey(token, path, body, key), null);
        } catch (Exception failure) {
            return new Outcome(null, failure);
        }
    }
}
