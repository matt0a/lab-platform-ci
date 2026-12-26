package gy.gov.moh.nphrl.labplatform.retention.internal;

import gy.gov.moh.nphrl.labplatform.retention.RetentionClock;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.stereotype.Component;

/**
 * Health contributor {@code retention} (main-application plan, section 5d, part (g); step M4.16a; DEFERRED 34's
 * proposal applied to this job): {@code DOWN} when no run of the retention job has succeeded for longer than
 * {@link RetentionJob#HEALTH_WINDOW} (48 hours), counted from the start of this instance until a run succeeds and from
 * the last successful run after that; {@code UP} otherwise. A run succeeds when none of its targets failed. A run that
 * never comes (the job switched off, which only the {@code test} and the {@code ci} profile may do) also turns it
 * {@code DOWN} after 48 hours.
 *
 * <p>It is <b>not</b> a member of the readiness group ({@code application.yaml}), as the {@code jobs} contributor is not:
 * a purge that fails must never take the application out of service. It counts in the overall {@code /actuator/health}
 * status. It has no details: nothing of a target, a row or a failure is exposed.
 */
@Component
class RetentionHealthIndicator implements HealthIndicator {

    private final RetentionJob job;
    private final RetentionClock clock;

    RetentionHealthIndicator(RetentionJob job, RetentionClock clock) {
        this.job = job;
        this.clock = clock;
    }

    @Override
    public Health health() {
        boolean overdue = clock.now().isAfter(job.lastSuccess().plus(RetentionJob.HEALTH_WINDOW));
        return (overdue ? Health.down() : Health.up()).build();
    }
}
