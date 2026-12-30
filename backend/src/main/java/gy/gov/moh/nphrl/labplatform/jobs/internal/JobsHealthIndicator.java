package gy.gov.moh.nphrl.labplatform.jobs.internal;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.stereotype.Component;

/**
 * Health contributor {@code jobs} (plan M2.7): {@code DOWN} while a {@code FAILED} job finished within the last 24 hours
 * ({@link JobMaintenance#HEALTH_WINDOW}), {@code UP} otherwise. A failed job is therefore announced for a day, kept for
 * {@code labplatform.jobs.purge-failed-after} (30 days) to be looked at, and then purged (Amendment 15).
 *
 * <p>It is <b>not</b> a member of the readiness group ({@code application.yaml}): a failed email must never take the
 * application out of service. Liveness does not include it either. It does count in the overall {@code /actuator/health}
 * status, which therefore answers {@code DOWN} while such a job is recent; readers that ask whether the application
 * serves read readiness (Amendment 16).
 *
 * <p>Its one detail is {@value #DETAIL}, a count: the plan names nothing more, so no job id, kind, payload, error code or
 * department is exposed (and {@code /actuator/health} shows no details to anyone in this application). If the count
 * cannot be read, the state is {@code UNKNOWN} without details, and the failure is logged by its class name only: at
 * ERROR for an {@link Error}, at WARN for an exception.
 * Whatever the count throws is caught, an {@link Error} included: even an {@code OutOfMemoryError} then reads as
 * {@code UNKNOWN}, which is accepted, because the health call must never hand on or print a throwable's message, cause
 * or stack.
 */
@Component
class JobsHealthIndicator implements HealthIndicator {

    private static final Logger log = LoggerFactory.getLogger(JobsHealthIndicator.class);

    /** The detail's name: how many jobs failed within the window. */
    static final String DETAIL = "failedInLast24Hours";

    /** The log line when the count cannot be read; its one argument is the throwable's simple class name. */
    private static final String UNREADABLE = "The jobs health check could not read the queue ({})";

    private final JobMaintenance maintenance;

    JobsHealthIndicator(JobMaintenance maintenance) {
        this.maintenance = maintenance;
    }

    @Override
    public Health health() {
        long failed;
        try {
            failed = maintenance.recentFailures();
        } catch (Throwable failure) {
            // The class name only, as the poller's (Amendment 11, Change 3); an Error at ERROR, an exception at WARN.
            if (failure instanceof Error) {
                log.error(UNREADABLE, FailureNames.simpleName(failure));
            } else {
                log.warn(UNREADABLE, FailureNames.simpleName(failure));
            }
            return Health.unknown().build();
        }
        return (failed > 0 ? Health.down() : Health.up())
                .withDetail(DETAIL, failed)
                .build();
    }
}
