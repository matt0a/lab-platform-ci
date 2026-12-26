package gy.gov.moh.nphrl.labplatform.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import gy.gov.moh.nphrl.labplatform.LoggingPins;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.logging.LogLevel;
import org.springframework.boot.logging.LoggingSystem;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;

/**
 * No password, password hash or token is ever written to the log (plan step S1.5), during successful and failed
 * logins, rate limiting and authenticated or rejected requests. To make this meaningful, the application's and
 * Spring Security's / Spring MVC's loggers are raised to DEBUG for the duration of each test.
 *
 * <p><b>What the absences can still catch, since the level floor of unit M2-U2a.</b> The floor refuses every library
 * line below INFO, so Spring Security's and Spring MVC's DEBUG lines no longer reach the console, raised or not. The
 * absences still cover everything that does: the application's own lines at DEBUG and above (its loggers stay
 * raisable), every library line at INFO and above, and anything printed straight to the streams. And the capture
 * proves itself in every test: two application lines, at DEBUG and at INFO, written through the real console at the
 * end of the test's window, must both be in it ({@link #assertTheCaptureWorks}). A window may otherwise be empty: in a
 * context started by an earlier test class, a refused request writes no line at all (shared run 49609762483, where
 * {@code MeEndpointIT} ran first and {@code isNotEmpty()} failed).
 */
@ExtendWith(OutputCaptureExtension.class)
class AuthLoggingIT extends SeededUsersIntegrationTest {

    private static final List<String> VERBOSE_LOGGERS =
            List.of("gy.gov.moh.nphrl.labplatform", "org.springframework.security", "org.springframework.web");

    /** BCrypt hash shape ($2a$10$...). */
    private static final String BCRYPT_PATTERN = "(?s).*\\$2[aby]\\$\\d\\d\\$.*";

    /** An application logger (raised to DEBUG with the others) for the capture's own proof. */
    private static final Logger PROBE = LoggerFactory.getLogger(AuthLoggingIT.class);

    static final String PROBE_DEBUG = "Auth logging capture probe at DEBUG";
    static final String PROBE_INFO = "Auth logging capture probe at INFO";

    private final LoggingSystem loggingSystem = LoggingSystem.get(getClass().getClassLoader());

    private LoggingPins.Raised raised;

    @BeforeEach
    void verboseLogging() {
        Map<String, LogLevel> debug = new LinkedHashMap<>();
        VERBOSE_LOGGERS.forEach(name -> debug.put(name, LogLevel.DEBUG));
        raised = LoggingPins.raise(loggingSystem, debug);
    }

    /** Restores the exact previous levels (never just "unset"), so no other test is affected. */
    @AfterEach
    void restoreLogging() {
        raised.close();
    }

    @Test
    void loginSuccessAndUseOfTheTokenLogNoSecrets(CapturedOutput output) throws Exception {
        String token = tokenFor("haemchem.head");
        assertThat(getMe(token).getResponse().getStatus()).isEqualTo(200);

        assertNoSecrets(output, token);
        // Spring MVC logs request and response objects at DEBUG: they must not show who signed in.
        assertThat(output.getAll()).doesNotContain("haemchem.head");
    }

    @Test
    void invalidLoginRequestsLogNoSubmittedValues(CapturedOutput output) throws Exception {
        String oversizedUsername = "SENTINEL-oversized-" + "u".repeat(120);
        String passwordInUsernameField = "SENTINEL-Pass-In-Username!";
        String malformedSecret = "SENTINEL-malformed-secret";
        String oversizedPassword = "SENTINEL-oversized-password-" + "p".repeat(1100);

        List<MvcResult> results = List.of(
                login(oversizedUsername, "x"),
                login("serology.entry", oversizedPassword),
                login(passwordInUsernameField, ""),
                postRaw("{\"username\":\"serology.entry\",\"password\": " + malformedSecret + "}"),
                postRaw("{\"username\":\"" + malformedSecret + "\",\"password\":"),
                postRaw(malformedSecret));
        // Also a regular (well-formed) failed attempt with a password typed into the username field.
        MvcResult typedIntoUsername = login(passwordInUsernameField, "some-password");

        results.forEach(result -> assertThat(result.getResponse().getStatus()).isEqualTo(400));
        assertThat(typedIntoUsername.getResponse().getStatus()).isEqualTo(401);
        assertThat(output.getAll())
                .doesNotContain("SENTINEL")
                .doesNotContain(passwordInUsernameField)
                .doesNotContain("some-password");
        assertNoSecrets(output, null);
    }

    @Test
    void failedAndRateLimitedLoginsLogNoSecrets(CapturedOutput output) throws Exception {
        String wrongPassword = "SENTINEL-wrong-password-1";
        for (int attempt = 0; attempt < 6; attempt++) {
            assertThat(login("serology.head", wrongPassword).getResponse().getStatus())
                    .as("attempt %d is refused", attempt + 1)
                    .isIn(401, 429);
        }
        assertThat(login("probe.nobody", wrongPassword).getResponse().getStatus())
                .as("an unknown user is refused")
                .isIn(401, 429);

        assertThat(output.getAll()).doesNotContain(wrongPassword);
        assertNoSecrets(output, null);
        // The block itself is logged, without the username.
        assertThat(output.getAll())
                .contains("Sign-in attempts temporarily blocked")
                .doesNotContain("serology.head");
    }

    @Test
    void rejectedTokensAreNotLogged(CapturedOutput output) throws Exception {
        String forged = TestTokens.sign(
                TestTokens.validClaims(userId("director")),
                com.nimbusds.jose.JWSAlgorithm.HS256,
                "fake-test-only-forged-signing-key-000000000000000000");
        MvcResult rejected = mockMvc.perform(get("/api/v1/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + forged))
                .andReturn();

        assertThat(rejected.getResponse().getStatus())
                .as("the forged token is refused")
                .isEqualTo(401);
        assertNoSecrets(output, forged);
    }

    private MvcResult postRaw(String body) throws Exception {
        return mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andReturn();
    }

    /**
     * The capture works in this test's window: an application line at DEBUG and one at INFO, written now through the
     * real console, are both in the captured output. A request in an already started context may write nothing, so
     * "the output is not empty" proves nothing (see the class comment).
     */
    private static void assertTheCaptureWorks(CapturedOutput output) {
        PROBE.debug(PROBE_DEBUG);
        PROBE.info(PROBE_INFO);
        String all = output.getAll();
        assertThat(all.contains(PROBE_DEBUG))
                .as("an application line at DEBUG reached the captured console")
                .isTrue();
        assertThat(all.contains(PROBE_INFO))
                .as("an application line at INFO reached the captured console")
                .isTrue();
    }

    private void assertNoSecrets(CapturedOutput output, String token) {
        assertTheCaptureWorks(output);
        String all = output.getAll();
        assertThat(all).doesNotContain(SEED_PASSWORD).doesNotContain(JWT_SECRET);
        assertThat(all).doesNotMatch(BCRYPT_PATTERN);
        users.findAll().forEach(user -> assertThat(all).doesNotContain(user.getPasswordHash()));
        if (token != null) {
            assertThat(all).doesNotContain(token);
            String[] parts = token.split("\\.");
            assertThat(all).doesNotContain(parts[1]).doesNotContain(parts[2]);
        }
    }
}
