package gy.gov.moh.nphrl.labplatform.identity.internal;

import gy.gov.moh.nphrl.labplatform.shared.ApiDocs;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Duration;
import java.util.List;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.web.util.WebUtils;

/**
 * The application's three cookies and their attributes (main-application plan section 5a (h), "Cookies"). The
 * application sets these three and no other; the test bases' {@code alwaysExpect} check fails any answer whose
 * {@code Set-Cookie} names another (M3.11).
 *
 * <p><b>The names.</b> The {@code __Host-} prefix is used in every profile. M3.11's first task (Amendment 23 (f)) probed
 * Playwright's Chromium on 25 Dec 2026: over {@code http://localhost} and {@code http://127.0.0.1} it kept the
 * {@code __Host-} cookie and sent it back (evidence {@code .reviews/evidence/m3-u4a/M3.11.md}), so the fallback names
 * without the prefix are not used.
 *
 * <p><b>Cross-site.</b> The session cookie is {@code SameSite=Lax}. Until step M3.12 brings the CSRF token (compatibility
 * C1 leaves CSRF off), that is the only cross-site barrier on the cookie path: a cross-site {@code POST}, {@code PUT} or
 * {@code DELETE} carries no cookie, a cross-site top-level {@code GET} does. Cross-site login forgery is closed (the
 * local sign-in accepts JSON only). Open until M3.12: cross-site top-level {@code GET}s that write a row, and, from a
 * same-site origin (a sibling subdomain, to which Lax sends the cookie), {@code POST}s without a body such as the
 * sign-out, and form-encoded {@code POST}s.
 *
 * <p>Nothing here logs; the values are never written anywhere but the {@code Set-Cookie} header.
 */
final class SessionCookies {

    /**
     * The session cookie: 32 random bytes, base64url; only its SHA-256 hash is stored. The name is
     * {@code shared.ApiDocs.SESSION_COOKIE_NAME} (M3.11b, Errata G2: the API description names the same cookie).
     */
    static final String SESSION = ApiDocs.SESSION_COOKIE_NAME;

    /** The OIDC sign-in attempt cookie (set from M3.15a; named here so the allow-list is complete from M3.11). */
    static final String SIGN_IN = "__Host-nphrl_signin";

    /** The readable CSRF cookie (M3.12), echoed in {@link #CSRF_HEADER}. */
    static final String CSRF = "__Host-XSRF-TOKEN";

    /** The header the page echoes the CSRF token in (section 5a (h)). */
    static final String CSRF_HEADER = "X-XSRF-TOKEN";

    /** The tab binding header (section 5a (h), M3.12). */
    static final String BINDING_HEADER = "X-Session-Binding";

    /** Every cookie name the application may set; nothing else, and never {@code JSESSIONID}. */
    static final List<String> ALL = List.of(SESSION, SIGN_IN, CSRF);

    /** The sign-in attempt's lifetime (section 5a (c)). */
    static final Duration SIGN_IN_MAX_AGE = Duration.ofMinutes(10);

    private SessionCookies() {}

    /**
     * The session cookie: {@code HttpOnly}, {@code Secure}, {@code SameSite=Lax}, {@code Path=/}, no {@code Domain} and
     * no {@code Max-Age} (it ends with the browser, and with the server's deadlines).
     */
    static ResponseCookie session(String token) {
        return ResponseCookie.from(SESSION, token)
                .httpOnly(true)
                .secure(true)
                .sameSite("Lax")
                .path("/")
                .build();
    }

    /**
     * The sign-in attempt cookie: {@code HttpOnly}, {@code Secure}, {@code SameSite=Lax} (it must come back on the
     * provider's top-level redirect), {@code Path=/}, no {@code Domain}, {@code Max-Age=600}. Used from M3.15a.
     */
    static ResponseCookie signInAttempt(String token) {
        return ResponseCookie.from(SIGN_IN, token)
                .httpOnly(true)
                .secure(true)
                .sameSite("Lax")
                .path("/")
                .maxAge(SIGN_IN_MAX_AGE)
                .build();
    }

    /** Adds the cookie as one {@code Set-Cookie} header. */
    static void add(HttpServletResponse response, ResponseCookie cookie) {
        response.addHeader(HttpHeaders.SET_COOKIE, cookie.toString());
    }

    /** The session cookie's value the browser sent, or null (an empty value counts as none). */
    static String sessionToken(HttpServletRequest request) {
        Cookie cookie = WebUtils.getCookie(request, SESSION);
        if (cookie == null || cookie.getValue() == null || cookie.getValue().isEmpty()) {
            return null;
        }
        return cookie.getValue();
    }

    /**
     * Whether the request carries a session cookie at all (any value): with a bearer token as well, the request is
     * refused (SecurityConfiguration); also used by the CSRF rule of M3.12.
     */
    static boolean carriesSessionCookie(HttpServletRequest request) {
        return WebUtils.getCookie(request, SESSION) != null;
    }
}
