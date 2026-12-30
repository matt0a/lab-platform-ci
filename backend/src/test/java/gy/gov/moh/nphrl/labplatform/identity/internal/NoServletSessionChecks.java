package gy.gov.moh.nphrl.labplatform.identity.internal;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.ResultMatcher;

/**
 * The no-servlet-session rule and the response-cookie contract, checked on every MockMvc answer of the test bases
 * (main-application plan M3.11, section 5a (c), "No servlet session, anywhere", and (h)'s cookie table):
 *
 * <ol>
 *   <li>the request holds no servlet session ({@code getSession(false) == null});
 *   <li>no {@code JSESSIONID} cookie is set, and every {@code Set-Cookie} names one of the application's three cookies
 *       ({@link SessionCookies#ALL});
 *   <li>the sign-out answer ({@code POST /api/v1/auth/logout}) and every 401 {@code session-ended} or
 *       {@code session-changed} answer carry no {@code Set-Cookie} at all.
 * </ol>
 *
 * <p>A failure names the method, the path (no query string) and the cookie names, never a cookie value.
 */
public final class NoServletSessionChecks {

    private NoServletSessionChecks() {}

    /** The three checks, for {@code alwaysExpect}. */
    public static ResultMatcher noServletSession() {
        return result -> {
            MockHttpServletRequest request = result.getRequest();
            MockHttpServletResponse response = result.getResponse();
            String where = request.getMethod() + " " + request.getRequestURI();
            if (request.getSession(false) != null) {
                throw new AssertionError("A servlet session exists after " + where);
            }
            List<String> names = setCookieNames(response);
            for (String name : names) {
                if (name.equalsIgnoreCase("JSESSIONID")) {
                    throw new AssertionError("JSESSIONID was set by " + where);
                }
                if (!SessionCookies.ALL.contains(name)) {
                    throw new AssertionError(
                            "A cookie outside the application's three was set by " + where + ": " + name);
                }
            }
            if (!names.isEmpty() && mustSetNoCookie(request, response)) {
                throw new AssertionError("An answer that must set no cookie set " + names + ": " + where + " ("
                        + response.getStatus() + ")");
            }
        };
    }

    /** The names of every cookie the answer sets, from the headers and from {@code addCookie}. */
    static List<String> setCookieNames(MockHttpServletResponse response) {
        List<String> names = new ArrayList<>();
        for (String header : response.getHeaders(HttpHeaders.SET_COOKIE)) {
            int equals = header.indexOf('=');
            names.add((equals < 0 ? header : header.substring(0, equals)).trim());
        }
        for (jakarta.servlet.http.Cookie cookie : response.getCookies()) {
            if (!names.contains(cookie.getName())) {
                names.add(cookie.getName());
            }
        }
        return names;
    }

    private static boolean mustSetNoCookie(MockHttpServletRequest request, MockHttpServletResponse response)
            throws Exception {
        if ("POST".equals(request.getMethod()) && SecurityConfiguration.LOGOUT_PATH.equals(request.getRequestURI())) {
            return true;
        }
        if (response.getStatus() != 401) {
            return false;
        }
        String body = response.getContentAsString().toLowerCase(Locale.ROOT);
        return body.contains(SessionProblems.SESSION_ENDED_TYPE) || body.contains(SessionProblems.SESSION_CHANGED_TYPE);
    }
}
