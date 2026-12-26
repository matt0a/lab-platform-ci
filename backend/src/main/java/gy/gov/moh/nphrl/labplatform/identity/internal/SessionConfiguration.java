package gy.gov.moh.nphrl.labplatform.identity.internal;

import java.time.Clock;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * The session store's settings and helpers (main-application plan M3.10): {@link SessionProperties} (and, from M3.10a,
 * {@link SessionCheckPoolProperties}), the session's own clock (the system clock in UTC; a test context declares a
 * {@code @Primary} one it controls) and the no-op hooks (a test context replaces them with latches).
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties({SessionProperties.class, SessionCheckPoolProperties.class, RequestBudgetProperties.class
})
class SessionConfiguration {

    @Bean
    SessionClock sessionClock() {
        return new SessionClock(Clock.systemUTC());
    }

    @Bean
    SessionHooks sessionHooks() {
        return new SessionHooks();
    }
}
