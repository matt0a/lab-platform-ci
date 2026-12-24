package gy.gov.moh.nphrl.labplatform.jobs.internal;

import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.jobs.JobsClock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Maintenance of the job table (plan M2.7, with Amendment 15): the only class besides {@link JdbcJobQueue} that runs SQL
 * against {@code job} (allow-listed for native SQL in {@code DataAccessArchitectureTest}), and the second of the two
 * cross-department operations on it (the first is the claim). It reads and writes no other table.
 *
 * <ul>
 *   <li><b>The daily purge</b> ({@link #purge()}, on {@code labplatform.jobs.purge-cron} in Guyana time, by default
 *       03:30; {@code -} switches the schedule off). Deletes, in one transaction of its own, the {@code DONE} rows that
 *       finished more than {@code labplatform.jobs.purge-done-after} ago (default 7 days) and the {@code FAILED} rows
 *       that finished more than {@code labplatform.jobs.purge-failed-after} ago (default 30 days), in every department.
 *       {@code QUEUED} and {@code RUNNING} rows are never deleted, whatever their age: they are work still to do.
 *       {@code finished_at} is set exactly on {@code DONE} and {@code FAILED} rows (V36's CHECK).
 *   <li><b>Recent failures</b> ({@link #recentFailures()}), for the health contributor {@code jobs}
 *       ({@link JobsHealthIndicator}): how many {@code FAILED} rows finished within the last {@link #HEALTH_WINDOW}, in
 *       every department. A count only.
 * </ul>
 *
 * <p>Every time comes from {@link JobsClock}, as in the queue (M2.5). The purge refuses to run inside an access scope
 * or a transaction (as the claim does): it is the scheduler's alone. Its log lines hold counts only, never a job's id,
 * kind, payload, key or department; a failure of the scheduled purge, an {@link Error} included, is caught and logged
 * by its simple class name only ({@link FailureNames}), so it never reaches Spring's scheduler, whose error handler
 * would log it with its stack (the redacting appender withholds the message, not the class names and frames).
 *
 * <p><b>Switched off.</b> With {@code labplatform.jobs.purge-cron=-} nothing is purged, so done and given-up jobs, with
 * the payloads they carry, stay until someone removes them, which Amendment 15 set out to prevent. Whether a start may
 * do that is {@link PurgeSwitchGuard}'s (Amendment 18): it refuses the start unless the active profiles are exactly
 * {@code test} or exactly {@code ci}, and in those two logs the one WARN that says so. This class logs nothing about
 * it, but it cannot be built before the guard has run: the guard is a constructor dependency (review of M2-U3, round
 * 1). With {@code spring.main.lazy-initialization=true} this bean stays eager, because Spring Boot keeps beans with
 * {@code @Scheduled} methods eager, so the guard is created with it; the guard is also {@code @Lazy(false)} itself.
 */
@Component
class JobMaintenance {

    private static final Logger log = LoggerFactory.getLogger(JobMaintenance.class);

    /** The purge's cron is read in Guyana time, as the nightly rollup rebuild's. */
    static final String PURGE_ZONE = "America/Guyana";

    /** A {@code FAILED} job reported by the health contributor while it finished within this window (plan M2.7). */
    static final Duration HEALTH_WINDOW = Duration.ofHours(24);

    /**
     * The purge's schedule: {@code labplatform.jobs.purge-cron}, with the record's default. {@link PurgeSwitchGuard}
     * resolves the same placeholder, so it sees what the scheduler will see.
     */
    static final String PURGE_SCHEDULE = "${labplatform.jobs.purge-cron:" + JobsProperties.DEFAULT_PURGE_CRON + "}";

    private final JdbcClient jdbc;
    private final JobsClock clock;
    private final JobsProperties properties;
    private final TransactionTemplate ownTransaction;

    /**
     * @param purgeSwitch the guard of {@code labplatform.jobs.purge-cron=-} (Amendment 18): a real dependency, so the
     *     check has run, and refused the start if it must, before this bean exists
     */
    JobMaintenance(
            JdbcClient jdbc,
            JobsClock clock,
            JobsProperties properties,
            PlatformTransactionManager transactionManager,
            PurgeSwitchGuard purgeSwitch) {
        Objects.requireNonNull(purgeSwitch, "The purge's switch guard must exist before the purge.");
        this.jdbc = jdbc;
        this.clock = clock;
        this.properties = properties;
        this.ownTransaction = new TransactionTemplate(transactionManager);
        this.ownTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /** How many rows one purge removed, per status. */
    record Purged(int done, int failed) {}

    /**
     * The schedule. Whatever the purge throws, an {@link Error} included, is caught and logged at ERROR by its class
     * name only (never its message, cause or stack), and the next day's run tries again.
     */
    @Scheduled(cron = PURGE_SCHEDULE, zone = PURGE_ZONE)
    void scheduled() {
        try {
            purge();
        } catch (Throwable failure) {
            // Never handed on to the scheduler, whose error handler would log the stack trace (the message withheld
            // by the redacting appender, the class names and frames not). At
            // ERROR, as the poller's: rows and their payloads stay past their time until a purge succeeds.
            log.error(
                    "The purge of finished jobs failed ({}); it runs again at its next time",
                    FailureNames.simpleName(failure));
        }
    }

    /**
     * Deletes the {@code DONE} rows older than {@code purge-done-after} and the {@code FAILED} rows older than
     * {@code purge-failed-after}, across departments, in one transaction of its own.
     *
     * @return the counts removed
     * @throws IllegalStateException if called while an access scope or a transaction is open on this thread
     */
    Purged purge() {
        if (AccessContextHolder.current().isPresent()
                || TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException(
                    "The purge of jobs runs without an access scope and outside any transaction.");
        }
        Purged purged = ownTransaction.execute(status -> {
            OffsetDateTime now = now();
            int done = jdbc.sql("DELETE FROM job WHERE status = 'DONE' AND finished_at < :before")
                    .param("before", now.minus(properties.purgeDoneAfter()))
                    .update();
            int failed = jdbc.sql("DELETE FROM job WHERE status = 'FAILED' AND finished_at < :before")
                    .param("before", now.minus(properties.purgeFailedAfter()))
                    .update();
            return new Purged(done, failed);
        });
        log.info("Purge of finished jobs: {} done and {} failed removed", purged.done(), purged.failed());
        return purged;
    }

    /** How many {@code FAILED} rows finished within the last {@link #HEALTH_WINDOW} (strictly after its start). */
    long recentFailures() {
        return jdbc.sql("SELECT count(*) FROM job WHERE status = 'FAILED' AND finished_at > :since")
                .param("since", now().minus(HEALTH_WINDOW))
                .query(Long.class)
                .single();
    }

    private OffsetDateTime now() {
        Instant instant = clock.now().truncatedTo(ChronoUnit.MICROS);
        return instant.atOffset(ZoneOffset.UTC);
    }
}
