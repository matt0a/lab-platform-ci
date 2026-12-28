package gy.gov.moh.nphrl.labplatform.jobs.internal;

import gy.gov.moh.nphrl.labplatform.jobs.JobsClock;
import java.time.Clock;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Infrastructure of the job queue (plans M2.5, M2.7): its settings, its default clock, and {@code @Scheduled} support
 * for the poller ({@link JobPoller}) and the daily purge ({@link JobMaintenance}). The rollups enable scheduling too
 * ({@code RollupConfiguration}); enabling it here as well keeps the queue's own schedules independent of that module.
 */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@EnableConfigurationProperties(JobsProperties.class)
class JobsConfiguration {

    /** The system UTC clock. A test context may supply a {@code @Primary} one instead (M2.8). */
    @Bean
    JobsClock jobsClock() {
        Clock system = Clock.systemUTC();
        return system::instant;
    }
}
