package gy.gov.moh.nphrl.labplatform.identity.internal;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import gy.gov.moh.nphrl.labplatform.TestcontainersConfiguration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcPrint;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Shared fixture for the login, token and {@code /me} integration tests: the whole application in the
 * {@code ci} profile (so {@link DevUserSeeder} really creates the six role logins at startup) on PostgreSQL 17,
 * with fake test-only secrets. All subclasses share one Spring context and one database.
 *
 * <p>Before each test the login brake and the authorisation cache are cleared, so tests don't influence each
 * other. Probe users created by tests use their own {@code probe.*} usernames.
 */
@SpringBootTest(
        properties = {
            "labplatform.security.jwt-secret=" + SeededUsersIntegrationTest.JWT_SECRET,
            "labplatform.seed.user-password=" + SeededUsersIntegrationTest.SEED_PASSWORD,
            "labplatform.jobs.worker.enabled=false"
        })
@ActiveProfiles("ci")
// Unit M3-U5c (register item 189 (x)): a failing case prints no request, whose headers would show the session cookie
// and
// the CSRF token.
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@Import({TestcontainersConfiguration.class, NoServletSessionMockMvc.class})
// Main-application plan M3.11: no servlet session in any run of this class.
@ExtendWith(NoServletSessionExtension.class)
abstract class SeededUsersIntegrationTest {

    /** Fake, test-only; 64+ characters so tests can also sign HS512 tokens with the same key. */
    static final String JWT_SECRET = "fake-test-only-ci-profile-jwt-secret-long-enough-for-hs512-0000000000";

    /** Fake, test-only seed password. */
    static final String SEED_PASSWORD = "fake-test-only-seed-password";

    @Autowired
    protected MockMvc mockMvc;

    @Autowired
    protected JsonMapper jsonMapper;

    @Autowired
    protected AppUserRepository users;

    @Autowired
    protected PasswordEncoder passwordEncoder;

    @Autowired
    protected LoginAttemptLimiter loginAttemptLimiter;

    @Autowired
    protected IdentityLookup identityLookup;

    @BeforeEach
    void resetLoginBrakeAndAuthorisationCache() {
        loginAttemptLimiter.clear();
        identityLookup.evictAll();
    }

    protected MvcResult login(String username, String password) throws Exception {
        String body = jsonMapper.writeValueAsString(Map.of("username", username, "password", password));
        return mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andReturn();
    }

    /** Logs in with the seed password and returns the access token. */
    protected String tokenFor(String username) throws Exception {
        return tokenFor(username, SEED_PASSWORD);
    }

    protected String tokenFor(String username, String password) throws Exception {
        MvcResult result = login(username, password);
        if (result.getResponse().getStatus() != 200) {
            throw new IllegalStateException(
                    "login failed with " + result.getResponse().getStatus());
        }
        return json(result).get("accessToken").asString();
    }

    protected MvcResult getMe(String token) throws Exception {
        return mockMvc.perform(get("/api/v1/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andReturn();
    }

    protected JsonNode json(MvcResult result) throws Exception {
        return jsonMapper.readTree(result.getResponse().getContentAsString());
    }

    protected UUID userId(String username) {
        return users.findByUsername(username).orElseThrow().getId();
    }

    /** Creates an enabled probe user without grants (or returns the existing one). */
    protected AppUser probeUser(String username, String password) {
        return users.findByUsername(username)
                .orElseGet(() -> users.saveAndFlush(
                        new AppUser(username, passwordEncoder.encode(password), "Probe user", Instant.now())));
    }
}
