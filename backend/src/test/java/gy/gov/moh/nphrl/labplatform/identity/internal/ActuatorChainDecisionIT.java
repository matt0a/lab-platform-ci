package gy.gov.moh.nphrl.labplatform.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import gy.gov.moh.nphrl.labplatform.TestcontainersConfiguration;
import jakarta.servlet.Filter;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authorization.AuthorizationResult;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter;
import org.springframework.security.web.FilterChainProxy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.AuthorizationFilter;
import org.springframework.security.web.context.AbstractSecurityWebApplicationInitializer;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

/**
 * The actuator chain's own authorisation decision, on the production configuration (plan Amendment 24, change (f),
 * step F.2; CVE-2026-59414, closed by Spring Boot 4.1.3). Only {@code health} and {@code info} are opened, through
 * {@code EndpointRequest.to(HealthEndpoint.class, InfoEndpoint.class)}; everything else under {@code /actuator/**} meets
 * {@code anyRequest().denyAll()} ({@code SecurityConfiguration}).
 *
 * <p>This class has its own context: {@code management.endpoints.web.exposure.include=health,info,env} as a test
 * property, so that {@code env} IS mapped and a denial cannot pass by the endpoint simply not existing. Closed after the
 * class ({@link DirtiesContext}), so its database container does not stay up.
 *
 * <ul>
 *   <li><b>Positive mapping controls</b>, through a {@code MockMvc} built WITHOUT the security filter (for the control
 *       only): {@code /actuator/env} answers 200, and {@code /actuator/health} is routed (not 404; it may be 200 or
 *       503, because the readiness contributors can be {@code OUT_OF_SERVICE} while the rollups build).
 *   <li><b>The decision itself</b>, for an anonymous request: the {@link SecurityFilterChain} that
 *       {@link FilterChainProxy} selects (the first whose {@code matches} is true), then that chain's
 *       {@link AuthorizationFilter#getAuthorizationManager()}, called with a {@link MockHttpServletRequest} on the
 *       context's {@code ServletContext} ({@code EndpointRequest} is an {@code ApplicationContextRequestMatcher}).
 *       Denied: {@code /actuator/env}, {@code /actuator/env/}, {@code /actuator/beans/}. Granted:
 *       {@code /actuator/health}, {@code /actuator/info} and {@code /actuator/health/x/y} (Spring Boot 4.1.4's
 *       {@code EndpointRequest} builds {@code /actuator/health/**} and {@code /actuator/info/**}, line 212: the path
 *       plus {@code "/**"}, which also matches the bare path; {@code to(Class...)} includes no links, line 82).
 *   <li><b>Through the whole chain</b>, a {@code MockMvc} WITH the security filter: {@code /actuator/env} answers 404
 *       (the deny, answered as 404 by the chain's handlers); {@code /actuator/health/x/y} answers 404 as well, but that
 *       404 is the health endpoint's (components hidden: {@code HealthEndpointSupport.getResult} returns nothing for a
 *       path below the root), after the chain has granted it. The two are asserted apart: the decision case shows the
 *       grant, this one the endpoint's answer.
 * </ul>
 *
 * Fault 4 of step F.2 ({@code denyAll()} changed to {@code permitAll()}) turns the denied decisions and the whole-chain
 * {@code /actuator/env} red; the granted decisions, the mapping controls and the health 404 stay green.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = "management.endpoints.web.exposure.include=health,info,env")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class ActuatorChainDecisionIT {

    private static final Authentication ANONYMOUS = new AnonymousAuthenticationToken(
            "actuator-chain-decision", "anonymousUser", AuthorityUtils.createAuthorityList("ROLE_ANONYMOUS"));

    @Autowired
    private WebApplicationContext context;

    private FilterChainProxy chains;

    @BeforeEach
    void securityFilterChain() {
        Filter filter = context.getBean(AbstractSecurityWebApplicationInitializer.DEFAULT_FILTER_NAME, Filter.class);
        assertThat(filter).as("the security filter").isInstanceOf(FilterChainProxy.class);
        chains = (FilterChainProxy) filter;
    }

    @Test
    void theMappingControlsAnswerWithoutTheSecurityFilter() throws Exception {
        MockMvc unsecured = MockMvcBuilders.webAppContextSetup(context).build();

        assertThat(unsecured
                        .perform(get("/actuator/env"))
                        .andReturn()
                        .getResponse()
                        .getStatus())
                .as("env is mapped in this context")
                .isEqualTo(200);
        assertThat(unsecured
                        .perform(get("/actuator/health"))
                        .andReturn()
                        .getResponse()
                        .getStatus())
                .as("health is routed")
                .isNotEqualTo(404);
    }

    @Test
    void anythingButHealthAndInfoIsDeniedByTheChain() {
        assertThat(decisions("/actuator/env", "/actuator/env/", "/actuator/beans/"))
                .as("the chain's decisions (true: granted)")
                .isEqualTo(Map.of("/actuator/env", false, "/actuator/env/", false, "/actuator/beans/", false));
    }

    @Test
    void healthInfoAndPathsBelowHealthAreGrantedByTheChain() {
        assertThat(decisions("/actuator/health", "/actuator/info", "/actuator/health/x/y"))
                .as("the chain's decisions (true: granted)")
                .isEqualTo(Map.of("/actuator/health", true, "/actuator/info", true, "/actuator/health/x/y", true));
    }

    @Test
    void throughTheWholeChainEnvAnswersNotFound() throws Exception {
        MockMvc secured =
                MockMvcBuilders.webAppContextSetup(context).addFilters(chains).build();

        assertThat(secured.perform(get("/actuator/env"))
                        .andReturn()
                        .getResponse()
                        .getStatus())
                .as("/actuator/env through the chain")
                .isEqualTo(404);
    }

    @Test
    void throughTheWholeChainAPathBelowHealthGetsTheEndpointsNotFound() throws Exception {
        MockMvc secured =
                MockMvcBuilders.webAppContextSetup(context).addFilters(chains).build();

        assertThat(secured.perform(get("/actuator/health/x/y"))
                        .andReturn()
                        .getResponse()
                        .getStatus())
                .as("/actuator/health/x/y through the chain (granted; the endpoint's own 404)")
                .isEqualTo(404);
    }

    /** Each path's decision, so that a failure names every path at once. */
    private Map<String, Boolean> decisions(String... paths) {
        Map<String, Boolean> decisions = new LinkedHashMap<>();
        for (String path : paths) {
            decisions.put(path, granted(path));
        }
        return decisions;
    }

    /** The decision of the chain that {@link FilterChainProxy} selects for an anonymous GET of {@code path}. */
    private boolean granted(String path) {
        MockHttpServletRequest request = new MockHttpServletRequest(context.getServletContext(), "GET", path);
        SecurityFilterChain chain = chains.getFilterChains().stream()
                .filter(candidate -> candidate.matches(request))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no security filter chain matches " + path));
        // The actuator chain is the one without a resource server (SecurityConfiguration, @Order(1)).
        assertThat(chain.getFilters())
                .as("the chain selected for %s is the actuator chain (no bearer token filter)", path)
                .noneMatch(BearerTokenAuthenticationFilter.class::isInstance);
        AuthorizationFilter authorization = chain.getFilters().stream()
                .filter(AuthorizationFilter.class::isInstance)
                .map(AuthorizationFilter.class::cast)
                .findFirst()
                .orElseThrow(() -> new AssertionError("no AuthorizationFilter in the chain for " + path));
        AuthorizationResult result = authorization.getAuthorizationManager().authorize(() -> ANONYMOUS, request);
        return result != null && result.isGranted();
    }
}
