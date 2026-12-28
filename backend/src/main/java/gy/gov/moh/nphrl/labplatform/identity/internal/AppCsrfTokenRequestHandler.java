package gy.gov.moh.nphrl.labplatform.identity.internal;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.function.Supplier;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.security.web.csrf.CsrfTokenRequestAttributeHandler;
import org.springframework.security.web.csrf.CsrfTokenRequestHandler;

/**
 * The forgery-protection token's request handler (main-application plan, Amendment 23 (c); Erratum 7 to section 5a,
 * X148, step M3.12j), in the API chain's {@code csrf(...)} since step M3.12 ({@link SecurityConfiguration}).
 *
 * <ul>
 *   <li>{@link #handle} delegates to Spring's {@link CsrfTokenRequestAttributeHandler} with its default attribute name,
 *       which makes the deferred token available as a request attribute without loading or generating it.
 *   <li>{@link #resolveCsrfTokenValue} reads the token from the {@code X-XSRF-TOKEN} header
 *       ({@link SessionCookies#CSRF_HEADER}) only: never from a form parameter, and with no XOR masking, so the page
 *       echoes the readable cookie's value as it is and Spring's {@code CsrfFilter} compares the two plainly.
 * </ul>
 *
 * Nothing here logs.
 */
final class AppCsrfTokenRequestHandler implements CsrfTokenRequestHandler {

    private final CsrfTokenRequestAttributeHandler attributes = new CsrfTokenRequestAttributeHandler();

    @Override
    public void handle(HttpServletRequest request, HttpServletResponse response, Supplier<CsrfToken> csrfToken) {
        attributes.handle(request, response, csrfToken);
    }

    @Override
    public String resolveCsrfTokenValue(HttpServletRequest request, CsrfToken csrfToken) {
        return request.getHeader(SessionCookies.CSRF_HEADER);
    }
}
