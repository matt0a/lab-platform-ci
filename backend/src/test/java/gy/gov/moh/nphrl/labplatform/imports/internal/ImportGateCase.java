package gy.gov.moh.nphrl.labplatform.imports.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import gy.gov.moh.nphrl.labplatform.TestcontainersConfiguration;
import gy.gov.moh.nphrl.labplatform.config.SeededDepartments;
import gy.gov.moh.nphrl.labplatform.identity.internal.NoServletSessionExtension;
import gy.gov.moh.nphrl.labplatform.identity.internal.NoServletSessionMockMvc;
import gy.gov.moh.nphrl.labplatform.imports.corpus.SyntheticFiles;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcPrint;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The shared part of the gate's five context tests (main-application plan 5c (i), step S5.10a, with Erratum 2's E69;
 * split into five top-level classes after the code review of unit S5-U4a, round 1, suggestion 4, so that a run naming
 * classes can select each one). Its name does not end in {@code IT}, so no run selects it on its own.
 *
 * <ul>
 *   <li>{@code ImportGateNoSyntheticProfileIT} ({@code test} alone): the upload is 403 {@code imports-not-open},
 *       nothing written; a code that names no department is still the unknown department's 404.
 *   <li>{@code ImportGateProdAndCiIT} ({@code test,prod,ci}): closed the same way ({@code prod} wins, (d)).
 *   <li>{@code ImportGateProdAndCiOpenedIT} ({@code test,prod,ci} with the setting on): admitted, and its load is not
 *       synthetic.
 *   <li>{@code ImportGateCiIT} ({@code test,ci}): open, and its load synthetic.
 *   <li>{@code ImportGateNoSyntheticProfileOpenedIT} ({@code test} alone with the setting on): admitted, and its load
 *       is not synthetic.
 * </ul>
 *
 * Each context runs beside Surefire's and Failsafe's {@code test} profile, as the plan says (review round 1, suggestion
 * 3), so {@code application-test.yaml} supplies the fake signing key, the worker and the recovery switched off and the
 * other test settings. The gate's answer and {@code is_synthetic} do not depend on {@code test}: both ask
 * {@code SyntheticProfiles.allow} ({@code (dev | demo | ci) & !prod}), which does not name it. One thing does: the
 * purge and retention guards ({@code PurgeSwitchGuard}, {@code RetentionSwitchGuard}) refuse a start whose purge or
 * retention schedule is {@code -} unless the active profiles are exactly {@code test} or exactly {@code ci}, and
 * {@code application-test.yaml} sets both to {@code -}; so the mixed sets give both schedules back their defaults
 * ({@link #DAILY_PURGE}, {@link #DAILY_RETENTION}), as a deployment has them.
 *
 * <p>{@code dev} and {@code prod,dev} are answered by A27-U0's {@code SyntheticProfilesTest} on a plain
 * {@code Environment}, not as contexts (S5.10a): a context started with {@code dev} would load the developer's settings
 * file. Each context gets its own database (each context gets its own container from
 * {@link TestcontainersConfiguration}) and is closed after its class ({@link DirtiesContext}), so at most one of them
 * runs at a time. Each case uses a Data entry login of Haem/Chem that it creates itself, with a fake password, and
 * registers the corpus's synthetic samples.
 *
 * <p><b>The identity mode</b> (main-application plan M3.9, merged into this unit with M3-U4): {@code local} is refused
 * unless every active profile is {@code dev}, {@code demo}, {@code ci} or {@code test}, so the two {@code test,prod,ci}
 * contexts state {@code oidc} with placeholder provider settings ({@link #OIDC_MODE} and the constants after it). In
 * that mode no password is checked and no password encoder exists, so their cases take a token signed by the
 * platform's own signer ({@link #token()}); the three other contexts sign in as before.
 */
// No request is printed when a case fails: its headers carry the case's bearer token (register item 189 (x)).
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@Import({TestcontainersConfiguration.class, NoServletSessionMockMvc.class})
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
// Main-application plan M3.11: no servlet session in any run of these contexts (merge of the design branch into
// M3-U4a).
@ExtendWith(NoServletSessionExtension.class)
abstract class ImportGateCase {

    static final String PASSWORD = "fake-test-only-import-gate-password";
    static final String USERNAME = "imports.gate.entry";

    /**
     * Two more Data entry logins of Haem/Chem, for the cases that need different people (S5.10q: one upload slot per
     * person): created on first use, with the same fake password.
     */
    static final String SECOND_USERNAME = "imports.gate.entry.second";

    static final String THIRD_USERNAME = "imports.gate.entry.third";

    static final String OPEN = ImportGate.SETTING + "=true";

    /** The purge's default schedule (03:30 Guyana time), for a mixed set of profiles, in which {@code -} is refused. */
    static final String DAILY_PURGE = "labplatform.jobs.purge-cron=0 30 3 * * *";

    /** The retention job's default schedule (03:45 Guyana time), for the same reason. */
    static final String DAILY_RETENTION = "labplatform.retention.cron=0 45 3 * * *";

    /*
     * The identity mode of a context with prod among its profiles (main-application plan M3.9, section 5a (a)): local
     * is refused unless every active profile is dev, demo, ci or test, so such a context states oidc with the
     * placeholder provider settings of testsupport.IdentityModeArguments (the .invalid domain names nothing real) and an
     * empty seed password, which oidc requires. The values are repeated here because an annotation takes constants.
     */
    static final String OIDC_MODE = "labplatform.identity.mode=oidc";
    static final String NO_SEED_PASSWORD = "labplatform.seed.user-password=";
    static final String OIDC_ISSUER = "labplatform.identity.oidc.issuer-uri=https://idp.invalid/realms/synthetic";
    static final String OIDC_CLIENT = "labplatform.identity.oidc.client-id=lab-platform-synthetic";
    static final String OIDC_ORIGIN = "labplatform.identity.oidc.public-origin=https://labs.invalid";
    static final String OIDC_FRESH =
            "labplatform.identity.oidc.fresh-authentication-verification=SYNTHETIC-CHECKLIST-ITEM";
    static final String OIDC_LOGOUT = "labplatform.identity.oidc.logout-style=none";

    /**
     * What a context with prod among its profiles states (main-application plan M4.31b): prod makes it a real
     * installation, and the tests' own word, synthetic, would contradict it and be refused. It is stated by the tests'
     * own name (M4.33d), which application-test.yaml hands to the installation's setting, never by that setting itself.
     */
    static final String REAL_INSTALLATION = "labplatform.test.installation=real";

    /** The platform's own access tokens' issuer and audience ({@code identity.internal.TokenConfiguration}). */
    private static final String TOKEN_ISSUER = "nphrl-lab-platform";

    private static final String TOKEN_AUDIENCE = "nphrl-lab-platform-api";

    @Autowired
    MockMvc mockMvc;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    JsonMapper jsonMapper;

    /** The application's encoder in the local mode; none exists in the oidc mode (M3.9). */
    @Autowired
    ObjectProvider<PasswordEncoder> passwordEncoder;

    /** The platform's own token signer, present in both modes. */
    @Autowired
    JwtEncoder accessTokenEncoder;

    @Autowired
    Environment environment;

    /** The uploads counted per person (S5.10t): forgotten before each case, never the slots' holds or permits. */
    @Autowired
    UploadCounts uploadCounts;

    @BeforeEach
    void loginAndSamples() {
        UploadFixtures.removeLoadsAndCorpusResults(jdbc);
        uploadCounts.forgetAll();
        UploadFixtures.registerCorpusSamples(jdbc);
        dataEntryOfHaemChem();
    }

    /** A Data entry login of Haem/Chem with a fake password, created once per database. */
    void dataEntryOfHaemChem() {
        dataEntryOfHaemChem(USERNAME);
    }

    /** As {@link #dataEntryOfHaemChem()}, for the login {@code username}. */
    void dataEntryOfHaemChem(String username) {
        long exists = jdbc.sql("SELECT count(*) FROM app_user WHERE username = :username")
                .param("username", username)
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
                .param("username", username)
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
    }

    /**
     * The case's bearer token: in the local mode from its own sign-in; in the oidc mode, where no password is checked
     * (M3.9), signed by the platform's own token signer exactly as the sign-in signs one (HS256, {@code typ} JWT, the
     * platform's issuer and audience, the login's id as subject, issued now, five minutes to live). The gate is asked
     * after the token is accepted, so how the token was obtained does not reach what the gate cases assert.
     */
    String token() throws Exception {
        return token(USERNAME);
    }

    /** As {@link #token()}, for the login {@code username} (one of this class's), created if it is not there yet. */
    String token(String username) throws Exception {
        dataEntryOfHaemChem(username);
        if ("oidc".equals(environment.getProperty("labplatform.identity.mode"))) {
            UUID user = userId(username);
            Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
            JwtClaimsSet claims = JwtClaimsSet.builder()
                    .issuer(TOKEN_ISSUER)
                    .audience(List.of(TOKEN_AUDIENCE))
                    .subject(user.toString())
                    .issuedAt(now)
                    .expiresAt(now.plus(Duration.ofMinutes(5)))
                    .build();
            JwsHeader header = JwsHeader.with(MacAlgorithm.HS256).type("JWT").build();
            return accessTokenEncoder
                    .encode(JwtEncoderParameters.from(header, claims))
                    .getTokenValue();
        }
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

    /** The id of the login {@code username}. */
    UUID userId(String username) {
        return jdbc.sql("SELECT id FROM app_user WHERE username = :username")
                .param("username", username)
                .query(UUID.class)
                .single();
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
        return jdbc.sql("SELECT count(*) FROM import_batch").query(Long.class).single();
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
