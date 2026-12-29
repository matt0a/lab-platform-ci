package gy.gov.moh.nphrl.labplatform.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.catchThrowable;

import jakarta.servlet.http.Cookie;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.server.resource.web.BearerTokenResolver;
import org.springframework.security.oauth2.server.resource.web.DefaultBearerTokenResolver;

/**
 * The one check for "both credentials" against Spring's own resolver (main-application plan, Erratum 7 to section 5a,
 * X148, step M3.12m): on a request with a session cookie, seven edge forms of the {@code Authorization} header. For each:
 * {@link SecurityConfiguration#carriesBothCredentials} answers as expected and never throws, and its answer equals "a
 * bare {@link DefaultBearerTokenResolver} (Spring's, built with its defaults, not the application's) returns a token or
 * throws" for that form; and the application's resolver refuses exactly the forms the check matches, with the
 * both-credentials error, while for the others it answers as Spring's does. No form holds a real token; nothing here
 * prints a header value.
 *
 * <p>Planted faults (the step's): the resolver's refusal removed (fault L1 of unit M3-U4a) turns the five bearer forms
 * red here; the check made to call Spring's resolver turns the malformed forms red at "never throws".
 */
class BothCredentialsTest {

    /** A made-up value in a token's shape, test only. */
    private static final String TOKEN_SHAPE = "synthetic-test-only-not-a-token";

    /**
     * The seven forms (the second reader's confirm note 2): the headers in order, and whether both credentials are
     * present.
     */
    static Stream<Arguments> forms() {
        return Stream.of(
                Arguments.of("a lower-case bearer scheme", List.of("bearer " + TOKEN_SHAPE), true),
                Arguments.of("a malformed bearer header (Bearer, a tab, x)", List.of("Bearer\tx"), true),
                Arguments.of("Bearer with no token", List.of("Bearer"), true),
                Arguments.of("Bearerabc", List.of("Bearerabc"), true),
                Arguments.of(
                        "two Authorization headers, the bearer one first",
                        List.of("Bearer " + TOKEN_SHAPE, "Basic synthetic-test-only"),
                        true),
                Arguments.of(
                        "two Authorization headers, Basic first",
                        List.of("Basic synthetic-test-only", "Bearer " + TOKEN_SHAPE),
                        false),
                Arguments.of("Basic alone", List.of("Basic synthetic-test-only"), false));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("forms")
    void theCheckAgreesWithSpringsResolverAndTheResolverRefusesExactlyWhatItMatches(
            String form, List<String> headers, boolean both) {
        MockHttpServletRequest request = withSessionCookie(headers);

        assertThatCode(() -> SecurityConfiguration.carriesBothCredentials(request))
                .as("%s: the check never throws", form)
                .doesNotThrowAnyException();
        assertThat(SecurityConfiguration.carriesBothCredentials(request))
                .as("%s: both credentials", form)
                .isEqualTo(both);
        assertThat(SecurityConfiguration.carriesBothCredentials(request))
                .as("%s: the check equals \"Spring's resolver returns a token or throws\"", form)
                .isEqualTo(springsResolverReturnsATokenOrThrows(withSessionCookie(headers)));

        BearerTokenResolver application = SecurityConfiguration.ignoringPublicRequests();
        Throwable thrown = catchThrowable(() -> application.resolve(withSessionCookie(headers)));
        if (both) {
            assertThat(thrown instanceof OAuth2AuthenticationException refused
                            && SecurityConfiguration.BOTH_CREDENTIALS.equals(
                                    refused.getError().getDescription()))
                    .as("%s: the application's resolver refuses it as both credentials", form)
                    .isTrue();
        } else {
            assertThat(thrown)
                    .as("%s: the application's resolver does not refuse it", form)
                    .isNull();
            assertThat(application.resolve(withSessionCookie(headers)))
                    .as("%s: and answers as Spring's resolver (no token)", form)
                    .isEqualTo(new DefaultBearerTokenResolver().resolve(withSessionCookie(headers)));
        }
    }

    /**
     * The cookie's side (review of unit M3-U5, round 1, code point 3): present is enough, whatever its value and however
     * many there are; with none, a bearer header alone is not both credentials.
     */
    static Stream<Arguments> cookies() {
        return Stream.of(
                Arguments.of("an empty session cookie", List.of(""), true),
                Arguments.of("two session cookies", List.of("synthetic-test-only-1", "synthetic-test-only-2"), true),
                Arguments.of("no session cookie", List.of(), false));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("cookies")
    void aBearerHeaderIsBothCredentialsWheneverASessionCookieIsPresent(String form, List<String> values, boolean both) {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/me");
        if (!values.isEmpty()) {
            request.setCookies(values.stream()
                    .map(value -> new Cookie(SessionCookies.SESSION, value))
                    .toArray(Cookie[]::new));
        }
        request.addHeader(HttpHeaders.AUTHORIZATION, "Bearer " + TOKEN_SHAPE);

        assertThat(SecurityConfiguration.carriesBothCredentials(request))
                .as("%s: both credentials", form)
                .isEqualTo(both);
        Throwable thrown = catchThrowable(
                () -> SecurityConfiguration.ignoringPublicRequests().resolve(request));
        assertThat(thrown instanceof OAuth2AuthenticationException refused
                        && SecurityConfiguration.BOTH_CREDENTIALS.equals(
                                refused.getError().getDescription()))
                .as("%s: refused by the application's resolver as both credentials", form)
                .isEqualTo(both);
        assertThat(thrown == null).as("%s: otherwise not refused at all", form).isEqualTo(!both);
    }

    private static boolean springsResolverReturnsATokenOrThrows(MockHttpServletRequest request) {
        try {
            return new DefaultBearerTokenResolver().resolve(request) != null;
        } catch (OAuth2AuthenticationException thrown) {
            return true;
        }
    }

    /** A protected GET (not one of the public requests) with a session cookie and {@code headers} in order. */
    private static MockHttpServletRequest withSessionCookie(List<String> headers) {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/me");
        request.setCookies(new Cookie(SessionCookies.SESSION, "synthetic-test-only-cookie"));
        headers.forEach(header -> request.addHeader(HttpHeaders.AUTHORIZATION, header));
        return request;
    }
}
