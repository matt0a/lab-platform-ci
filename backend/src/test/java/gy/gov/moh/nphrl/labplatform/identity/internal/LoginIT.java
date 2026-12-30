package gy.gov.moh.nphrl.labplatform.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.crypto.MACVerifier;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

/**
 * {@code POST /api/v1/auth/login} (plan §2.5): a valid login returns an HS256 token with exactly the agreed
 * claims; unknown user, wrong password and disabled user get the identical 401 Problem Details; the sixth failed
 * attempt for a username within a minute gets 429.
 */
class LoginIT extends SeededUsersIntegrationTest {

    @Test
    void validLoginReturnsATokenWithTheExpectedClaims() throws Exception {
        Instant before = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        MvcResult result = login("haemchem.entry", SEED_PASSWORD);

        assertThat(result.getResponse().getStatus()).isEqualTo(200);
        JsonNode body = json(result);
        assertThat(body.get("user").get("username").asString()).isEqualTo("haemchem.entry");
        assertThat(body.get("user").get("displayName").asString()).isEqualTo("Haem/Chem data entry");

        SignedJWT jwt = SignedJWT.parse(body.get("accessToken").asString());
        assertThat(jwt.getHeader().getAlgorithm()).isEqualTo(JWSAlgorithm.HS256);
        assertThat(jwt.verify(new MACVerifier(JWT_SECRET.getBytes(StandardCharsets.UTF_8))))
                .isTrue();

        JWTClaimsSet claims = jwt.getJWTClaimsSet();
        assertThat(claims.getSubject()).isEqualTo(userId("haemchem.entry").toString());
        assertThat(claims.getIssuer()).isEqualTo("nphrl-lab-platform");
        assertThat(claims.getAudience()).containsExactly("nphrl-lab-platform-api");
        Instant issuedAt = claims.getIssueTime().toInstant();
        Instant expiresAt = claims.getExpirationTime().toInstant();
        assertThat(issuedAt).isBetween(before, Instant.now());
        assertThat(Duration.between(issuedAt, expiresAt)).isEqualTo(Duration.ofHours(8));
        assertThat(Instant.parse(body.get("expiresAt").asString())).isEqualTo(expiresAt);
        // No roles, permissions or departments in the token: they are loaded per request.
        assertThat(claims.getClaims().keySet()).containsExactlyInAnyOrder("sub", "iss", "aud", "iat", "exp");
    }

    @Test
    void usernameIsCaseInsensitive() throws Exception {
        assertThat(login("  HaemChem.Entry ", SEED_PASSWORD).getResponse().getStatus())
                .isEqualTo(200);
    }

    @Test
    void wrongPasswordUnknownUserAndDisabledUserGetTheSameProblem() throws Exception {
        AppUser disabled = probeUser("probe.disabled.login", SEED_PASSWORD);
        disabled.disable();
        users.saveAndFlush(disabled);

        MvcResult wrongPassword = login("haemchem.entry", "not-the-password");
        MvcResult unknownUser = login("nobody.here", SEED_PASSWORD);
        MvcResult disabledUser = login("probe.disabled.login", SEED_PASSWORD);

        for (MvcResult result : List.of(wrongPassword, unknownUser, disabledUser)) {
            assertThat(result.getResponse().getStatus()).isEqualTo(401);
            assertThat(result.getResponse().getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
            JsonNode problem = json(result);
            assertThat(problem.get("status").asInt()).isEqualTo(401);
            assertThat(problem.get("detail").asString()).isEqualTo("The username or password is incorrect.");
            assertThat(problem.has("accessToken")).isFalse();
            // Same challenge as every other 401 of the API; no session or cookie.
            assertThat(result.getResponse().getHeader(HttpHeaders.WWW_AUTHENTICATE))
                    .isEqualTo("Bearer");
            assertThat(NoServletSessionChecks.setCookieNames(result.getResponse()))
                    .isEmpty();
        }
        String body = wrongPassword.getResponse().getContentAsString();
        assertThat(unknownUser.getResponse().getContentAsString()).isEqualTo(body);
        assertThat(disabledUser.getResponse().getContentAsString()).isEqualTo(body);
    }

    @Test
    void sixthFailedAttemptWithinAMinuteIsRateLimited() throws Exception {
        for (int attempt = 1; attempt <= 5; attempt++) {
            assertThat(login("serology.entry", "wrong-" + attempt).getResponse().getStatus())
                    .as("attempt %d", attempt)
                    .isEqualTo(401);
        }

        MvcResult sixth = login("serology.entry", "wrong-6");

        assertThat(sixth.getResponse().getStatus()).isEqualTo(429);
        assertThat(sixth.getResponse().getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        assertThat(json(sixth).get("status").asInt()).isEqualTo(429);
        assertThat(Long.parseLong(sixth.getResponse().getHeader(HttpHeaders.RETRY_AFTER)))
                .isBetween(1L, 60L);

        // Blocked even with the right password, and case variants are the same username.
        assertThat(login("serology.entry", SEED_PASSWORD).getResponse().getStatus())
                .isEqualTo(429);
        assertThat(login("SEROLOGY.ENTRY", SEED_PASSWORD).getResponse().getStatus())
                .isEqualTo(429);
        // Other usernames are unaffected.
        assertThat(login("serology.head", SEED_PASSWORD).getResponse().getStatus())
                .isEqualTo(200);
    }

    @Test
    void unknownUsernamesAreRateLimitedToo() throws Exception {
        for (int attempt = 1; attempt <= 5; attempt++) {
            login("probe.unknown.guess", "wrong-" + attempt);
        }

        assertThat(login("probe.unknown.guess", "wrong-6").getResponse().getStatus())
                .isEqualTo(429);
    }

    @Test
    void successfulLoginResetsTheFailureCount() throws Exception {
        for (int attempt = 1; attempt <= 4; attempt++) {
            login("haemchem.head", "wrong-" + attempt);
        }
        assertThat(login("haemchem.head", SEED_PASSWORD).getResponse().getStatus())
                .isEqualTo(200);
        for (int attempt = 1; attempt <= 5; attempt++) {
            assertThat(login("haemchem.head", "wrong-again-" + attempt)
                            .getResponse()
                            .getStatus())
                    .isEqualTo(401);
        }
    }

    @Test
    void blankFieldsAreAValidationProblemWithFieldErrors() throws Exception {
        JsonNode problem = expectBadRequest(jsonMapper.writeValueAsString(Map.of("username", "", "password", " ")));

        assertThat(fieldErrors(problem)).containsExactly("username: must not be blank", "password: must not be blank");
    }

    @Test
    void missingFieldsAreAValidationProblemWithFieldErrors() throws Exception {
        assertThat(fieldErrors(expectBadRequest("{}")))
                .containsExactly("username: is required", "password: is required");
        assertThat(fieldErrors(expectBadRequest("{\"username\":\"haemchem.entry\"}")))
                .containsExactly("password: is required");
    }

    @Test
    void oversizedFieldsAreAValidationProblemThatNeverEchoesTheValue() throws Exception {
        String longUsername = "SENTINEL-username-" + "u".repeat(100);
        String longPassword = "SENTINEL-password-" + "p".repeat(1024);

        MvcResult result =
                postLogin(jsonMapper.writeValueAsString(Map.of("username", longUsername, "password", longPassword)));

        assertThat(result.getResponse().getStatus()).isEqualTo(400);
        JsonNode problem = json(result);
        assertThat(fieldErrors(problem))
                .containsExactly(
                        "username: is too long (at most 100 characters)",
                        "password: is too long (at most 1024 characters)");
        assertThat(result.getResponse().getContentAsString()).doesNotContain("SENTINEL");
    }

    @Test
    void longestAllowedPasswordIsCheckedNormally() throws Exception {
        assertThat(login("haemchem.entry", "p".repeat(1024)).getResponse().getStatus())
                .isEqualTo(401);
    }

    @Test
    void malformedJsonIsAValidationProblemThatNeverEchoesTheBody() throws Exception {
        MvcResult result = postLogin("{\"username\": SENTINEL-bare-token, \"password\": \"x\"");

        assertThat(result.getResponse().getStatus()).isEqualTo(400);
        assertThat(result.getResponse().getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        assertThat(json(result).get("errors").isEmpty()).isTrue();
        assertThat(result.getResponse().getContentAsString()).doesNotContain("SENTINEL");
    }

    @Test
    void validationFailuresDoNotCountAsSignInAttempts() throws Exception {
        for (int i = 0; i < 10; i++) {
            postLogin("{\"username\":\"haemchem.entry\"}");
        }

        assertThat(login("haemchem.entry", SEED_PASSWORD).getResponse().getStatus())
                .isEqualTo(200);
    }

    @Test
    void parallelAttemptsCannotBypassTheLimit() throws Exception {
        int requests = 20;
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Integer>> statuses = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(requests)) {
            for (int i = 0; i < requests; i++) {
                String password = "wrong-parallel-" + i;
                statuses.add(pool.submit(() -> {
                    start.await();
                    return login("probe.parallel", password).getResponse().getStatus();
                }));
            }
            start.countDown();
            List<Integer> results = new ArrayList<>();
            for (Future<Integer> status : statuses) {
                results.add(status.get(60, TimeUnit.SECONDS));
            }
            assertThat(results).containsOnly(401, 429);
            assertThat(results).filteredOn(status -> status == 401).hasSizeLessThanOrEqualTo(5);
            assertThat(results).filteredOn(status -> status == 429).hasSizeGreaterThanOrEqualTo(15);
        }
    }

    private MvcResult postLogin(String body) throws Exception {
        return mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andReturn();
    }

    private JsonNode expectBadRequest(String body) throws Exception {
        MvcResult result = postLogin(body);
        assertThat(result.getResponse().getStatus()).isEqualTo(400);
        assertThat(result.getResponse().getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        JsonNode problem = json(result);
        assertThat(problem.get("status").asInt()).isEqualTo(400);
        assertThat(problem.get("title").asString()).isEqualTo("Invalid sign-in request");
        return problem;
    }

    /** {@code errors} as "field: message" strings; each entry has exactly these two properties. */
    private static List<String> fieldErrors(JsonNode problem) {
        List<String> errors = new ArrayList<>();
        problem.get("errors").forEach(error -> {
            assertThat(error.propertyNames()).containsExactlyInAnyOrder("field", "message");
            errors.add(
                    error.get("field").asString() + ": " + error.get("message").asString());
        });
        return errors;
    }

    @Test
    void aStaleTokenDoesNotBlockSigningIn() throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/auth/login")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer not-a-valid-token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(
                                Map.of("username", "director", "password", SEED_PASSWORD))))
                .andReturn();

        assertThat(result.getResponse().getStatus()).isEqualTo(200);
    }

    @Test
    void theIssuedTokenIsAcceptedUntilItExpires() throws Exception {
        String token = tokenFor("serology.head");
        JWTClaimsSet claims = SignedJWT.parse(token).getJWTClaimsSet();

        assertThat(getMe(token).getResponse().getStatus()).isEqualTo(200);
        assertThat(claims.getExpirationTime().toInstant())
                .isCloseTo(Instant.now().plus(Duration.ofHours(8)), within(1, ChronoUnit.MINUTES));
    }
}
