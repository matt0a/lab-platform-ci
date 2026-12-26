package gy.gov.moh.nphrl.labplatform.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import com.nimbusds.jose.JWSAlgorithm;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;

/**
 * The API is an OAuth2 resource server that accepts only its own HS256 tokens (plan §2.5): missing, expired,
 * forged, wrong-issuer, wrong-audience, unsigned ({@code alg=none}) and other-algorithm tokens (HS384/HS512 with
 * the right key) all get the same 401 Problem Details with a {@code WWW-Authenticate: Bearer} challenge. A
 * hand-made token with correct claims is accepted (positive control), so each rejection is caused by the one
 * defect the case introduces.
 */
class TokenValidationIT extends SeededUsersIntegrationTest {

    private static final String OTHER_SECRET = "fake-test-only-some-other-secret-0000000000000000000000000000000000";

    @Test
    void handMadeTokenWithCorrectClaimsIsAccepted() throws Exception {
        String token =
                TestTokens.sign(TestTokens.validClaims(userId("haemchem.entry")), JWSAlgorithm.HS256, JWT_SECRET);

        assertThat(getMe(token).getResponse().getStatus()).isEqualTo(200);
    }

    @Test
    void missingTokenIsRejected() throws Exception {
        MvcResult result = mockMvc.perform(get("/api/v1/me")).andReturn();

        assertUnauthorized(result, "Bearer");
    }

    @Test
    void nonBearerAuthorizationIsRejected() throws Exception {
        MvcResult result = mockMvc.perform(get("/api/v1/me").header(HttpHeaders.AUTHORIZATION, "Basic YWRtaW46eA=="))
                .andReturn();

        assertThat(result.getResponse().getStatus()).isEqualTo(401);
    }

    static Stream<Arguments> badTokens() {
        return Stream.of(
                bad(
                        "expired",
                        subject -> TestTokens.sign(
                                TestTokens.validClaims(subject)
                                        .issueTime(Date.from(Instant.now().minus(Duration.ofHours(9))))
                                        .expirationTime(Date.from(Instant.now().minus(Duration.ofMinutes(5)))),
                                JWSAlgorithm.HS256,
                                JWT_SECRET)),
                bad(
                        "wrong signature",
                        subject -> TestTokens.sign(TestTokens.validClaims(subject), JWSAlgorithm.HS256, OTHER_SECRET)),
                bad(
                        "wrong issuer",
                        subject -> TestTokens.sign(
                                TestTokens.validClaims(subject).issuer("someone-else"),
                                JWSAlgorithm.HS256,
                                JWT_SECRET)),
                bad(
                        "no issuer",
                        subject -> TestTokens.sign(
                                TestTokens.validClaims(subject).issuer(null), JWSAlgorithm.HS256, JWT_SECRET)),
                bad(
                        "wrong audience",
                        subject -> TestTokens.sign(
                                TestTokens.validClaims(subject).audience("another-api"),
                                JWSAlgorithm.HS256,
                                JWT_SECRET)),
                bad(
                        "no audience",
                        subject -> TestTokens.sign(
                                TestTokens.validClaims(subject).audience((String) null),
                                JWSAlgorithm.HS256,
                                JWT_SECRET)),
                bad(
                        "no expiry",
                        subject -> TestTokens.sign(
                                TestTokens.validClaims(subject).expirationTime(null), JWSAlgorithm.HS256, JWT_SECRET)),
                bad(
                        "no issued-at",
                        subject -> TestTokens.sign(
                                TestTokens.validClaims(subject).issueTime(null), JWSAlgorithm.HS256, JWT_SECRET)),
                bad(
                        "not yet valid",
                        subject -> TestTokens.sign(
                                TestTokens.validClaims(subject)
                                        .notBeforeTime(Date.from(Instant.now().plus(Duration.ofHours(1)))),
                                JWSAlgorithm.HS256,
                                JWT_SECRET)),
                bad("alg=none", subject -> TestTokens.unsigned(TestTokens.validClaims(subject))),
                bad(
                        "HS384 with the same key",
                        subject -> TestTokens.sign(TestTokens.validClaims(subject), JWSAlgorithm.HS384, JWT_SECRET)),
                bad(
                        "HS512 with the same key",
                        subject -> TestTokens.sign(TestTokens.validClaims(subject), JWSAlgorithm.HS512, JWT_SECRET)),
                bad(
                        "no subject",
                        subject -> TestTokens.sign(
                                TestTokens.validClaims(subject).subject(null), JWSAlgorithm.HS256, JWT_SECRET)),
                bad(
                        "subject is not a user id",
                        subject -> TestTokens.sign(
                                TestTokens.validClaims(subject).subject("haemchem.entry"),
                                JWSAlgorithm.HS256,
                                JWT_SECRET)),
                bad(
                        "unknown user",
                        subject -> TestTokens.sign(
                                TestTokens.validClaims(UUID.randomUUID()), JWSAlgorithm.HS256, JWT_SECRET)),
                bad("garbage", subject -> "not.a.jwt"),
                bad("signature stripped", subject -> {
                    String valid = TestTokens.sign(TestTokens.validClaims(subject), JWSAlgorithm.HS256, JWT_SECRET);
                    return valid.substring(0, valid.lastIndexOf('.') + 1);
                }));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("badTokens")
    void badTokensAreRejected(String name, Function<UUID, String> token) throws Exception {
        MvcResult result = getMe(token.apply(userId("haemchem.entry")));

        assertUnauthorized(result, "Bearer error=\"invalid_token\"");
    }

    private static Arguments bad(String name, Function<UUID, String> token) {
        return Arguments.of(name, token);
    }

    private static void assertUnauthorized(MvcResult result, String challenge) throws Exception {
        assertThat(result.getResponse().getStatus()).isEqualTo(401);
        assertThat(result.getResponse().getHeader(HttpHeaders.WWW_AUTHENTICATE)).isEqualTo(challenge);
        assertThat(result.getResponse().getContentType()).startsWith(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        assertThat(result.getResponse().getContentAsString()).isEqualTo(ProblemDetailsAuthenticationEntryPoint.BODY);
    }
}
