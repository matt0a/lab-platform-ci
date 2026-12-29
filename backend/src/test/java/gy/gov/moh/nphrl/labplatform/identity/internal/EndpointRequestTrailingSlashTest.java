package gy.gov.moh.nphrl.labplatform.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.boot.actuate.autoconfigure.endpoint.EndpointAutoConfiguration;
import org.springframework.boot.actuate.autoconfigure.endpoint.web.WebEndpointAutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.health.actuate.endpoint.HealthEndpoint;
import org.springframework.boot.health.autoconfigure.actuate.endpoint.HealthEndpointAutoConfiguration;
import org.springframework.boot.health.autoconfigure.contributor.HealthContributorAutoConfiguration;
import org.springframework.boot.health.autoconfigure.registry.HealthContributorRegistryAutoConfiguration;
import org.springframework.boot.security.autoconfigure.actuate.web.servlet.EndpointRequest;
import org.springframework.boot.security.autoconfigure.actuate.web.servlet.RequestMatcherProvider;
import org.springframework.boot.security.autoconfigure.actuate.web.servlet.SecurityRequestMatchersManagementContextConfiguration;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.boot.webmvc.autoconfigure.DispatcherServletAutoConfiguration;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.web.context.ConfigurableWebApplicationContext;
import org.springframework.web.context.WebApplicationContext;

/**
 * A regression on the advisory's trigger, CVE-2026-59414 (plan Amendment 24, change (f), step F.2): an endpoint path
 * mapping that ends in {@code /}. It tests Spring Boot's fix, not the application's configuration;
 * {@code ProfileConfigFilesTest} pins that no configuration file sets a path mapping, a base path or a health group's
 * additional path.
 *
 * <p><b>The smallest set with which {@code EndpointRequest} resolves:</b> {@link EndpointAutoConfiguration},
 * {@link WebEndpointAutoConfiguration} (the {@code PathMappedEndpoints}), {@link HealthContributorAutoConfiguration},
 * {@link HealthContributorRegistryAutoConfiguration} and {@link HealthEndpointAutoConfiguration} (the health endpoint
 * itself, which needs a contributor registry), and the management request-matcher configuration
 * ({@link SecurityRequestMatchersManagementContextConfiguration}, whose {@code RequestMatcherProvider} needs the
 * {@code DispatcherServletPath} of {@link DispatcherServletAutoConfiguration}).
 *
 * <ul>
 *   <li><b>Control:</b> without a path mapping, {@code EndpointRequest.to(HealthEndpoint.class)} matches
 *       {@code /actuator/health/x}, on both versions.
 *   <li><b>The trigger:</b> with {@code management.endpoints.web.path-mapping.health=health/}, on 4.1.4 it matches
 *       {@code /actuator/health/x}; on 4.1.2 it does not, because the pattern becomes {@code /actuator/health//**} and
 *       the empty element does not match {@code x}. A path mapping keeps its slash
 *       ({@code MappingWebEndpointPathMapper.getRootPath} returns the property as written); the base path does not
 *       ({@code WebEndpointProperties.cleanBasePath} removes it), so the trigger is the mapping.
 * </ul>
 *
 * Fault 5 (i) of step F.2 runs this class on Spring Boot 4.1.2: the trigger fails, the control stays green.
 */
class EndpointRequestTrailingSlashTest {

    private final WebApplicationContextRunner runner = new WebApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(
                    EndpointAutoConfiguration.class,
                    WebEndpointAutoConfiguration.class,
                    HealthContributorAutoConfiguration.class,
                    HealthContributorRegistryAutoConfiguration.class,
                    HealthEndpointAutoConfiguration.class,
                    DispatcherServletAutoConfiguration.class,
                    // Among the auto-configurations, not as a user configuration: its nested configuration's
                    // @ConditionalOnBean(DispatcherServletPath) must see DispatcherServletAutoConfiguration's bean,
                    // which a user configuration, registered on its own terms, did not (checked: no provider bean).
                    SecurityRequestMatchersManagementContextConfiguration.class));

    @Test
    void withoutAPathMappingHealthMatchesAPathBelowIt() {
        runner.run(context -> {
            assertThat(context).hasSingleBean(RequestMatcherProvider.class);
            assertThat(matches(context.getSourceApplicationContext(), "/actuator/health/x"))
                    .as("EndpointRequest.to(HealthEndpoint.class) and /actuator/health/x, no path mapping")
                    .isTrue();
        });
    }

    @Test
    void aPathMappingEndingInASlashStillMatchesAPathBelowIt() {
        runner.withPropertyValues("management.endpoints.web.path-mapping.health=health/")
                .run(context -> {
                    assertThat(context).hasSingleBean(RequestMatcherProvider.class);
                    assertThat(matches(context.getSourceApplicationContext(), "/actuator/health/x"))
                            .as("EndpointRequest.to(HealthEndpoint.class) and /actuator/health/x, mapping health/")
                            .isTrue();
                });
    }

    /** Whether {@code EndpointRequest.to(HealthEndpoint.class)} matches a GET of {@code path} in {@code context}. */
    private static boolean matches(ConfigurableWebApplicationContext context, String path) {
        // EndpointRequest finds its context through the servlet context, as in a running application.
        context.getServletContext().setAttribute(WebApplicationContext.ROOT_WEB_APPLICATION_CONTEXT_ATTRIBUTE, context);
        RequestMatcher matcher = EndpointRequest.to(HealthEndpoint.class);
        return matcher.matches(new MockHttpServletRequest(context.getServletContext(), "GET", path));
    }
}
