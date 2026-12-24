package gy.gov.moh.nphrl.labplatform;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.web.ErrorProperties;
import org.springframework.boot.autoconfigure.web.ErrorProperties.IncludeAttribute;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.devtools.settings.DevToolsSettings;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.ClassPathResource;

/**
 * Error responses never carry stack traces, exception class names, exception messages or binding details,
 * also in the dev profile, where Spring Boot DevTools adds its own defaults
 * ({@code spring.web.error.include-stacktrace=always}, ...) as the lowest-precedence property source.
 *
 * <p>Binds the real {@link ErrorProperties} (prefix {@code spring.web.error}, Boot 4) from the dev-like
 * property source order: {@code application-dev.yaml}, {@code application.yaml}, then the DevTools defaults.
 * Settings under the removed Boot 3 prefix {@code server.error} would be ignored and this test would fail.
 */
class ErrorResponseConfigurationTest {

    @Test
    void devToolsDefaultsWouldExposeErrorDetails() {
        // Precondition: proves the test below runs against the defaults it must override.
        Map<String, Object> devToolsDefaults = DevToolsSettings.get().getPropertyDefaults();

        assertThat(devToolsDefaults)
                .containsEntry("spring.web.error.include-stacktrace", "always")
                .containsEntry("spring.web.error.include-message", "always")
                .containsEntry("spring.web.error.include-binding-errors", "always");
    }

    @Test
    void effectiveErrorSettingsHideDetailsEvenWithDevToolsDefaults() throws IOException {
        ErrorProperties error = bindErrorPropertiesAsInDevProfile();

        assertThat(error.getIncludeStacktrace()).isEqualTo(IncludeAttribute.NEVER);
        assertThat(error.isIncludeException()).isFalse();
        assertThat(error.getIncludeMessage()).isEqualTo(IncludeAttribute.NEVER);
        assertThat(error.getIncludeBindingErrors()).isEqualTo(IncludeAttribute.NEVER);
    }

    private static ErrorProperties bindErrorPropertiesAsInDevProfile() throws IOException {
        StandardEnvironment environment = new StandardEnvironment();
        MutablePropertySources sources = environment.getPropertySources();
        sources.remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
        sources.remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);
        YamlPropertySourceLoader yaml = new YamlPropertySourceLoader();
        for (String file : new String[] {"application-dev.yaml", "application.yaml"}) {
            yaml.load(file, new ClassPathResource(file)).forEach(sources::addLast);
        }
        // DevToolsPropertyDefaultsPostProcessor adds these with addLast("devtools", ...).
        sources.addLast(new MapPropertySource("devtools", DevToolsSettings.get().getPropertyDefaults()));

        return Binder.get(environment)
                .bind("spring.web.error", ErrorProperties.class)
                .orElseGet(ErrorProperties::new);
    }
}
