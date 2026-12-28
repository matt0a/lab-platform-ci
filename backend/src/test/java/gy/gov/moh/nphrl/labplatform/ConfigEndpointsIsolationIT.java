package gy.gov.moh.nphrl.labplatform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import gy.gov.moh.nphrl.labplatform.config.DepartmentDashboards;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Endpoint layer of the department isolation proof (plan §2.6 item 6) for the config endpoints of step S1.7,
 * written before the controllers: {@code GET /api/v1/departments}, {@code GET /api/v1/departments/{code}/tests}
 * and {@code GET /api/v1/departments/{code}/form-schema?test=}.
 *
 * <ul>
 *   <li>The department list holds only the caller's departments (both for Director and Admin).
 *   <li>A department the caller can't see answers 404 with the same body as a department that doesn't exist, so
 *       a response never confirms that a department exists. The bodies are compared without {@code instance}
 *       (fixed and path-free since the S1.8 review, so it would not differ anyway).
 *   <li>An authorised request naming another department's test answers 404 like an unknown test.
 *   <li>Stage 6, M6.9: the reference lists {@code GET /api/v1/config/organisms} and {@code GET /api/v1/config/ast-cards}
 *       belong to no department: every signed-in role sees the same body, and both need a token.
 * </ul>
 */
class ConfigEndpointsIsolationIT extends DepartmentIsolationIT {

    private static final Path CONFIG = Path.of("src/main/resources/config");

    private static final List<String> HAEM_CHEM_TESTS = List.of("creatinine", "glucose", "haemoglobin", "wbc");
    /**
     * S2.15: the tests offered for new results; the retired Dengue NS1 and HIV screen are not listed. The HIV Ag/Ab
     * ELISA from S3.13 U4a3.
     */
    private static final List<String> SEROLOGY_TESTS = List.of("dengue_igm", "hiv_elisa", "hiv_rapid", "syphilis_rpr");

    private static final List<String> RETIRED_SEROLOGY_TESTS = List.of("dengue_ns1", "hiv_screen");

    private static final JsonMapper PLAIN = JsonMapper.builder().build();

    @Autowired
    private DepartmentDashboards departmentDashboards;

    /** Glucose as the test list and the form endpoint describe it (member order does not matter). */
    private static final JsonNode GLUCOSE = PLAIN.readTree("{\"code\":\"glucose\",\"name\":\"Glucose\","
            + "\"resultType\":\"numeric\",\"unit\":\"mmol/L\",\"displayDecimals\":1,\"formSchemaVersion\":1,"
            + "\"retired\":false}");

    // ---- GET /api/v1/departments ----

    @Test
    void serologyUsersListOnlySerology() throws Exception {
        for (String user : List.of(SEROLOGY_ENTRY, SEROLOGY_HEAD)) {
            MvcResult result = getAs(user, "/api/v1/departments");

            assertThat(result.getResponse().getStatus()).isEqualTo(200);
            assertThat(json(result))
                    .as(user)
                    .isEqualTo(parse("[{\"code\":\"serology\",\"name\":\"Serology\",\"facilityRequired\":false,"
                            + "\"qcConfigured\":true}]"));
        }
    }

    /**
     * S3.6a: every listed department says whether it has QC configured (Microbiology has no {@code qc} section), from
     * the same source as the hub's {@code NOT_CONFIGURED}: {@link DepartmentDashboards#qcConfigured(UUID)}.
     */
    @Test
    void everyListedDepartmentSaysWhetherItHasQcConfigured() throws Exception {
        assertThat(qcConfiguredByCode(DIRECTOR))
                .containsExactly(Map.entry("haem-chem", true), Map.entry("micro", false), Map.entry("serology", true));
        assertThat(qcConfiguredByCode(ADMIN))
                .containsExactly(Map.entry("haem-chem", true), Map.entry("serology", true));
        for (String user : List.of(HAEM_CHEM_ENTRY, HAEM_CHEM_HEAD)) {
            assertThat(qcConfiguredByCode(user)).as(user).containsExactly(Map.entry("haem-chem", true));
        }

        JsonNode listed = json(getAs(DIRECTOR, "/api/v1/departments"));
        assertThat(listed).hasSize(3);
        for (JsonNode department : listed) {
            String code = department.get("code").asString();
            UUID id = jdbc.sql("SELECT id FROM department WHERE code = :code")
                    .param("code", code)
                    .query(UUID.class)
                    .single();
            assertThat(department.get("qcConfigured").isBoolean()).as(code).isTrue();
            assertThat(department.get("qcConfigured").booleanValue())
                    .as("%s: the same answer as the hub's rule", code)
                    .isEqualTo(departmentDashboards.qcConfigured(id));
        }
    }

    /** Department code to {@code qcConfigured}, in the order listed. */
    private Map<String, Boolean> qcConfiguredByCode(String user) throws Exception {
        Map<String, Boolean> byCode = new LinkedHashMap<>();
        for (JsonNode department : json(getAs(user, "/api/v1/departments"))) {
            JsonNode qcConfigured = department.get("qcConfigured");
            assertThat(qcConfigured.isBoolean())
                    .as("%s %s", user, department.get("code").asString())
                    .isTrue();
            byCode.put(department.get("code").asString(), qcConfigured.booleanValue());
        }
        return byCode;
    }

    @Test
    void haemChemUsersListOnlyHaemChem() throws Exception {
        for (String user : List.of(HAEM_CHEM_ENTRY, HAEM_CHEM_HEAD)) {
            JsonNode departments = json(getAs(user, "/api/v1/departments"));

            assertThat(codes(departments)).as(user).containsExactly("haem-chem");
            assertThat(departments.get(0).get("name").asString()).isEqualTo("Haematology/Chemistry");
        }
    }

    /** S3b.2: the Director lists every department, Microbiology included; the Admin not the restricted one (D54). */
    @Test
    void theDirectorListsEveryDepartmentAndTheAdminAllButMicrobiology() throws Exception {
        assertThat(codes(json(getAs(DIRECTOR, "/api/v1/departments"))))
                .containsExactly("haem-chem", "micro", "serology");
        assertThat(codes(json(getAs(ADMIN, "/api/v1/departments")))).containsExactly("haem-chem", "serology");
    }

    @Test
    void departmentsNeedAToken() throws Exception {
        MvcResult result = mockMvc.perform(get("/api/v1/departments")).andReturn();

        assertThat(result.getResponse().getStatus()).isEqualTo(401);
        assertThat(result.getResponse().getContentType()).startsWith("application/problem+json");
    }

    // ---- GET /api/v1/departments/{code}/tests ----

    @Test
    void serologyEntryGets404ForHaemChemTestsLikeAnUnknownDepartment() throws Exception {
        MvcResult foreign = getAs(SEROLOGY_ENTRY, "/api/v1/departments/haem-chem/tests");
        MvcResult unknown = getAs(SEROLOGY_ENTRY, "/api/v1/departments/microbiology/tests");

        assertNotFoundProblem(foreign, "/api/v1/departments/haem-chem/tests");
        assertNotFoundProblem(unknown, "/api/v1/departments/microbiology/tests");
        assertThat(withoutInstance(foreign)).isEqualTo(withoutInstance(unknown));
        assertThat(foreign.getResponse().getContentAsString())
                .doesNotContain("glucose")
                .doesNotContain("Haematology");
    }

    @Test
    void haemChemEntryGets404ForSerologyTests() throws Exception {
        assertNotFoundProblem(
                getAs(HAEM_CHEM_ENTRY, "/api/v1/departments/serology/tests"), "/api/v1/departments/serology/tests");
    }

    @Test
    void usersListTheTestsOfTheirOwnDepartment() throws Exception {
        JsonNode serology = json(getAs(SEROLOGY_ENTRY, "/api/v1/departments/serology/tests"));
        JsonNode haemChem = json(getAs(HAEM_CHEM_HEAD, "/api/v1/departments/haem-chem/tests"));

        assertThat(codes(serology)).containsExactlyElementsOf(SEROLOGY_TESTS);
        assertThat(codes(haemChem)).containsExactlyElementsOf(HAEM_CHEM_TESTS);
    }

    @ParameterizedTest
    @ValueSource(strings = {DIRECTOR, ADMIN})
    void directorAndAdminListTheTestsOfBothDepartments(String user) throws Exception {
        assertThat(codes(json(getAs(user, "/api/v1/departments/haem-chem/tests"))))
                .containsExactlyElementsOf(HAEM_CHEM_TESTS);
        assertThat(codes(json(getAs(user, "/api/v1/departments/serology/tests"))))
                .containsExactlyElementsOf(SEROLOGY_TESTS);
    }

    @Test
    void testListCarriesTheTypedMetadata() throws Exception {
        JsonNode haemChem = json(getAs(HAEM_CHEM_ENTRY, "/api/v1/departments/haem-chem/tests"));
        JsonNode serology = json(getAs(SEROLOGY_ENTRY, "/api/v1/departments/serology/tests"));

        assertThat(byCode(haemChem, "glucose")).isEqualTo(GLUCOSE);
        assertThat(byCode(haemChem, "wbc").get("unit").asString()).isEqualTo("×10⁹/L");
        assertThat(byCode(haemChem, "creatinine").get("displayDecimals").asInt())
                .isEqualTo(2);
        assertThat(byCode(serology, "dengue_igm"))
                .isEqualTo(parse("{\"code\":\"dengue_igm\",\"name\":\"Dengue IgM ELISA\","
                        + "\"resultType\":\"qualitative\",\"unit\":null,\"displayDecimals\":null,"
                        + "\"formSchemaVersion\":1,\"retired\":false}"));
        assertThat(byCode(serology, "hiv_rapid").get("name").asString()).isEqualTo("HIV rapid test");
    }

    /**
     * S2.15: a retired test is never offered (the test list is for entry and filters), but its form is still answered,
     * marked retired, so stored results keep their labels; another department's user still gets 404 for it.
     */
    @Test
    void retiredTestsAreNotListedButTheirFormsStillDescribeStoredResults() throws Exception {
        for (String user : List.of(SEROLOGY_ENTRY, SEROLOGY_HEAD, DIRECTOR, ADMIN)) {
            JsonNode listed = json(getAs(user, "/api/v1/departments/serology/tests"));
            assertThat(codes(listed)).as(user).doesNotContainAnyElementsOf(RETIRED_SEROLOGY_TESTS);
            listed.forEach(test -> assertThat(test.get("retired").asBoolean()).isFalse());
        }

        JsonNode dengue = json(getAs(SEROLOGY_ENTRY, "/api/v1/departments/serology/form-schema?test=dengue_ns1"));
        assertThat(dengue.get("test"))
                .isEqualTo(parse("{\"code\":\"dengue_ns1\",\"name\":\"Dengue NS1 antigen\","
                        + "\"resultType\":\"qualitative\",\"unit\":null,\"displayDecimals\":null,"
                        + "\"formSchemaVersion\":2,\"retired\":true}"));
        assertThat(dengue.get("version").asInt()).isEqualTo(2);
        assertThat(dengue.get("schema")).isEqualTo(readConfig("forms/serology/dengue_ns1.v2.schema.json"));
        JsonNode hiv = json(getAs(SEROLOGY_HEAD, "/api/v1/departments/serology/form-schema?test=hiv_screen"));
        assertThat(hiv.at("/test/retired").asBoolean()).isTrue();
        assertThat(hiv.get("schema")).isEqualTo(readConfig("forms/serology/hiv_screen.v1.schema.json"));

        assertNotFoundProblem(
                getAs(HAEM_CHEM_ENTRY, "/api/v1/departments/serology/form-schema?test=dengue_ns1"),
                "/api/v1/departments/serology/form-schema");
    }

    /** Rows another test inserted directly (not in the config files) are not offered as tests. */
    @Test
    void testsThatAreNotConfiguredAreNotListed() throws Exception {
        DepartmentRows rows = departmentRows(SEROLOGY);
        String code = jdbc.sql("SELECT code FROM test_definition WHERE id = :id")
                .param("id", rows.testDefinitionId())
                .query(String.class)
                .single();

        assertThat(codes(json(getAs(SEROLOGY_ENTRY, "/api/v1/departments/serology/tests"))))
                .doesNotContain(code)
                .containsExactlyElementsOf(SEROLOGY_TESTS);
        assertNotFoundProblem(
                getAs(SEROLOGY_ENTRY, "/api/v1/departments/serology/form-schema?test=" + code),
                "/api/v1/departments/serology/form-schema");
    }

    // ---- GET /api/v1/departments/{code}/form-schema?test= ----

    /**
     * Main-application plan M4.5b, rule 5: {@code DepartmentConfigService}'s one problem property, the test-missing
     * {@code errors}, had no test. A missing or empty test code answers 400 with exactly one field error.
     */
    @Test
    void aFormReadWithoutATestCodeAnswers400WithExactlyOneFieldError() throws Exception {
        for (String path :
                List.of("/api/v1/departments/serology/form-schema?test=", "/api/v1/departments/serology/form-schema")) {
            MvcResult result = getAs(SEROLOGY_ENTRY, path);

            assertThat(result.getResponse().getStatus()).as(path).isEqualTo(400);
            JsonNode problem = json(result);
            assertThat(problem.get("errors"))
                    .as(path)
                    .isEqualTo(parse("[{\"field\":\"test\",\"message\":\"Choose a test.\"}]"));
            assertThat(problem.get("status").asInt()).as(path).isEqualTo(400);
        }
    }

    @Test
    void serologyEntryGets404ForAHaemChemFormSchemaLikeAnUnknownDepartment() throws Exception {
        MvcResult foreign = getAs(SEROLOGY_ENTRY, "/api/v1/departments/haem-chem/form-schema?test=glucose");
        MvcResult unknown = getAs(SEROLOGY_ENTRY, "/api/v1/departments/microbiology/form-schema?test=glucose");

        assertNotFoundProblem(foreign, "/api/v1/departments/haem-chem/form-schema");
        assertNotFoundProblem(unknown, "/api/v1/departments/microbiology/form-schema");
        assertThat(withoutInstance(foreign)).isEqualTo(withoutInstance(unknown));
        assertThat(withoutInstance(foreign))
                .as("the same body as the tests endpoint")
                .isEqualTo(withoutInstance(getAs(SEROLOGY_ENTRY, "/api/v1/departments/haem-chem/tests")));
        assertThat(foreign.getResponse().getContentAsString()).doesNotContain("mmol");
    }

    /** An authorised Serology request that names a Haem/Chem test code: 404, the same as an unknown test. */
    @Test
    void aHaemChemTestCodeInTheSerologyDepartmentIsNotFound() throws Exception {
        MvcResult foreignTest = getAs(SEROLOGY_ENTRY, "/api/v1/departments/serology/form-schema?test=glucose");
        MvcResult unknownTest = getAs(SEROLOGY_ENTRY, "/api/v1/departments/serology/form-schema?test=no_such_test");

        assertNotFoundProblem(foreignTest, "/api/v1/departments/serology/form-schema");
        assertNotFoundProblem(unknownTest, "/api/v1/departments/serology/form-schema");
        assertThat(json(foreignTest)).isEqualTo(json(unknownTest));
        assertThat(foreignTest.getResponse().getContentAsString()).doesNotContain("mmol");
    }

    @Test
    void formSchemaReturnsTheCurrentVersionWithSchemaLayoutAndTestMetadata() throws Exception {
        JsonNode body = json(getAs(HAEM_CHEM_ENTRY, "/api/v1/departments/haem-chem/form-schema?test=glucose"));

        assertThat(body.propertyNames()).containsExactlyInAnyOrder("department", "test", "version", "schema", "ui");
        assertThat(body.get("department").asString()).isEqualTo("haem-chem");
        assertThat(body.get("version").asInt()).isEqualTo(1);
        assertThat(body.get("test")).isEqualTo(GLUCOSE);
        assertThat(body.get("schema")).isEqualTo(readConfig("forms/haem-chem/glucose.v1.schema.json"));
        assertThat(body.get("ui")).isEqualTo(readConfig("forms/haem-chem/glucose.v1.ui.json"));
    }

    @ParameterizedTest
    @ValueSource(strings = {DIRECTOR, ADMIN})
    void directorAndAdminReadFormSchemasOfBothDepartments(String user) throws Exception {
        JsonNode glucose = json(getAs(user, "/api/v1/departments/haem-chem/form-schema?test=glucose"));
        JsonNode dengue = json(getAs(user, "/api/v1/departments/serology/form-schema?test=dengue_igm"));

        assertThat(glucose.at("/test/code").asString()).isEqualTo("glucose");
        assertThat(dengue.at("/test/code").asString()).isEqualTo("dengue_igm");
        assertThat(dengue.get("version").asInt()).isEqualTo(1);
        assertThat(dengue.get("schema")).isEqualTo(readConfig("forms/serology/dengue_igm.v1.schema.json"));
        assertThat(dengue.get("ui")).isEqualTo(readConfig("forms/serology/dengue_igm.v1.ui.json"));
    }

    @Test
    void serologyEntryReadsEachSerologyFormSchema() throws Exception {
        for (String test : SEROLOGY_TESTS) {
            MvcResult result = getAs(SEROLOGY_ENTRY, "/api/v1/departments/serology/form-schema?test=" + test);

            assertThat(result.getResponse().getStatus()).as(test).isEqualTo(200);
            // S2.15: every test offered now is at version 1.
            assertThat(json(result).get("schema")).isEqualTo(readConfig("forms/serology/" + test + ".v1.schema.json"));
            assertThat(json(result).at("/test/retired").asBoolean()).isFalse();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"<absent>", "", " "})
    void aMissingTestIsAFieldError(String test) throws Exception {
        var request = get("/api/v1/departments/serology/form-schema")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + tokenFor(SEROLOGY_ENTRY));
        if (!test.equals("<absent>")) {
            request.param("test", test);
        }
        MvcResult result = mockMvc.perform(request).andReturn();

        assertThat(result.getResponse().getStatus()).isEqualTo(400);
        assertThat(result.getResponse().getContentType()).startsWith("application/problem+json");
        JsonNode errors = json(result).get("errors");
        assertThat(errors).hasSize(1);
        assertThat(errors.get(0).get("field").asString()).isEqualTo("test");
        assertThat(errors.get(0).get("message").asString()).isNotBlank();
    }

    /** The department is checked before the query parameter: a foreign department is 404 even without a test. */
    @Test
    void aForeignDepartmentIsNotFoundEvenWithoutATest() throws Exception {
        assertNotFoundProblem(
                getAs(SEROLOGY_ENTRY, "/api/v1/departments/haem-chem/form-schema"),
                "/api/v1/departments/haem-chem/form-schema");
    }

    // ---- GET /api/v1/config/organisms and /api/v1/config/ast-cards (stage 6, M6.9) ----

    /**
     * Main-application plan, stage 6, M6.9: the organism list and the susceptibility cards are reference data, owned by
     * no department, so every signed-in role sees the same body whatever its departments, the test-only mixed reader
     * (Data entry in Serology, QC reading only in Haem/Chem) included: no department grant narrows them.
     */
    @ParameterizedTest
    @ValueSource(strings = {"/api/v1/config/organisms", "/api/v1/config/ast-cards"})
    void everySignedInRoleSeesTheSameReferenceList(String path) throws Exception {
        MvcResult director = getAs(DIRECTOR, path);
        assertThat(director.getResponse().getStatus()).isEqualTo(200);
        JsonNode expected = json(director);
        assertThat(expected.isObject()).isTrue();
        // Register item 177 (a): a holder of the quality assurance role and a login with no department too.
        gy.gov.moh.nphrl.labplatform.testsupport.ReferenceListReaders.ensure(jdbc, SEED_PASSWORD);
        for (String user : List.of(
                ADMIN,
                HAEM_CHEM_HEAD,
                HAEM_CHEM_ENTRY,
                SEROLOGY_HEAD,
                SEROLOGY_ENTRY,
                "micro.head",
                "micro.entry",
                mixedReaderUsername(),
                gy.gov.moh.nphrl.labplatform.testsupport.ReferenceListReaders.QUALITY_ASSURANCE,
                gy.gov.moh.nphrl.labplatform.testsupport.ReferenceListReaders.NO_DEPARTMENT)) {
            MvcResult result = getAs(user, path);
            assertThat(result.getResponse().getStatus()).as(user).isEqualTo(200);
            assertThat(json(result))
                    .as("%s: the same body as the Director's", user)
                    .isEqualTo(expected);
        }
    }

    /** The test-only mixed reader of {@link #mixedReaderToken()}, created on first use, as a username. */
    private String mixedReaderUsername() throws Exception {
        mixedReaderToken();
        return MIXED_READER;
    }

    @Test
    void configEndpointsNeedAToken() throws Exception {
        for (String path : List.of(
                "/api/v1/departments/serology/tests",
                "/api/v1/departments/serology/form-schema?test=hiv_rapid",
                "/api/v1/config/organisms",
                "/api/v1/config/ast-cards")) {
            assertThat(mockMvc.perform(get(path)).andReturn().getResponse().getStatus())
                    .as(path)
                    .isEqualTo(401);
        }
    }

    // ---- department-specific permission (service check, not the coarse @PreAuthorize gate) ----

    /**
     * A synthetic user who reads results in Serology and can see Haem/Chem, but only with QC_READ there. The coarse
     * gate passes (RESULT_READ in some department), so only {@code requireDepartment} stands between them and
     * Haem/Chem's configuration. The cache is warmed by the Director first, so a cached department must still be
     * refused.
     */
    @Test
    void aVisibleDepartmentWithoutResultReadThereIs403EvenWhenCached() throws Exception {
        assertThat(getAs(DIRECTOR, "/api/v1/departments/haem-chem/tests")
                        .getResponse()
                        .getStatus())
                .isEqualTo(200);
        assertThat(getAs(DIRECTOR, "/api/v1/departments/haem-chem/form-schema?test=glucose")
                        .getResponse()
                        .getStatus())
                .isEqualTo(200);
        String token = mixedReaderToken();

        for (String path : List.of(
                "/api/v1/departments/haem-chem/tests", "/api/v1/departments/haem-chem/form-schema?test=glucose")) {
            MvcResult result = getWithToken(token, path);
            assertThat(result.getResponse().getStatus()).as(path).isEqualTo(403);
            assertThat(result.getResponse().getContentType()).startsWith("application/problem+json");
            JsonNode body = json(result);
            assertThat(body.get("status").asInt()).isEqualTo(403);
            assertThat(body.get("title").asString()).isEqualTo("Forbidden");
            assertThat(result.getResponse().getContentAsString())
                    .doesNotContain("glucose\"")
                    .doesNotContain("mmol")
                    .doesNotContain("haem-chem");
        }
        assertThat(codes(json(getWithToken(token, "/api/v1/departments/serology/tests"))))
                .containsExactlyElementsOf(SEROLOGY_TESTS);
        assertThat(codes(json(getWithToken(token, "/api/v1/departments"))))
                .as("both departments are visible to this user")
                .containsExactly("haem-chem", "serology");
    }

    /** Users who cannot see the department still get the 404 that an unknown department gets (not 403). */
    @Test
    void usersWithoutVisibilityStillGetTheUnknownDepartment404AfterTheCacheIsWarm() throws Exception {
        getAs(DIRECTOR, "/api/v1/departments/haem-chem/tests");

        MvcResult foreign = getAs(SEROLOGY_ENTRY, "/api/v1/departments/haem-chem/tests");
        MvcResult unknown = getAs(SEROLOGY_ENTRY, "/api/v1/departments/microbiology/tests");

        assertNotFoundProblem(foreign, "/api/v1/departments/haem-chem/tests");
        assertThat(withoutInstance(foreign)).isEqualTo(withoutInstance(unknown));
    }

    private static final String MIXED_READER = "mixed.reader";

    /**
     * Creates (once per database) a test-only role {@code TEST_QC_READER} holding only QC_READ and the user
     * {@code mixed.reader} with Data entry in Serology and that role in Haem/Chem; returns a real access token.
     */
    private String mixedReaderToken() throws Exception {
        jdbc.sql("""
                        INSERT INTO role (id, code, name, all_departments)
                        VALUES (:id, 'TEST_QC_READER', 'QC reader (test only)', false)
                        ON CONFLICT (code) DO NOTHING
                        """).param("id", java.util.UUID.randomUUID()).update();
        java.util.UUID role = jdbc.sql("SELECT id FROM role WHERE code = 'TEST_QC_READER'")
                .query(java.util.UUID.class)
                .single();
        jdbc.sql("""
                        INSERT INTO role_permission (role_id, permission_id)
                        SELECT :role, id FROM permission WHERE code = 'QC_READ'
                        ON CONFLICT DO NOTHING
                        """).param("role", role).update();
        jdbc.sql("""
                        INSERT INTO app_user (id, username, password_hash, display_name, enabled, created_at)
                        VALUES (:id, :username, :hash, 'Mixed-permission reader (test only)', true, now())
                        ON CONFLICT (username) DO NOTHING
                        """)
                .param("id", java.util.UUID.randomUUID())
                .param("username", MIXED_READER)
                .param(
                        "hash",
                        new org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder().encode(SEED_PASSWORD))
                .update();
        java.util.UUID user = userId(MIXED_READER);
        grant(user, SEROLOGY, "DATA_ENTRY");
        grant(user, HAEM_CHEM, "TEST_QC_READER");
        return login(MIXED_READER, SEED_PASSWORD);
    }

    private void grant(java.util.UUID user, java.util.UUID department, String roleCode) {
        jdbc.sql("""
                        INSERT INTO user_department_role (id, user_id, department_id, role_id, role_all_departments)
                        SELECT :id, :user, :department, r.id, r.all_departments FROM role r WHERE r.code = :role
                        ON CONFLICT DO NOTHING
                        """)
                .param("id", java.util.UUID.randomUUID())
                .param("user", user)
                .param("department", department)
                .param("role", roleCode)
                .update();
    }

    // ---- helpers ----

    private void assertNotFoundProblem(MvcResult result, String path) throws Exception {
        assertThat(result.getResponse().getStatus()).as(path).isEqualTo(404);
        assertThat(result.getResponse().getContentType()).startsWith("application/problem+json");
        JsonNode body = json(result);
        assertThat(body.get("status").asInt()).isEqualTo(404);
        assertThat(body.get("title").asString()).isEqualTo("Not Found");
        // A fixed, path-free instance (S1.8 review: a request path can contain an accession number).
        assertThat(body.get("instance").asString()).as(path).isEqualTo("/");
    }

    private JsonNode withoutInstance(MvcResult result) throws Exception {
        ObjectNode body = (ObjectNode) json(result);
        body.remove("instance");
        return body;
    }

    private static List<String> codes(JsonNode array) {
        List<String> codes = new ArrayList<>();
        array.forEach(item -> codes.add(item.get("code").asString()));
        return codes;
    }

    private static JsonNode byCode(JsonNode array, String code) {
        for (JsonNode item : array) {
            if (item.get("code").asString().equals(code)) {
                return item;
            }
        }
        throw new AssertionError("no entry " + code);
    }

    private static JsonNode parse(String json) {
        return PLAIN.readTree(json);
    }

    private JsonNode readConfig(String file) throws IOException {
        return jsonMapper.readTree(Files.readString(CONFIG.resolve(file)));
    }
}
