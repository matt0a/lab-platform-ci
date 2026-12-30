package gy.gov.moh.nphrl.labplatform.retention.internal;

import gy.gov.moh.nphrl.labplatform.retention.RetentionClock;
import java.time.Clock;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Infrastructure of the retention job (main-application plan, section 5d, part (g); step M4.16a): its settings, its
 * default clock, and {@code @Scheduled} support for the daily run. The jobs and the rollups enable scheduling too;
 * enabling it here as well keeps this module's schedule independent of theirs.
 */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@EnableConfigurationProperties(RetentionProperties.class)
class RetentionConfiguration {

    /** The system UTC clock. A test context may supply a {@code @Primary} one instead. */
    @Bean
    RetentionClock retentionClock() {
        Clock system = Clock.systemUTC();
        return system::instant;
    }
}
