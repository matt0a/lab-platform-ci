package gy.gov.moh.nphrl.labplatform.jobs.internal;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.scheduling.support.CronExpression;

/**
 * Settings of the job queue (plans M2.5, M2.6, M2.7, Amendment 18). Every refusal stops the start, and no refusal
 * repeats the value. The rules here need no environment and hold in every profile; whether the purge may be switched
 * off depends on the active profiles and is {@link PurgeSwitchGuard}'s.
 *
 * @param lease how long a claim holds a job ({@code labplatform.jobs.lease}, default {@value #DEFAULT_LEASE}); after it
 *     a lapsed claim may be taken over by another worker. There is no renewal, so anything a job calls must time out
 *     sooner ({@code ENVIRONMENT.md}). Must be more than zero.
 * @param maxAttempts how many claims a job gets ({@code labplatform.jobs.max-attempts}, default
 *     {@value #DEFAULT_MAX_ATTEMPTS}); a job whose lease lapsed at this count is failed instead of claimed again, and a
 *     job whose attempt at this count fails is given up. At least 1.
 * @param batchSize how many due jobs one run of the worker claims ({@code labplatform.jobs.batch-size}, default
 *     {@value #DEFAULT_BATCH_SIZE}; M2.6, used by the poller of M2.7). At least 1.
 * @param pollInterval the wait between the end of one run of the worker and the start of the next
 *     ({@code labplatform.jobs.poll-interval}, default {@value #DEFAULT_POLL_INTERVAL}; M2.7). Must be more than zero.
 * @param worker whether this instance runs the worker ({@code labplatform.jobs.worker.enabled}, default true; M2.7).
 * @param purgeDoneAfter how long a {@code DONE} job is kept before the daily purge removes it
 *     ({@code labplatform.jobs.purge-done-after}, default {@value #DEFAULT_PURGE_DONE_AFTER}; M2.7). Must be more than
 *     zero and at most 90 days ({@link #LONGEST_KEPT}, Amendment 18, D214), compared exactly, to the nanosecond.
 * @param purgeFailedAfter how long a {@code FAILED} job is kept before the daily purge removes it
 *     ({@code labplatform.jobs.purge-failed-after}, default {@value #DEFAULT_PURGE_FAILED_AFTER}; Amendment 15). Never
 *     shorter than {@code purgeDoneAfter}: a failed job is kept at least as long as a finished one. At most 90 days
 *     ({@link #LONGEST_KEPT}, Amendment 18). Both periods are capped, not promised: a row goes at the next purge that
 *     succeeds after its period has passed.
 * @param purgeCron when the purge runs, in Guyana time ({@code labplatform.jobs.purge-cron}, default
 *     {@value #DEFAULT_PURGE_CRON}, once a day); {@code -} switches it off, as {@code labplatform.events.recovery-cron}
 *     does. Must be {@code -} or a valid six-field Spring cron expression. The record accepts {@code -} in any
 *     environment; {@link PurgeSwitchGuard} stops the start with it unless the active profiles are exactly
 *     {@code test} or exactly {@code ci} (Amendment 18).
 */
@ConfigurationProperties("labplatform.jobs")
record JobsProperties(
        @DefaultValue(JobsProperties.DEFAULT_LEASE) Duration lease,
        @DefaultValue(JobsProperties.DEFAULT_MAX_ATTEMPTS) int maxAttempts,
        @DefaultValue(JobsProperties.DEFAULT_BATCH_SIZE) int batchSize,
        @DefaultValue(JobsProperties.DEFAULT_POLL_INTERVAL) Duration pollInterval,
        @DefaultValue Worker worker,

        @DefaultValue(JobsProperties.DEFAULT_PURGE_DONE_AFTER)
        Duration purgeDoneAfter,

        @DefaultValue(JobsProperties.DEFAULT_PURGE_FAILED_AFTER)
        Duration purgeFailedAfter,

        @DefaultValue(JobsProperties.DEFAULT_PURGE_CRON) String purgeCron) {

    static final String DEFAULT_LEASE = "PT5M";

    static final String DEFAULT_MAX_ATTEMPTS = "5";

    static final String DEFAULT_BATCH_SIZE = "10";

    static final String DEFAULT_POLL_INTERVAL = "PT2S";

    static final String DEFAULT_PURGE_DONE_AFTER = "P7D";

    static final String DEFAULT_PURGE_FAILED_AFTER = "P30D";

    /** 03:30 every day; {@link JobMaintenance} reads it in {@link JobMaintenance#PURGE_ZONE}. */
    static final String DEFAULT_PURGE_CRON = "0 30 3 * * *";

    /** The value of {@code labplatform.jobs.purge-cron} that switches the purge off (Spring's disabled trigger). */
    static final String CRON_DISABLED = "-";

    static final String INVALID_LEASE = "labplatform.jobs.lease must be more than zero.";

    static final String INVALID_MAX_ATTEMPTS = "labplatform.jobs.max-attempts must be at least 1.";

    static final String INVALID_BATCH_SIZE = "labplatform.jobs.batch-size must be at least 1.";

    static final String INVALID_POLL_INTERVAL = "labplatform.jobs.poll-interval must be more than zero.";

    static final String INVALID_PURGE_DONE_AFTER = "labplatform.jobs.purge-done-after must be more than zero.";

    /** The longest either keeping time may be set to (Amendment 18, D214); exactly this is accepted. */
    static final Duration LONGEST_KEPT = Duration.ofDays(90);

    static final String INVALID_PURGE_DONE_AFTER_TOO_LONG =
            "labplatform.jobs.purge-done-after must not be longer than 90 days.";

    static final String INVALID_PURGE_FAILED_AFTER_TOO_LONG =
            "labplatform.jobs.purge-failed-after must not be longer than 90 days.";

    static final String INVALID_PURGE_FAILED_AFTER =
            "labplatform.jobs.purge-failed-after must not be shorter than labplatform.jobs.purge-done-after.";

    static final String INVALID_PURGE_CRON =
            "labplatform.jobs.purge-cron must be \"-\" or a valid six-field cron expression.";

    /**
     * Whether this instance runs the worker.
     *
     * @param enabled {@code labplatform.jobs.worker.enabled}, default true. When false no {@link JobPoller} bean exists
     *     ({@code @ConditionalOnProperty}); the runner itself always exists. The tests switch it off everywhere but in
     *     {@code JobPollerIT} (plan M2.7, Amendment 9).
     */
    record Worker(@DefaultValue("true") boolean enabled) {}

    @ConstructorBinding
    JobsProperties {
        if (lease == null) {
            lease = Duration.parse(DEFAULT_LEASE);
        }
        if (pollInterval == null) {
            pollInterval = Duration.parse(DEFAULT_POLL_INTERVAL);
        }
        if (worker == null) {
            worker = new Worker(true);
        }
        if (purgeDoneAfter == null) {
            purgeDoneAfter = Duration.parse(DEFAULT_PURGE_DONE_AFTER);
        }
        if (purgeFailedAfter == null) {
            purgeFailedAfter = Duration.parse(DEFAULT_PURGE_FAILED_AFTER);
        }
        if (purgeCron == null) {
            purgeCron = DEFAULT_PURGE_CRON;
        }
        // The values themselves are not repeated.
        if (isNotPositive(lease)) {
            throw new IllegalArgumentException(INVALID_LEASE);
        }
        if (maxAttempts < 1) {
            throw new IllegalArgumentException(INVALID_MAX_ATTEMPTS);
        }
        if (batchSize < 1) {
            throw new IllegalArgumentException(INVALID_BATCH_SIZE);
        }
        if (isNotPositive(pollInterval)) {
            throw new IllegalArgumentException(INVALID_POLL_INTERVAL);
        }
        // The order of the four period checks decides which text a double fault gets (Amendment 18).
        if (isNotPositive(purgeDoneAfter)) {
            throw new IllegalArgumentException(INVALID_PURGE_DONE_AFTER);
        }
        if (purgeDoneAfter.compareTo(LONGEST_KEPT) > 0) {
            throw new IllegalArgumentException(INVALID_PURGE_DONE_AFTER_TOO_LONG);
        }
        if (purgeFailedAfter.compareTo(purgeDoneAfter) < 0) {
            throw new IllegalArgumentException(INVALID_PURGE_FAILED_AFTER);
        }
        if (purgeFailedAfter.compareTo(LONGEST_KEPT) > 0) {
            throw new IllegalArgumentException(INVALID_PURGE_FAILED_AFTER_TOO_LONG);
        }
        if (!purgeCron.equals(CRON_DISABLED) && !CronExpression.isValidExpression(purgeCron)) {
            throw new IllegalArgumentException(INVALID_PURGE_CRON);
        }
    }

    /** The settings of M2.5 and M2.6 with every setting of M2.7 at its default (tests that build a queue directly). */
    JobsProperties(Duration lease, int maxAttempts, int batchSize) {
        this(lease, maxAttempts, batchSize, null, null, null, null, null);
    }

    private static boolean isNotPositive(Duration duration) {
        return duration.isNegative() || duration.isZero();
    }
}
