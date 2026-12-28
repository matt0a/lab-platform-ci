package gy.gov.moh.nphrl.labplatform.identity.internal;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Set;
import org.springframework.http.HttpMethod;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.OrRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;

/**
 * Which requests of the API chain need the forgery-protection token (main-application plan section 5a (h), "Where it is
 * required"; Errata G1; Erratum 7 to section 5a, X148): a request that is not {@code GET}, {@code HEAD} or
 * {@code OPTIONS} and
 *
 * <ul>
 *   <li>carries the session cookie, whatever the cookie's value and whatever the request's content type (step M3.12); or
 *   <li>is a {@code POST} to the local sign-in, the sign-out or the session activity endpoint, <b>even without a session
 *       cookie</b> (step M3.12k), so that no other site can sign a browser in as somebody else. The refusal comes before
 *       anything is read, so it tells the caller nothing about any session.
 * </ul>
 *
 * What needs none:
 *
 * <ul>
 *   <li><b>Compatibility C3:</b> the legacy {@code POST /api/v1/auth/login} never needs the token while it exists (step
 *       M3.28 removes it).
 *   <li>A request without a session cookie carries no ambient credential, so it needs no token on any other path: a
 *       protected path answers it 401 from the entry point, and a bearer request of compatibility C1 is untouched.
 *       Spring's bearer token support also exempts a request whose bearer token its resolver returns, whatever this rule
 *       says ({@code OAuth2ResourceServerConfigurer}), so a sign-out sent with a bearer token alone is not asked for the
 *       CSRF token; it has no session to end and answers 401 {@code session-ended}.
 * </ul>
 *
 * A pure check of the method, the path and the cookie's presence; nothing is loaded and nothing is logged.
 */
final class SessionCsrfRule implements RequestMatcher {

    private static final Set<String> SAFE_METHODS =
            Set.of(HttpMethod.GET.name(), HttpMethod.HEAD.name(), HttpMethod.OPTIONS.name());

    private static final RequestMatcher LEGACY_LOGIN =
            PathPatternRequestMatcher.pathPattern(HttpMethod.POST, SecurityConfiguration.LOGIN_PATH);

    private static final RequestMatcher ALWAYS = new OrRequestMatcher(
            PathPatternRequestMatcher.pathPattern(HttpMethod.POST, SecurityConfiguration.LOCAL_SIGN_IN_PATH),
            PathPatternRequestMatcher.pathPattern(HttpMethod.POST, SecurityConfiguration.LOGOUT_PATH),
            PathPatternRequestMatcher.pathPattern(HttpMethod.POST, SecurityConfiguration.SESSION_ACTIVITY_PATH));

    @Override
    public boolean matches(HttpServletRequest request) {
        if (SAFE_METHODS.contains(request.getMethod()) || LEGACY_LOGIN.matches(request)) {
            return false;
        }
        return SessionCookies.carriesSessionCookie(request) || ALWAYS.matches(request);
    }
}
