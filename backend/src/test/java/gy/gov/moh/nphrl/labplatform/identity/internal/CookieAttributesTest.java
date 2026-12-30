package gy.gov.moh.nphrl.labplatform.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.web.csrf.DefaultCsrfToken;

/**
 * The production attributes of the application's cookies (main-application plan M3.11, section 5a (h)'s cookie
 * table), without a Spring context. The performance harness setting of M3.26a does not exist yet, so these are the
 * only attributes there are; M3.26a adds the case "with the setting absent" around the same assertions. The CSRF
 * cookie's case joined with its repository in M3.12j.
 *
 * <p>Planted faults: {@code httpOnly(false)} on the session cookie turns
 * {@link #theSessionCookieIsHttpOnlySecureLaxHostOnlyAndEndsWithTheBrowser} red (M3.11b); {@code secure(true)} or
 * {@code sameSite("Strict")} taken out of {@link SessionCookies#csrf} turns
 * {@link #theCsrfCookieIsReadableSecureStrictHostOnlyAndEndsWithTheBrowser} red (M3.12j).
 */
class CookieAttributesTest {

    private static final String SYNTHETIC_VALUE = "c3ludGhldGljLXRlc3QtdmFsdWUtMDAwMDAwMDAwMDAwMDA";

    @Test
    void theCookieNamesAreTheThreeOfTheTable() {
        assertThat(SessionCookies.ALL)
                .containsExactly("__Host-nphrl_session", "__Host-nphrl_signin", "__Host-XSRF-TOKEN");
        assertThat(SessionCookies.ALL).noneMatch(name -> name.equalsIgnoreCase("JSESSIONID"));
    }

    @Test
    void theSessionCookieIsHttpOnlySecureLaxHostOnlyAndEndsWithTheBrowser() {
        ResponseCookie cookie = SessionCookies.session(SYNTHETIC_VALUE);

        assertThat(cookie.getName()).isEqualTo(SessionCookies.SESSION);
        assertThat(cookie.getValue()).isEqualTo(SYNTHETIC_VALUE);
        assertThat(cookie.isHttpOnly()).isTrue();
        assertThat(cookie.isSecure()).isTrue();
        assertThat(cookie.getSameSite()).isEqualTo("Lax");
        assertThat(cookie.getPath()).isEqualTo("/");
        assertThat(cookie.getDomain()).isNull();
        assertThat(cookie.getMaxAge().isNegative()).as("no Max-Age").isTrue();
        assertThat(cookie.toString())
                .contains("HttpOnly", "Secure", "SameSite=Lax", "Path=/")
                .doesNotContain("Domain", "Max-Age", "Expires");
    }

    @Test
    void theSignInAttemptCookieIsHttpOnlySecureLaxHostOnlyForTenMinutes() {
        ResponseCookie cookie = SessionCookies.signInAttempt(SYNTHETIC_VALUE);

        assertThat(cookie.getName()).isEqualTo(SessionCookies.SIGN_IN);
        assertThat(cookie.isHttpOnly()).isTrue();
        assertThat(cookie.isSecure()).isTrue();
        assertThat(cookie.getSameSite()).isEqualTo("Lax");
        assertThat(cookie.getPath()).isEqualTo("/");
        assertThat(cookie.getDomain()).isNull();
        assertThat(cookie.getMaxAge()).isEqualTo(Duration.ofSeconds(600));
    }

    /**
     * The third cookie (M3.12j; Errata X124 and X140): the one builder's, and what the repository's {@code saveToken}
     * writes, on a request that is not secure, so that {@code Secure} is shown to come from the builder (Spring's default
     * would take it from the request).
     */
    @Test
    void theCsrfCookieIsReadableSecureStrictHostOnlyAndEndsWithTheBrowser() {
        ResponseCookie cookie = SessionCookies.csrf(SYNTHETIC_VALUE);
        MockHttpServletRequest notSecure = new MockHttpServletRequest("GET", "/api/v1/auth/csrf");
        MockHttpServletResponse answer = new MockHttpServletResponse();
        new AppCsrfTokenRepository()
                .saveToken(
                        new DefaultCsrfToken(SessionCookies.CSRF_HEADER, "_csrf", SYNTHETIC_VALUE), notSecure, answer);

        assertThat(cookie.getName()).isEqualTo("__Host-XSRF-TOKEN");
        assertThat(cookie.getValue()).isEqualTo(SYNTHETIC_VALUE);
        assertThat(cookie.isHttpOnly()).as("readable by the page").isFalse();
        assertThat(cookie.isSecure()).as("Secure").isTrue();
        assertThat(cookie.getSameSite()).isEqualTo("Strict");
        assertThat(cookie.getPath()).isEqualTo("/");
        assertThat(cookie.getDomain()).isNull();
        assertThat(cookie.getMaxAge().isNegative()).as("no Max-Age").isTrue();
        assertThat(notSecure.isSecure())
                .as("control: the request is not secure")
                .isFalse();
        assertThat(answer.getHeaders(HttpHeaders.SET_COOKIE)).hasSize(1);
        assertThat(answer.getHeaders(HttpHeaders.SET_COOKIE).getFirst().split("; "))
                .as("what saveToken writes: the same cookie, these attributes and no others")
                .containsExactlyInAnyOrder(
                        "__Host-XSRF-TOKEN=" + SYNTHETIC_VALUE, "Path=/", "Secure", "SameSite=Strict");
    }
}
