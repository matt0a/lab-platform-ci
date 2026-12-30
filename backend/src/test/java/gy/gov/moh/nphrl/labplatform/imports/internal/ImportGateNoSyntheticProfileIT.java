package gy.gov.moh.nphrl.labplatform.imports.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import gy.gov.moh.nphrl.labplatform.config.SealedFixtureDepartment;
import gy.gov.moh.nphrl.labplatform.config.SeededDepartments;
import gy.gov.moh.nphrl.labplatform.identity.internal.AccessContextBuilder;
import gy.gov.moh.nphrl.labplatform.identity.internal.IdentityLookup;
import gy.gov.moh.nphrl.labplatform.imports.corpus.SyntheticFiles;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The gate with no synthetic profile ({@code test} alone): closed (S5.10a); see {@link ImportGateCase}. With the sealed
 * tier's fixture department in the import catalog ({@link SealedFixtureDepartment}, inserted into this context's own
 * database only), so that its case shows the gate asked after the department checks for a sealed department too.
 */
@SpringBootTest
@Import(SealedFixtureDepartment.InTheImportCatalog.class)
class ImportGateNoSyntheticProfileIT extends ImportGateCase {

    /**
     * E93's sealed caller (Erratum 4, closing paragraph; Erratum 5, E145 (a)): the Data entry role in
     * Haematology/Chemistry and the Director's all-departments grant, which carries no import permission. A role-style
     * login with the case's fake password.
     */
    static final String SEALED_CALLER = "imports.gate.sealedcaller";

    @Autowired
    IdentityLookup identityLookup;

    @Autowired
    AccessContextBuilder accessContexts;

    @Test
    void theUploadIsRefusedBeforeAnythingIsReadOrWritten() throws Exception {
        assertThat(environment.getActiveProfiles()).containsExactly("test");
        assertClosed();
    }

    /** E102 New (15): the gate comes after the department checks, so it tells nothing of an unknown department. */
    @Test
    void aDepartmentTheCallerCannotKnowIsStillTheUnknownDepartment() throws Exception {
        long before = loads();

        MvcResult result = uploadTheGlucoseTemplate("no-such-department");

        assertThat(result.getResponse().getStatus()).isEqualTo(404);
        JsonNode problem = jsonMapper.readTree(result.getResponse().getContentAsString());
        assertThat(problem.get("detail").asString()).isEqualTo("Department not found.");
        assertThat(loads()).isEqualTo(before);
    }

    /**
     * E93 New (1), E102 New (15), register item 137, strengthened by register item 173 (a) (Erratum 5, E145 (a)): with
     * the gate closed, E93's sealed caller, who knows every unsealed department through the Director's grant, is still
     * answered for the sealed department as for an unknown code, body for body, not with a 403: the gate and the import
     * permissions are asked after {@code knowsDepartment}. <b>The contrast:</b> the same caller for the restricted but
     * unsealed Microbiology, which it knows without an import permission there, gets the standard 403, not the gate's
     * {@code imports-not-open}: so the 404 is the sealed tier's, not the caller's want of grants.
     */
    @Test
    void aSealedDepartmentIsStillTheUnknownDepartmentWithTheGateClosed() throws Exception {
        SealedFixtureDepartment.insert(jdbc);
        sealedCaller();
        identityLookup.evictAll();
        accessContexts.evictDepartments();
        String token = tokenOf(SEALED_CALLER);
        long before = loads();
        long audits = stagedAuditRows();

        MvcResult sealed = upload(token, SealedFixtureDepartment.CODE, "glucose");
        MvcResult unknown = upload(token, "no-such-department", "glucose");
        MvcResult micro = upload(token, "micro", "culture");

        assertThat(sealed.getResponse().getStatus()).isEqualTo(404);
        assertThat(withoutInstance(sealed)).isEqualTo(withoutInstance(unknown));
        assertThat(sealed.getResponse().getContentType())
                .isEqualTo(unknown.getResponse().getContentType());
        assertThat(sealed.getResponse().getContentAsString()).doesNotContain(SealedFixtureDepartment.CODE);
        assertThat(micro.getResponse().getStatus())
                .as("Microbiology is known to the sealed caller through the Director's grant")
                .isEqualTo(403);
        JsonNode microProblem = jsonMapper.readTree(micro.getResponse().getContentAsString());
        assertThat(microProblem.path("type").asString())
                .as("the standard 403, not the gate's")
                .isNotEqualTo("/problems/imports-not-open");
        assertThat(withoutInstance(micro)).isNotEqualTo(withoutInstance(unknown));
        assertThat(loads()).isEqualTo(before);
        assertThat(stagedAuditRows())
                .as("privacy review round 1, note 8: no audit row")
                .isEqualTo(audits);
    }

    /**
     * S5.10d: the list of a department the caller may load into is closed too, after the department checks: a code that
     * names no department keeps its 404.
     */
    @Test
    void theListOfLoadsIsClosedAfterTheDepartmentChecks() throws Exception {
        String token = token();

        MvcResult closed = getWith(token, "/api/v1/imports?department=haem-chem");
        MvcResult unknown = getWith(token, "/api/v1/imports?department=no-such-department");

        assertNotOpen(closed);
        assertThat(jsonMapper
                        .readTree(closed.getResponse().getContentAsString())
                        .has("items"))
                .isFalse();
        assertThat(unknown.getResponse().getStatus()).isEqualTo(404);
    }

    /**
     * S5.10l (Erratum 5, E136): with imports closed, the caller's own load is not shown, and an unknown id keeps its 404:
     * the gate is asked after the lookup.
     */
    @Test
    void oneLoadIsClosedAfterTheLookup() throws Exception {
        UUID load = aLoadOfTheCaller();
        String token = token();

        assertNotOpen(getWith(token, "/api/v1/imports/" + load));
        assertThat(getWith(token, "/api/v1/imports/" + UUID.randomUUID())
                        .getResponse()
                        .getStatus())
                .isEqualTo(404);
    }

    /** A staged load of Haem/Chem by this class's login, written by SQL: no upload is admitted here. */
    private UUID aLoadOfTheCaller() {
        UUID caller = jdbc.sql("SELECT id FROM app_user WHERE username = :username")
                .param("username", USERNAME)
                .query(UUID.class)
                .single();
        return UploadFixtures.load(jdbc, SeededDepartments.HAEM_CHEM_ID, caller, "STAGED", Instant.now());
    }

    /** The gate's one answer: 403 {@code imports-not-open}. */
    private void assertNotOpen(MvcResult result) throws Exception {
        assertThat(result.getResponse().getStatus()).isEqualTo(403);
        assertThat(jsonMapper
                        .readTree(result.getResponse().getContentAsString())
                        .get("type")
                        .asString())
                .isEqualTo("/problems/imports-not-open");
    }

    private MvcResult getWith(String token, String path) throws Exception {
        return mockMvc.perform(get(path).header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andReturn();
    }

    /** E93's sealed caller, created once per database: Data entry in Haem/Chem and the Director's grant. */
    private void sealedCaller() {
        long exists = jdbc.sql("SELECT count(*) FROM app_user WHERE username = :username")
                .param("username", SEALED_CALLER)
                .query(Long.class)
                .single();
        if (exists > 0) {
            return;
        }
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO app_user (id, username, password_hash, display_name, enabled, created_at)
                        VALUES (:id, :username, :hash, 'Synthetic test login', true, now())
                        """)
                .param("id", id)
                .param("username", SEALED_CALLER)
                .param(
                        "hash",
                        passwordEncoder
                                .getIfAvailable(BCryptPasswordEncoder::new)
                                .encode(PASSWORD))
                .update();
        jdbc.sql("""
                        INSERT INTO user_department_role (id, user_id, department_id, role_id, role_all_departments)
                        SELECT :id, :user, :department, r.id, r.all_departments FROM role r WHERE r.code = 'DATA_ENTRY'
                        """)
                .param("id", UUID.randomUUID())
                .param("user", id)
                .param("department", SeededDepartments.HAEM_CHEM_ID)
                .update();
        jdbc.sql("""
                        INSERT INTO user_department_role (id, user_id, department_id, role_id, role_all_departments)
                        SELECT :id, :user, NULL, r.id, r.all_departments FROM role r WHERE r.code = 'DIRECTOR'
                        """).param("id", UUID.randomUUID()).param("user", id).update();
    }

    /** A token from the local sign-in ({@code test} alone: the local identity mode). */
    private String tokenOf(String username) throws Exception {
        MvcResult login = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(Map.of("username", username, "password", PASSWORD))))
                .andReturn();
        assertThat(login.getResponse().getStatus()).as("the case's own login").isEqualTo(200);
        return jsonMapper
                .readTree(login.getResponse().getContentAsString())
                .get("accessToken")
                .asString();
    }

    private MvcResult upload(String token, String department, String test) throws Exception {
        return mockMvc.perform(post("/api/v1/imports")
                        .param("department", department)
                        .param("test", test)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType("text/csv")
                        .content(SyntheticFiles.template("glucose").bytes()))
                .andReturn();
    }

    private long stagedAuditRows() {
        return jdbc.sql("SELECT count(*) FROM audit_event WHERE action = 'IMPORT_BATCH_STAGED'")
                .query(Long.class)
                .single();
    }

    private JsonNode withoutInstance(MvcResult result) throws Exception {
        ObjectNode body = (ObjectNode) jsonMapper.readTree(result.getResponse().getContentAsString());
        body.remove("instance");
        return body;
    }
}
