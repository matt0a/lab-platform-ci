package gy.gov.moh.nphrl.labplatform.shared.internal;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.configuration.FluentConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.flyway.autoconfigure.FlywayConfigurationCustomizer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/**
 * The checks {@link DatabaseAccountsConfiguration}'s customizer makes before it hands the checked {@code app_role} to
 * Flyway (the privacy review of unit M4-C1a, round 2, finding 2 and note 4): a placeholder key that Flyway would read
 * as {@code app_role} (Flyway 12 lower-cases placeholder names) is refused, and so is a default schema or schema that
 * is not a plain name ({@code ${flyway:defaultSchema}} is pasted into the migration as text too). Container-free; the
 * maps are built in a fixed order, both ways round, so no case depends on a hash order.
 */
class DatabaseAccountsConfigurationTest {

    @ParameterizedTest
    @ValueSource(strings = {"app_ROLE", "APP_ROLE", "App_Role", "aPp_rOlE"})
    void aKeyThatDiffersFromAppRoleOnlyInCaseIsRefusedInAnyOrder(String variant) {
        for (Map<String, String> placeholders : List.of(
                ordered("app_role", "", variant, "x'y"),
                ordered(variant, "x'y", "app_role", ""),
                ordered(variant, "x'y", "other", "kept"))) {
            assertThatThrownBy(() -> DatabaseAccountsConfiguration.refuseCaseVariants(placeholders))
                    .as(placeholders.keySet().toString())
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessage(DatabaseAccountsConfiguration.CASE_VARIANT_REFUSED);
        }
    }

    @Test
    void exactlyAppRoleAndOtherKeysPass() {
        assertThatCode(() -> DatabaseAccountsConfiguration.refuseCaseVariants(
                        ordered("app_role", "", "app_role_x", "1", "approle", "2", "other", "3")))
                .doesNotThrowAnyException();
        assertThatCode(() -> DatabaseAccountsConfiguration.refuseCaseVariants(Map.of()))
                .doesNotThrowAnyException();
    }

    /** Round 3, note 2: a key named like one of Flyway's own placeholders meets it in the same case-blind map. */
    @ParameterizedTest
    @ValueSource(strings = {"flyway:defaultSchema", "FLYWAY:DEFAULTSCHEMA", "Flyway_user", "flyway"})
    void aKeyThatStartsWithFlywayIsRefused(String key) {
        assertThatThrownBy(() -> DatabaseAccountsConfiguration.refuseBuiltInKeys(ordered("app_role", "", key, "x'y")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage(DatabaseAccountsConfiguration.BUILT_IN_KEY_REFUSED);
    }

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {"#{|}|:", "${|]|:", "${|}|."})
    void aPlaceholderPrefixSuffixOrSeparatorOtherThanFlywaysDefaultsIsRefused(
            String prefix, String suffix, String separator) {
        assertThatThrownBy(() -> DatabaseAccountsConfiguration.refusePlaceholderSyntax(prefix, suffix, separator))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage(DatabaseAccountsConfiguration.PLACEHOLDER_SYNTAX_REFUSED);
    }

    @Test
    void flywaysDefaultSyntaxAndKeysNotStartingWithFlywayPass() {
        FluentConfiguration defaults = Flyway.configure();
        assertThatCode(() -> DatabaseAccountsConfiguration.refusePlaceholderSyntax(
                        defaults.getPlaceholderPrefix(),
                        defaults.getPlaceholderSuffix(),
                        defaults.getPlaceholderSeparator()))
                .as("Flyway's own defaults are the ones the check expects")
                .doesNotThrowAnyException();
        assertThatCode(() -> DatabaseAccountsConfiguration.refuseBuiltInKeys(
                        ordered("app_role", "", "myflyway", "1", "fly", "2", "other", "3")))
                .doesNotThrowAnyException();
    }

    @ParameterizedTest
    @ValueSource(strings = {"Public", "x'y", "s\"; DROP", "sch-ema", "1schema"})
    void aSchemaThatIsNotAPlainNameIsRefusedAsDefaultOrInTheList(String schema) {
        assertThatThrownBy(() -> DatabaseAccountsConfiguration.refuseUnplainSchemas(schema, new String[0]))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage(DatabaseAccountsConfiguration.SCHEMA_REFUSED);
        assertThatThrownBy(() -> DatabaseAccountsConfiguration.refuseUnplainSchemas(null, new String[] {"ok", schema}))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage(DatabaseAccountsConfiguration.SCHEMA_REFUSED);
    }

    @Test
    void plainOrAbsentSchemasPass() {
        assertThatCode(() -> DatabaseAccountsConfiguration.refuseUnplainSchemas(null, null))
                .doesNotThrowAnyException();
        assertThatCode(() -> DatabaseAccountsConfiguration.refuseUnplainSchemas("", new String[0]))
                .doesNotThrowAnyException();
        assertThatCode(() -> DatabaseAccountsConfiguration.refuseUnplainSchemas(
                        "flyway_output_probe", new String[] {"public", "_s2"}))
                .doesNotThrowAnyException();
    }

    /** The customizer itself makes all four checks, before it touches the placeholders. */
    @Test
    void theCustomizerRefusesACaseVariantAnUnplainSchemaABuiltInKeyAndAnotherSyntax() {
        new ApplicationContextRunner()
                .withUserConfiguration(DatabaseAccountsConfiguration.class)
                .withPropertyValues("labplatform.db.app-role=labplatform_runtime")
                .run(started -> {
                    FlywayConfigurationCustomizer customizer = started.getBean(FlywayConfigurationCustomizer.class);
                    FluentConfiguration variant = Flyway.configure().placeholders(ordered("app_ROLE", "x'y"));
                    assertThatThrownBy(() -> customizer.customize(variant))
                            .hasMessage(DatabaseAccountsConfiguration.CASE_VARIANT_REFUSED);
                    FluentConfiguration schema = Flyway.configure().defaultSchema("x'y");
                    assertThatThrownBy(() -> customizer.customize(schema))
                            .hasMessage(DatabaseAccountsConfiguration.SCHEMA_REFUSED);
                    FluentConfiguration builtIn =
                            Flyway.configure().placeholders(ordered("FLYWAY:DEFAULTSCHEMA", "x'y"));
                    assertThatThrownBy(() -> customizer.customize(builtIn))
                            .hasMessage(DatabaseAccountsConfiguration.BUILT_IN_KEY_REFUSED);
                    FluentConfiguration syntax = Flyway.configure().placeholderSeparator(".");
                    assertThatThrownBy(() -> customizer.customize(syntax))
                            .hasMessage(DatabaseAccountsConfiguration.PLACEHOLDER_SYNTAX_REFUSED);
                });
    }

    private static Map<String, String> ordered(String... keysAndValues) {
        Map<String, String> map = new LinkedHashMap<>();
        for (int i = 0; i < keysAndValues.length; i += 2) {
            map.put(keysAndValues[i], keysAndValues[i + 1]);
        }
        return map;
    }
}
