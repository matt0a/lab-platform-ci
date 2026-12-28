package gy.gov.moh.nphrl.labplatform.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseCookie;

/**
 * The production attributes of the application's cookies (main-application plan M3.11, section 5a (h)'s cookie
 * table), without a Spring context. The performance harness setting of M3.26a does not exist yet, so these are the
 * only attributes there are; M3.26a adds the case "with the setting absent" around the same assertions. The CSRF
 * cookie's case joins with its repository in M3.12.
 *
 * <p>Planted fault (M3.11b): {@code httpOnly(false)} on the session cookie turns
 * {@link #theSessionCookieIsHttpOnlySecureLaxHostOnlyAndEndsWithTheBrowser} red.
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
}
