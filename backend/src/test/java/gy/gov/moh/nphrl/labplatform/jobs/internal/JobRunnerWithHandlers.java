package gy.gov.moh.nphrl.labplatform.jobs.internal;

import gy.gov.moh.nphrl.labplatform.jobs.JobHandler;
import java.time.Duration;
import java.util.List;
import org.springframework.context.ApplicationContext;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.databind.json.JsonMapper;

/**
 * Test helper (plan M2.9, early privacy review, item 2): drains the queue with a {@link JobRunner} of its own, built
 * from the context's queue, mapper, transaction manager and settings exactly as the application's runner is (its second
 * constructor, as {@code JobRunnerIT} uses it), but over the handler instances a test supplies. So a test can run a
 * production handler class wired to a test-only collaborator (a sender behind a transactional proxy) through the real
 * runner code, without replacing a bean of the shared context. The queue's clock is the context's.
 */
public final class JobRunnerWithHandlers {

    private JobRunnerWithHandlers() {}

    /**
     * {@link JobDrains#drainAllDue(JobRunner, int)} with a runner over {@code handlers} only.
     *
     * @return how many jobs were claimed in total
     */
    public static int drainAllDue(ApplicationContext context, List<JobHandler<?>> handlers, int batchSize) {
        JobRunner runner = new JobRunner(
                context.getBean(JdbcJobQueue.class),
                handlers,
                context.getBean(JsonMapper.class),
                context.getBean(PlatformTransactionManager.class),
                context.getBean(JobsProperties.class));
        return JobDrains.drainAllDue(runner, batchSize);
    }

    /** The context's {@code labplatform.jobs.lease} (plan M2.11: a test moves its clock past it). */
    public static Duration lease(ApplicationContext context) {
        return context.getBean(JobsProperties.class).lease();
    }

    /** The context's {@code labplatform.jobs.max-attempts} (plan M2.11). */
    public static int maxAttempts(ApplicationContext context) {
        return context.getBean(JobsProperties.class).maxAttempts();
    }

    /** The runner's back-off after the failed attempt {@code attempt} (1-based; plan M2.6). */
    public static Duration backoff(int attempt) {
        return JobRunner.backoff(attempt);
    }
}
