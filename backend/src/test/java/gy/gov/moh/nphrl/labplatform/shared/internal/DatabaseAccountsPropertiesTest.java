package gy.gov.moh.nphrl.labplatform.shared.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.PropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import org.springframework.core.io.ClassPathResource;

/**
 * {@code labplatform.db.app-role} (main-application plan M4.2): the runtime group role that the audit log's append-only
 * migration grants to. Empty by default (one account); a value that is not a plain role name is refused at binding
 * with a fixed text; and {@code application.yaml} hands the setting to Flyway as the placeholder {@code app_role},
 * under exactly that key, empty when the setting is not set (Flyway refuses a placeholder with no value).
 */
class DatabaseAccountsPropertiesTest {

    private final ApplicationContextRunner context =
            new ApplicationContextRunner().withUserConfiguration(DatabaseAccountsConfiguration.class);

    @Test
    void theDefaultIsEmpty() {
        assertThat(new DatabaseAccountsProperties(null).appRole()).isEmpty();
        context.run(started -> assertThat(
                        started.getBean(DatabaseAccountsProperties.class).appRole())
                .isEmpty());
    }

    @ParameterizedTest
    @ValueSource(strings = {"labplatform_runtime", "_r", "a", "r2_d2"})
    void aPlainRoleNameIsAccepted(String value) {
        assertThat(new DatabaseAccountsProperties(value).appRole()).isEqualTo(value);
    }

    @Test
    void aNameOfSixtyThreeCharactersIsTheLongestAccepted() {
        String longest = "r" + "x".repeat(62);
        assertThat(new DatabaseAccountsProperties(longest).appRole()).isEqualTo(longest);
        assertThatThrownBy(() -> new DatabaseAccountsProperties(longest + "x"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage(DatabaseAccountsProperties.INVALID_APP_ROLE);
    }

    @ParameterizedTest
    @ValueSource(strings = {" ", "Runtime", "1role", "run-time", "run time", "role\"; DROP", "r'x", "rôle"})
    void anythingElseIsRefusedWithTheFixedText(String value) {
        // Exactly the constant, so the value is never repeated (the constant contains spaces, so a check that it
        // does not contain the value would wrongly fail for the blank value).
        assertThatThrownBy(() -> new DatabaseAccountsProperties(value))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage(DatabaseAccountsProperties.INVALID_APP_ROLE);
    }

    @Test
    void aRefusedValueStopsTheStartWithTheFixedText() {
        context.withPropertyValues("labplatform.db.app-role=Not-A-Role").run(started -> {
            assertThat(started).hasFailed();
            assertThat(started.getStartupFailure()).rootCause().hasMessage(DatabaseAccountsProperties.INVALID_APP_ROLE);
        });
    }

    @Test
    void aConfiguredRoleIsBound() {
        context.withPropertyValues("labplatform.db.app-role=labplatform_runtime")
                .run(started -> assertThat(started.getBean(DatabaseAccountsProperties.class)
                                .appRole())
                        .isEqualTo("labplatform_runtime"));
    }

    @Test
    void theBaseConfigurationGivesFlywayThePlaceholderUnderItsOwnKey() throws IOException {
        assertThat(flywayPlaceholders(Map.of())).containsExactly(Map.entry("app_role", ""));
        assertThat(flywayPlaceholders(Map.of("labplatform.db.app-role", "labplatform_runtime")))
                .containsExactly(Map.entry("app_role", "labplatform_runtime"));
        assertThat(flywayPlaceholders(Map.of("LABPLATFORM_DB_APPROLE", "labplatform_runtime")))
                .as("the environment variable's form")
                .containsExactly(Map.entry("app_role", "labplatform_runtime"));
    }

    /** {@code spring.flyway.placeholders} as Spring Boot binds it from the packaged {@code application.yaml}. */
    private static Map<String, String> flywayPlaceholders(Map<String, Object> settings) throws IOException {
        StandardEnvironment environment = new StandardEnvironment();
        environment.getPropertySources().remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
        environment.getPropertySources().remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);
        if (!settings.isEmpty()) {
            // A dotted name as a plain setting; anything else as an environment variable, under the name Spring
            // Boot gives the process environment (so its relaxed mapping applies).
            environment
                    .getPropertySources()
                    .addFirst(
                            settings.keySet().iterator().next().contains(".")
                                    ? new MapPropertySource("settings", settings)
                                    : new SystemEnvironmentPropertySource(
                                            StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME, settings));
        }
        // The packaged file: the test resources hold no application.yaml of their own.
        for (PropertySource<?> source :
                new YamlPropertySourceLoader().load("application.yaml", new ClassPathResource("application.yaml"))) {
            environment.getPropertySources().addLast(source);
        }
        // As SpringApplication does: placeholders then resolve through the relaxed names too.
        ConfigurationPropertySources.attach(environment);
        return Binder.get(environment)
                .bind("spring.flyway.placeholders", Bindable.mapOf(String.class, String.class))
                .orElse(Map.of());
    }
}
