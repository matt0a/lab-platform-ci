package gy.gov.moh.nphrl.labplatform.shared.internal;

import java.util.HashMap;
import java.util.Map;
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
 * <p>Flyway pastes a placeholder into a migration as raw text ({@code v_role text := '${app_role}';}), before any check
 * the migration itself makes, so the value must be checked before Flyway is configured. The customizer below takes the
 * bound, checked {@link DatabaseAccountsProperties}: Spring Boot's Flyway auto-configuration resolves every
 * {@link FlywayConfigurationCustomizer} bean while it builds the {@code Flyway} bean, before the migration runs, so a
 * refused value stops the start with nothing migrated, with lazy initialisation too (the customizer, and with it the
 * properties, are created on that demand). It sets {@code app_role} whatever {@code spring.flyway.placeholders} holds;
 * {@code application.yaml} only gives the placeholder a literal empty value, for the test slices that run the
 * migrations without the application's configuration classes.
 *
 * <p>Order: just before {@code FlywayQueryOutputConfiguration}'s customizer (lowest precedence), after any other; the
 * two touch different settings.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(DatabaseAccountsProperties.class)
class DatabaseAccountsConfiguration {

    /** The placeholder the audit log's append-only migration reads. */
    static final String APP_ROLE_PLACEHOLDER = "app_role";

    @Bean
    @Order(Ordered.LOWEST_PRECEDENCE - 1)
    FlywayConfigurationCustomizer flywayAppRoleFromCheckedSetting(DatabaseAccountsProperties accounts) {
        return configuration -> {
            // Flyway replaces the whole map, so the others are carried over.
            Map<String, String> placeholders = new HashMap<>(configuration.getPlaceholders());
            placeholders.put(APP_ROLE_PLACEHOLDER, accounts.appRole());
            configuration.placeholders(placeholders);
        };
    }
}
