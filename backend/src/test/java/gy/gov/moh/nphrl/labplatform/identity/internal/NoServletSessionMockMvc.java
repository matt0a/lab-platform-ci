package gy.gov.moh.nphrl.labplatform.identity.internal;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcBuilderCustomizer;
import org.springframework.context.annotation.Bean;

/**
 * Adds {@link NoServletSessionChecks#noServletSession()} to every request of the auto-configured MockMvc
 * ({@code alwaysExpect}; main-application plan M3.11). Imported by each test base that uses {@code @AutoConfigureMockMvc}
 * ({@code DepartmentIsolationIT}, {@code StatelessSecurityTests}, {@code OpenApiSpecTestSupport},
 * {@code SeededUsersIntegrationTest} and, since the merge of the import's upload, {@code ImportGateCase}), so every class
 * built on them is checked.
 */
@TestConfiguration(proxyBeanMethods = false)
public class NoServletSessionMockMvc {

    @Bean
    MockMvcBuilderCustomizer noServletSessionOnEveryAnswer() {
        return builder -> builder.alwaysExpect(NoServletSessionChecks.noServletSession());
    }
}
