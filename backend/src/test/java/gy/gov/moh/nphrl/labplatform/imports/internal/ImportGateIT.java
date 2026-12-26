package gy.gov.moh.nphrl.labplatform.imports.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import gy.gov.moh.nphrl.labplatform.TestcontainersConfiguration;
import gy.gov.moh.nphrl.labplatform.config.SeededDepartments;
import gy.gov.moh.nphrl.labplatform.imports.corpus.SyntheticFiles;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.NestedTestConfiguration;
import org.springframework.test.context.NestedTestConfiguration.EnclosingConfiguration;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The gate for real data at request time (main-application plan 5c (i), step S5.10a, with Erratum 2's E69): one
 * application context per case, each on its own database (each context gets its own container from
 * {@link TestcontainersConfiguration}) and closed after its case ({@link DirtiesContext}), so at most one of them runs
 * at a time.
 *
 * <ul>
 *   <li>No synthetic profile ({@code test} alone): the upload is 403 {@code imports-not-open}, nothing written.
 *   <li>{@code prod,ci}: closed the same way ({@code prod} wins, (d)).
 *   <li>{@code prod,ci} with the setting on: admitted, and its load is not synthetic.
 *   <li>{@code ci}: open, and its load synthetic.
 *   <li>{@code test} alone with the setting on (the setting on outside the synthetic profiles): admitted, and its load
 *       is not synthetic.
 * </ul>
 *
 * {@code dev} and {@code prod,dev} are answered by A27-U0's {@code SyntheticProfilesTest} on a plain
 * {@code Environment}, not as contexts (S5.10a): a context started with {@code dev} would load the developer's settings
 * file. The later import endpoints add their own gate case in the step that builds them.
 *
 * <p>Each case signs in as a Data entry login of Haem/Chem that it creates itself, with a fake password, and registers
 * the corpus's synthetic samples.
 */
@NestedTestConfiguration(EnclosingConfiguration.OVERRIDE)
class ImportGateIT {

    static final String JWT_SECRET = "fake-test-only-import-gate-jwt-secret-000000000000000000";
    static final String PASSWORD = "fake-test-only-import-gate-password";
    static final String USERNAME = "imports.gate.entry";

    /** The settings every case outside the test profile needs: a fake secret, no worker, no recovery. */
    static final String SECRET = "labplatform.security.jwt-secret=" + JWT_SECRET;

    static final String NO_WORKER = "labplatform.jobs.worker.enabled=false";
    static final String NO_RECOVERY = "labplatform.events.recovery-cron=-";
    static final String SEED_PASSWORD = "labplatform.seed.user-password=fake-test-only-import-gate-seed-password";
    static final String OPEN = ImportGate.SETTING + "=true";

    /** What each case needs: the context's own beans, a login, the corpus samples, and the upload. */
    abstract static class GateCase {

        @Autowired
        MockMvc mockMvc;

        @Autowired
        JdbcClient jdbc;

        @Autowired
        JsonMapper jsonMapper;

        @Autowired
        PasswordEncoder passwordEncoder;

        @Autowired
        Environment environment;

        @BeforeEach
        void loginAndSamples() {
            UploadFixtures.removeLoadsAndCorpusResults(jdbc);
            UploadFixtures.registerCorpusSamples(jdbc);
            dataEntryOfHaemChem();
        }

        /** A Data entry login of Haem/Chem with a fake password, created once per database. */
        void dataEntryOfHaemChem() {
            long exists = jdbc.sql("SELECT count(*) FROM app_user WHERE username = :username")
                    .param("username", USERNAME)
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
                    .param("username", USERNAME)
                    .param("hash", passwordEncoder.encode(PASSWORD))
                    .update();
            jdbc.sql("""
                            INSERT INTO user_department_role (id, user_id, department_id, role_id, role_all_departments)
                            SELECT :id, :user, :department, r.id, r.all_departments FROM role r WHERE r.code = 'DATA_ENTRY'
                            """)
                    .param("id", UUID.randomUUID())
                    .param("user", id)
                    .param("department", SeededDepartments.HAEM_CHEM_ID)
                    .update();
        }

        String token() throws Exception {
            MvcResult login = mockMvc.perform(post("/api/v1/auth/login")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(jsonMapper.writeValueAsString(Map.of("username", USERNAME, "password", PASSWORD))))
                    .andReturn();
            assertThat(login.getResponse().getStatus())
                    .as("the case's own login")
                    .isEqualTo(200);
            return jsonMapper
                    .readTree(login.getResponse().getContentAsString())
                    .get("accessToken")
                    .asString();
        }

        MvcResult uploadTheGlucoseTemplate() throws Exception {
            return uploadTheGlucoseTemplate("haem-chem");
        }

        MvcResult uploadTheGlucoseTemplate(String department) throws Exception {
            return mockMvc.perform(post("/api/v1/imports")
                            .param("department", department)
                            .param("test", "glucose")
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + token())
                            .contentType("text/csv")
                            .content(SyntheticFiles.template("glucose").bytes()))
                    .andReturn();
        }

        long loads() {
            return jdbc.sql("SELECT count(*) FROM import_batch")
                    .query(Long.class)
                    .single();
        }

        void assertClosed() throws Exception {
            long before = loads();

            MvcResult result = uploadTheGlucoseTemplate();

            assertThat(result.getResponse().getStatus()).isEqualTo(403);
            JsonNode problem = jsonMapper.readTree(result.getResponse().getContentAsString());
            assertThat(problem.get("type").asString()).isEqualTo("/problems/imports-not-open");
            assertThat(problem.get("detail").asString()).isEqualTo("Loading files is not open on this system yet.");
            assertThat(loads()).as("nothing written").isEqualTo(before);
        }

        void assertAdmitted(boolean synthetic) throws Exception {
            MvcResult result = uploadTheGlucoseTemplate();

            assertThat(result.getResponse().getStatus()).isEqualTo(201);
            UUID id = UUID.fromString(jsonMapper
                    .readTree(result.getResponse().getContentAsString())
                    .get("id")
                    .asString());
            assertThat(jdbc.sql("SELECT is_synthetic FROM import_batch WHERE id = :id")
                            .param("id", id)
                            .query(Boolean.class)
                            .single())
                    .as("is_synthetic follows the synthetic-profiles rule alone, never the gate's setting")
                    .isEqualTo(synthetic);
        }
    }

    @Nested
    @SpringBootTest(properties = {NO_WORKER})
    @AutoConfigureMockMvc
    @Import(TestcontainersConfiguration.class)
    @DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
    class NoSyntheticProfile extends GateCase {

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
    }

    @Nested
    @SpringBootTest(properties = {SECRET, SEED_PASSWORD, NO_WORKER, NO_RECOVERY})
    @ActiveProfiles({"prod", "ci"})
    @AutoConfigureMockMvc
    @Import(TestcontainersConfiguration.class)
    @DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
    class ProdAndCi extends GateCase {

        @Test
        void prodClosesTheGateThoughCiIsActive() throws Exception {
            assertThat(environment.getActiveProfiles()).containsExactlyInAnyOrder("prod", "ci");
            assertClosed();
        }
    }

    @Nested
    @SpringBootTest(properties = {SECRET, SEED_PASSWORD, NO_WORKER, NO_RECOVERY, OPEN})
    @ActiveProfiles({"prod", "ci"})
    @AutoConfigureMockMvc
    @Import(TestcontainersConfiguration.class)
    @DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
    class ProdAndCiOpened extends GateCase {

        @Test
        void theSettingAdmitsTheUploadAndItsLoadIsNotSynthetic() throws Exception {
            assertAdmitted(false);
        }
    }

    @Nested
    @SpringBootTest(properties = {SECRET, SEED_PASSWORD, NO_WORKER, NO_RECOVERY, "labplatform.jobs.purge-cron=-"})
    @ActiveProfiles("ci")
    @AutoConfigureMockMvc
    @Import(TestcontainersConfiguration.class)
    @DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
    class Ci extends GateCase {

        @Test
        void theGateIsOpenAndTheLoadIsSynthetic() throws Exception {
            assertThat(environment.getActiveProfiles()).containsExactly("ci");
            assertAdmitted(true);
        }
    }

    @Nested
    @SpringBootTest(properties = {NO_WORKER, OPEN})
    @AutoConfigureMockMvc
    @Import(TestcontainersConfiguration.class)
    @DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
    class NoSyntheticProfileOpened extends GateCase {

        @Test
        void theSettingAdmitsTheUploadAndItsLoadIsNotSynthetic() throws Exception {
            assertThat(environment.getActiveProfiles()).containsExactly("test");
            assertAdmitted(false);
        }
    }
}
