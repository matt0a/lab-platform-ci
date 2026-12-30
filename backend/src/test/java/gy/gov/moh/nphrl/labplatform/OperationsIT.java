package gy.gov.moh.nphrl.labplatform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import gy.gov.moh.nphrl.labplatform.accessioning.AccessionNumbers;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

/**
 * Server-issued operation keys (plan step S1.13b), written before the implementation: every save's outcome can be
 * recovered from the server by its own user, no new key is used while an earlier operation could still commit, and
 * nothing about an operation is shown to anyone but its user while they may still create its kind of record in its
 * department.
 *
 * <ul>
 *   <li>Issuing: needs the create permission in the department; refused (409) while an earlier operation of the same
 *       user, department and kind is ISSUED or not acknowledged, so a second open tab cannot start a new save.
 *   <li>Creates need an issued key; a create after an abandon is 409 and writes nothing.
 *   <li>Abandon and acknowledge lock the operation row like a create: an abandon sent while a create holds the row
 *       waits and then answers COMPLETED.
 *   <li>Lock order of a create: operation row, then the idempotency claim, then the per-day accession lock.
 *   <li>Another user's key is 404 on every endpoint; A → B → A lists show only one's own operations; a revoked
 *       create permission in a still-visible department hides the operation (404, left out of the list) and changes
 *       nothing, and recovery completes once access is back.
 *   <li>Recovery: no age cutoff; a lost committed response and a delayed create are both recovered.
 *   <li>The recently abandoned list (main-application plan M1.6a): the caller's ABANDONED operations of one kind in
 *       one department from the last 30 minutes, acknowledged or not, oldest first, at most 20; a request without a
 *       mode still lists the unresolved operations; invalid modes and values are 400 field errors.
 * </ul>
 */
class OperationsIT extends SamplesAndResultsApiSupport {

    private static final Map<String, Object> HIV = Map.of("result", "NEGATIVE", "kit_lot", "HIVR-2611");

    @Autowired
    private CreateHooks.Hook hook;

    @Autowired
    private DataSource dataSource;

    @AfterEach
    void disarm() {
        hook.disarm();
    }

    // ---- issuing ----

    @Test
    void anIssuedKeyIsMetadataOnlyAndOpen() throws Exception {
        MvcResult issued = issueWithToken(tokenFor(SEROLOGY_ENTRY), "sample", "serology");

        assertThat(issued.getResponse().getStatus()).isEqualTo(201);
        JsonNode operation = json(issued);
        assertThat(operation.propertyNames())
                .containsExactlyInAnyOrder(
                        "key",
                        "kind",
                        "department",
                        "status",
                        "active",
                        "issuedAt",
                        "resolvedAt",
                        "acknowledgedAt",
                        "statusCode",
                        "resource");
        assertThat(UUID.fromString(operation.get("key").asString()).version())
                .as("UUIDv7")
                .isEqualTo(7);
        assertThat(operation.get("kind").asString()).isEqualTo("sample");
        assertThat(operation.get("department").asString()).isEqualTo("serology");
        assertThat(operation.get("status").asString()).isEqualTo("ISSUED");
        // M1.5a: the lease starts with the key.
        assertThat(operation.get("active").isBoolean()).isTrue();
        assertThat(operation.get("active").booleanValue()).isTrue();
        for (String empty : List.of("resolvedAt", "acknowledgedAt", "statusCode", "resource")) {
            assertThat(operation.get(empty).isNull()).as(empty).isTrue();
        }
    }

    @Test
    void aSecondKeyIsRefusedUntilTheFirstIsResolvedAndAcknowledged() throws Exception {
        String token = tokenFor(SEROLOGY_ENTRY);
        String first = issueKeyWithToken(token, "sample", "serology");

        MvcResult whileIssued = issueWithToken(token, "sample", "serology");
        assertThat(whileIssued.getResponse().getStatus()).isEqualTo(409);
        assertThat(json(whileIssued).get("detail").asString()).isEqualTo("Finish or check the previous save first.");
        assertThat(issueWithToken(token, "result", "serology").getResponse().getStatus())
                .as("another kind is independent")
                .isEqualTo(201);

        assertThat(postWithKey(SEROLOGY_ENTRY, SAMPLES, sampleBody("serology"), first)
                        .getResponse()
                        .getStatus())
                .isEqualTo(201);
        assertThat(issueWithToken(token, "sample", "serology").getResponse().getStatus())
                .as("completed but not acknowledged")
                .isEqualTo(409);

        assertThat(operationAction(token, first, "ack").getResponse().getStatus())
                .isEqualTo(200);
        assertThat(issueWithToken(token, "sample", "serology").getResponse().getStatus())
                .isEqualTo(201);
    }

    @Test
    void anotherDepartmentIsIndependent() throws Exception {
        String username =
                testUser("twodept.issuer", Map.of(SEROLOGY, List.of("DATA_ENTRY"), HAEM_CHEM, List.of("DATA_ENTRY")));
        String token = login(username, SEED_PASSWORD);

        issueKeyWithToken(token, "sample", "serology");
        assertThat(issueWithToken(token, "sample", "haem-chem").getResponse().getStatus())
                .isEqualTo(201);
        assertThat(issueWithToken(token, "sample", "serology").getResponse().getStatus())
                .isEqualTo(409);
    }

    @Test
    void twoTabsCannotBothStartASave() throws Exception {
        String token = tokenFor(SEROLOGY_ENTRY);
        // Tab A gets a key and saves; the response is lost (the test simply ignores it).
        String tabA = issueKeyWithToken(token, "sample", "serology");
        postWithKey(SEROLOGY_ENTRY, SAMPLES, sampleBody("serology"), tabA);
        RowCounts before = counts();

        // Tab B asks for a key for its own save: refused, so it goes to recovery.
        MvcResult tabB = issueWithToken(token, "sample", "serology");
        // B can never create under a key of its own making.
        MvcResult madeUp = postWithKey(
                SEROLOGY_ENTRY,
                SAMPLES,
                sampleBody("serology"),
                UUID.randomUUID().toString());

        assertThat(tabB.getResponse().getStatus()).isEqualTo(409);
        assertThat(madeUp.getResponse().getStatus()).isEqualTo(400);
        assertThat(json(madeUp).at("/errors/0/field").asString()).isEqualTo(IDEMPOTENCY_KEY);
        assertThat(counts()).isEqualTo(before);
        // Recovery finds A's save completed.
        JsonNode listed = single(list(token, "serology"));
        assertThat(listed.get("key").asString()).isEqualTo(tabA);
        assertThat(listed.get("status").asString()).isEqualTo("COMPLETED");
    }

    @Test
    void issuingNeedsTheCreatePermissionInTheDepartment() throws Exception {
        long before = operationRows();

        MvcResult foreign = issueWithToken(tokenFor(SEROLOGY_ENTRY), "sample", "haem-chem");
        MvcResult unknown = issueWithToken(tokenFor(SEROLOGY_ENTRY), "sample", "microbiology");
        MvcResult director = issueWithToken(tokenFor(DIRECTOR), "result", "serology");
        MvcResult admin = issueWithToken(tokenFor(ADMIN), "sample", "serology");

        for (MvcResult refused : List.of(foreign, unknown, director, admin)) {
            assertThat(refused.getResponse().getStatus()).isEqualTo(403);
            assertThat(refused.getResponse().getContentType()).startsWith("application/problem+json");
        }
        assertThat(withoutInstance(foreign)).isEqualTo(withoutInstance(unknown));
        assertThat(operationRows()).isEqualTo(before);
    }

    @Test
    void anInvalidIssueRequestIsAFieldError() throws Exception {
        String token = tokenFor(SEROLOGY_ENTRY);

        MvcResult badKind = issueWithToken(token, "qc", "serology");
        MvcResult noDepartment = mockMvc.perform(
                        org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(OPERATIONS)
                                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                                .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                                .content("{\"kind\":\"sample\"}"))
                .andReturn();

        assertThat(badKind.getResponse().getStatus()).isEqualTo(400);
        assertThat(json(badKind).at("/errors/0/field").asString()).isEqualTo("kind");
        assertThat(noDepartment.getResponse().getStatus()).isEqualTo(400);
        assertThat(json(noDepartment).at("/errors/0/field").asString()).isEqualTo("department");
    }

    // ---- reading, recovering and acknowledging ----

    /**
     * A committed save whose response was lost: the list shows it COMPLETED with the stored status and a link; the
     * sample is fetched by id before acknowledging (its generated accession number comes back), then acknowledged.
     */
    @Test
    void aLostCommittedResponseIsRecoveredWithItsSample() throws Exception {
        String token = tokenFor(SEROLOGY_ENTRY);
        String key = issueKeyWithToken(token, "sample", "serology");
        JsonNode saved = json(postWithKey(SEROLOGY_ENTRY, SAMPLES, sampleBody("serology"), key));

        JsonNode listed = single(list(token, "serology"));
        JsonNode got = json(getWithToken(token, OPERATIONS + "/" + key));

        assertThat(got).isEqualTo(listed);
        assertThat(listed.get("status").asString()).isEqualTo("COMPLETED");
        assertThat(listed.get("statusCode").asInt()).isEqualTo(201);
        assertThat(listed.get("resolvedAt").isNull()).isFalse();
        assertThat(listed.get("acknowledgedAt").isNull()).isTrue();
        assertThat(listed.at("/resource/kind").asString()).isEqualTo("sample");
        assertThat(listed.at("/resource/id").asString())
                .isEqualTo(saved.get("id").asString());
        assertThat(listed.at("/resource/href").asString())
                .isEqualTo(SAMPLES + "/" + saved.get("id").asString());
        assertThat(listed.toString())
                .as("metadata only")
                .doesNotContain(saved.get("accessionNo").asString())
                .doesNotContain(saved.get("patientCode").asString());

        JsonNode recovered =
                json(getWithToken(token, listed.at("/resource/href").asString()));
        assertThat(recovered.get("accessionNo").asString())
                .isEqualTo(saved.get("accessionNo").asString());

        JsonNode acknowledged = json(operationAction(token, key, "ack"));
        assertThat(acknowledged.get("acknowledgedAt").isNull()).isFalse();
        assertThat(json(operationAction(token, key, "ack")))
                .as("acknowledging again changes nothing")
                .isEqualTo(acknowledged);
        assertThat(list(token, "serology")).isEmpty();
    }

    @Test
    void aCompletedResultLinksToTheResult() throws Exception {
        String accession = newAccession(SEROLOGY_ENTRY, "serology");
        String token = tokenFor(SEROLOGY_ENTRY);
        String key = issueKeyWithToken(token, "result", "serology");
        JsonNode saved =
                json(postWithKey(SEROLOGY_ENTRY, RESULTS, resultBody("serology", accession, "hiv_rapid", 1, HIV), key));

        JsonNode operation = json(getWithToken(token, OPERATIONS + "/" + key));

        assertThat(operation.get("kind").asString()).isEqualTo("result");
        assertThat(operation.at("/resource/href").asString())
                .isEqualTo(RESULTS + "/" + saved.get("id").asString());
        assertThat(json(getWithToken(token, operation.at("/resource/href").asString())))
                .isEqualTo(saved);
    }

    @Test
    void anIssuedOperationCannotBeAcknowledged() throws Exception {
        String token = tokenFor(SEROLOGY_ENTRY);
        String key = issueKeyWithToken(token, "sample", "serology");

        MvcResult ack = operationAction(token, key, "ack");

        assertThat(ack.getResponse().getStatus()).isEqualTo(409);
        assertThat(status(key)).isEqualTo("ISSUED");
        assertThat(acknowledged(key)).isFalse();
    }

    @Test
    void operationsOlderThanSevenDaysAreStillListed() throws Exception {
        String token = tokenFor(SEROLOGY_ENTRY);
        String old = issueKeyWithToken(token, "sample", "serology");
        jdbc.sql("UPDATE operation SET issued_at = issued_at - interval '30 days' WHERE id = :id")
                .param("id", UUID.fromString(old))
                .update();
        String recent = issueKeyWithToken(token, "result", "serology");

        List<JsonNode> listed = list(token, "serology");

        assertThat(listed).extracting(node -> node.get("key").asString()).containsExactly(old, recent);
    }

    @Test
    void theListNeedsAVisibleDepartmentAndOnlyUnacknowledged() throws Exception {
        String token = tokenFor(SEROLOGY_ENTRY);

        MvcResult foreign = getWithToken(token, OPERATIONS + "?department=haem-chem");
        MvcResult unknown = getWithToken(token, OPERATIONS + "?department=microbiology");
        MvcResult missing = getWithToken(token, OPERATIONS);
        MvcResult acknowledgedToo = getWithToken(token, OPERATIONS + "?department=serology&unacknowledged=false");

        assertThat(foreign.getResponse().getStatus()).isEqualTo(404);
        assertThat(withoutInstance(foreign)).isEqualTo(withoutInstance(unknown));
        assertThat(missing.getResponse().getStatus()).isEqualTo(400);
        assertThat(json(missing).at("/errors/0/field").asString()).isEqualTo("department");
        assertThat(acknowledgedToo.getResponse().getStatus()).isEqualTo(400);
        assertThat(json(acknowledgedToo).at("/errors/0/field").asString()).isEqualTo("unacknowledged");
        assertThat(getWithToken(token, OPERATIONS + "?department=serology&unacknowledged=true")
                        .getResponse()
                        .getStatus())
                .isEqualTo(200);
    }

    @Test
    void usersWithoutAnyCreatePermissionAreRefusedByTheGate() throws Exception {
        for (String user : List.of(DIRECTOR, ADMIN)) {
            String token = tokenFor(user);
            assertThat(getWithToken(token, OPERATIONS + "?department=serology")
                            .getResponse()
                            .getStatus())
                    .as(user)
                    .isEqualTo(403);
            assertThat(getWithToken(token, OPERATIONS + "/" + UUID.randomUUID())
                            .getResponse()
                            .getStatus())
                    .as(user)
                    .isEqualTo(403);
        }
    }

    @Test
    void anUnknownOrMalformedKeyIsTheFixed404() throws Exception {
        String token = tokenFor(SEROLOGY_ENTRY);

        MvcResult unknown = getWithToken(token, OPERATIONS + "/" + UUID.randomUUID());
        MvcResult malformed = getWithToken(token, OPERATIONS + "/not-a-key");
        MvcResult abandonUnknown = operationAction(token, UUID.randomUUID().toString(), "abandon");
        MvcResult ackMalformed = operationAction(token, "not-a-key", "ack");

        for (MvcResult result : List.of(unknown, malformed, abandonUnknown, ackMalformed)) {
            assertThat(result.getResponse().getStatus()).isEqualTo(404);
            assertThat(withoutInstance(result)).isEqualTo(withoutInstance(unknown));
        }
    }

    // ---- abandon ----

    /** Lost request: nothing reached the server, recovery abandons, and the delayed original request gets 409. */
    @Test
    void anAbandonedOperationRefusesALaterCreateAndWritesNothing() throws Exception {
        String token = tokenFor(SEROLOGY_ENTRY);
        String key = issueKeyWithToken(token, "sample", "serology");

        JsonNode abandoned = json(operationAction(token, key, "abandon"));
        assertThat(abandoned.get("status").asString()).isEqualTo("ABANDONED");
        assertThat(abandoned.get("resolvedAt").isNull()).isFalse();
        assertThat(json(operationAction(token, key, "abandon")))
                .as("abandoning again changes nothing")
                .isEqualTo(abandoned);
        RowCounts before = counts();

        MvcResult delayed = postWithKey(SEROLOGY_ENTRY, SAMPLES, sampleBody("serology"), key);

        assertThat(delayed.getResponse().getStatus()).isEqualTo(409);
        assertThat(json(delayed).get("title").asString()).isEqualTo("Save cancelled");
        assertThat(json(delayed).get("detail").asString())
                .isEqualTo(
                        "This save was cancelled from another window, so nothing was saved. Check it was not entered again there, then save it.");
        assertThat(counts()).isEqualTo(before);
        assertThat(status(key)).isEqualTo("ABANDONED");
        assertThat(operationAction(token, key, "ack").getResponse().getStatus()).isEqualTo(200);
        assertThat(issueWithToken(token, "sample", "serology").getResponse().getStatus())
                .isEqualTo(201);
    }

    @Test
    void abandoningACompletedOperationLeavesItCompleted() throws Exception {
        String token = tokenFor(SEROLOGY_ENTRY);
        String key = issueKeyWithToken(token, "sample", "serology");
        postWithKey(SEROLOGY_ENTRY, SAMPLES, sampleBody("serology"), key);

        JsonNode afterAbandon = json(operationAction(token, key, "abandon"));

        assertThat(afterAbandon.get("status").asString()).isEqualTo("COMPLETED");
        assertThat(afterAbandon.get("statusCode").asInt()).isEqualTo(201);
    }

    /** A delayed create: still in progress when recovery abandons; the abandon waits for it and answers COMPLETED. */
    @Test
    void anAbandonSentWhileACreateHoldsTheRowWaitsAndAnswersCompleted() throws Exception {
        String token = tokenFor(SEROLOGY_ENTRY);
        String key = issueKeyWithToken(token, "sample", "serology");
        CountDownLatch createInside = new CountDownLatch(1);
        CountDownLatch releaseCreate = new CountDownLatch(1);
        hook.armOnce(event -> {
            createInside.countDown();
            await(releaseCreate);
        });
        ExecutorService threads = Executors.newFixedThreadPool(2);
        try {
            Future<MvcResult> create =
                    threads.submit(() -> postWithTokenAndKey(token, SAMPLES, sampleBody("serology"), key));
            assertThat(createInside.await(30, TimeUnit.SECONDS)).isTrue();
            Future<MvcResult> abandon = threads.submit(() -> operationAction(token, key, "abandon"));
            awaitBlockedOn(OPERATION_ROW_LOCK);
            assertThat(abandon.isDone()).as("the abandon waits for the create").isFalse();
            releaseCreate.countDown();

            MvcResult created = create.get(60, TimeUnit.SECONDS);
            MvcResult abandoned = abandon.get(60, TimeUnit.SECONDS);

            assertThat(created.getResponse().getStatus()).isEqualTo(201);
            assertThat(abandoned.getResponse().getStatus()).isEqualTo(200);
            assertThat(json(abandoned).get("status").asString()).isEqualTo("COMPLETED");
            assertThat(json(abandoned).at("/resource/id").asString())
                    .isEqualTo(json(created).get("id").asString());
        } finally {
            releaseCreate.countDown();
            threads.shutdownNow();
        }
    }

    // ---- lock order: operation row, then the idempotency claim, then the per-day accession lock ----

    /** While another transaction holds the operation row, the create holds neither the claim nor the day lock. */
    @Test
    void aCreateTakesTheOperationRowBeforeTheClaimAndTheDayLock() throws Exception {
        String token = tokenFor(SEROLOGY_ENTRY);
        String key = issueKeyWithToken(token, "sample", "serology");
        Map<String, Object> body = sampleBody("serology");
        String accession = randomAccession();
        body.put("accessionNo", accession);
        LocalDate day = AccessionNumbers.dayOf(accession).orElseThrow();
        ensureCounterRow(day);
        RowCounts before = counts();

        ExecutorService threads = Executors.newSingleThreadExecutor();
        try (Connection holder = dataSource.getConnection()) {
            holder.setAutoCommit(false);
            try (PreparedStatement lock = holder.prepareStatement("SELECT 1 FROM operation WHERE id = ? FOR UPDATE")) {
                lock.setObject(1, UUID.fromString(key));
                lock.executeQuery();
            }
            Future<MvcResult> create = threads.submit(() -> postWithTokenAndKey(token, SAMPLES, body, key));
            awaitBlockedOn(OPERATION_ROW_LOCK);

            assertThat(dayLockIsFree(day)).as("the day lock is not taken yet").isTrue();
            assertThat(claimIsFree(SEROLOGY_ENTRY, key))
                    .as("the key is not claimed yet")
                    .isTrue();
            holder.commit();

            assertThat(create.get(60, TimeUnit.SECONDS).getResponse().getStatus())
                    .isEqualTo(201);
        } finally {
            threads.shutdownNow();
        }
        assertThat(counts().samples()).isEqualTo(before.samples() + 1);
    }

    /** While the create waits for the day lock, it already holds the operation row and the claim. */
    @Test
    void aCreateHoldsTheOperationRowAndTheClaimWhileWaitingForTheDayLock() throws Exception {
        String token = tokenFor(SEROLOGY_ENTRY);
        String key = issueKeyWithToken(token, "sample", "serology");
        Map<String, Object> body = sampleBody("serology");
        String accession = randomAccession();
        body.put("accessionNo", accession);
        LocalDate day = AccessionNumbers.dayOf(accession).orElseThrow();
        ensureCounterRow(day);

        ExecutorService threads = Executors.newSingleThreadExecutor();
        try (Connection holder = dataSource.getConnection()) {
            holder.setAutoCommit(false);
            try (PreparedStatement lock =
                    holder.prepareStatement("SELECT 1 FROM accession_counter WHERE day = ? FOR UPDATE")) {
                lock.setObject(1, day);
                lock.executeQuery();
            }
            Future<MvcResult> create = threads.submit(() -> postWithTokenAndKey(token, SAMPLES, body, key));
            awaitBlockedOn("%INSERT INTO accession_counter%");

            assertThat(operationRowIsFree(key)).as("the operation row is held").isFalse();
            assertThat(claimIsFree(SEROLOGY_ENTRY, key))
                    .as("the key is claimed")
                    .isFalse();
            holder.commit();

            assertThat(create.get(60, TimeUnit.SECONDS).getResponse().getStatus())
                    .isEqualTo(201);
        } finally {
            threads.shutdownNow();
        }
        assertThat(status(key)).isEqualTo("COMPLETED");
    }

    // ---- isolation ----

    @Test
    void anotherUsersKeyIsUnknownOnEveryEndpoint() throws Exception {
        String ownerToken = tokenFor(SEROLOGY_ENTRY);
        String key = issueKeyWithToken(ownerToken, "sample", "serology");
        String other = tokenFor(SEROLOGY_HEAD);
        RowCounts before = counts();

        MvcResult get = getWithToken(other, OPERATIONS + "/" + key);
        // M1.5a: the heartbeat.
        MvcResult heartbeat = operationAction(other, key, "heartbeat");
        // M1.5b: the conditional abandon.
        MvcResult conditionalAbandon = operationAction(other, key, "abandon?ifInactive=true");
        MvcResult abandon = operationAction(other, key, "abandon");
        MvcResult ack = operationAction(other, key, "ack");
        MvcResult create = postWithTokenAndKey(other, SAMPLES, sampleBody("serology"), key);
        MvcResult unknown = getWithToken(other, OPERATIONS + "/" + UUID.randomUUID());

        for (MvcResult result : List.of(get, heartbeat, conditionalAbandon, abandon, ack, create)) {
            assertThat(result.getResponse().getStatus()).isEqualTo(404);
        }
        assertThat(withoutInstance(get)).isEqualTo(withoutInstance(unknown));
        assertThat(withoutInstance(heartbeat)).isEqualTo(withoutInstance(unknown));
        assertThat(withoutInstance(conditionalAbandon)).isEqualTo(withoutInstance(unknown));
        assertThat(list(other, "serology"))
                .extracting(node -> node.get("key").asString())
                .doesNotContain(key);
        assertThat(counts()).isEqualTo(before);
        assertThat(status(key)).as("nothing changed").isEqualTo("ISSUED");
        assertThat(postWithKey(SEROLOGY_ENTRY, SAMPLES, sampleBody("serology"), key)
                        .getResponse()
                        .getStatus())
                .as("the owner's key still works")
                .isEqualTo(201);
    }

    /** A → B → A on the same machine: each user's list holds only their own operations. */
    @Test
    void eachUsersListHoldsOnlyTheirOwnOperations() throws Exception {
        String a = tokenFor(SEROLOGY_ENTRY);
        String aKey = issueKeyWithToken(a, "sample", "serology");
        postWithKey(SEROLOGY_ENTRY, SAMPLES, sampleBody("serology"), aKey);

        String b = tokenFor(SEROLOGY_HEAD);
        List<JsonNode> bBefore = list(b, "serology");
        String bKey = issueKeyWithToken(b, "sample", "serology");
        List<JsonNode> bAfter = list(b, "serology");

        List<JsonNode> aAgain = list(tokenFor(SEROLOGY_ENTRY), "serology");

        assertThat(bBefore).isEmpty();
        assertThat(bAfter).extracting(node -> node.get("key").asString()).containsExactly(bKey);
        assertThat(aAgain).extracting(node -> node.get("key").asString()).containsExactly(aKey);
        assertThat(single(aAgain).get("status").asString()).isEqualTo("COMPLETED");
    }

    /**
     * Commit → lost response → the create permission is revoked in a department that stays visible: get, list,
     * abandon, acknowledge and a replay reveal nothing and change nothing. Once access is restored, recovery
     * completes.
     */
    @Test
    void aRevokedCreatePermissionInAVisibleDepartmentHidesTheOperationUntilRestored() throws Exception {
        String username = testUser(
                "revoked.entry",
                Map.of(SEROLOGY, List.of("DATA_ENTRY", QC_READER_ROLE), HAEM_CHEM, List.of("DATA_ENTRY")));
        String token = login(username, SEED_PASSWORD);
        Map<String, Object> body = sampleBody("serology");
        String completed = issueKeyWithToken(token, "sample", "serology");
        MvcResult saved = postWithTokenAndKey(token, SAMPLES, body, completed);
        assertThat(saved.getResponse().getStatus()).isEqualTo(201);
        String open = issueKeyWithToken(token, "result", "serology");
        RowCounts before = counts();

        revoke(username, SEROLOGY, "DATA_ENTRY");

        assertThat(json(getWithToken(token, "/api/v1/me")).get("departments"))
                .as("Serology is still visible")
                .anySatisfy(department ->
                        assertThat(department.get("code").asString()).isEqualTo("serology"));
        assertThat(list(token, "serology")).as("left out of the list").isEmpty();
        for (String key : List.of(completed, open)) {
            for (MvcResult result : List.of(
                    getWithToken(token, OPERATIONS + "/" + key),
                    // M1.5a: the heartbeat.
                    operationAction(token, key, "heartbeat"),
                    // M1.5b: the conditional abandon.
                    operationAction(token, key, "abandon?ifInactive=true"),
                    operationAction(token, key, "abandon"),
                    operationAction(token, key, "ack"))) {
                assertThat(result.getResponse().getStatus()).as(key).isEqualTo(404);
                assertThat(result.getResponse().getContentAsString())
                        .doesNotContain("COMPLETED")
                        .doesNotContain("serology");
            }
        }
        MvcResult replay = postWithTokenAndKey(token, SAMPLES, body, completed);
        assertThat(replay.getResponse().getStatus()).isEqualTo(404);
        assertThat(replay.getResponse().getContentAsString())
                .doesNotContain(json(saved).get("accessionNo").asString());
        assertThat(status(completed)).isEqualTo("COMPLETED");
        assertThat(acknowledged(completed)).isFalse();
        assertThat(status(open)).as("not abandoned").isEqualTo("ISSUED");
        assertThat(counts()).isEqualTo(before);

        grant(username, SEROLOGY, "DATA_ENTRY");

        List<JsonNode> recovered = list(token, "serology");
        assertThat(recovered).extracting(node -> node.get("key").asString()).containsExactly(completed, open);
        assertThat(json(operationAction(token, completed, "ack")).get("status").asString())
                .isEqualTo("COMPLETED");
        assertThat(json(operationAction(token, open, "abandon")).get("status").asString())
                .isEqualTo("ABANDONED");
        assertThat(operationAction(token, open, "ack").getResponse().getStatus())
                .isEqualTo(200);
        assertThat(list(token, "serology")).isEmpty();
    }

    @Test
    void theOperationTableKeepsItsInvariants() {
        UUID user = userId(SEROLOGY_ENTRY);
        assertThatThrownBy(() -> jdbc.sql("""
                        INSERT INTO operation (id, user_id, department_id, kind, status, issued_at, acknowledged_at)
                        VALUES (:id, :user, :department, 'SAMPLE', 'ISSUED', now(), now())
                        """)
                        .param("id", UUID.randomUUID())
                        .param("user", user)
                        .param("department", SEROLOGY)
                        .update())
                .as("an issued operation cannot be acknowledged")
                .hasMessageContaining("operation_outcome_check");
        assertThatThrownBy(() -> jdbc.sql("""
                        INSERT INTO operation (id, user_id, department_id, kind, status, issued_at, resolved_at)
                        VALUES (:id, :user, :department, 'SAMPLE', 'COMPLETED', now(), now())
                        """)
                        .param("id", UUID.randomUUID())
                        .param("user", user)
                        .param("department", SEROLOGY)
                        .update())
                .as("a completed operation links its stored response and record")
                .hasMessageContaining("operation_outcome_check");
        assertThatThrownBy(() -> jdbc.sql("""
                        INSERT INTO operation (id, user_id, department_id, kind, status, issued_at)
                        VALUES (:id, :user, :department, 'QC', 'ISSUED', now())
                        """)
                        .param("id", UUID.randomUUID())
                        .param("user", user)
                        .param("department", SEROLOGY)
                        .update())
                .hasMessageContaining("operation_kind_check");
    }

    /** The stored response linked from a completed operation is that operation's own: same user, key, department. */
    @Test
    void aCompletedOperationCannotPointAtAnotherKeysResponse() throws Exception {
        String key = issueKey(SEROLOGY_ENTRY, "sample", "serology");
        // A record of the same user and department, but of another key.
        UUID otherRecord = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO idempotency_record (id, department_id, user_id, idem_key, request_fingerprint, state,
                                                        created_at)
                        VALUES (:id, :department, :user, :key, repeat('0', 64), 'IN_PROGRESS', now())
                        """)
                .param("id", otherRecord)
                .param("department", SEROLOGY)
                .param("user", userId(SEROLOGY_ENTRY))
                .param("key", UUID.randomUUID())
                .update();

        assertThatThrownBy(() -> jdbc.sql("""
                        UPDATE operation SET status = 'COMPLETED', resolved_at = issued_at,
                               idempotency_record_id = :record, resource_id = :record
                         WHERE id = :id
                        """)
                        .param("record", otherRecord)
                        .param("id", UUID.fromString(key))
                        .update())
                .hasMessageContaining("operation_idempotency_record_fk");
        jdbc.sql("DELETE FROM idempotency_record WHERE id = :id")
                .param("id", otherRecord)
                .update();
    }

    // ---- the recently abandoned list (main-application plan M1.6a, D166) ----

    /**
     * {@code recentlyAbandoned=true&kind=…}: the caller's ABANDONED operations of that kind in that department whose
     * {@code resolved_at} is within 30 minutes of the server's clock, acknowledged or not, oldest first, as the
     * operation view.
     */
    @Test
    void anAbandonedSaveIsListedBeforeAndAfterItsAcknowledgement() throws Exception {
        String token = newEntryToken("recent.listed");
        String key = issueKeyWithToken(token, "sample", "serology");
        assertThat(json(operationAction(token, key, "abandon")).get("status").asString())
                .isEqualTo("ABANDONED");

        List<JsonNode> before = recentlyAbandoned(token, "serology", "sample");
        assertThat(operationAction(token, key, "ack").getResponse().getStatus()).isEqualTo(200);
        List<JsonNode> after = recentlyAbandoned(token, "serology", "sample");

        assertThat(before).extracting(node -> node.get("key").asString()).containsExactly(key);
        assertThat(after).extracting(node -> node.get("key").asString()).containsExactly(key);
        JsonNode listed = after.get(0);
        assertThat(listed.propertyNames())
                .containsExactlyInAnyOrder(
                        "key",
                        "kind",
                        "department",
                        "status",
                        "active",
                        "issuedAt",
                        "resolvedAt",
                        "acknowledgedAt",
                        "statusCode",
                        "resource");
        assertThat(listed.get("kind").asString()).isEqualTo("sample");
        assertThat(listed.get("department").asString()).isEqualTo("serology");
        assertThat(listed.get("status").asString()).isEqualTo("ABANDONED");
        assertThat(listed.get("active").booleanValue()).isFalse();
        assertThat(listed.get("resource").isNull()).isTrue();
        assertThat(before.get(0).get("acknowledgedAt").isNull()).isTrue();
        assertThat(listed.get("acknowledgedAt").isNull()).isFalse();
    }

    /**
     * The window is measured from the abandon on the server's clock: moving an operation's times back by 29 minutes
     * keeps it in the list, by 31 minutes takes it out (the same as the clock moving forward).
     */
    @Test
    void aSaveAbandonedLongerAgoThanTheWindowIsNotListed() throws Exception {
        String token = newEntryToken("recent.window");
        String outside = abandonedAndAcknowledged(token, "sample", "serology");
        String inside = abandonedAndAcknowledged(token, "sample", "serology");
        age(outside, "31 minutes");
        age(inside, "29 minutes");

        List<JsonNode> listed = recentlyAbandoned(token, "serology", "sample");

        assertThat(listed).extracting(node -> node.get("key").asString()).containsExactly(inside);
    }

    /**
     * Privacy review of M1.6a, note 1: the window runs from the abandon ({@code resolved_at}), not from the start. A save
     * started 40 minutes ago and abandoned 5 minutes ago is listed (first: it is the oldest by start). The reverse, a
     * save started 5 minutes ago and abandoned 40 minutes ago, cannot exist: {@code
     * operation_resolved_after_issued_check} refuses it.
     */
    @Test
    void theWindowRunsFromTheAbandonNotFromTheStart() throws Exception {
        String token = newEntryToken("recent.from");
        String startedLongAgo = abandonedAndAcknowledged(token, "sample", "serology");
        String recent = abandonedAndAcknowledged(token, "sample", "serology");
        setTimes(startedLongAgo, "40 minutes", "5 minutes");

        List<JsonNode> listed = recentlyAbandoned(token, "serology", "sample");

        assertThat(listed).extracting(node -> node.get("key").asString()).containsExactly(startedLongAgo, recent);
        assertThatThrownBy(() -> setTimes(recent, "5 minutes", "40 minutes"))
                .as("abandoned before it was started")
                .hasMessageContaining("operation_resolved_after_issued_check");
    }

    @Test
    void anotherUsersDepartmentsAndKindsAreNotListed() throws Exception {
        String token = newEntryToken("recent.mine");
        String mine = abandonedAndAcknowledged(token, "sample", "serology");
        String otherDepartment = abandonedAndAcknowledged(token, "sample", "haem-chem");
        String otherKind = abandonedAndAcknowledged(token, "result", "serology");
        String otherToken = newEntryToken("recent.theirs");
        String otherUser = abandonedAndAcknowledged(otherToken, "sample", "serology");

        assertThat(recentlyAbandoned(token, "serology", "sample"))
                .extracting(node -> node.get("key").asString())
                .containsExactly(mine);
        assertThat(recentlyAbandoned(token, "haem-chem", "sample"))
                .extracting(node -> node.get("key").asString())
                .containsExactly(otherDepartment);
        assertThat(recentlyAbandoned(token, "serology", "result"))
                .extracting(node -> node.get("key").asString())
                .containsExactly(otherKind);
        assertThat(recentlyAbandoned(otherToken, "serology", "sample"))
                .extracting(node -> node.get("key").asString())
                .containsExactly(otherUser);
    }

    /**
     * Data entry may not record corrective actions: that kind in Serology answers exactly as the list answers a
     * department the caller cannot use (the same 404 body).
     */
    @Test
    void aKindTheCallerMayNotCreateIsRefusedAsTheListRefusesADepartment() throws Exception {
        String username = testUser("recent.refused", Map.of(SEROLOGY, List.of("DATA_ENTRY")));
        String token = tokenFor(username);
        // A corrective action abandoned while the user could still record them, so there is something to hide.
        grant(username, SEROLOGY, "LAB_HEAD");
        String hidden = abandonedAndAcknowledged(token, "qc_corrective_action", "serology");
        revoke(username, SEROLOGY, "LAB_HEAD");

        MvcResult refused = getWithToken(
                token, OPERATIONS + "?department=serology&recentlyAbandoned=true&kind=qc_corrective_action");
        MvcResult foreign = getWithToken(token, OPERATIONS + "?department=haem-chem");
        MvcResult foreignRecent =
                getWithToken(token, OPERATIONS + "?department=haem-chem&recentlyAbandoned=true&kind=sample");

        assertThat(foreign.getResponse().getStatus()).isEqualTo(404);
        assertThat(foreign.getResponse().getContentType()).startsWith("application/problem+json");
        assertThat(json(foreign).get("instance").asString())
                .as("a fixed, path-free instance")
                .isEqualTo("/");
        for (MvcResult result : List.of(refused, foreignRecent)) {
            // The whole answer, byte for byte: status, Content-Type and body.
            assertThat(result.getResponse().getStatus()).isEqualTo(404);
            assertThat(result.getResponse().getContentType())
                    .isEqualTo(foreign.getResponse().getContentType());
            assertThat(result.getResponse().getContentAsString())
                    .isEqualTo(foreign.getResponse().getContentAsString())
                    .doesNotContain(hidden);
        }
    }

    @Test
    void issuedAndCompletedOperationsAreNeverListed() throws Exception {
        String token = newEntryToken("recent.status");
        String completed = issueKeyWithToken(token, "sample", "serology");
        assertThat(postWithTokenAndKey(token, SAMPLES, sampleBody("serology"), completed)
                        .getResponse()
                        .getStatus())
                .isEqualTo(201);
        String completedUnacknowledged = issueKeyWithToken(token, "result", "serology");
        String accession = newAccession(SEROLOGY_ENTRY, "serology");
        assertThat(postWithTokenAndKey(
                                token,
                                RESULTS,
                                resultBody("serology", accession, "hiv_rapid", 1, HIV),
                                completedUnacknowledged)
                        .getResponse()
                        .getStatus())
                .isEqualTo(201);
        assertThat(operationAction(token, completed, "ack").getResponse().getStatus())
                .isEqualTo(200);
        String issued = issueKeyWithToken(token, "sample", "serology");

        assertThat(recentlyAbandoned(token, "serology", "sample")).isEmpty();
        assertThat(recentlyAbandoned(token, "serology", "result")).isEmpty();
        assertThat(status(issued)).isEqualTo("ISSUED");
        assertThat(status(completedUnacknowledged)).isEqualTo("COMPLETED");
    }

    /** The list is per kind: twenty abandoned operations of another kind, all older, do not push this kind out. */
    @Test
    void twentyAbandonedOfAnotherKindDoNotHideOneOfThisKind() throws Exception {
        String username = testUser("recent.kinds", Map.of(SEROLOGY, List.of("DATA_ENTRY")));
        String token = tokenFor(username);
        insertAbandoned(userId(username), SEROLOGY, "RESULT", 20);
        String sample = abandonedAndAcknowledged(token, "sample", "serology");

        assertThat(recentlyAbandoned(token, "serology", "sample"))
                .extracting(node -> node.get("key").asString())
                .containsExactly(sample);
        assertThat(recentlyAbandoned(token, "serology", "result")).hasSize(20);
    }

    @Test
    void twentyOneOfThisKindGiveTheOldestTwenty() throws Exception {
        String username = testUser("recent.cap", Map.of(SEROLOGY, List.of("DATA_ENTRY")));
        String token = tokenFor(username);
        List<String> inserted = insertAbandoned(userId(username), SEROLOGY, "SAMPLE", 21);

        List<JsonNode> listed = recentlyAbandoned(token, "serology", "sample");

        assertThat(listed)
                .extracting(node -> node.get("key").asString())
                .containsExactlyElementsOf(inserted.subList(0, 20));
    }

    /**
     * Today's list is kept: without either mode a request lists the unresolved operations (ISSUED, or resolved and
     * not acknowledged), exactly as with {@code unacknowledged=true}, and never an acknowledged abandoned one.
     */
    @Test
    void withoutAModeTheListStillListsTheUnresolvedOperations() throws Exception {
        String token = newEntryToken("recent.modes");
        String acknowledged = abandonedAndAcknowledged(token, "qc_run", "serology");
        String abandoned = issueKeyWithToken(token, "result", "serology");
        assertThat(operationAction(token, abandoned, "abandon").getResponse().getStatus())
                .isEqualTo(200);
        String issued = issueKeyWithToken(token, "sample", "serology");

        MvcResult neither = getWithToken(token, OPERATIONS + "?department=serology");
        MvcResult unacknowledged = getWithToken(token, OPERATIONS + "?department=serology&unacknowledged=true");

        assertThat(neither.getResponse().getStatus()).isEqualTo(200);
        List<String> listed = new ArrayList<>();
        json(neither).forEach(node -> listed.add(node.get("key").asString()));
        assertThat(listed).containsExactly(abandoned, issued);
        assertThat(unacknowledged.getResponse().getStatus()).isEqualTo(200);
        assertThat(json(neither).equals(json(unacknowledged)))
                .as("the same list as with unacknowledged=true")
                .isTrue();
        assertThat(recentlyAbandoned(token, "serology", "qc_run"))
                .extracting(node -> node.get("key").asString())
                .containsExactly(acknowledged);
        assertThat(recentlyAbandoned(token, "serology", "result"))
                .extracting(node -> node.get("key").asString())
                .containsExactly(abandoned);
    }

    @Test
    void invalidModesAndValuesAre400FieldErrors() throws Exception {
        String token = newEntryToken("recent.invalid");
        String key = abandonedAndAcknowledged(token, "sample", "serology");
        Map<String, String> fieldOf = Map.ofEntries(
                Map.entry("&unacknowledged=true&recentlyAbandoned=true&kind=sample", "recentlyAbandoned"),
                Map.entry("&recentlyAbandoned=true", "kind"),
                Map.entry("&recentlyAbandoned=false&kind=sample", "recentlyAbandoned"),
                Map.entry("&recentlyAbandoned=yes&kind=sample", "recentlyAbandoned"),
                Map.entry("&recentlyAbandoned=&kind=sample", "recentlyAbandoned"),
                Map.entry("&recentlyAbandoned=true&kind=qc", "kind"),
                Map.entry("&recentlyAbandoned=true&kind=SAMPLE", "kind"),
                Map.entry("&recentlyAbandoned=true&kind=", "kind"),
                Map.entry("&kind=sample", "kind"),
                // Privacy review of M1.6a, note 5: a repeated parameter is one invalid value (Spring joins the values
                // with a comma), refused with the fixed message and never echoed.
                Map.entry("&kind=sample&kind=result", "kind"),
                Map.entry("&recentlyAbandoned=true&kind=sample&kind=result", "kind"),
                Map.entry("&recentlyAbandoned=true&recentlyAbandoned=true&kind=sample", "recentlyAbandoned"));

        for (Map.Entry<String, String> request : fieldOf.entrySet()) {
            MvcResult refused = getWithToken(token, OPERATIONS + "?department=serology" + request.getKey());

            assertThat(refused.getResponse().getStatus()).as(request.getKey()).isEqualTo(400);
            assertThat(refused.getResponse().getContentType()).startsWith("application/problem+json");
            assertThat(json(refused).get("errors")).as(request.getKey()).hasSize(1);
            assertThat(json(refused).at("/errors/0/field").asString())
                    .as(request.getKey())
                    .isEqualTo(request.getValue());
            assertThat(json(refused).at("/errors/0/message").asString())
                    .as(request.getKey())
                    .isIn(
                            "must be true",
                            "cannot be combined with unacknowledged",
                            "must be sample, result, qc_corrective_action or qc_run",
                            "is only used with recentlyAbandoned=true",
                            "is required with recentlyAbandoned=true");
            assertThat(refused.getResponse().getContentAsString())
                    .as(request.getKey())
                    .doesNotContain(key)
                    .doesNotContain("sample,result")
                    .doesNotContain("true,true")
                    .doesNotContain("SAMPLE")
                    .doesNotContain("yes")
                    .doesNotContain("\"qc\"");
        }
    }

    @Test
    void theRecentlyAbandonedListIsRefusedByTheGateForLoginsWithoutAnyCreatePermission() throws Exception {
        for (String user : List.of(DIRECTOR, ADMIN)) {
            MvcResult refused = getWithToken(
                    tokenFor(user), OPERATIONS + "?department=serology&recentlyAbandoned=true&kind=sample");
            assertThat(refused.getResponse().getStatus()).as(user).isEqualTo(403);
            assertThat(refused.getResponse().getContentType()).startsWith("application/problem+json");
        }
    }

    // ---- helpers ----

    /** A token of a fresh synthetic user with data entry in Serology and Haem/Chem. */
    private String newEntryToken(String prefix) throws Exception {
        return tokenFor(testUser(prefix, Map.of(SEROLOGY, List.of("DATA_ENTRY"), HAEM_CHEM, List.of("DATA_ENTRY"))));
    }

    /** {@code GET /api/v1/operations?department=…&recentlyAbandoned=true&kind=…}, asserting 200. */
    private List<JsonNode> recentlyAbandoned(String token, String department, String kind) throws Exception {
        MvcResult result =
                getWithToken(token, OPERATIONS + "?department=" + department + "&recentlyAbandoned=true&kind=" + kind);
        assertThat(result.getResponse().getStatus())
                .as(result.getResponse().getContentAsString())
                .isEqualTo(200);
        List<JsonNode> operations = new ArrayList<>();
        json(result).forEach(operations::add);
        return operations;
    }

    /** A key of {@code kind} issued, abandoned and acknowledged; its key. */
    private String abandonedAndAcknowledged(String token, String kind, String department) throws Exception {
        String key = issueKeyWithToken(token, kind, department);
        assertThat(json(operationAction(token, key, "abandon")).get("status").asString())
                .isEqualTo("ABANDONED");
        assertThat(operationAction(token, key, "ack").getResponse().getStatus()).isEqualTo(200);
        return key;
    }

    /** Moves an operation's times back by {@code interval} (an SQL interval), as if the clock had moved forward. */
    private void age(String key, String interval) {
        assertThat(jdbc.sql("""
                                UPDATE operation
                                   SET issued_at = issued_at - CAST(:interval AS interval),
                                       resolved_at = resolved_at - CAST(:interval AS interval),
                                       acknowledged_at = acknowledged_at - CAST(:interval AS interval)
                                 WHERE id = :id
                                """)
                        .param("interval", interval)
                        .param("id", UUID.fromString(key))
                        .update())
                .isEqualTo(1);
    }

    /**
     * Sets an operation's start to {@code issuedAgo} and its abandon (and acknowledgement) to {@code resolvedAgo} before
     * the database's clock (SQL intervals).
     */
    private void setTimes(String key, String issuedAgo, String resolvedAgo) {
        assertThat(jdbc.sql("""
                                UPDATE operation
                                   SET issued_at = clock_timestamp() - CAST(:issuedAgo AS interval),
                                       resolved_at = clock_timestamp() - CAST(:resolvedAgo AS interval),
                                       acknowledged_at = clock_timestamp() - CAST(:resolvedAgo AS interval)
                                 WHERE id = :id
                                """)
                        .param("issuedAgo", issuedAgo)
                        .param("resolvedAgo", resolvedAgo)
                        .param("id", UUID.fromString(key))
                        .update())
                .isEqualTo(1);
    }

    /**
     * {@code count} acknowledged ABANDONED operations of {@code kind} (the database value, e.g. {@code SAMPLE}),
     * written with SQL one second apart, the oldest 25 minutes ago (well inside the window); their keys, oldest first.
     */
    private List<String> insertAbandoned(UUID user, UUID department, String kind, int count) {
        List<String> keys = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            UUID id = UUID.randomUUID();
            jdbc.sql("""
                            INSERT INTO operation (id, user_id, department_id, kind, status, issued_at, resolved_at,
                                                   acknowledged_at)
                            SELECT :id, :user, :department, :kind, 'ABANDONED', t, t + interval '1 second',
                                   t + interval '2 seconds'
                              FROM (SELECT clock_timestamp() - interval '25 minutes'
                                           + make_interval(secs => CAST(:offset AS double precision)) AS t) AS times
                            """)
                    .param("id", id)
                    .param("user", user)
                    .param("department", department)
                    .param("kind", kind)
                    .param("offset", i)
                    .update();
            keys.add(id.toString());
        }
        return keys;
    }

    private List<JsonNode> list(String token, String department) throws Exception {
        MvcResult result = getWithToken(token, OPERATIONS + "?department=" + department + "&unacknowledged=true");
        assertThat(result.getResponse().getStatus())
                .as(result.getResponse().getContentAsString())
                .isEqualTo(200);
        List<JsonNode> operations = new ArrayList<>();
        json(result).forEach(operations::add);
        return operations;
    }

    private static JsonNode single(List<JsonNode> operations) {
        assertThat(operations).hasSize(1);
        return operations.get(0);
    }

    private String status(String key) {
        return jdbc.sql("SELECT status FROM operation WHERE id = :id")
                .param("id", UUID.fromString(key))
                .query(String.class)
                .single();
    }

    private boolean acknowledged(String key) {
        return jdbc.sql("SELECT acknowledged_at IS NOT NULL FROM operation WHERE id = :id")
                .param("id", UUID.fromString(key))
                .query(Boolean.class)
                .single();
    }

    private long operationRows() {
        return jdbc.sql("SELECT count(*) FROM operation").query(Long.class).single();
    }

    private void ensureCounterRow(LocalDate day) {
        jdbc.sql("INSERT INTO accession_counter (day, last_number) VALUES (:day, 0) ON CONFLICT (day) DO NOTHING")
                .param("day", day)
                .update();
    }

    /** True if another transaction can lock the day's counter row at once (nobody holds it). */
    private boolean dayLockIsFree(LocalDate day) throws SQLException {
        return lockable("SELECT 1 FROM accession_counter WHERE day = ? FOR UPDATE NOWAIT", day);
    }

    private boolean operationRowIsFree(String key) throws SQLException {
        return lockable("SELECT 1 FROM operation WHERE id = ? FOR UPDATE NOWAIT", UUID.fromString(key));
    }

    /**
     * True if another transaction can claim {@code key} for the user right away, i.e. no uncommitted claim of it
     * exists (a held claim makes this insert wait on the unique index, and the lock timeout ends the wait). Always
     * rolled back.
     */
    private boolean claimIsFree(String username, String key) throws SQLException {
        try (Connection probe = dataSource.getConnection()) {
            probe.setAutoCommit(false);
            try (Statement timeout = probe.createStatement()) {
                timeout.execute("SET LOCAL lock_timeout = '300ms'");
            }
            try (PreparedStatement insert = probe.prepareStatement("""
                    INSERT INTO idempotency_record (id, department_id, user_id, idem_key, request_fingerprint, state,
                                                    created_at)
                    VALUES (?, ?, ?, ?, repeat('0', 64), 'IN_PROGRESS', now())
                    ON CONFLICT (user_id, idem_key) DO NOTHING
                    """)) {
                insert.setObject(1, UUID.randomUUID());
                insert.setObject(2, SEROLOGY);
                insert.setObject(3, userId(username));
                insert.setObject(4, UUID.fromString(key));
                insert.executeUpdate();
                return true;
            } catch (SQLException lockNotAvailable) {
                if ("55P03".equals(lockNotAvailable.getSQLState())) {
                    return false;
                }
                throw lockNotAvailable;
            } finally {
                probe.rollback();
            }
        }
    }

    private boolean lockable(String sql, Object parameter) throws SQLException {
        try (Connection probe = dataSource.getConnection()) {
            probe.setAutoCommit(false);
            try (PreparedStatement statement = probe.prepareStatement(sql)) {
                statement.setObject(1, parameter);
                statement.executeQuery();
                return true;
            } catch (SQLException lockNotAvailable) {
                if ("55P03".equals(lockNotAvailable.getSQLState())) {
                    return false;
                }
                throw lockNotAvailable;
            } finally {
                probe.rollback();
            }
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await(30, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
