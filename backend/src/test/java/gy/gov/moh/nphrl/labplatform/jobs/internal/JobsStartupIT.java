package gy.gov.moh.nphrl.labplatform.jobs.internal;

import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.TestcontainersConfiguration;
import gy.gov.moh.nphrl.labplatform.jobs.JobsClock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.health.actuate.endpoint.HealthEndpointGroup;
import org.springframework.boot.health.actuate.endpoint.HealthEndpointGroups;
import org.springframework.boot.health.contributor.HealthContributors;
import org.springframework.boot.health.registry.HealthContributorRegistry;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.scheduling.config.ScheduledTaskHolder;

/**
 * The jobs module as the application starts it under the test configuration (main-application plan M2.7, with
 * Amendment 9): the {@code test} profile (Surefire and Failsafe), whose {@code application-test.yaml} switches the worker
 * off, and no test clock. Same context configuration as {@code LabPlatformApplicationTests}, so the context is reused.
 *
 * <ul>
 *   <li>No {@link JobPoller} bean exists, and the runner does: it runs a batch against the real schema (the queue of
 *       this context is empty: nothing here enqueues).
 *   <li>The {@link JobsClock} bean is the system clock, and the settings are the defaults: a 5-minute lease, 5 attempts,
 *       batches of 10, a 2-second interval (moved here from {@code JobLeaseIT} by Amendment 9, correction 6).
 *   <li>The health contributor {@code jobs} is registered under that name and counts in the overall status, but is a
 *       member of neither the readiness nor the liveness group, which keep their members.
 *   <li>The purge is switched off here and the start was allowed (Amendment 18): the active profiles are exactly
 *       {@code test}, {@code purge-cron} is {@code -}, and the one {@link PurgeSwitchGuard} exists.
 * </ul>
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
class JobsStartupIT {

    @Autowired
    private ApplicationContext context;

    @Autowired
    private JobRunner runner;

    @Autowired
    private JobsClock clock;

    @Autowired
    private JobsProperties properties;

    @Autowired
    private HealthContributorRegistry healthContributors;

    @Autowired
    private HealthEndpointGroups healthGroups;

    @Test
    void theTestConfigurationStartsTheApplicationWithoutAPollerAndWithAWorkingRunner() {
        assertThat(properties.worker().enabled()).as("application-test.yaml").isFalse();
        assertThat(context.getBeanNamesForType(JobPoller.class)).isEmpty();
        assertThat(context.getBeanNamesForType(JobRunner.class)).hasSize(1);
        assertThat(context.getBeanNamesForType(JobMaintenance.class)).hasSize(1);

        assertThat(runner.runBatch(properties.batchSize()))
                .as("a batch claims against the real schema; nothing is queued here")
                .isZero();
    }

    /**
     * {@code application-test.yaml} sets {@code labplatform.jobs.purge-cron} to {@code -}: the purge is not scheduled
     * (a full run may cross 03:30 Guyana time), and no poll is either. That a real cron is registered is
     * {@code JobMaintenanceIT}'s.
     */
    @Test
    void neitherThePurgeNorAPollIsScheduledUnderTheTestConfiguration() {
        assertThat(properties.purgeCron()).isEqualTo("-");
        List<String> scheduled = context.getBeansOfType(ScheduledTaskHolder.class).values().stream()
                .flatMap(holder -> holder.getScheduledTasks().stream())
                .map(task -> task.getTask().toString())
                .toList();

        assertThat(scheduled)
                .as("the application's other schedules are registered, so the list is not empty by accident")
                .isNotEmpty()
                .doesNotContain(JobMaintenance.class.getName() + ".scheduled", JobPoller.class.getName() + ".poll");
    }

    /** Amendment 18: {@code -} in exactly the {@code test} profile is allowed; the guard that allowed it is here. */
    @Test
    void theTestProfileAloneSwitchesThePurgeOffThroughTheGuard() {
        assertThat(context.getEnvironment().getActiveProfiles()).containsExactly("test");
        assertThat(properties.purgeCron()).isEqualTo("-");
        assertThat(context.getBeanNamesForType(PurgeSwitchGuard.class)).hasSize(1);
    }

    @Test
    void theQueueHasTheDefaultSettingsAndTheSystemClock() {
        assertThat(properties.lease()).isEqualTo(Duration.ofMinutes(5));
        assertThat(properties.maxAttempts()).isEqualTo(5);
        assertThat(properties.batchSize()).isEqualTo(10);
        assertThat(properties.pollInterval()).isEqualTo(Duration.ofSeconds(2));
        assertThat(properties.purgeDoneAfter()).isEqualTo(Duration.ofDays(7));
        assertThat(properties.purgeFailedAfter()).isEqualTo(Duration.ofDays(30));
        assertThat(context.getBeanNamesForType(JobsClock.class)).hasSize(1);
        Instant before = Instant.now();
        Instant read = clock.now();
        assertThat(read).isBetween(before.minusSeconds(1), Instant.now().plusSeconds(1));
    }

    @Test
    void theJobsContributorCountsInTheOverallStatusButInNeitherProbeGroup() {
        assertThat(healthContributors.getContributor("jobs")).isInstanceOf(JobsHealthIndicator.class);
        assertThat(healthGroups.getPrimary().isMember("jobs"))
                .as("the overall /actuator/health")
                .isTrue();

        HealthEndpointGroup readiness = healthGroups.get("readiness");
        HealthEndpointGroup liveness = healthGroups.get("liveness");
        assertThat(readiness).isNotNull();
        assertThat(liveness).isNotNull();
        assertThat(readiness.isMember("jobs"))
                .as("a failed job never takes the application out of service")
                .isFalse();
        assertThat(liveness.isMember("jobs")).isFalse();
        // The groups keep their members (so the two checks above are not vacuous).
        assertThat(readiness.isMember("readinessState")).isTrue();
        assertThat(readiness.isMember("rollups")).isTrue();
        assertThat(readiness.isMember("qcBackfill")).isTrue();
    }

    /**
     * Plan Amendment 16: the group {@code database} exists and holds {@code db} only (not {@code jobs}); readiness
     * still holds exactly its three members. "Exactly" is checked over every contributor the registry holds.
     */
    @Test
    void theDatabaseGroupHoldsDbOnlyAndReadinessKeepsExactlyItsThreeMembers() {
        HealthEndpointGroup database = healthGroups.get("database");
        assertThat(database).as("the database group").isNotNull();
        assertThat(healthContributors.getContributor("db"))
                .as("the db contributor exists")
                .isNotNull();
        List<String> contributors =
                healthContributors.stream().map(HealthContributors.Entry::name).toList();
        assertThat(contributors).contains("db", "jobs", "readinessState", "rollups", "qcBackfill");
        assertThat(contributors.stream().filter(database::isMember).toList())
                .as("the database group's members")
                .containsExactly("db");
        HealthEndpointGroup readiness = healthGroups.get("readiness");
        assertThat(contributors.stream().filter(readiness::isMember).toList())
                .as("readiness's members")
                .containsExactlyInAnyOrder("readinessState", "rollups", "qcBackfill");
        assertThat(healthGroups.getNames())
                .as("the health groups")
                .containsExactlyInAnyOrder("database", "liveness", "readiness");
    }
}
