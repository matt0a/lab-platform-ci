package gy.gov.moh.nphrl.labplatform.identity.internal;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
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
 *       echoes the readable cookie's value as it is. <b>It hands Spring's {@code CsrfFilter} the value only when it is the
 *       expected one, and otherwise nothing</b> (Codex's review of unit M3-U5c, round 2, finding 2): the filter puts a
 *       value that does not match into the message of its {@code InvalidCsrfTokenException} (spring-security-web 7.1.4),
 *       and an old token is a secret all the same. The comparison is {@link MessageDigest#isEqual}'s, constant in time,
 *       as the filter's own is, which then runs again on what it is handed. "Nothing" is null and not a fixed word: the
 *       filter never takes null for the expected token, while a fixed word would match a cookie that held it. One
 *       text is outside this handler: Spring's firewall names a header's value in its own exception when the value
 *       holds a character it does not allow, a message written at DEBUG only; a token this application issues holds
 *       no such character (privacy review of unit M3-U5c, second confirm).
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
        String sent = request.getHeader(SessionCookies.CSRF_HEADER);
        if (sent == null) {
            return null;
        }
        boolean expected = MessageDigest.isEqual(
                csrfToken.getToken().getBytes(StandardCharsets.UTF_8), sent.getBytes(StandardCharsets.UTF_8));
        return expected ? sent : null;
    }
}
