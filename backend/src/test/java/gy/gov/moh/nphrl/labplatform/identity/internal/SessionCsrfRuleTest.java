package gy.gov.moh.nphrl.labplatform.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.servlet.http.Cookie;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.mock.web.MockHttpServletRequest;

/**
 * Which requests need the CSRF token, form by form (main-application plan M3.12, section 5a (h)); the chain's answers
 * are {@code CsrfIT}'s. The cookie's value is synthetic and never printed.
 */
class SessionCsrfRuleTest {

    private final SessionCsrfRule rule = new SessionCsrfRule();

    @ParameterizedTest(name = "{0} {1}, session cookie {2}: needs the token {3}")
    @CsvSource({
        "POST, /api/v1/samples, true, true",
        "PUT, /api/v1/samples, true, true",
        "PATCH, /api/v1/samples, true, true",
        "DELETE, /api/v1/samples, true, true",
        "POST, /api/v1/imports, true, true",
        "POST, /api/v1/auth/local/sign-in, true, true",
        "POST, /api/v1/auth/logout, true, true",
        "GET, /api/v1/samples, true, false",
        "HEAD, /api/v1/samples, true, false",
        "OPTIONS, /api/v1/samples, true, false",
        "POST, /api/v1/samples, false, false",
        // Step M3.12k: these three even without a session cookie, by their exact path and method only.
        "POST, /api/v1/auth/local/sign-in, false, true",
        "POST, /api/v1/auth/logout, false, true",
        "POST, /api/v1/session/activity, false, true",
        "GET, /api/v1/session, false, false",
        "GET, /api/v1/auth/local/sign-in, false, false",
        "PUT, /api/v1/auth/logout, false, false",
        "POST, /api/v1/imports, false, false",
        "POST, /api/v1/auth/login, false, false",
        // Compatibility C3: the legacy login, its exact path and method only.
        "POST, /api/v1/auth/login, true, false",
        "PUT, /api/v1/auth/login, true, true",
        "POST, /api/v1/auth/login/, true, true"
    })
    void aRequestNeedsTheTokenExactlyWhenTheRuleSaysSo(String method, String path, boolean cookie, boolean needed) {
        MockHttpServletRequest request = new MockHttpServletRequest(method, path);
        if (cookie) {
            // An empty value counts too: the rule asks whether the cookie is there, not what it holds.
            request.setCookies(new Cookie(SessionCookies.SESSION, ""));
        }

        assertThat(rule.matches(request)).isEqualTo(needed);
    }
}
