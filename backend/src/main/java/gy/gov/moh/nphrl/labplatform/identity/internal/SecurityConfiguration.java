package gy.gov.moh.nphrl.labplatform.identity.internal;

import java.util.List;
import org.springframework.boot.actuate.info.InfoEndpoint;
import org.springframework.boot.health.actuate.endpoint.HealthEndpoint;
import org.springframework.boot.security.autoconfigure.actuate.web.servlet.EndpointRequest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.server.resource.web.BearerTokenResolver;
import org.springframework.security.oauth2.server.resource.web.DefaultBearerTokenResolver;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.AuthorizationFilter;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.OrRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;

/**
 * Web security (baseline from S1.1, plan D19; login and JWT from S1.5, plan §2.5).
 *
 * <ul>
 *   <li>OpenAPI description and Swagger UI (S1.11): public in the dev profile only
 *       ({@link #PUBLIC_API_DOCS_PROFILES}); in every other profile they are ordinary API paths that need a token.
 *   <li>Actuator: only {@code health} and {@code info} are public. Any other {@code /actuator/**} path
 *       answers 404, whether or not the endpoint exists, so the response does not reveal which management
 *       endpoints are present (only health and info are exposed anyway, see {@code application.yaml}).
 *   <li>Everything else is an OAuth2 resource server: {@code POST /api/v1/auth/login} is public, every other
 *       request needs a valid HS256 access token ({@link TokenConfiguration}) whose subject is an existing,
 *       enabled user ({@link AccessContextFilter}, which also opens the user's access scope). Failures answer
 *       401 with Problem Details and
 *       a {@code WWW-Authenticate: Bearer} challenge ({@link ProblemDetailsAuthenticationEntryPoint}).
 *       Stateless, no login page.
 * </ul>
 *
 * <p>CSRF protection is disabled on every chain on purpose: they are stateless and cookie-free (the API
 * authenticates with a bearer token in the Authorization header), so a browser cannot attach credentials to a
 * forged request, and the default session-backed token repository would create an HTTP session.
 */
@Configuration(proxyBeanMethods = false)
class SecurityConfiguration {

    static final String LOGIN_PATH = "/api/v1/auth/login";

    private static final RequestMatcher LOGIN = PathPatternRequestMatcher.pathPattern(HttpMethod.POST, LOGIN_PATH);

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
                // Stateless, cookie-free chain: no CSRF tokens (they would be stored in a new HTTP session).
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .requestCache(cache -> cache.disable());
        return http.build();
    }

    @Bean
    @Order(2)
    SecurityFilterChain defaultSecurityFilterChain(
            HttpSecurity http, JwtDecoder accessTokenDecoder, AccessContextBuilder accessContexts) throws Exception {
        ProblemDetailsAuthenticationEntryPoint entryPoint = new ProblemDetailsAuthenticationEntryPoint();
        http.authorizeHttpRequests(requests ->
                        requests.requestMatchers(LOGIN).permitAll().anyRequest().authenticated())
                .oauth2ResourceServer(resourceServer -> resourceServer
                        .jwt(jwt -> jwt.decoder(accessTokenDecoder)
                                .jwtAuthenticationConverter(new GrantsJwtAuthenticationConverter()))
                        .bearerTokenResolver(ignoringLoginRequests())
                        .authenticationEntryPoint(entryPoint))
                .exceptionHandling(exceptions -> exceptions
                        .authenticationEntryPoint(entryPoint)
                        // S1.6: every 403 is a fixed Problem Details body (no department or user named).
                        .accessDeniedHandler(new ProblemDetailsAccessDeniedHandler()))
                // Bearer-token API without cookies: no CSRF tokens, which would also create a session.
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .requestCache(cache -> cache.disable());
        // S1.6: user scope + permission authorities after JWT authentication, before authorisation (plan §2.6).
        // Authorities are the union of the user's grants: @PreAuthorize is a coarse gate only, and services must
        // still call AccessContext.requireDepartment (method security does not apply in task/system scopes).
        http.addFilterBefore(new AccessContextFilter(accessContexts), AuthorizationFilter.class);
        return http.build();
    }

    /**
     * Reads the bearer token from the Authorization header only, and ignores it on the login request so a stale
     * token left in the browser cannot block signing in again.
     */
    private static BearerTokenResolver ignoringLoginRequests() {
        DefaultBearerTokenResolver headerOnly = new DefaultBearerTokenResolver();
        return request -> LOGIN.matches(request) ? null : headerOnly.resolve(request);
    }
}
