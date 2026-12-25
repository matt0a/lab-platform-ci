package gy.gov.moh.nphrl.labplatform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import gy.gov.moh.nphrl.labplatform.identity.AccessContext;
import gy.gov.moh.nphrl.labplatform.identity.Permission;
import gy.gov.moh.nphrl.labplatform.identity.SeparationOfDutiesTest;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.HttpHeaders;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

/**
 * Separation of duties and the second-person rule end to end (main-application plan M3.5, plan (f)), on the shared
 * isolation context: real grants in the database, the access context the request filter builds, {@code /me}, the
 * coarse {@code @PreAuthorize} gates, the fixed warning in the log, and the test-only verify endpoint
 * ({@code POST /api/v1/test-only/scoping/results/{id}/verify}, {@link ScopingTestConfiguration}).
 *
 * <p>The extra logins hold no Lab head or Director grant, so none of them becomes an alert recipient in the shared
 * database (recipients are chosen by those two role codes). Synthetic only: role-style logins, generated codes.
 */
@ExtendWith(OutputCaptureExtension.class)
class SeparationOfDutiesIT extends DepartmentIsolationIT {

    /** The Admin plus Data entry in Serology: a D36 conflict. */
    private static final String ADMIN_AND_ENTRY = "probe.sod.admin.entry";

    /** An all-departments reader (no USER_ADMIN) plus Data entry in Serology: no conflict (positive control). */
    private static final String READER_AND_ENTRY = "probe.sod.reader.entry";

    /** An all-departments reader plus an all-departments identity store grant: a D40 conflict. */
    private static final String STORE_AND_READER = "probe.sod.store.reader";

    /** The identity store and a result read through one department grant in Haem/Chem: no conflict. */
    private static final String STORE_IN_DEPARTMENT = "probe.sod.store.department";

    /** Senior scientist in Serology, Data entry in Haem/Chem: RESULT_VERIFY, but not in Haem/Chem. */
    private static final String VERIFIER_ELSEWHERE = "probe.sod.verify.elsewhere";

    /**
     * The Admin plus Senior scientist in Haem/Chem: a D36 conflict over every write a Senior scientist holds,
     * RESULT_VERIFY and QC_CORRECTIVE_ACTION included, which Data entry does not hold (code review of unit M3-U2,
     * round 1, finding 1).
     */
    private static final String ADMIN_AND_SENIOR = "probe.sod.admin.senior";

    /** Senior scientist in Haem/Chem alone: the positive control of {@link #ADMIN_AND_SENIOR}. */
    private static final String SENIOR_HAEM = "probe.sod.senior.haem";

    /**
     * Viewer in Haem/Chem (dashboards only) plus Senior scientist in Serology: RESULT_VERIFY elsewhere, and a
     * visible Haem/Chem where it may not read results (privacy review of unit M3-U2, P2).
     */
    private static final String VIEWER_VERIFIER = "probe.sod.viewer.verifier";

    private static final String READER_ROLE = "TEST_SOD_ALL_DEPARTMENTS_READER";
    private static final String STORE_ROLE = "TEST_SOD_IDENTITY_STORE";
    private static final String STORE_DEPARTMENT_ROLE = "TEST_SOD_IDENTITY_STORE_DEPARTMENT";

    private static final String VERIFY = "/api/v1/test-only/scoping/results/%s/verify";
    private static final String PATIENT_CODE_ALPHABET = "23456789ABCDEFGHJKMNPQRSTUVWXYZ";
    private static final SecureRandom RANDOM = new SecureRandom();

    @Autowired
    private PasswordEncoder passwordEncoder;

    @BeforeEach
    void loginsAndRoles() {
        role(READER_ROLE, true, "RESULT_READ", "DASHBOARD_READ", "QC_READ");
        role(STORE_ROLE, true, "IDENTITY_STORE_READ");
        role(STORE_DEPARTMENT_ROLE, false, "IDENTITY_STORE_READ", "RESULT_READ");
        user(ADMIN_AND_ENTRY, new Grant("ADMIN", null), new Grant("DATA_ENTRY", SEROLOGY));
        user(READER_AND_ENTRY, new Grant(READER_ROLE, null), new Grant("DATA_ENTRY", SEROLOGY));
        user(STORE_AND_READER, new Grant(READER_ROLE, null), new Grant(STORE_ROLE, null));
        user(STORE_IN_DEPARTMENT, new Grant(STORE_DEPARTMENT_ROLE, HAEM_CHEM));
        user(VERIFIER_ELSEWHERE, new Grant("SENIOR_SCIENTIST", SEROLOGY), new Grant("DATA_ENTRY", HAEM_CHEM));
        user(ADMIN_AND_SENIOR, new Grant("ADMIN", null), new Grant("SENIOR_SCIENTIST", HAEM_CHEM));
        user(SENIOR_HAEM, new Grant("SENIOR_SCIENTIST", HAEM_CHEM));
        user(VIEWER_VERIFIER, new Grant("VIEWER", HAEM_CHEM), new Grant("SENIOR_SCIENTIST", SEROLOGY));
        identityLookup.evictAll();
    }

    // ---- D36 at request time ----

    @Test
    void anAdminWithADataEntryGrantHoldsNeitherSideAndTheWarningNamesNoOne(CapturedOutput output) throws Exception {
        int before = output.getAll().length();
        AccessContext admin = accessContextOf(ADMIN);
        AccessContext reader = accessContextOf(READER_AND_ENTRY);
        assertThat(output.getAll().substring(before))
                .as("positive control: grants without a conflict log nothing")
                .doesNotContain("separation-of-duties");

        AccessContext mixed = accessContextOf(ADMIN_AND_ENTRY);

        assertThat(admin.hasGlobalPermission(Permission.USER_ADMIN))
                .as("positive control")
                .isTrue();
        assertThat(reader.hasPermission(SEROLOGY, Permission.RESULT_ENTER))
                .as("positive control")
                .isTrue();
        assertThat(mixed.hasGlobalPermission(Permission.USER_ADMIN)).isFalse();
        for (UUID department : List.of(HAEM_CHEM, SEROLOGY)) {
            assertThat(mixed.permissionsIn(department))
                    .doesNotContainAnyElementsOf(SeparationOfDutiesTest.PLANNED_LAB_DATA_WRITES);
            assertThat(mixed.hasPermission(department, Permission.RESULT_READ))
                    .as("reads kept")
                    .isTrue();
        }
        assertThat(mixed.hasGlobalPermission(Permission.AUDIT_READ)).isTrue();

        String logged = output.getAll().substring(before);
        assertThat(logged).contains("A user's grants break separation-of-duties rule D36; both sides are withheld.");
        assertThat(logged)
                .doesNotContain(ADMIN_AND_ENTRY)
                .doesNotContain(userId(ADMIN_AND_ENTRY).toString())
                .doesNotContain(SEROLOGY.toString());
    }

    /** Over HTTP: {@code /me} shows neither side, and the coarse gate of the save keys refuses (403). */
    @Test
    void theConflictIsWhatTheEndpointsSee() throws Exception {
        JsonNode mixed = json(getAs(ADMIN_AND_ENTRY, "/api/v1/me"));
        List<String> permissions = strings(mixed.get("permissions"));
        assertThat(permissions).doesNotContain("USER_ADMIN").doesNotContainAnyElementsOf(writes());
        assertThat(permissions).contains("RESULT_READ", "AUDIT_READ");
        assertThat(strings(json(getAs(ADMIN, "/api/v1/me")).get("permissions")))
                .as("positive control")
                .contains("USER_ADMIN");

        assertThat(getAs(ADMIN_AND_ENTRY, "/api/v1/operations?department=serology")
                        .getResponse()
                        .getStatus())
                .isEqualTo(403);
        assertThat(getAs(READER_AND_ENTRY, "/api/v1/operations?department=serology")
                        .getResponse()
                        .getStatus())
                .as("positive control: the same Data entry grant without the Admin role")
                .isEqualTo(200);
    }

    // ---- D40 at request time ----

    @Test
    void theIdentityStoreAndAnAllDepartmentsResultReadAreBothWithheld(CapturedOutput output) throws Exception {
        DepartmentRows haem = departmentRows(HAEM_CHEM);
        int before = output.getAll().length();

        AccessContext conflicted = accessContextOf(STORE_AND_READER);
        AccessContext department = accessContextOf(STORE_IN_DEPARTMENT);

        assertThat(conflicted.hasPermission(Permission.IDENTITY_STORE_READ)).isFalse();
        assertThat(conflicted.hasPermission(HAEM_CHEM, Permission.RESULT_READ)).isFalse();
        assertThat(conflicted.hasPermission(HAEM_CHEM, Permission.DASHBOARD_READ))
                .as("other reads stay")
                .isTrue();
        assertThat(department.hasPermission(HAEM_CHEM, Permission.IDENTITY_STORE_READ))
                .as("positive control: through a department grant")
                .isTrue();
        assertThat(department.hasPermission(HAEM_CHEM, Permission.RESULT_READ)).isTrue();
        assertThat(output.getAll().substring(before))
                .contains("A user's grants break separation-of-duties rule D40; both sides are withheld.")
                .doesNotContain(STORE_AND_READER);

        String path = "/api/v1/results/" + haem.resultId();
        MvcResult refused = getAs(STORE_AND_READER, path);
        assertThat(refused.getResponse().getStatus()).isIn(403, 404);
        assertThat(refused.getResponse().getContentAsString())
                .doesNotContain(haem.resultId().toString());
        assertThat(getAs(READER_AND_ENTRY, path).getResponse().getStatus())
                .as("positive control: the same reader role without the identity store reads it")
                .isEqualTo(200);
    }

    // ---- the second-person rule through the test-only verify endpoint ----

    @Test
    void aResultIsVerifiedOnlyByASecondPersonHoldingResultVerifyInItsDepartment() throws Exception {
        UUID enteredByHead = resultEnteredBy(HAEM_CHEM_HEAD);
        UUID enteredByEntry = resultEnteredBy(HAEM_CHEM_ENTRY);

        assertThat(verify(HAEM_CHEM_HEAD, enteredByHead).getResponse().getStatus())
                .as("the enterer")
                .isEqualTo(403);
        MvcResult second = verify(HAEM_CHEM_HEAD, enteredByEntry);
        assertThat(second.getResponse().getStatus())
                .as("positive control: a second person with RESULT_VERIFY there")
                .isEqualTo(200);
        assertThat(json(second).get("id").asString()).isEqualTo(enteredByEntry.toString());

        for (String withoutVerify : List.of(HAEM_CHEM_ENTRY, DIRECTOR, ADMIN)) {
            assertThat(verify(withoutVerify, enteredByHead).getResponse().getStatus())
                    .as("%s holds no RESULT_VERIFY", withoutVerify)
                    .isEqualTo(403);
        }
        assertThat(verify(VERIFIER_ELSEWHERE, enteredByHead).getResponse().getStatus())
                .as("RESULT_VERIFY in Serology only, Haem/Chem visible through Data entry")
                .isEqualTo(403);
        assertThat(jdbc.sql("SELECT count(*) FROM result WHERE id IN (:ids) AND status <> 'ENTERED'")
                        .param("ids", List.of(enteredByHead, enteredByEntry))
                        .query(Long.class)
                        .single())
                .as("the test-only check writes nothing")
                .isZero();
    }

    /** Department isolation of the new endpoint: another department's verifier gets 404 and learns nothing. */
    @Test
    void anotherDepartmentsVerifierGets404AndNothingAboutTheResult() throws Exception {
        UUID result = resultEnteredBy(HAEM_CHEM_ENTRY);
        UUID department = HAEM_CHEM;

        MvcResult other = verify(SEROLOGY_HEAD, result);
        assertThat(other.getResponse().getStatus()).isEqualTo(404);
        assertThat(other.getResponse().getContentAsString())
                .doesNotContain(result.toString())
                .doesNotContain(department.toString())
                .doesNotContain("haem-chem");
        assertThat(verify(SEROLOGY_HEAD, UUID.randomUUID()).getResponse().getStatus())
                .as("the same answer as a result that does not exist")
                .isEqualTo(404);
        assertThat(verify(HAEM_CHEM_HEAD, result).getResponse().getStatus())
                .as("positive control: the department's own verifier")
                .isEqualTo(200);
    }

    /**
     * Code review of unit M3-U2, round 1, finding 1: the Admin who is also a Senior scientist holds none of plan (f)'s
     * lab-data writes ({@code SeparationOfDutiesTest.PLANNED_LAB_DATA_WRITES}, the plan's list, never the code's; round
     * 3 suggestion 2) and no USER_ADMIN; so the verify endpoint refuses it (no RESULT_VERIFY anywhere: 403). Positive
     * control: a Senior scientist of the department without the Admin role verifies the same result.
     */
    @Test
    void anAdminWhoIsAlsoASeniorScientistNeitherVerifiesNorAdministers() throws Exception {
        UUID result = resultEnteredBy(HAEM_CHEM_ENTRY);

        List<String> mixed = strings(json(getAs(ADMIN_AND_SENIOR, "/api/v1/me")).get("permissions"));
        assertThat(mixed)
                .doesNotContain("USER_ADMIN")
                .doesNotContainAnyElementsOf(writes())
                .contains("RESULT_READ", "QC_READ", "AUDIT_READ");
        assertThat(verify(ADMIN_AND_SENIOR, result).getResponse().getStatus()).isEqualTo(403);

        // A role literal on purpose, not writes(): the control shows what the Senior scientist's column holds, and a
        // later lab-data write it is not given (one for lab heads only) must not be demanded of it here.
        assertThat(strings(json(getAs(SENIOR_HAEM, "/api/v1/me")).get("permissions")))
                .as("positive control: the Senior scientist alone holds every write")
                .contains(
                        "SAMPLE_REGISTER",
                        "RESULT_ENTER",
                        "QC_ENTER",
                        "QC_CORRECTIVE_ACTION",
                        "RESULT_VERIFY",
                        // Stage 5, S5.3a (E51): the Senior scientist loads and accepts files.
                        "IMPORT_LOAD",
                        "IMPORT_ACCEPT");
        assertThat(verify(SENIOR_HAEM, result).getResponse().getStatus())
                .as("positive control")
                .isEqualTo(200);
    }

    /**
     * Privacy review of unit M3-U2, P2: a verifier who can see the result's department but may not read results there
     * (Viewer in Haem/Chem, Senior scientist in Serology) gets the unknown result's 404, never a 403 that confirms the
     * result exists. Control: the same login verifies a Serology result someone else entered.
     */
    @Test
    void aViewerInTheResultsDepartmentWhoVerifiesElsewhereGetsTheUnknownResultsAnswer() throws Exception {
        UUID haem = resultEnteredBy(HAEM_CHEM_ENTRY);

        MvcResult unknown = verify(VIEWER_VERIFIER, UUID.randomUUID());
        MvcResult viewer = verify(VIEWER_VERIFIER, haem);
        assertThat(unknown.getResponse().getStatus()).isEqualTo(404);
        assertThat(viewer.getResponse().getStatus()).isEqualTo(404);
        assertThat(viewer.getResponse().getContentAsString())
                .isEqualTo(unknown.getResponse().getContentAsString());

        assertThat(verify(VIEWER_VERIFIER, serologyResultEnteredBy(SEROLOGY_ENTRY))
                        .getResponse()
                        .getStatus())
                .as("control: a Serology result, where it verifies")
                .isEqualTo(200);
    }

    // ---- helpers ----

    private MvcResult verify(String username, UUID resultId) throws Exception {
        return mockMvc.perform(post(VERIFY.formatted(resultId))
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + tokenFor(username)))
                .andReturn();
    }

    /** A Haem/Chem result on its own sample (one result per sample and test), entered by {@code username}. */
    private UUID resultEnteredBy(String username) {
        return resultEnteredBy(HAEM_CHEM, username);
    }

    /** The same, in Serology. */
    private UUID serologyResultEnteredBy(String username) {
        return resultEnteredBy(SEROLOGY, username);
    }

    private UUID resultEnteredBy(UUID department, String username) {
        SqlFixtures fixtures = new SqlFixtures(jdbc);
        String suffix = Long.toHexString(RANDOM.nextLong() & Long.MAX_VALUE);
        Instant receivedAt = Instant.parse("2026-11-16T13:30:00Z").plusSeconds(RANDOM.nextInt(86_400));
        UUID test = fixtures.numericTest(department, "sod" + suffix, "mmol/L");
        UUID formSchema = fixtures.formSchema(department, test, 1);
        UUID patient = fixtures.patient(patientCode());
        UUID sample = fixtures.sample(
                department,
                patient,
                "NPHRL-%06d-%04d".formatted(RANDOM.nextInt(1_000_000), RANDOM.nextInt(10_000)),
                receivedAt);
        return fixtures.qualitativeResult(department, sample, test, formSchema, receivedAt, userId(username));
    }

    private static String patientCode() {
        StringBuilder code = new StringBuilder("P-");
        for (int i = 0; i < 6; i++) {
            code.append(PATIENT_CODE_ALPHABET.charAt(RANDOM.nextInt(PATIENT_CODE_ALPHABET.length())));
        }
        return code.toString();
    }

    private record Grant(String role, UUID department) {}

    /** A test-only role holding exactly {@code permissions} (created once per database). */
    private void role(String code, boolean allDepartments, String... permissions) {
        jdbc.sql("""
                        INSERT INTO role (id, code, name, all_departments)
                        VALUES (:id, :code, 'Test role (test only)', :all)
                        ON CONFLICT (code) DO NOTHING
                        """)
                .param("id", UUID.randomUUID())
                .param("code", code)
                .param("all", allDepartments)
                .update();
        for (String permission : permissions) {
            jdbc.sql("""
                            INSERT INTO role_permission (role_id, permission_id)
                            SELECT r.id, p.id FROM role r, permission p WHERE r.code = :role AND p.code = :permission
                            ON CONFLICT DO NOTHING
                            """).param("role", code).param("permission", permission).update();
        }
    }

    /** A role login with the seed password and these grants (created once per database). */
    private void user(String username, Grant... grants) {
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
        for (Grant grant : grants) {
            jdbc.sql("""
                            INSERT INTO user_department_role (id, user_id, department_id, role_id, role_all_departments)
                            SELECT :id, :user, CAST(:department AS uuid), r.id, r.all_departments FROM role r WHERE r.code = :role
                            """)
                    .param("id", UUID.randomUUID())
                    .param("user", id)
                    .param("department", grant.department())
                    .param("role", grant.role())
                    .update();
        }
    }

    private static List<String> writes() {
        return SeparationOfDutiesTest.PLANNED_LAB_DATA_WRITES.stream()
                .map(Permission::name)
                .toList();
    }

    private static List<String> strings(JsonNode array) {
        List<String> values = new ArrayList<>();
        array.forEach(node -> values.add(node.asString()));
        return values;
    }
}
