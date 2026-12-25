package gy.gov.moh.nphrl.labplatform.jobs.internal;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * The worker (plan M2.7, with Amendment 11, Change 3): one run of {@link JobRunner#runBatch(int)} with
 * {@code labplatform.jobs.batch-size}, then a wait of {@code labplatform.jobs.poll-interval} (a fixed delay, so two runs
 * never overlap on one instance), then the next. Several instances may poll the same database: a claim skips rows
 * another worker holds ({@code FOR UPDATE SKIP LOCKED}, M2.5).
 *
 * <p><b>Only when switched on.</b> The bean exists only while {@code labplatform.jobs.worker.enabled} is {@code true}
 * (the default). The runner always exists; the tests switch the worker off everywhere but in {@code JobPollerIT} and
 * drain the queue themselves ({@code JobDrains}), so no background run races a test's write and its assertion.
 *
 * <p><b>A run that throws is survived.</b> Whatever a run throws, an {@link Error} included (a handler's {@code Error}
 * leaves {@code runBatch} as the same object, M2.6), is caught here and logged at ERROR with the throwable's simple
 * class name only: never its message, its cause or its stack, which may hold anything a handler or a library put there.
 * It is never handed on to Spring's scheduler, whose error handler would log the stack trace (the redacting appender
 * withholds the message, not the class names and frames). The next
 * run follows after the usual delay. A job whose run was cut short stays claimed until its lease lapses and is then
 * claimed again (M2.5).
 */
@Component
@ConditionalOnProperty(
        prefix = "labplatform.jobs.worker",
        name = "enabled",
        havingValue = "true",
        matchIfMissing = true)
class JobPoller {

    private static final Logger log = LoggerFactory.getLogger(JobPoller.class);

    private final JobRunner runner;
    private final int batchSize;

    JobPoller(JobRunner runner, JobsProperties properties) {
        this.runner = runner;
        this.batchSize = properties.batchSize();
    }

    /** One run; the placeholder's default is the settings' default, so both read the same value. */
    @Scheduled(fixedDelayString = "${labplatform.jobs.poll-interval:" + JobsProperties.DEFAULT_POLL_INTERVAL + "}")
    void poll() {
        try {
            runner.runBatch(batchSize);
        } catch (Throwable failure) {
            // The class name only (Amendment 11, Change 3); the next run follows after the usual delay.
            log.error(
                    "A run of the job worker failed ({}); the next run follows as scheduled",
                    FailureNames.simpleName(failure));
        }
    }
}
