package gy.gov.moh.nphrl.labplatform.audit.internal;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.json.JsonMapper;

/**
 * The real audit listener for a sliced test context (main-application plan M4.16a): a test in another package cannot
 * name the package-private {@link AuditLog}, so it imports this configuration, which registers one {@link AuditLog} bean
 * on the context's {@link JdbcClient}. Its {@code @EventListener} methods then write {@code audit_event} rows in the
 * publishing transaction, as in the application. Used by {@code JobMaintenanceIT} (a {@code @DataJpaTest} slice, which
 * holds no Jackson mapper bean, so the listener gets a mapper of its own built as the application's default).
 */
@TestConfiguration(proxyBeanMethods = false)
public class AuditLogSlice {

    @Bean
    AuditLog auditLog(JdbcClient jdbc) {
        return new AuditLog(jdbc, JsonMapper.builder().build());
    }
}
