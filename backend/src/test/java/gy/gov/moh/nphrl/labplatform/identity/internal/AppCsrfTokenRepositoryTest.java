package gy.gov.moh.nphrl.labplatform.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.servlet.http.Cookie;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.security.web.csrf.DeferredCsrfToken;

/**
 * The forgery-protection token's repository without a chain (main-application plan, Erratum 7 to section 5a, X148, step
 * M3.12j): the round trip through one cookie name, the deletion, and the deferred token that is never saved. The
 * attributes of the cookie are {@link CookieAttributesTest}'s. No assertion prints a token: values are compared as
 * booleans.
 *
 * <p>Planted faults (the step's): the deferred token saving again (Spring's default) turns
 * {@link #aDeferredTokenOnARequestWithNoCookieIsGeneratedAndWritesNothing} red; the wrapped repository reading another
 * cookie name turns {@link #aSavedTokenSentBackLoadsAsTheSameToken} red.
 */
class AppCsrfTokenRepositoryTest {

    private final AppCsrfTokenRepository repository = new AppCsrfTokenRepository();

    @Test
    void aSavedTokenSentBackLoadsAsTheSameToken() {
        MockHttpServletRequest first = new MockHttpServletRequest("GET", "/api/v1/auth/csrf");
        MockHttpServletResponse answer = new MockHttpServletResponse();
        CsrfToken generated = repository.generateToken(first);

        repository.saveToken(generated, first, answer);
        MockHttpServletRequest next = new MockHttpServletRequest("POST", "/api/v1/samples");
        next.setCookies(new Cookie(
                SessionCookies.CSRF,
                SessionTestSupport.setCookieValue(answer, SessionCookies.CSRF).orElseThrow()));
        CsrfToken loaded = repository.loadToken(next);
        DeferredCsrfToken deferred = repository.loadDeferredToken(next, new MockHttpServletResponse());

        assertThat(generated.getHeaderName())
                .as("the generated token names the header the page echoes it in")
                .isEqualTo(SessionCookies.CSRF_HEADER);
        assertThat(loaded != null && loaded.getToken().equals(generated.getToken()))
                .as("the cookie sent back loads as the same token")
                .isTrue();
        assertThat(loaded.getHeaderName()).isEqualTo(SessionCookies.CSRF_HEADER);
        assertThat(deferred.isGenerated())
                .as("the deferred token is the cookie's")
                .isFalse();
        assertThat(deferred.get().getToken().equals(generated.getToken()))
                .as("the deferred token is the same token")
                .isTrue();
    }

    @Test
    void savingNoTokenExpiresTheCookieAndLoadsNothingForTheRestOfTheRequest() {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/v1/samples");
        request.setCookies(new Cookie(SessionCookies.CSRF, "synthetic-test-only-csrf"));
        assertThat(repository.loadToken(request) != null)
                .as("control: the request's cookie loads before the deletion")
                .isTrue();
        MockHttpServletResponse answer = new MockHttpServletResponse();

        repository.saveToken(null, request, answer);

        List<String> headers = answer.getHeaders(HttpHeaders.SET_COOKIE);
        assertThat(headers.size()).as("one Set-Cookie").isOne();
        assertThat(headers.getFirst().startsWith(SessionCookies.CSRF + "=;"))
                .as("the same name, an empty value")
                .isTrue();
        assertThat(attributesOf(headers.getFirst()))
                .as("expired, with the cookie's own path and attributes and no others")
                .containsExactlyInAnyOrder("Path=/", "Secure", "SameSite=Strict", "Max-Age=0");
        assertThat(repository.loadToken(request) == null)
                .as("nothing loads for the rest of the request")
                .isTrue();
    }

    @Test
    void aDeferredTokenOnARequestWithNoCookieIsGeneratedAndWritesNothing() {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/v1/samples");
        MockHttpServletResponse answer = new MockHttpServletResponse();

        DeferredCsrfToken deferred = repository.loadDeferredToken(request, answer);

        assertThat(deferred.isGenerated()).as("no cookie: generated").isTrue();
        assertThat(deferred.get() == deferred.get())
                .as("one token to compare with")
                .isTrue();
        assertThat(answer.getHeaderNames())
                .as("nothing is written to the answer")
                .isEmpty();
    }

    /** The attributes after the value; {@code Expires} (a date, beside {@code Max-Age=0}) left out. */
    private static List<String> attributesOf(String setCookie) {
        return Arrays.stream(setCookie.split(";"))
                .skip(1)
                .map(String::strip)
                .filter(attribute -> !attribute.startsWith("Expires="))
                .toList();
    }
}
