package gy.gov.moh.nphrl.labplatform.shared.internal;

import org.springframework.boot.flyway.autoconfigure.FlywayConfigurationCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;

/**
 * Migrations print no rows (plan M2.6c, Amendment 13, correction 4; the early privacy read of the step). Flyway prints
 * at INFO the rows of any migration statement that returns columns (a {@code SELECT}, and an {@code INSERT},
 * {@code UPDATE} or {@code DELETE} with {@code RETURNING}), which can be record data. {@code application.yaml} sets
 * {@code spring.flyway.output-query-results=false} as documentation; this customizer makes it so whatever is
 * configured, because Spring Boot 4.1.4's {@code FlywayAutoConfiguration.FlywayConfiguration.flyway} applies the bound
 * properties first ({@code configureProperties}) and the {@link FlywayConfigurationCustomizer} beans after them, in
 * their order. It has the lowest precedence; no other customizer, of the application or of Spring Boot, touches this
 * setting today.
 */
@Configuration(proxyBeanMethods = false)
class FlywayQueryOutputConfiguration {

    @Bean
    @Order(Ordered.LOWEST_PRECEDENCE)
    FlywayConfigurationCustomizer flywayPrintsNoQueryResults() {
        return configuration -> configuration.outputQueryResults(false);
    }
}
