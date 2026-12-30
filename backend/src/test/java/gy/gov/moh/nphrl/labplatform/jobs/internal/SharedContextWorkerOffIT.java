package gy.gov.moh.nphrl.labplatform.jobs.internal;

import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.DepartmentIsolationIT;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;

/**
 * The shared isolation context has no background worker (main-application plan M2.7, moved here from M2.8 by
 * Amendment 9). {@link DepartmentIsolationIT} runs under the {@code ci} profile, so {@code application-test.yaml} does
 * not reach it; its own {@code labplatform.jobs.worker.enabled=false} does. Without it, a poller would claim the jobs
 * that {@code JdbcJobQueueIT} and {@code JobLeaseIT} write into this context's database between a test's write and its
 * assertion. The runner itself is there: the tests drain the queue themselves ({@code JobDrains}).
 *
 * <p>Amendment 18: the context's own {@code labplatform.jobs.purge-cron=-} is allowed because its active profiles are
 * exactly {@code ci}; the guard that allowed it is here.
 */
class SharedContextWorkerOffIT extends DepartmentIsolationIT {

    @Autowired
    private ApplicationContext context;

    @Autowired
    private JobsProperties properties;

    @Test
    void theSharedContextHasNoPollerAndOneRunner() {
        assertThat(properties.worker().enabled()).isFalse();
        assertThat(context.getBeanNamesForType(JobPoller.class)).isEmpty();
        assertThat(context.getBeanNamesForType(JobRunner.class)).hasSize(1);
    }

    @Test
    void theCiProfileAloneSwitchesThePurgeOffThroughTheGuard() {
        assertThat(context.getEnvironment().getActiveProfiles()).containsExactly("ci");
        assertThat(properties.purgeCron()).isEqualTo("-");
        assertThat(context.getBeanNamesForType(PurgeSwitchGuard.class)).hasSize(1);
    }
}
