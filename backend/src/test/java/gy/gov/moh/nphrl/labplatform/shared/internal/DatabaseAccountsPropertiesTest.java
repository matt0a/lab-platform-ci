package gy.gov.moh.nphrl.labplatform.shared.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.lang.reflect.Constructor;
import java.util.Map;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.configuration.FluentConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.diagnostics.FailureAnalysis;
import org.springframework.boot.diagnostics.FailureAnalyzer;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.flyway.autoconfigure.FlywayConfigurationCustomizer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.PropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import org.springframework.core.io.ClassPathResource;

/**
 * {@code labplatform.db.app-role} (main-application plan M4.2): the runtime group role that the audit log's append-only
 * migration grants to. Empty by default (one account); a value that is not a plain role name is refused at binding
 * with a fixed text, as are {@code public}, {@code none} and {@code pg_} names; the checked value reaches Flyway as
 * the placeholder {@code app_role} only through {@link DatabaseAccountsConfiguration}'s customizer, and
 * {@code application.yaml} gives the placeholder only a literal empty value (Flyway refuses a placeholder with no
 * value), never the raw setting.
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
    @ValueSource(strings = {"labplatform_runtime", "_r", "a", "r2_d2", "publics", "nones", "pg", "xpg_r", "_pg_r"})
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
    @ValueSource(
            strings = {
                " ",
                "Runtime",
                "1role",
                "run-time",
                "run time",
                "role\"; DROP",
                "r'x",
                "rôle",
                "public",
                "none",
                "pg_",
                "pg_monitor",
                "pg_labplatform"
            })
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

    /**
     * Spring Boot's own report of the refused setting (its bind-failure analyser, printed as "APPLICATION FAILED TO
     * START") gives the fixed text as the reason and no value: the refusal comes from the record's constructor, after
     * every setting is bound, so the report names only the prefix {@code labplatform.db} and has no "Value" line
     * (observed on Spring Boot 4.1.4; the review expected one). {@code ENVIRONMENT.md} says so.
     */
    @Test
    void springBootsFailureReportGivesTheFixedReasonAndNotTheValue() {
        context.withPropertyValues("labplatform.db.app-role=Not-A-Role").run(started -> {
            String report = bindFailureReport(started.getStartupFailure());
            assertThat(report)
                    .contains("Failed to bind properties under 'labplatform.db'")
                    .contains("Reason: java.lang.IllegalArgumentException: "
                            + DatabaseAccountsProperties.INVALID_APP_ROLE)
                    .doesNotContain("Not-A-Role")
                    .doesNotContain("Value:");
        });
    }

    @Test
    void theCustomizerGivesFlywayTheCheckedValueOverAnyOtherAndKeepsTheOtherPlaceholders() {
        context.withPropertyValues("labplatform.db.app-role=labplatform_runtime")
                .run(started -> {
                    FluentConfiguration configuration =
                            Flyway.configure().placeholders(Map.of("app_role", "x'y", "other", "kept"));
                    started.getBean(FlywayConfigurationCustomizer.class).customize(configuration);
                    assertThat(configuration.getPlaceholders())
                            .containsExactlyInAnyOrderEntriesOf(
                                    Map.of("app_role", "labplatform_runtime", "other", "kept"));
                });
        context.run(started -> {
            FluentConfiguration configuration = Flyway.configure();
            started.getBean(FlywayConfigurationCustomizer.class).customize(configuration);
            assertThat(configuration.getPlaceholders()).containsEntry("app_role", "");
        });
    }

    @Test
    void theBaseConfigurationGivesFlywayOnlyALiteralEmptyValueNeverTheRawSetting() throws IOException {
        assertThat(flywayPlaceholders(Map.of())).containsExactly(Map.entry("app_role", ""));
        assertThat(flywayPlaceholders(Map.of("labplatform.db.app-role", "x'y")))
                .containsExactly(Map.entry("app_role", ""));
        assertThat(flywayPlaceholders(Map.of("LABPLATFORM_DB_APPROLE", "x'y")))
                .as("the environment variable's form")
                .containsExactly(Map.entry("app_role", ""));
    }

    /** The description Spring Boot's bind-failure analyser (package-private in Spring Boot 4.1.4) gives a failure. */
    private static String bindFailureReport(Throwable failure) throws ReflectiveOperationException {
        Constructor<?> constructor = Class.forName("org.springframework.boot.diagnostics.analyzer.BindFailureAnalyzer")
                .getDeclaredConstructor();
        constructor.setAccessible(true);
        FailureAnalysis analysis = ((FailureAnalyzer) constructor.newInstance()).analyze(failure);
        assertThat(analysis)
                .as("the bind-failure analyser recognises the failure")
                .isNotNull();
        return analysis.getDescription();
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
