package gy.gov.moh.nphrl.labplatform;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

/**
 * The later saves of a cancelled save (main-application plan M1.6a, Amendment 8, D166 layer 2), written before the
 * implementation: {@code GET /api/v1/operations/{key}/later-saves} lists what the caller has saved, in the cancelled
 * save's department and of its kind, since it was started.
 *
 * <ul>
 *   <li>The answer: the caller's COMPLETED operations of the same user, department and kind (all three taken from the
 *       operation, never from the request) issued at or after the operation, oldest first, at most five, with
 *       {@code more} when a sixth exists; each save is its time ({@code resolved_at}) and the record's
 *       {@code {kind, id, href}}, which is null without the kind's read permission. Nothing else: no key, no status,
 *       no payload, no patient code or accession number.
 *   <li>Left out: earlier saves, another kind, another department, another user, ISSUED and ABANDONED operations.
 *   <li>Only for an ABANDONED operation (acknowledged or not): ISSUED and COMPLETED answer 409 and change nothing.
 *   <li>Isolation: another user's key, an unknown key and a malformed key answer the same fixed 404; a revoked create
 *       permission answers that 404 until it is restored; logins without any create permission get 403.
 * </ul>
 *
 * <p>Every test uses fresh synthetic users of its own, so the operations other tests leave in the shared database
 * never reach its answers.
 */
class OperationLaterSavesIT extends SamplesAndResultsApiSupport {

    private static final Map<String, Object> HIV = Map.of("result", "NEGATIVE", "kit_lot", "HIVR-2611");

    /** A role with SAMPLE_REGISTER only (created once per database): may register samples but not read them. */
    private static final String SAMPLE_REGISTRAR_ROLE = "TEST_SAMPLE_REGISTRAR";

    // ---- the answer ----

    @Test
    void laterSavesAreListedOldestFirstWithTheirTimeAndRecordAndNothingElse() throws Exception {
        String token = newEntryToken("later.listed");
        JsonNode earlier = completedSample(token, "serology");
        String anchor = cancelled(token, "sample", "serology");

        JsonNode first = completedSample(token, "serology");
        // Another kind (a result for the same sample), another department, another user.
        completedResult(token, first.get("accessionNo").asString());
        completedSample(token, "haem-chem");
        completedSample(newEntryToken("later.other"), "serology");
        // ABANDONED after the anchor.
        String abandonedLater = cancelled(token, "sample", "serology");
        JsonNode second = completedSample(token, "serology");
        // ISSUED, left open.
        String open = issueKeyWithToken(token, "sample", "serology");

        MvcResult answered = laterSaves(token, anchor);

        assertThat(answered.getResponse().getStatus()).isEqualTo(200);
        JsonNode body = json(answered);
        assertThat(body.propertyNames()).containsExactlyInAnyOrder("saves", "more");
        assertThat(body.get("more").isBoolean()).isTrue();
        assertThat(body.get("more").booleanValue()).isFalse();
        assertThat(ids(body)).containsExactly(id(first), id(second));
        for (JsonNode save : body.get("saves")) {
            assertThat(save.propertyNames()).containsExactlyInAnyOrder("savedAt", "resource");
            assertThat(save.get("resource").propertyNames()).containsExactlyInAnyOrder("kind", "id", "href");
            assertThat(save.at("/resource/kind").asString()).isEqualTo("sample");
            assertThat(save.at("/resource/href").asString())
                    .isEqualTo(SAMPLES + "/" + save.at("/resource/id").asString());
        }
        assertThat(Instant.parse(body.at("/saves/0/savedAt").asString()))
                .as("savedAt is the operation's resolved_at")
                .isEqualTo(resolvedAt(first.get("operationKey").asString()));
        assertThat(Instant.parse(body.at("/saves/1/savedAt").asString()))
                .isEqualTo(resolvedAt(second.get("operationKey").asString()));
        String text = answered.getResponse().getContentAsString();
        assertThat(text)
                .as("no key, status, payload or identifier")
                .doesNotContain(anchor)
                .doesNotContain(abandonedLater)
                .doesNotContain(open)
                .doesNotContain(first.get("operationKey").asString())
                .doesNotContain(first.get("accessionNo").asString())
                .doesNotContain(first.get("patientCode").asString())
                .doesNotContain(earlier.get("id").asString())
                .doesNotContain("COMPLETED")
                .doesNotContain("status");
        assertThat(operationStatus(anchor)).as("read-only").isEqualTo("ABANDONED");
        assertThat(operationStatus(open)).isEqualTo("ISSUED");
    }

    /** Five later saves give five and no more; seven give the oldest five and {@code more}. */
    @Test
    void fiveLaterSavesGiveFiveAndSevenGiveTheOldestFiveAndMore() throws Exception {
        String token = newEntryToken("later.seven");
        String anchor = cancelled(token, "sample", "serology");
        List<String> saved = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            saved.add(id(completedSample(token, "serology")));
        }

        JsonNode five = json(laterSaves(token, anchor));

        assertThat(ids(five)).containsExactlyElementsOf(saved);
        assertThat(five.get("more").booleanValue()).isFalse();

        for (int i = 0; i < 2; i++) {
            saved.add(id(completedSample(token, "serology")));
        }

        JsonNode seven = json(laterSaves(token, anchor));

        assertThat(ids(seven)).containsExactlyElementsOf(saved.subList(0, 5));
        assertThat(seven.get("more").booleanValue()).isTrue();
    }

    /**
     * Five unrelated saves come before the one that matters: it is the sixth, so it is not shown, and {@code more}
     * says there is more.
     */
    @Test
    void fiveUnrelatedSavesBeforeASixthGiveFiveAndMoreWithoutTheSixth() throws Exception {
        String token = newEntryToken("later.sixth");
        String anchor = cancelled(token, "sample", "serology");
        List<String> unrelated = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            unrelated.add(id(completedSample(token, "serology")));
        }
        String sixth = id(completedSample(token, "serology"));

        JsonNode answer = json(laterSaves(token, anchor));

        assertThat(ids(answer)).containsExactlyElementsOf(unrelated).doesNotContain(sixth);
        assertThat(answer.get("more").booleanValue()).isTrue();
    }

    /** The anchor is usually acknowledged by the time a form asks; an unacknowledged one answers the same. */
    @Test
    void anAcknowledgedOrUnacknowledgedAbandonedKeyWorks() throws Exception {
        String token = newEntryToken("later.ack");
        String anchor = cancelled(token, "sample", "serology");
        String later = id(completedSample(token, "serology"));
        assertThat(acknowledged(anchor)).as("acknowledged").isTrue();

        JsonNode acknowledged = json(laterSaves(token, anchor));
        jdbc.sql("UPDATE operation SET acknowledged_at = NULL WHERE id = :id")
                .param("id", UUID.fromString(anchor))
                .update();
        MvcResult unacknowledged = laterSaves(token, anchor);

        assertThat(ids(acknowledged)).containsExactly(later);
        assertThat(unacknowledged.getResponse().getStatus()).isEqualTo(200);
        assertThat(json(unacknowledged)).isEqualTo(acknowledged);
    }

    @Test
    void anIssuedOrCompletedKeyAnswers409AndChangesNothing() throws Exception {
        String token = newEntryToken("later.409");
        String completed =
                completedSample(token, "serology").get("operationKey").asString();
        String issued = issueKeyWithToken(token, "sample", "serology");
        String completedBefore = row(completed);
        String issuedBefore = row(issued);
        String leaseBefore = lease(issued);

        for (String key : List.of(issued, completed)) {
            MvcResult refused = laterSaves(token, key);

            assertThat(refused.getResponse().getStatus()).as(key).isEqualTo(409);
            assertThat(refused.getResponse().getContentType()).startsWith("application/problem+json");
            assertThat(json(refused).get("title").asString()).isEqualTo("Save not cancelled");
            assertThat(refused.getResponse().getContentAsString()).doesNotContain(key);
        }
        assertThat(row(completed)).as("nothing changed").isEqualTo(completedBefore);
        assertThat(row(issued)).as("nothing changed").isEqualTo(issuedBefore);
        assertThat(lease(issued)).as("the lease is not renewed").isEqualTo(leaseBefore);
    }

    // ---- isolation ----

    @Test
    void anotherUsersKeyAnUnknownKeyAndAMalformedKeyGiveTheSame404() throws Exception {
        String ownerToken = newEntryToken("later.owner");
        String anchor = cancelled(ownerToken, "sample", "serology");
        completedSample(ownerToken, "serology");
        String other = tokenFor(SEROLOGY_HEAD);

        MvcResult unknown = laterSaves(other, UUID.randomUUID().toString());
        MvcResult malformed = laterSaves(other, "not-a-key");
        List<MvcResult> refused = new ArrayList<>();
        refused.add(laterSaves(newEntryToken("later.colleague"), anchor));
        for (String user : List.of(SEROLOGY_HEAD, SEROLOGY_ENTRY, HAEM_CHEM_ENTRY, HAEM_CHEM_HEAD)) {
            refused.add(laterSaves(tokenFor(user), anchor));
        }

        assertThat(unknown.getResponse().getStatus()).isEqualTo(404);
        assertThat(unknown.getResponse().getContentType()).startsWith("application/problem+json");
        assertThat(json(unknown).get("detail").asString()).isEqualTo("No save with this key is available to you.");
        assertThat(json(unknown).get("instance").asString())
                .as("a fixed, path-free instance")
                .isEqualTo("/");
        refused.add(malformed);
        for (MvcResult result : refused) {
            assertSameRefusal(result, unknown);
        }
        assertThat(laterSaves(ownerToken, anchor).getResponse().getStatus())
                .as("the owner's key still works")
                .isEqualTo(200);
    }

    @Test
    void aRevokedCreatePermissionGives404UntilRestored() throws Exception {
        // Data entry in Haem/Chem too, so the gate (a create permission somewhere) still lets the user through.
        String username = testUser(
                "later.revoked",
                Map.of(SEROLOGY, List.of("DATA_ENTRY", QC_READER_ROLE), HAEM_CHEM, List.of("DATA_ENTRY")));
        String token = tokenFor(username);
        String anchor = cancelled(token, "sample", "serology");
        String later = id(completedSample(token, "serology"));
        MvcResult unknown = laterSaves(token, UUID.randomUUID().toString());

        revoke(username, SEROLOGY, "DATA_ENTRY");

        assertThat(json(getWithToken(token, "/api/v1/me")).get("departments"))
                .as("Serology is still visible")
                .anySatisfy(department ->
                        assertThat(department.get("code").asString()).isEqualTo("serology"));
        MvcResult hidden = laterSaves(token, anchor);
        assertThat(unknown.getResponse().getStatus()).isEqualTo(404);
        assertSameRefusal(hidden, unknown);

        grant(username, SEROLOGY, "DATA_ENTRY");

        MvcResult restored = laterSaves(token, anchor);
        assertThat(restored.getResponse().getStatus()).isEqualTo(200);
        assertThat(ids(json(restored))).containsExactly(later);
    }

    @Test
    void theDirectorAndTheAdminGet403() throws Exception {
        String token = newEntryToken("later.gate");
        String anchor = cancelled(token, "sample", "serology");

        for (String user : List.of(DIRECTOR, ADMIN)) {
            for (String key : List.of(anchor, UUID.randomUUID().toString())) {
                MvcResult refused = laterSaves(tokenFor(user), key);
                assertThat(refused.getResponse().getStatus()).as(user).isEqualTo(403);
                assertThat(refused.getResponse().getContentType()).startsWith("application/problem+json");
            }
        }
    }

    /**
     * Without the kind's read permission (RESULT_READ for a sample) the save is still listed with its time, but without
     * the record: the caller could not open it.
     */
    @Test
    void withoutTheReadPermissionTheResourceIsNull() throws Exception {
        String username =
                testUser("later.noread", Map.of(SEROLOGY, List.of("DATA_ENTRY"), HAEM_CHEM, List.of("DATA_ENTRY")));
        String token = tokenFor(username);
        String anchor = cancelled(token, "sample", "serology");
        JsonNode later = completedSample(token, "serology");
        JsonNode readable = json(laterSaves(token, anchor));

        ensureSampleRegistrarRole();
        revoke(username, SEROLOGY, "DATA_ENTRY");
        grant(username, SEROLOGY, SAMPLE_REGISTRAR_ROLE);

        MvcResult answered = laterSaves(token, anchor);

        assertThat(readable.at("/saves/0/resource/id").asString()).isEqualTo(id(later));
        assertThat(answered.getResponse().getStatus()).isEqualTo(200);
        JsonNode body = json(answered);
        assertThat(body.get("saves")).hasSize(1);
        assertThat(body.at("/saves/0/resource").isNull()).isTrue();
        assertThat(Instant.parse(body.at("/saves/0/savedAt").asString()))
                .isEqualTo(resolvedAt(later.get("operationKey").asString()));
        assertThat(answered.getResponse().getContentAsString()).doesNotContain(id(later));
    }

    // ---- helpers ----

    /** The same 404 as {@code expected}: status, Content-Type and the whole body, byte for byte. */
    private static void assertSameRefusal(MvcResult result, MvcResult expected) throws Exception {
        assertThat(result.getResponse().getStatus()).isEqualTo(404);
        assertThat(result.getResponse().getContentType())
                .isEqualTo(expected.getResponse().getContentType());
        assertThat(result.getResponse().getContentAsString())
                .isEqualTo(expected.getResponse().getContentAsString());
    }

    private MvcResult laterSaves(String token, String key) throws Exception {
        return getWithToken(token, OPERATIONS + "/" + key + "/later-saves");
    }

    /** A token of a fresh synthetic user with data entry in Serology and Haem/Chem. */
    private String newEntryToken(String prefix) throws Exception {
        return tokenFor(testUser(prefix, Map.of(SEROLOGY, List.of("DATA_ENTRY"), HAEM_CHEM, List.of("DATA_ENTRY"))));
    }

    /** A save of {@code kind} in {@code department} that was cancelled (ABANDONED) and acknowledged; its key. */
    private String cancelled(String token, String kind, String department) throws Exception {
        String key = issueKeyWithToken(token, kind, department);
        assertThat(json(operationAction(token, key, "abandon")).get("status").asString())
                .isEqualTo("ABANDONED");
        acknowledge(token, key);
        return key;
    }

    /**
     * A sample registered in {@code department} under a key of its own (COMPLETED, acknowledged): the created sample,
     * with its operation key added as {@code operationKey}.
     */
    private JsonNode completedSample(String token, String department) throws Exception {
        String key = issueKeyWithToken(token, "sample", department);
        MvcResult created = postWithTokenAndKey(token, SAMPLES, sampleBody(department), key);
        assertThat(created.getResponse().getStatus())
                .as(created.getResponse().getContentAsString())
                .isEqualTo(201);
        acknowledge(token, key);
        tools.jackson.databind.node.ObjectNode sample = (tools.jackson.databind.node.ObjectNode) json(created);
        sample.put("operationKey", key);
        return sample;
    }

    /** A result entered for {@code accession} in Serology under a key of its own (COMPLETED, acknowledged). */
    private void completedResult(String token, String accession) throws Exception {
        String key = issueKeyWithToken(token, "result", "serology");
        MvcResult created =
                postWithTokenAndKey(token, RESULTS, resultBody("serology", accession, "hiv_rapid", 1, HIV), key);
        assertThat(created.getResponse().getStatus())
                .as(created.getResponse().getContentAsString())
                .isEqualTo(201);
        acknowledge(token, key);
    }

    private void acknowledge(String token, String key) throws Exception {
        assertThat(operationAction(token, key, "ack").getResponse().getStatus()).isEqualTo(200);
    }

    private static String id(JsonNode record) {
        return record.get("id").asString();
    }

    /** The record ids of the listed saves, in order. */
    private static List<String> ids(JsonNode answer) {
        List<String> ids = new ArrayList<>();
        answer.get("saves").forEach(save -> ids.add(save.at("/resource/id").asString()));
        return ids;
    }

    private Instant resolvedAt(String key) {
        return jdbc.sql("SELECT resolved_at FROM operation WHERE id = :id")
                .param("id", UUID.fromString(key))
                .query(OffsetDateTime.class)
                .single()
                .toInstant();
    }

    private boolean acknowledged(String key) {
        return jdbc.sql("SELECT acknowledged_at IS NOT NULL FROM operation WHERE id = :id")
                .param("id", UUID.fromString(key))
                .query(Boolean.class)
                .single();
    }

    /** The whole operation row as text (every column, including the version). */
    private String row(String key) {
        return jdbc.sql("SELECT CAST(row_to_json(o) AS text) FROM operation o WHERE o.id = :id")
                .param("id", UUID.fromString(key))
                .query(String.class)
                .single();
    }

    private String lease(String key) {
        return jdbc.sql("SELECT CAST(row_to_json(l) AS text) FROM operation_lease l WHERE l.operation_id = :id")
                .param("id", UUID.fromString(key))
                .query(String.class)
                .single();
    }

    private void ensureSampleRegistrarRole() {
        jdbc.sql("""
                        INSERT INTO role (id, code, name, all_departments)
                        VALUES (:id, :code, 'Sample registrar (test only)', false)
                        ON CONFLICT (code) DO NOTHING
                        """)
                .param("id", UUID.randomUUID())
                .param("code", SAMPLE_REGISTRAR_ROLE)
                .update();
        jdbc.sql("""
                        INSERT INTO role_permission (role_id, permission_id)
                        SELECT r.id, p.id FROM role r, permission p
                         WHERE r.code = :code AND p.code = 'SAMPLE_REGISTER'
                        ON CONFLICT DO NOTHING
                        """).param("code", SAMPLE_REGISTRAR_ROLE).update();
    }
}
