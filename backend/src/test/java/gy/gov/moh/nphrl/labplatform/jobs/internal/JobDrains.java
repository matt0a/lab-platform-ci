package gy.gov.moh.nphrl.labplatform.jobs.internal;

import org.springframework.context.ApplicationContext;

/**
 * Test helper (plan M2.6): runs batches until a batch claims nothing. With the queue's clock fixed, a failed job is
 * rescheduled at least 30 seconds later and leases do not expire, so one complete drain attempts every job that was due
 * when it started exactly once and defers every retry.
 */
public final class JobDrains {

    /** The most batches one drain runs before it gives up (a guard against a queue that never empties). */
    static final int MAX_BATCHES = 1_000;

    private JobDrains() {}

    /**
     * Calls {@code runner.runBatch(batchSize)} until a call claims nothing.
     *
     * @return how many jobs were claimed in total
     * @throws IllegalStateException if the queue is not empty after {@value #MAX_BATCHES} batches
     */
    static int drainAllDue(JobRunner runner, int batchSize) {
        int claimed = 0;
        for (int batch = 0; batch < MAX_BATCHES; batch++) {
            int inBatch = runner.runBatch(batchSize);
            if (inBatch == 0) {
                return claimed;
            }
            claimed += inBatch;
        }
        throw new IllegalStateException("The queue was not drained within " + MAX_BATCHES + " batches.");
    }

    /**
     * {@link #drainAllDue(JobRunner, int)} with the runner of {@code context}, for test helpers outside this package
     * ({@code AlertsSupport.drainEmailJobs()}, plan M2.8), which cannot name the package-private {@link JobRunner}.
     *
     * @return how many jobs were claimed in total
     */
    public static int drainAllDue(ApplicationContext context, int batchSize) {
        return drainAllDue(context.getBean(JobRunner.class), batchSize);
    }
}
