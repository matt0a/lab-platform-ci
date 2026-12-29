package gy.gov.moh.nphrl.labplatform.identity.internal;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import jakarta.servlet.http.Cookie;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.json.JsonMapper;

/**
 * How the session tests act as a browser (main-application plan M3.11, M3.12, M3.12k): a session cookie, a CSRF cookie
 * with the same token in {@code X-XSRF-TOKEN} (double submit: any value the test chooses passes while both agree), and
 * the tab binding in {@code X-Session-Binding}. Every helper sends all three, so a test written for M3.11 kept passing
 * when M3.12 and M3.12k turned CSRF on, and will when M3.12f turns the binding on. Nothing here prints a value.
 */
public final class SessionTestSupport {

    /** A synthetic CSRF token for requests made before any bootstrap (the double-submit check only compares). */
    public static final String TEST_CSRF_TOKEN = "synthetic-test-csrf-token-0001";

    private SessionTestSupport() {}

    /**
     * A browser's session as the tests hold it. {@link #toString()} masks all three values.
     *
     * @param cookie the session cookie's value
     * @param binding the tab binding
     * @param csrf the CSRF token (cookie and header)
     */
    public record Browser(String cookie, String binding, String csrf) {

        public Browser withCsrf(String newCsrf) {
            return new Browser(cookie, binding, newCsrf);
        }

        public Browser withBinding(String newBinding) {
            return new Browser(cookie, newBinding, csrf);
        }

        public Browser withCookie(String newCookie) {
            return new Browser(newCookie, binding, csrf);
        }

        @Override
        public String toString() {
            return "Browser[cookie=******, binding=******, csrf=******]";
        }
    }

    /** The session cookie, the CSRF cookie and header, and the binding header. */
    public static MockHttpServletRequestBuilder as(Browser browser, MockHttpServletRequestBuilder request) {
        List<Cookie> cookies = new ArrayList<>();
        if (browser.cookie() != null) {
            cookies.add(new Cookie(SessionCookies.SESSION, browser.cookie()));
        }
        if (browser.csrf() != null) {
            cookies.add(new Cookie(SessionCookies.CSRF, browser.csrf()));
            request.header(SessionCookies.CSRF_HEADER, browser.csrf());
        }
        if (!cookies.isEmpty()) {
            request.cookie(cookies.toArray(Cookie[]::new));
        }
        if (browser.binding() != null) {
            request.header(SessionCookies.BINDING_HEADER, browser.binding());
        }
        return request;
    }

    /**
     * {@link #as} with {@code headerToken} in the CSRF header in place of the browser's own token (null: no header); the
     * browser's cookies and binding are sent as they are.
     */
    public static MockHttpServletRequestBuilder asWithCsrfHeader(
            Browser browser, String headerToken, MockHttpServletRequestBuilder request) {
        as(browser.withCsrf(null), request);
        if (browser.csrf() != null) {
            request.cookie(new Cookie(SessionCookies.CSRF, browser.csrf()));
        }
        return headerToken == null ? request : request.header(SessionCookies.CSRF_HEADER, headerToken);
    }

    /** A request with the CSRF cookie and header only (an anonymous browser that has bootstrapped). */
    public static MockHttpServletRequestBuilder withCsrf(String csrf, MockHttpServletRequestBuilder request) {
        return request.cookie(new Cookie(SessionCookies.CSRF, csrf)).header(SessionCookies.CSRF_HEADER, csrf);
    }

    /** The path of the local session sign-in. */
    public static final String LOCAL_SIGN_IN = SecurityConfiguration.LOCAL_SIGN_IN_PATH;

    /**
     * {@code POST /api/v1/auth/local/sign-in} with the CSRF cookie and header (required since M3.12k)
     * and, when {@code previous} is not null, the session cookie the browser still carries.
     */
    public static MvcResult signIn(MockMvc mockMvc, String username, String password, String csrf, String previous)
            throws Exception {
        MockHttpServletRequestBuilder request = post(LOCAL_SIGN_IN)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"username\":\"" + username + "\",\"password\":\"" + password + "\"}");
        List<Cookie> cookies = new ArrayList<>();
        if (csrf != null) {
            cookies.add(new Cookie(SessionCookies.CSRF, csrf));
            request.header(SessionCookies.CSRF_HEADER, csrf);
        }
        if (previous != null) {
            cookies.add(new Cookie(SessionCookies.SESSION, previous));
        }
        if (!cookies.isEmpty()) {
            request.cookie(cookies.toArray(Cookie[]::new));
        }
        return mockMvc.perform(request).andReturn();
    }

    /**
     * The browser after a successful sign-in: the session cookie the answer set, the binding of its body, and the CSRF
     * token the answer renewed (M3.12k), or the one sent if it renewed none.
     */
    public static Browser browserAfter(MvcResult signIn, JsonMapper json, String csrfSent) throws Exception {
        if (signIn.getResponse().getStatus() != 200) {
            throw new AssertionError("sign-in answered " + signIn.getResponse().getStatus());
        }
        String cookie = setCookieValue(signIn.getResponse(), SessionCookies.SESSION)
                .orElseThrow(() -> new AssertionError("no session cookie set"));
        String binding = json.readTree(signIn.getResponse().getContentAsString())
                .get("binding")
                .asString();
        String csrf = setCookieValue(signIn.getResponse(), SessionCookies.CSRF).orElse(csrfSent);
        return new Browser(cookie, binding, csrf);
    }

    /** Signs in and returns the browser (fails if refused). */
    public static Browser signedIn(MockMvc mockMvc, JsonMapper json, String username, String password)
            throws Exception {
        return browserAfter(signIn(mockMvc, username, password, TEST_CSRF_TOKEN, null), json, TEST_CSRF_TOKEN);
    }

    /** The value of the cookie {@code name} the answer sets, if it sets it. */
    public static Optional<String> setCookieValue(MockHttpServletResponse response, String name) {
        for (String header : response.getHeaders(HttpHeaders.SET_COOKIE)) {
            if (header.startsWith(name + "=")) {
                int end = header.indexOf(';');
                return Optional.of(header.substring(name.length() + 1, end < 0 ? header.length() : end));
            }
        }
        return Optional.empty();
    }

    /** The full {@code Set-Cookie} header for {@code name}, if any (for attribute assertions). */
    public static Optional<String> setCookieHeader(MockHttpServletResponse response, String name) {
        return response.getHeaders(HttpHeaders.SET_COOKIE).stream()
                .filter(header -> header.startsWith(name + "="))
                .findFirst();
    }
}
