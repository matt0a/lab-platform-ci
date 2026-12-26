package gy.gov.moh.nphrl.labplatform.qc.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MvcResult;

/**
 * The adversarial Codex review of unit M3-U2: the QC WRITE endpoints must not tell a caller that a run or a lot exists
 * where the caller may not read QC, as the read side no longer does (privacy review P1). A run or a lot of a department
 * where the caller holds neither {@code QC_READ} nor the path's write (it cannot see the department, or sees it as a
 * Viewer, dashboards only) is answered with the unknown record's 404, the same status, content type and body, before
 * any write check; a readable record without the write permission keeps its 403; and the idempotency layer, which
 * looks the run up before it refuses a key that is not the caller's, answers the same for an issued key, an unissued
 * key and a key issued to another user.
 *
 * <p>The callers pass every coarse gate: Senior scientist in Serology holds {@code QC_ENTER} and
 * {@code QC_CORRECTIVE_ACTION} there, and may be issued keys there. {@code VIEWER_SENIOR} also holds Viewer in Haem/Chem;
 * {@code READER_SENIOR} holds a test-only role with {@code QC_READ} (and {@code DASHBOARD_READ}) in Haem/Chem instead,
 * so Haem/Chem's runs and lots are readable to it but not writable. Synthetic only: role logins.
 */
class QcWriteExistenceIT extends QcApiSupport {

    private static final String VIEWER_SENIOR = "probe.qcw.viewer.senior";
    private static final String READER_SENIOR = "probe.qcw.reader.senior";
    private static final String QC_READER_ROLE = "TEST_QCW_QC_READER";
    private static final String CORRECTIVE_KIND = "qc_corrective_action";

    @Autowired
    private PasswordEncoder passwordEncoder;

    private QcTest haem;
    private UUID haemLevel1;
    private UUID haemLevel2;
    private UUID haemRun;
    private QcTest serology;
    private UUID serologyLevel1;
    private UUID serologyLevel2;
    private UUID serologyRun;

    @BeforeEach
    void loginsAndRecords() throws Exception {
        role(QC_READER_ROLE, "QC_READ", "DASHBOARD_READ");
        user(VIEWER_SENIOR, "VIEWER");
        user(READER_SENIOR, QC_READER_ROLE);
        identityLookup.evictAll();
        haem = numericTest(HAEM_CHEM);
        haemLevel1 = numericLot(haem, 1);
        haemLevel2 = numericLot(haem, 2);
        haemRun = UUID.fromString(enterRun(HAEM_CHEM_HEAD, haem, T, List.of(reading(haemLevel1, 100.5)))
                .get("id")
                .asString());
        serology = numericTest(SEROLOGY);
        serologyLevel1 = numericLot(serology, 1);
        serologyLevel2 = numericLot(serology, 2);
        serologyRun = UUID.fromString(enterRun(SEROLOGY_HEAD, serology, T, List.of(reading(serologyLevel1, 100.5)))
                .get("id")
                .asString());
    }

    // ---- POST /qc/runs/{id}/readings ----

    @Test
    void aViewerAddingAReadingToAnotherDepartmentsRunWithAnIssuedKeyGetsTheUnknownRunsAnswer() throws Exception {
        Map<String, Object> body = reading(haemLevel2, 200.5);
        MvcResult unknown = withIssuedKey(VIEWER_SENIOR, QC_KIND, readingsPath(UUID.randomUUID()), body);
        assertThat(unknown.getResponse().getStatus())
                .as("an unknown run, issued key")
                .isEqualTo(404);

        assertSameAnswer(withIssuedKey(VIEWER_SENIOR, QC_KIND, readingsPath(haemRun), body), unknown, "issued");
        assertThat(qcCounts(haem).readings()).as("nothing written").isEqualTo(1);
    }

    /** The idempotency layer looks the run up before it refuses a key never issued: the same answer as above. */
    @Test
    void aViewerAddingAReadingToAnotherDepartmentsRunWithAnUnissuedKeyGetsTheUnknownRunsAnswer() throws Exception {
        Map<String, Object> body = reading(haemLevel2, 200.5);
        MvcResult unknownIssued = withIssuedKey(VIEWER_SENIOR, QC_KIND, readingsPath(UUID.randomUUID()), body);
        MvcResult unknownUnissued = withUnissuedKey(VIEWER_SENIOR, readingsPath(UUID.randomUUID()), body);
        assertSameAnswer(unknownUnissued, unknownIssued, "an unknown run, unissued key");

        assertSameAnswer(withUnissuedKey(VIEWER_SENIOR, readingsPath(haemRun), body), unknownIssued, "unissued");
        assertThat(qcCounts(haem).readings()).as("nothing written").isEqualTo(1);
    }

    @Test
    void aReadableRunWithoutQcEnterIsStillRefusedAndAWriterStillWrites() throws Exception {
        MvcResult refused = withIssuedKey(READER_SENIOR, QC_KIND, readingsPath(haemRun), reading(haemLevel2, 200.5));
        assertThat(refused.getResponse().getStatus())
                .as("readable, not writable: %s", refused.getResponse().getContentAsString())
                .isEqualTo(403);

        MvcResult written = postQcAs(HAEM_CHEM_HEAD, readingsPath(haemRun), "haem-chem", reading(haemLevel2, 200.5));
        assertThat(written.getResponse().getStatus())
                .as(
                        "control: the department's writer adds the reading: %s",
                        written.getResponse().getContentAsString())
                .isEqualTo(201);
        MvcResult own = postQcAs(VIEWER_SENIOR, readingsPath(serologyRun), "serology", reading(serologyLevel2, 200.5));
        assertThat(own.getResponse().getStatus())
                .as(
                        "control: the same login writes in its own department: %s",
                        own.getResponse().getContentAsString())
                .isEqualTo(201);
    }

    // ---- POST /qc/runs/{id}/corrective-actions ----

    @Test
    void aViewerRecordingACorrectiveActionOnAnotherDepartmentsRunWithAnIssuedKeyGetsTheUnknownRunsAnswer()
            throws Exception {
        Map<String, Object> body = Map.of("action", "Recalibrated and re-ran the controls (synthetic).");
        MvcResult unknown = withIssuedKey(VIEWER_SENIOR, CORRECTIVE_KIND, correctivePath(UUID.randomUUID()), body);
        assertThat(unknown.getResponse().getStatus())
                .as("an unknown run, issued key")
                .isEqualTo(404);

        assertSameAnswer(
                withIssuedKey(VIEWER_SENIOR, CORRECTIVE_KIND, correctivePath(haemRun), body), unknown, "issued");
    }

    @Test
    void aViewerRecordingACorrectiveActionOnAnotherDepartmentsRunWithAnUnissuedKeyGetsTheUnknownRunsAnswer()
            throws Exception {
        Map<String, Object> body = Map.of("action", "Recalibrated and re-ran the controls (synthetic).");
        MvcResult unknownIssued =
                withIssuedKey(VIEWER_SENIOR, CORRECTIVE_KIND, correctivePath(UUID.randomUUID()), body);
        assertSameAnswer(
                withUnissuedKey(VIEWER_SENIOR, correctivePath(UUID.randomUUID()), body),
                unknownIssued,
                "an unknown run, unissued key");

        assertSameAnswer(withUnissuedKey(VIEWER_SENIOR, correctivePath(haemRun), body), unknownIssued, "unissued");
    }

    @Test
    void aReadableRunWithoutCorrectiveActionIsStillRefusedAndAWriterPassesTheChecks() throws Exception {
        Map<String, Object> body = Map.of("action", "Recalibrated and re-ran the controls (synthetic).");
        MvcResult refused = withIssuedKey(READER_SENIOR, CORRECTIVE_KIND, correctivePath(haemRun), body);
        assertThat(refused.getResponse().getStatus())
                .as("readable, not writable: %s", refused.getResponse().getContentAsString())
                .isEqualTo(403);

        // The run passed its controls, so it has no open review: the lab head passes every access check and gets the
        // "not open" conflict, which is answered only after them.
        MvcResult head = withIssuedKey(HAEM_CHEM_HEAD, CORRECTIVE_KIND, correctivePath(haemRun), body);
        assertThat(head.getResponse().getStatus())
                .as("control: past the access checks: %s", head.getResponse().getContentAsString())
                .isEqualTo(409);
    }

    // ---- a key issued to another user ----

    /**
     * Privacy review of the fix, NOTE 4: a key that is someone else's takes the idempotency layer's third branch, which
     * also looks the run up first ({@code department.get()}) before its own 404 for someone else's key. On a hidden
     * run, for both by-id writes, the answer must be the unknown run's, the same as with the caller's own key.
     */
    @Test
    void aViewerSendingAnotherUsersKeyOnAHiddenRunGetsTheUnknownRunsAnswer() throws Exception {
        Map<String, Object> readingBody = reading(haemLevel2, 200.5);
        MvcResult unknownReading = withIssuedKey(VIEWER_SENIOR, QC_KIND, readingsPath(UUID.randomUUID()), readingBody);
        assertThat(unknownReading.getResponse().getStatus())
                .as("an unknown run, own key")
                .isEqualTo(404);
        assertSameAnswer(
                withKeyOfAnother(VIEWER_SENIOR, SEROLOGY_HEAD, QC_KIND, readingsPath(haemRun), readingBody),
                unknownReading,
                "readings, another user's key");

        Map<String, Object> actionBody = Map.of("action", "Recalibrated and re-ran the controls (synthetic).");
        MvcResult unknownAction =
                withIssuedKey(VIEWER_SENIOR, CORRECTIVE_KIND, correctivePath(UUID.randomUUID()), actionBody);
        assertThat(unknownAction.getResponse().getStatus())
                .as("an unknown run, own key")
                .isEqualTo(404);
        assertSameAnswer(
                withKeyOfAnother(VIEWER_SENIOR, SEROLOGY_HEAD, CORRECTIVE_KIND, correctivePath(haemRun), actionBody),
                unknownAction,
                "corrective action, another user's key");

        assertThat(qcCounts(haem).readings()).as("nothing written").isEqualTo(1);
    }

    // ---- a lot reference in the body ----

    @Test
    void aLotOfAnotherDepartmentInTheBodyIsTheUnknownLotsAnswerForAViewer() throws Exception {
        MvcResult unknownRun = withIssuedKey(
                VIEWER_SENIOR, QC_KIND, QC_RUNS, runBody(serology, T, List.of(reading(UUID.randomUUID(), 100.5))));
        assertThat(unknownRun.getResponse().getStatus())
                .as("an unknown lot, new run")
                .isEqualTo(404);
        assertSameAnswer(
                withIssuedKey(
                        VIEWER_SENIOR, QC_KIND, QC_RUNS, runBody(serology, T, List.of(reading(haemLevel1, 100.5)))),
                unknownRun,
                "a Haem/Chem lot in a new Serology run");

        MvcResult unknownReading =
                withIssuedKey(VIEWER_SENIOR, QC_KIND, readingsPath(serologyRun), reading(UUID.randomUUID(), 200.5));
        assertThat(unknownReading.getResponse().getStatus())
                .as("an unknown lot, added reading")
                .isEqualTo(404);
        assertSameAnswer(
                withIssuedKey(VIEWER_SENIOR, QC_KIND, readingsPath(serologyRun), reading(haemLevel2, 200.5)),
                unknownReading,
                "a Haem/Chem lot added to a Serology run");
        assertThat(unknownRun.getResponse().getContentAsString())
                .isEqualTo(unknownReading.getResponse().getContentAsString());
    }

    @Test
    void aReadableLotOfAnotherDepartmentIsStillTheTestsValidationAnswer() throws Exception {
        MvcResult refused = withIssuedKey(
                READER_SENIOR, QC_KIND, QC_RUNS, runBody(serology, T, List.of(reading(haemLevel1, 100.5))));
        assertThat(fieldErrors(refused))
                .as("readable: the lot is named as not this test's")
                .contains("readings[0].lotId");
    }

    // ---- helpers ----

    private static String correctivePath(UUID runId) {
        return QC_RUNS + "/" + runId + "/corrective-actions";
    }

    /** The request with a key issued to {@code username} in Serology, which it may write in; the key settled after. */
    private MvcResult withIssuedKey(String username, String kind, String path, Object body) throws Exception {
        String token = tokenFor(username);
        String department = username.equals(HAEM_CHEM_HEAD) ? "haem-chem" : "serology";
        String key = issueKeyWithToken(token, kind, department);
        try {
            return postWithTokenAndKey(token, path, body, key);
        } finally {
            settle(token, key);
        }
    }

    /** The request from {@code username} with a key issued to {@code owner} in Serology; the owner settles it after. */
    private MvcResult withKeyOfAnother(String username, String owner, String kind, String path, Object body)
            throws Exception {
        String ownerToken = tokenFor(owner);
        String key = issueKeyWithToken(ownerToken, kind, "serology");
        try {
            return postWithTokenAndKey(tokenFor(username), path, body, key);
        } finally {
            settle(ownerToken, key);
        }
    }

    /** The request with a key never issued to anyone. */
    private MvcResult withUnissuedKey(String username, String path, Object body) throws Exception {
        return postWithTokenAndKey(
                tokenFor(username), path, body, UUID.randomUUID().toString());
    }

    private static void assertSameAnswer(MvcResult actual, MvcResult unknown, String what) throws Exception {
        assertThat(actual.getResponse().getStatus())
                .as("%s: status (%s)", what, actual.getResponse().getContentAsString())
                .isEqualTo(404);
        assertThat(actual.getResponse().getContentType())
                .as("%s: content type", what)
                .isEqualTo(unknown.getResponse().getContentType());
        assertThat(actual.getResponse().getContentAsString())
                .as("%s: body", what)
                .isEqualTo(unknown.getResponse().getContentAsString());
    }

    /** A test-only per-department role holding exactly {@code permissions} (created once per database). */
    private void role(String code, String... permissions) {
        jdbc.sql("""
                        INSERT INTO role (id, code, name, all_departments)
                        VALUES (:id, :code, 'Test role (test only)', false)
                        ON CONFLICT (code) DO NOTHING
                        """).param("id", UUID.randomUUID()).param("code", code).update();
        for (String permission : permissions) {
            jdbc.sql("""
                            INSERT INTO role_permission (role_id, permission_id)
                            SELECT r.id, p.id FROM role r, permission p WHERE r.code = :role AND p.code = :permission
                            ON CONFLICT DO NOTHING
                            """).param("role", code).param("permission", permission).update();
        }
    }

    /** A login (once per database): {@code haemRole} in Haem/Chem and Senior scientist in Serology. */
    private void user(String username, String haemRole) {
        boolean exists = jdbc.sql("SELECT count(*) FROM app_user WHERE username = :username")
                        .param("username", username)
                        .query(Long.class)
                        .single()
                > 0;
        if (exists) {
            return;
        }
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO app_user (id, username, password_hash, display_name, enabled, created_at)
                        VALUES (:id, :username, :hash, 'Synthetic test login', true, now())
                        """)
                .param("id", id)
                .param("username", username)
                .param("hash", passwordEncoder.encode(SEED_PASSWORD))
                .update();
        grant(id, haemRole, HAEM_CHEM);
        grant(id, "SENIOR_SCIENTIST", SEROLOGY);
    }

    private void grant(UUID user, String role, UUID department) {
        jdbc.sql("""
                        INSERT INTO user_department_role (id, user_id, department_id, role_id, role_all_departments)
                        SELECT :id, :user, :department, r.id, r.all_departments FROM role r WHERE r.code = :role
                        """)
                .param("id", UUID.randomUUID())
                .param("user", user)
                .param("department", department)
                .param("role", role)
                .update();
    }
}
