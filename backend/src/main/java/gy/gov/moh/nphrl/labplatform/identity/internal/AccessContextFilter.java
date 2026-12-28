package gy.gov.moh.nphrl.labplatform.identity.internal;

import gy.gov.moh.nphrl.labplatform.identity.AccessContext;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.Permission;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.context.SecurityContextHolderStrategy;
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Opens the {@code UserScope} of each authenticated API request (plan §2.2, §2.6 layer 1). Runs in the API
 * security filter chain after JWT authentication and exception translation, before authorisation:
 *
 * <ol>
 *   <li>builds the user's access context with {@link AccessContextBuilder} (grants from {@link IdentityLookup},
 *       the one deliberately unscoped read, cached 60 s, never the token's claims; effective permissions against the
 *       department catalog, S3b.1), the same builder {@code GET /api/v1/me} uses;
 *   <li>an unknown or disabled user fails with {@link InvalidBearerTokenException}, which the exception
 *       translation turns into the usual 401 Problem Details;
 *   <li>replaces the authentication with one carrying the context's permissions as
 *       authorities (plain names, e.g. {@code RESULT_READ}), so {@code @PreAuthorize} works;
 *   <li>opens the user scope for the rest of the request and clears it in {@code finally}, also when the
 *       request fails.
 * </ol>
 *
 * <p><b>Two credentials</b> (main-application plan M3.11, compatibility C1): the access token as above, and a session
 * cookie admitted by {@link AppSecurityContextRepository} ({@link AppSessionAuthentication}), for which an unknown or
 * inactive user fails with {@link SessionEndedException} (401 {@code /problems/session-ended}) and the authentication
 * is replaced, for the request only, by an {@link AppRequestAuthentication} with the same authorities.
 *
 * <p>Unauthenticated requests (the public login, or requests about to be refused with 401) pass through without a
 * scope. Not a Spring bean, so it is never registered as a servlet filter of its own.
 *
 * <p><b>Leaked scope:</b> if a scope is already active on the thread when any request enters (a bug elsewhere),
 * the request is refused with a fixed 500 Problem Details response and never runs under that context. The leaked
 * scope is left alone (it is not this filter's to close) and logged without identifiers.
 *
 * <p><b>Authorities are a coarse gate.</b> They are the union of the user's grants across departments, so
 * {@code @PreAuthorize("hasAuthority('RESULT_ENTER')")} only says "allowed somewhere". Services must still call
 * {@code AccessContext.requireDepartment(departmentId, permission)} for the department they touch. Method security
 * does not apply in department task or system scopes (no Spring Security authentication), so services rely on
 * {@code AccessContext} checks, never on {@code @PreAuthorize} alone.
 */
final class AccessContextFilter extends OncePerRequestFilter {

    private static final String INVALID = "The access token is not valid.";

    static final String LEAKED_SCOPE_BODY = "{\"type\":\"about:blank\",\"title\":\"Internal Server Error\","
            + "\"status\":500,\"detail\":\"The request could not be processed.\"}";

    private static final Logger log = LoggerFactory.getLogger(AccessContextFilter.class);

    private final AccessContextBuilder accessContexts;
    private final SecurityContextHolderStrategy securityContexts = SecurityContextHolder.getContextHolderStrategy();

    AccessContextFilter(AccessContextBuilder accessContexts) {
        this.accessContexts = accessContexts;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (AccessContextHolder.current().isPresent()) {
            log.error("Request refused: an access scope was still active on the request thread");
            response.setStatus(HttpStatus.INTERNAL_SERVER_ERROR.value());
            response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
            response.setCharacterEncoding(StandardCharsets.UTF_8.name());
            response.getWriter().write(LEAKED_SCOPE_BODY);
            return;
        }
        Authentication authentication = securityContexts.getContext().getAuthentication();
        if (authentication instanceof AppSessionAuthentication session) {
            // Main-application plan M3.11, Amendment 23 (g): the session path. The admitted session's user is loaded
            // as a token's is; an unknown or inactive user gets the 401 session-ended (through the exception
            // translation and the entry point). For this request only, the authentication becomes an
            // AppRequestAuthentication with the permission authorities; it is never stored.
            AppPrincipal principal = session.getPrincipal();
            AccessContext access = accessContexts
                    .forUser(principal.userId())
                    .orElseThrow(SessionEndedException::new)
                    .access();
            // M3.11a: the admitted session (its id, binding and admission time, as SessionService.admit answered it) is
            // recorded on the thread with the user scope, for the commit guard, and cleared with it. It must be the
            // one the repository admitted for this request; anything else is refused as an ended session.
            SessionResults.AdmittedSession admitted = AppSecurityContextRepository.admittedSession(request);
            if (admitted == null || !admitted.sessionId().equals(principal.sessionId())) {
                throw new SessionEndedException();
            }
            SecurityContext withAuthorities = securityContexts.createEmptyContext();
            withAuthorities.setAuthentication(new AppRequestAuthentication(principal, authorities(access)));
            securityContexts.setContext(withAuthorities);
            try (AccessContextHolder.OpenScope scope = AccessContextHolder.openUserScope(access);
                    AdmittedRequests.Open recorded = AdmittedRequests.open(admitted)) {
                chain.doFilter(request, response);
            }
            return;
        }
        if (!(authentication instanceof JwtAuthenticationToken token)) {
            chain.doFilter(request, response);
            return;
        }
        UUID userId = GrantsJwtAuthenticationConverter.subjectOf(token.getToken());
        AccessContext access = accessContexts
                .forUser(userId)
                .orElseThrow(() -> new InvalidBearerTokenException(INVALID))
                .access();

        SecurityContext withAuthorities = securityContexts.createEmptyContext();
        withAuthorities.setAuthentication(
                new JwtAuthenticationToken(token.getToken(), authorities(access), token.getName()));
        securityContexts.setContext(withAuthorities);

        try (AccessContextHolder.OpenScope scope = AccessContextHolder.openUserScope(access)) {
            chain.doFilter(request, response);
        }
    }

    private static List<GrantedAuthority> authorities(AccessContext access) {
        return access.permissions().stream()
                .map(Permission::authority)
                .<GrantedAuthority>map(SimpleGrantedAuthority::new)
                .toList();
    }
}
