package gy.gov.moh.nphrl.labplatform.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Method;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.context.annotation.Profile;
import org.springframework.core.annotation.Order;
import org.springframework.core.env.Profiles;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;

/**
 * The security chain that makes the OpenAPI description and Swagger UI public exists in the dev profile only
 * (plan step S1.11, privacy-security review of S1.5): never in demo, ci, test, prod or the default profile, not
 * even when one of those is combined with dev (prod since the code review of A27-U0). Evaluates the bean method's real {@link Profile} annotation;
 * {@code ApiDocsExposureIT} proves the behaviour with real startups.
 */
class PublicApiDocsProfileTest {

    @ParameterizedTest
    @ValueSource(strings = {"dev", "dev,other"})
    void publicInDev(String profiles) throws NoSuchMethodException {
        assertThat(publicWith(profiles)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "",
                "default",
                "demo",
                "ci",
                "test",
                "prod",
                "dev,demo",
                "demo,dev",
                "dev,ci",
                "dev,test",
                "dev,prod",
                "prod,dev"
            })
    void neverPublicOutsideDev(String profiles) throws NoSuchMethodException {
        assertThat(publicWith(profiles)).isFalse();
    }

    @Test
    void chainRunsBeforeTheApiChainAndCoversOnlyTheDocsPaths() throws NoSuchMethodException {
        assertThat(chainMethod().getAnnotation(Order.class).value()).isZero();
        assertThat(SecurityConfiguration.API_DOCS_PATHS)
                .containsExactly(
                        "/v3/api-docs", "/v3/api-docs/**", "/v3/api-docs.yaml", "/swagger-ui.html", "/swagger-ui/**");
    }

    private static boolean publicWith(String profiles) throws NoSuchMethodException {
        MockEnvironment environment = new MockEnvironment();
        environment.setActiveProfiles(profiles.isEmpty() ? new String[0] : profiles.split(","));
        String[] expressions = chainMethod().getAnnotation(Profile.class).value();
        assertThat(List.of(expressions)).containsExactly(SecurityConfiguration.PUBLIC_API_DOCS_PROFILES);
        return environment.acceptsProfiles(Profiles.of(expressions));
    }

    private static Method chainMethod() throws NoSuchMethodException {
        return SecurityConfiguration.class.getDeclaredMethod("publicApiDocsSecurityFilterChain", HttpSecurity.class);
    }
}
