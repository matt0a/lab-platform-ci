package gy.gov.moh.nphrl.labplatform.identity.internal;

import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import org.springframework.boot.actuate.info.InfoEndpoint;
import org.springframework.boot.health.actuate.endpoint.HealthEndpoint;
import org.springframework.boot.security.autoconfigure.actuate.web.servlet.EndpointRequest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.server.resource.BearerTokenErrors;
import org.springframework.security.oauth2.server.resource.web.BearerTokenResolver;
import org.springframework.security.oauth2.server.resource.web.DefaultBearerTokenResolver;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.AuthorizationFilter;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.OrRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.util.StringUtils;

/**
 * Web security (baseline from S1.1, plan D19; login and JWT from S1.5, plan §2.5).
 *
 * <ul>
 *   <li>OpenAPI description and Swagger UI (S1.11): public in the dev profile only
 *       ({@link #PUBLIC_API_DOCS_PROFILES}); in every other profile they are ordinary API paths that need a token.
 *   <li>Actuator: only {@code health} and {@code info} are public. Any other {@code /actuator/**} path
 *       answers 404, whether or not the endpoint exists, so the response does not reveal which management
 *       endpoints are present (only health and info are exposed anyway, see {@code application.yaml}).
 *   <li>Everything else is the API chain. Its public requests (the legacy {@code POST /api/v1/auth/login}, the local
 *       sign-in and {@code GET /api/v1/auth/mode}) need nothing, and neither a bearer token nor a session cookie is
 *       read on them. Every other request needs either the application's session cookie, admitted by
 *       {@link AppSecurityContextRepository}, or, under compatibility C1 until step M3.28, a valid HS256 access token
 *       ({@link TokenConfiguration}); either way the user must exist and be enabled ({@link AccessContextFilter},
 *       which also opens the user's access scope). <b>A request that carries both a session cookie (whatever its
 *       state) and an {@code Authorization} header starting with {@code bearer} in any letter case (well formed or
 *       not) is refused with 401</b>, before any admission, scope, session check or token read or validation: neither
 *       credential is chosen for it (the main session's decision of 26 Dec 2026, D351, from the privacy review of unit
 *       M3-U4a's confirm round, note 1: on a shared browser one user's live cookie and another user's token must not
 *       run the second user's requests as the first). One check says what "both credentials" is,
 *       {@link #carriesBothCredentials}, a pure header check; the bearer token resolver asks it after its public check
 *       and before Spring's own resolver (step M3.12m), and step M3.12f's binding filter will ask the same one. Failures
 *       answer 401 with Problem Details: a token's, and the two credentials together, with a
 *       {@code WWW-Authenticate: Bearer} challenge; a refused cookie's as {@code /problems/session-ended}
 *       ({@link ProblemDetailsAuthenticationEntryPoint}). Stateless, no login page. The {@code DPoP} scheme is no
 *       credential here: Spring Security 7.1 adds the filter that reads it only where a chain calls
 *       {@code oauth2ResourceServer(...).dPoP(...)}. Never call it, not even with a matcher that matches nothing.
 * </ul>
 *
 * <p><b>Sessions (main-application plan M3.11).</b> The API chain also admits the application's session cookie through
 * {@link AppSecurityContextRepository} (the only stored context), alongside the token of compatibility C1;
 * {@link AccessContextFilter} handles both. Spring's default logout is off on every chain. Every call this class makes to
 * {@code exceptionHandling}, {@code authenticationEntryPoint}, {@code accessDeniedHandler} and {@code addFilter*} stays
 * here (the rule Unit A27-U0 and stage 4 pin).
 *
 * <p><b>CSRF is off under compatibility C1 until step M3.12</b>, on every chain: the default session-backed token
 * repository would create an HTTP session, and M3.12 brings the cookie-to-header token. Since M3.11 the API chain
 * accepts the session cookie, which a browser does attach to a forged request; until M3.12 the cookie's
 * {@code SameSite=Lax} is the only cross-site barrier on the cookie path (from another site, a {@code POST}, {@code PUT}
 * or {@code DELETE} carries no cookie; a top-level {@code GET} does). Cross-site login forgery is closed: the local
 * sign-in accepts {@code application/json} only, which a cross-site form cannot send without a preflight, and no CORS is
 * configured (privacy review of unit M3-U4a, round 1, finding 2). What stays open until steps M3.12 and M3.12k (the
 * {@code POST}s) and M3.12c (the {@code GET}s) close it (main-application plan, Erratum 6 to section 5a, X123's window
 * paragraph, (a) and (b), as Erratum 7, X145 (i), words it): <b>from another site</b>, a top-level {@code GET} (a link
 * or a redirect) carries the session cookie, so any {@code GET} under {@code /api/v1} can be started, those that write a
 * row among them (an export's audit row, an audited read); <b>from a same-site origin</b> (a sibling subdomain of the
 * deployment's domain, to which Lax sends the cookie on every request): any {@code GET}, every {@code POST} whose
 * endpoint reads its body whatever its content type (a form can send {@code text/plain}, {@code multipart/form-data}
 * and a form encoding without a preflight), and the {@code POST}s without a body, such as the sign-out. A {@code PUT},
 * a {@code DELETE} and a body sent as {@code application/json} need a preflight, which no CORS configuration answers.
 * Until those steps are merged, no deployment, no real data and no stack used by anyone but the builders signs in by
 * cookie ({@code docs/DEFERRED.md}, item 172, which names the units).
 */
@Configuration(proxyBeanMethods = false)
class SecurityConfiguration {

    static final String LOGIN_PATH = "/api/v1/auth/login";

    private static final RequestMatcher LOGIN = PathPatternRequestMatcher.pathPattern(HttpMethod.POST, LOGIN_PATH);

    /** M3.11: the local session sign-in (public; in {@code local} mode only, a 404 otherwise). */
    static final String LOCAL_SIGN_IN_PATH = "/api/v1/auth/local/sign-in";

    /** M3.11: the sign-out (needs a session). */
    static final String LOGOUT_PATH = "/api/v1/auth/logout";

    /** M3.11: the identity mode (public, both modes). */
    static final String MODE_PATH = "/api/v1/auth/mode";

    /** M3.11: the session read (needs a session; exempt from the tab binding in M3.12). */
    static final String SESSION_PATH = "/api/v1/session";

    /** M3.13: "still here" (needs a session); named here because M3.12's CSRF rule covers it. */
    static final String SESSION_ACTIVITY_PATH = "/api/v1/session/activity";

    private static final RequestMatcher LOCAL_SIGN_IN =
            PathPatternRequestMatcher.pathPattern(HttpMethod.POST, LOCAL_SIGN_IN_PATH);

    private static final RequestMatcher MODE = PathPatternRequestMatcher.pathPattern(HttpMethod.GET, MODE_PATH);

    /** Every public request of the API chain: the legacy login (C1), the local sign-in and the mode. */
    private static final RequestMatcher PUBLIC = new OrRequestMatcher(LOGIN, LOCAL_SIGN_IN, MODE);

    /**
     * Profiles in which the OpenAPI description and Swagger UI are public (S1.11): dev, and nothing else; never beside
     * prod (found in the code review of A27-U0).
     */
    static final String PUBLIC_API_DOCS_PROFILES = "dev & !demo & !ci & !test & !prod";

    /** springdoc's default paths: the description (JSON, YAML, Swagger UI config) and Swagger UI. */
    static final List<String> API_DOCS_PATHS =
            List.of("/v3/api-docs", "/v3/api-docs/**", "/v3/api-docs.yaml", "/swagger-ui.html", "/swagger-ui/**");

    private static final RequestMatcher PUBLIC_API_DOCS = new OrRequestMatcher(API_DOCS_PATHS.stream()
            .map(path -> (RequestMatcher) PathPatternRequestMatcher.pathPattern(HttpMethod.GET, path))
            .toList());

    /**
     * Dev only: the OpenAPI description and Swagger UI are readable without a token, so {@code npm run gen:api}
     * can read the live spec. Acceptable because the dev profile binds to 127.0.0.1 (plan D19). Never active in
     * demo, ci, test, prod or the default profile, even when combined with dev: there these paths fall through to the
     * API chain and need a token (and springdoc is switched off outside dev and test, so they answer 404).
     * Only GET is public; the matcher assumes springdoc's default paths ({@code ProfileConfigFilesTest} pins
     * that they are not changed).
     */
    @Bean
    @Order(0)
    @Profile(PUBLIC_API_DOCS_PROFILES)
    SecurityFilterChain publicApiDocsSecurityFilterChain(HttpSecurity http) throws Exception {
        http.securityMatcher(PUBLIC_API_DOCS)
                .authorizeHttpRequests(requests -> requests.anyRequest().permitAll())
                // M3.11, Amendment 23 (b): Spring's default logout is off on every chain.
                .logout(logout -> logout.disable())
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .requestCache(cache -> cache.disable());
        return http.build();
    }

    @Bean
    @Order(1)
    SecurityFilterChain actuatorSecurityFilterChain(HttpSecurity http) throws Exception {
        http.securityMatcher("/actuator/**")
                .authorizeHttpRequests(requests -> requests.requestMatchers(
                                EndpointRequest.to(HealthEndpoint.class, InfoEndpoint.class))
                        .permitAll()
                        .anyRequest()
                        .denyAll())
                .exceptionHandling(exceptions -> exceptions
                        .authenticationEntryPoint(new HttpStatusEntryPoint(HttpStatus.NOT_FOUND))
                        .accessDeniedHandler(
                                (request, response, denied) -> response.setStatus(HttpStatus.NOT_FOUND.value())))
                .logout(logout -> logout.disable())
                // Stateless, cookie-free chain: no CSRF tokens (they would be stored in a new HTTP session).
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .requestCache(cache -> cache.disable());
        return http.build();
    }

    @Bean
    @Order(2)
    SecurityFilterChain defaultSecurityFilterChain(
            HttpSecurity http,
            JwtDecoder accessTokenDecoder,
            AccessContextBuilder accessContexts,
            AppSecurityContextRepository sessionContexts)
            throws Exception {
        ProblemDetailsAuthenticationEntryPoint entryPoint = new ProblemDetailsAuthenticationEntryPoint();
        http.authorizeHttpRequests(requests -> requests.requestMatchers(PUBLIC)
                        .permitAll()
                        .anyRequest()
                        .authenticated())
                .oauth2ResourceServer(resourceServer -> resourceServer
                        .jwt(jwt -> jwt.decoder(accessTokenDecoder)
                                .jwtAuthenticationConverter(new GrantsJwtAuthenticationConverter()))
                        .bearerTokenResolver(ignoringPublicRequests())
                        .authenticationEntryPoint(entryPoint))
                .exceptionHandling(exceptions -> exceptions
                        .authenticationEntryPoint(entryPoint)
                        // S1.6: every 403 is a fixed Problem Details body (no department or user named).
                        .accessDeniedHandler(new ProblemDetailsAccessDeniedHandler()))
                // M3.11, section 5a (c), Amendment 23 (s): the session cookie is the only stored context; the
                // repository loads it through SessionService.admit and stores nothing else (research item 15: a
                // shared repository survives STATELESS).
                .securityContext(context -> context.securityContextRepository(sessionContexts))
                // M3.11, Amendment 23 (b): no default /logout (the application's sign-out is POST /api/v1/auth/logout).
                .logout(logout -> logout.disable())
                // CSRF arrives with M3.12 (compatibility C1 until then): a cookie-to-header token, never in a session.
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .requestCache(cache -> cache.disable());
        // S1.6: user scope + permission authorities after JWT authentication, before authorisation (plan §2.6).
        // Authorities are the union of the user's grants: @PreAuthorize is a coarse gate only, and services must
        // still call AccessContext.requireDepartment (method security does not apply in task/system scopes).
        http.addFilterBefore(new AccessContextFilter(accessContexts), AuthorizationFilter.class);
        return http.build();
    }

    /** Why a request with both credentials is refused (an OAuth2 error description; never written to an answer). */
    static final String BOTH_CREDENTIALS = "A request carries both a session cookie and a bearer token";

    /**
     * The one check for "this request carries both credentials" (main-application plan, Erratum 7 to section 5a, X148,
     * step M3.12m): the session cookie is present, whatever its value ({@link SessionCookies#carriesSessionCookie}), and
     * the request's first {@code Authorization} header starts with {@code bearer} in any letter case, no space required.
     * That is Spring Security's own prefix test (spring-security-oauth2-resource-server 7.1.4,
     * {@code DefaultBearerTokenResolver}: it reads the first header with {@code getHeader} and returns no token unless
     * the header starts so; anything after the prefix that is not a well-formed token makes it throw), so the check is
     * true wherever Spring's resolver, built with its defaults as here, returns a token or throws; its parameter
     * transport is off, so a token in a parameter is never read. A pure header check: it adds no throw of its own
     * (Spring's firewall wrapper can throw from {@code getHeader}), never decodes or validates a token and never calls
     * Spring's resolver. {@link AppSecurityContextRepository} asks it as well, so that such a request is not admitted
     * on an ERROR dispatch either, where the resolver does not run.
     */
    static boolean carriesBothCredentials(HttpServletRequest request) {
        return SessionCookies.carriesSessionCookie(request)
                && StringUtils.startsWithIgnoreCase(request.getHeader(HttpHeaders.AUTHORIZATION), "bearer");
    }

    /**
     * Reads the bearer token from the Authorization header only, in three steps (step M3.12m). First the public check:
     * on the public requests (the two sign-ins and the mode) it reads no token and refuses nothing, so a stale token
     * left in the browser cannot block signing in again. Then {@link #carriesBothCredentials}: a request that carries a
     * session cookie (whatever its state) and a bearer {@code Authorization} header, well formed or not, is refused: the
     * {@link OAuth2AuthenticationException} it throws leaves Spring Security's bearer token filter for the entry point
     * (the 401 of a refused token) before the session is loaded, any scope is opened, or the token is read, decoded or
     * validated (the main session's decision of 26 Dec 2026, D351, replacing "the cookie decides" of the code review's
     * round 1, finding 7). Only then Spring's resolver, with its defaults.
     */
    static BearerTokenResolver ignoringPublicRequests() {
        DefaultBearerTokenResolver headerOnly = new DefaultBearerTokenResolver();
        return request -> {
            if (PUBLIC.matches(request)) {
                return null;
            }
            if (carriesBothCredentials(request)) {
                throw new OAuth2AuthenticationException(BearerTokenErrors.invalidRequest(BOTH_CREDENTIALS));
            }
            return headerOnly.resolve(request);
        };
    }

    /**
     * Whether {@code request} is one of the API chain's public requests. Such a request is never admitted on a session
     * cookie and runs in no user scope ({@link AppSecurityContextRepository}; code review of unit M3-U4a, round 1,
     * finding 5).
     */
    static boolean isPublic(HttpServletRequest request) {
        return PUBLIC.matches(request);
    }
}
