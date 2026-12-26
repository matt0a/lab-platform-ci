package gy.gov.moh.nphrl.labplatform.retention.internal;

import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.DepartmentIsolationIT;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;

/**
 * The shared isolation context has no daily retention run (main-application plan, section 5d, step M4.16a: "off in
 * shared test contexts as the job purge is"; code review of unit M4-C1c, finding 1). {@link DepartmentIsolationIT} runs
 * under the {@code ci} profile, so {@code application-test.yaml} does not reach it; its own
 * {@code labplatform.retention.cron=-} does. Without it, a run crossing 03:45 Guyana time would delete completed
 * {@code projection_ack} rows and write {@code RETENTION_PURGED} rows in the middle of shared-context tests that read
 * them. The switch is allowed because the active profiles are exactly {@code ci}; the guard that allowed it is here (the
 * purge's matching case is {@code SharedContextWorkerOffIT}'s).
 */
class SharedContextRetentionOffIT extends DepartmentIsolationIT {

    @Autowired
    private ApplicationContext context;

    @Autowired
    private RetentionProperties properties;

    @Test
    void theCiProfileAloneSwitchesTheRetentionJobOffThroughTheGuard() {
        assertThat(context.getEnvironment().getActiveProfiles()).containsExactly("ci");
        assertThat(properties.switchedOff()).isTrue();
        assertThat(context.getBeanNamesForType(RetentionSwitchGuard.class)).hasSize(1);
    }
}
