package gy.gov.moh.nphrl.labplatform.identity.internal;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Set;
import org.springframework.http.HttpMethod;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;

/**
 * Which requests of the API chain need the forgery-protection token (main-application plan section 5a (h), "Where it is
 * required"; Erratum 7 to section 5a, X148). <b>The rule's first half (step M3.12):</b> every request that is not
 * {@code GET}, {@code HEAD} or {@code OPTIONS} and carries the session cookie, whatever the cookie's value and whatever
 * the request's content type. Its second half, the local sign-in, the sign-out and the session activity endpoint even
 * without a session cookie, is step M3.12k's.
 *
 * <ul>
 *   <li><b>Compatibility C3:</b> the legacy {@code POST /api/v1/auth/login} never needs the token while it exists (step
 *       M3.28 removes it).
 *   <li>A request without a session cookie carries no ambient credential, so it needs no token: a protected path answers
 *       it 401 from the entry point, and a bearer request of compatibility C1 is untouched.
 * </ul>
 *
 * A pure check of the method, the path and the cookie's presence; nothing is loaded and nothing is logged.
 */
final class SessionCsrfRule implements RequestMatcher {

    private static final Set<String> SAFE_METHODS =
            Set.of(HttpMethod.GET.name(), HttpMethod.HEAD.name(), HttpMethod.OPTIONS.name());

    private static final RequestMatcher LEGACY_LOGIN =
            PathPatternRequestMatcher.pathPattern(HttpMethod.POST, SecurityConfiguration.LOGIN_PATH);

    @Override
    public boolean matches(HttpServletRequest request) {
        if (SAFE_METHODS.contains(request.getMethod()) || LEGACY_LOGIN.matches(request)) {
            return false;
        }
        return SessionCookies.carriesSessionCookie(request);
    }
}
