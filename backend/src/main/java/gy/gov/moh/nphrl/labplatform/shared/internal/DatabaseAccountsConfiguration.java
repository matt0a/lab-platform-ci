package gy.gov.moh.nphrl.labplatform.shared.internal;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.flyway.autoconfigure.FlywayConfigurationCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;

/**
 * Settings of the database accounts (main-application plan M4.2): {@code labplatform.db.*}, and the one way the
 * runtime group role reaches the migrations.
 *
 * <p>Flyway pastes a placeholder into a migration as raw text ({@code v_role text := '${app_role}';}, and
 * {@code ${flyway:defaultSchema}} the same way), before any check the migration itself makes, so the values must be
 * checked before Flyway is configured. The customizer below takes the bound, checked {@link DatabaseAccountsProperties}:
 * Spring Boot's Flyway auto-configuration resolves every {@link FlywayConfigurationCustomizer} bean while it builds the
 * {@code Flyway} bean, before the migration runs, so a refused value stops the start with nothing migrated, with lazy
 * initialisation too (the customizer, and with it the properties, are created on that demand).
 *
 * <p>The customizer writes the checked value over the key {@code app_role}. Flyway 12 reads placeholder names without
 * regard to case ({@code PlaceholderReplacingReader.CaseInsensitiveMap} lower-cases each key, and of two keys that
 * collide the one copied last wins, in a plain {@code HashMap}'s order), so a configured key such as {@code app_ROLE}
 * could replace the checked value: the customizer refuses to start, with {@link #CASE_VARIANT_REFUSED}, when the
 * placeholders hold any key other than exactly {@code app_role} that equals it ignoring case. For the same reason it
 * refuses, with {@link #BUILT_IN_KEY_REFUSED}, a configured key that starts with {@code flyway} ignoring case (Flyway's
 * own {@code flyway:defaultSchema} and the like meet configured keys in that map), and, with
 * {@link #PLACEHOLDER_SYNTAX_REFUSED}, a placeholder prefix, suffix or separator other than Flyway's defaults (with
 * another separator, a plain configured key could supply a built-in). It also refuses, with {@link #SCHEMA_REFUSED}, a
 * configured default schema or schema that is not a plain name. What it cannot see is left to steps M4.4 and M4.4a: a
 * customizer of someone else's ordered after this one, a Flyway run outside the application, and a hostile schema
 * name reached through {@code current_schema()}. {@code application.yaml}
 * only gives the placeholder a literal empty value, for the test slices that run the migrations without the
 * application's configuration classes.
 *
 * <p>Order: just before {@code FlywayQueryOutputConfiguration}'s customizer (lowest precedence), after any other; the
 * two touch different settings.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(DatabaseAccountsProperties.class)
class DatabaseAccountsConfiguration {

    /** The placeholder the audit log's append-only migration reads. */
    static final String APP_ROLE_PLACEHOLDER = "app_role";

    static final String CASE_VARIANT_REFUSED = "spring.flyway.placeholders holds a key that differs from app_role only"
            + " in letter case. Flyway reads placeholder names without regard to case, so it could replace the checked"
            + " value: remove it, and set labplatform.db.app-role instead.";

    static final String BUILT_IN_KEY_REFUSED = "spring.flyway.placeholders holds a key that starts with flyway."
            + " Flyway's own placeholders, such as flyway:defaultSchema, are read from the same names without regard"
            + " to case, so such a key could replace one of them: remove it.";

    static final String PLACEHOLDER_SYNTAX_REFUSED = "spring.flyway.placeholder-prefix, placeholder-suffix and"
            + " placeholder-separator must keep Flyway's defaults: the migrations, and the checks made before Flyway"
            + " runs, rely on them.";

    /** Flyway 12's defaults ({@code FlywayModel}), which the migrations and the checks here are written for. */
    static final String DEFAULT_PREFIX = "${";

    static final String DEFAULT_SUFFIX = "}";

    static final String DEFAULT_SEPARATOR = ":";

    static final String SCHEMA_REFUSED = "spring.flyway.default-schema and spring.flyway.schemas must each be a plain"
            + " schema name: lower case letters, digits and underscores, starting with a letter or an underscore, at"
            + " most 63 characters.";

    private static final Pattern PLAIN_NAME = Pattern.compile(DatabaseAccountsProperties.ROLE_NAME);

    @Bean
    @Order(Ordered.LOWEST_PRECEDENCE - 1)
    FlywayConfigurationCustomizer flywayAppRoleFromCheckedSetting(DatabaseAccountsProperties accounts) {
        return configuration -> {
            refuseCaseVariants(configuration.getPlaceholders());
            refuseBuiltInKeys(configuration.getPlaceholders());
            refusePlaceholderSyntax(
                    configuration.getPlaceholderPrefix(),
                    configuration.getPlaceholderSuffix(),
                    configuration.getPlaceholderSeparator());
            refuseUnplainSchemas(configuration.getDefaultSchema(), configuration.getSchemas());
            // Flyway replaces the whole map, so the others are carried over.
            Map<String, String> placeholders = new HashMap<>(configuration.getPlaceholders());
            placeholders.put(APP_ROLE_PLACEHOLDER, accounts.appRole());
            configuration.placeholders(placeholders);
        };
    }

    /** Refuses any key other than exactly {@code app_role} that Flyway would read as {@code app_role}. */
    static void refuseCaseVariants(Map<String, String> placeholders) {
        for (String key : placeholders.keySet()) {
            if (!APP_ROLE_PLACEHOLDER.equals(key)
                    && (APP_ROLE_PLACEHOLDER.equalsIgnoreCase(key)
                            // As Flyway lower-cases (the default locale), and as the root locale does.
                            || APP_ROLE_PLACEHOLDER.equals(key.toLowerCase())
                            || APP_ROLE_PLACEHOLDER.equals(key.toLowerCase(Locale.ROOT)))) {
                throw new IllegalStateException(CASE_VARIANT_REFUSED);
            }
        }
    }

    /**
     * Refuses a configured key that starts with {@code flyway}, ignoring case: Flyway adds its own placeholders
     * ({@code flyway:defaultSchema}, {@code flyway:user} and the like) to the same case-insensitive map.
     */
    static void refuseBuiltInKeys(Map<String, String> placeholders) {
        for (String key : placeholders.keySet()) {
            if (key.regionMatches(true, 0, "flyway", 0, "flyway".length())) {
                throw new IllegalStateException(BUILT_IN_KEY_REFUSED);
            }
        }
    }

    /** Refuses a placeholder prefix, suffix or separator other than Flyway's defaults. */
    static void refusePlaceholderSyntax(String prefix, String suffix, String separator) {
        if (!DEFAULT_PREFIX.equals(prefix) || !DEFAULT_SUFFIX.equals(suffix) || !DEFAULT_SEPARATOR.equals(separator)) {
            throw new IllegalStateException(PLACEHOLDER_SYNTAX_REFUSED);
        }
    }

    /** Refuses a default schema or schema that is not a plain name; an absent or empty default schema is not set. */
    static void refuseUnplainSchemas(String defaultSchema, String[] schemas) {
        if (defaultSchema != null
                && !defaultSchema.isEmpty()
                && !PLAIN_NAME.matcher(defaultSchema).matches()) {
            throw new IllegalStateException(SCHEMA_REFUSED);
        }
        for (String schema : schemas == null ? new String[0] : schemas) {
            if (schema == null || !PLAIN_NAME.matcher(schema).matches()) {
                throw new IllegalStateException(SCHEMA_REFUSED);
            }
        }
    }
}
