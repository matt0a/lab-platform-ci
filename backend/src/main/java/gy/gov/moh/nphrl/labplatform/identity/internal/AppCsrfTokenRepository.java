package gy.gov.moh.nphrl.labplatform.identity.internal;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.security.web.csrf.CsrfTokenRepository;
import org.springframework.security.web.csrf.DeferredCsrfToken;

/**
 * The forgery-protection token's repository (main-application plan, Amendment 23 (c); Erratum 7 to section 5a, X148,
 * step M3.12j), in the API chain's {@code csrf(...)} since step M3.12 ({@link SecurityConfiguration}).
 *
 * <ul>
 *   <li><b>Loading</b> goes through a wrapped Spring {@link CookieCsrfTokenRepository}, configured from
 *       {@link SessionCookies}' constants ({@link SessionCookies#CSRF} and {@link SessionCookies#CSRF_HEADER}), so the
 *       name it reads is the name {@link SessionCookies#csrf} writes: one name for the writer and the reader.
 *   <li><b>{@link #loadDeferredToken} never saves</b>: a missing token is generated in memory (to be compared and
 *       refused), and no cookie is written, so a refused write that carried no CSRF cookie gets a 403 with no
 *       {@code Set-Cookie}. (Spring's default deferred token saves one: {@code RepositoryDeferredCsrfToken}.)
 *   <li><b>{@link #saveToken}</b> writes the one cookie {@link SessionCookies#csrf} builds (readable, {@code Secure}
 *       always, never taken from the request, {@code SameSite=Strict}, {@code Path=/}, no {@code Domain}, no
 *       {@code Max-Age}), as one {@code Set-Cookie} header. Spring's {@code CookieCsrfTokenRepository.saveToken} builds
 *       its cookie inside and only writes it to a response (spring-security-web 7.1.4), so it could not give a
 *       controller the header to return; this repository does not use it.
 *   <li><b>{@code saveToken(null)}</b> writes Spring's form of a deletion: the same cookie expired ({@code Max-Age=0},
 *       an empty value, the same name, path and attributes, so that a browser honours a {@code __Host-} deletion), and
 *       marks the request so that loading returns nothing for the rest of it (a request attribute of this class's own;
 *       Spring's is private to its class). Spring's {@code CsrfAuthenticationStrategy} would call it, but Amendment 23
 *       replaces that strategy with one that does nothing, so no path of today reaches it.
 * </ul>
 *
 * Nothing here logs; a token's value is written only to the {@code Set-Cookie} header.
 */
final class AppCsrfTokenRepository implements CsrfTokenRepository {

    /** Set on a request whose token was deleted ({@code saveToken(null)}): loading then returns nothing. */
    private static final String REMOVED = AppCsrfTokenRepository.class.getName() + ".REMOVED";

    private final CookieCsrfTokenRepository cookies;

    AppCsrfTokenRepository() {
        this.cookies = CookieCsrfTokenRepository.withHttpOnlyFalse();
        this.cookies.setCookieName(SessionCookies.CSRF);
        this.cookies.setHeaderName(SessionCookies.CSRF_HEADER);
        this.cookies.setCookiePath("/");
    }

    @Override
    public CsrfToken generateToken(HttpServletRequest request) {
        return cookies.generateToken(request);
    }

    /**
     * A new token's value, for the local sign-in's answer (step M3.12k), which sets it in the cookie {@link
     * SessionCookies#csrf} builds; nothing is saved here. A plain value, so that the sign-in's controller uses no Spring
     * Security type (Errata G9's list of reviewed classes stays as it is).
     */
    String newTokenValue(HttpServletRequest request) {
        return generateToken(request).getToken();
    }

    @Override
    public void saveToken(CsrfToken token, HttpServletRequest request, HttpServletResponse response) {
        if (token == null) {
            SessionCookies.add(response, SessionCookies.expiredCsrf());
            request.setAttribute(REMOVED, Boolean.TRUE);
        } else {
            SessionCookies.add(response, SessionCookies.csrf(token.getToken()));
            request.removeAttribute(REMOVED);
        }
    }

    @Override
    public CsrfToken loadToken(HttpServletRequest request) {
        if (Boolean.TRUE.equals(request.getAttribute(REMOVED))) {
            return null;
        }
        return cookies.loadToken(request);
    }

    /** The request's token, or a new one generated in memory; never saved here. */
    @Override
    public DeferredCsrfToken loadDeferredToken(HttpServletRequest request, HttpServletResponse response) {
        return new InMemory(this, request);
    }

    /** Loads on first use, once; a missing token is generated and not saved. */
    private static final class InMemory implements DeferredCsrfToken {

        private final AppCsrfTokenRepository repository;
        private final HttpServletRequest request;
        private CsrfToken token;
        private boolean generated;

        InMemory(AppCsrfTokenRepository repository, HttpServletRequest request) {
            this.repository = repository;
            this.request = request;
        }

        @Override
        public CsrfToken get() {
            init();
            return token;
        }

        @Override
        public boolean isGenerated() {
            init();
            return generated;
        }

        private void init() {
            if (token != null) {
                return;
            }
            token = repository.loadToken(request);
            generated = token == null;
            if (generated) {
                token = repository.generateToken(request);
            }
        }
    }
}
