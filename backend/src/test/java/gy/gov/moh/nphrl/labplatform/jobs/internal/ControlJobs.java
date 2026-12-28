package gy.gov.moh.nphrl.labplatform.jobs.internal;

import gy.gov.moh.nphrl.labplatform.FailingDataSource;
import gy.gov.moh.nphrl.labplatform.FailingDataSource.Seam;
import gy.gov.moh.nphrl.labplatform.TransactionSeams;
import gy.gov.moh.nphrl.labplatform.config.SeededDepartments;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.Permission;
import gy.gov.moh.nphrl.labplatform.jobs.JobHandler;
import gy.gov.moh.nphrl.labplatform.jobs.JobOutcome;
import gy.gov.moh.nphrl.labplatform.jobs.JobQueue;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Case 13a's seam for the unprotected control (main-application plan M2.6e3, Amendment 13 with its correction 6, row
 * 13a; review unit M2-U2b). Control section 13a of {@code UnprotectedControlIT} runs THE CASE'S OWN SEAM in the control
 * child: the real {@link JobRunner}, its {@code REQUIRES_NEW} handler transaction, {@link FailingDataSource}'s commit
 * seam, the case's SQLSTATE. It lives in the runner's package because {@link JobRunner#runBatch(int)} is
 * package-private.
 *
 * <ul>
 *   <li><b>The handler</b> (a bean of this test configuration, kind {@value #KIND}) runs {@link #commitFails}, the
 *       same body as {@code JobRunnerReportersIT}'s {@code commitFailsHandler}: it writes a probe row
 *       ({@link TransactionSeams#insertProbe}), arms {@code Connection.commit()} to fail once with
 *       {@link TransactionSeams#COMMIT_STATE} on the commanding thread, and returns {@code done}.
 *   <li><b>The driver</b>, {@link #enqueueAndRunOne}, enqueues one job of that kind through the application's
 *       {@link JobQueue} as a producer does (a department task scope, a transaction; as
 *       {@code JobRunnerReportersIT.enqueue}), calls {@code runBatch(1)} on the calling thread, and reports what
 *       happened: how many jobs were claimed, how often the handler ran, the job's status, and whether the probe row
 *       committed.
 * </ul>
 *
 * <p><b>Nothing else claims the job in the child.</b> On this branch the application has no job poller and nothing
 * enqueues jobs. On the trial combination with unit M2-U3 ({@code wip/combine-1}) a poller exists while
 * {@code labplatform.jobs.worker.enabled} is true (its default, also under {@code ci}); the control child is started
 * with it off ({@code UnprotectedControlIT}).
 *
 * <p>A {@link TestConfiguration}: Spring Boot's test type filter keeps it out of every component scan, the control
 * child's included; the child adds it to its sources by name. The probe table is the child's {@code reporter_probe}
 * ({@link TransactionSeams#createProbeTable}, created before the first section).
 */
@TestConfiguration(proxyBeanMethods = false)
public class ControlJobs {

    /** The test-only kind of the control's job. */
    public static final String KIND = "control-commit-fails";

    static final UUID DEPARTMENT = SeededDepartments.SEROLOGY_ID;

    static final Set<Permission> PERMISSIONS = Set.of(Permission.ALERT_READ);

    /** How often the handler ran since the last {@link #enqueueAndRunOne}. */
    static final AtomicInteger HANDLED = new AtomicInteger();

    /** The payload: the reference of the probe row the handler writes. */
    record Probe(UUID ref) {}

    /**
     * What one run of the driver did.
     *
     * @param claimed what {@code runBatch(1)} returned
     * @param handled how often the handler ran
     * @param status the job's status afterwards
     * @param probeCommitted whether the handler's probe row is in the table afterwards
     */
    public record Run(int claimed, int handled, String status, boolean probeCommitted) {}

    @Bean
    JobHandler<Probe> controlCommitFailsHandler(FailingDataSource.Control control, JdbcClient jdbc) {
        return new CommitFails(control, jdbc);
    }

    /** Writes a probe row, arms the failure of its own transaction's commit, and succeeds. */
    static final class CommitFails implements JobHandler<Probe> {

        private final FailingDataSource.Control control;
        private final JdbcClient jdbc;

        CommitFails(FailingDataSource.Control control, JdbcClient jdbc) {
            this.control = control;
            this.jdbc = jdbc;
        }

        @Override
        public String kind() {
            return KIND;
        }

        @Override
        public Set<Permission> taskPermissions() {
            return PERMISSIONS;
        }

        @Override
        public Class<Probe> payloadType() {
            return Probe.class;
        }

        @Override
        public JobOutcome handle(Probe payload) {
            HANDLED.incrementAndGet();
            return commitFails(control, jdbc, payload.ref());
        }
    }

    /**
     * Case 13a's handler body, ONE for the protected case and its control (code review of M2-U2b, second reader):
     * {@code JobRunnerReportersIT}'s {@code commitFailsHandler} and {@link CommitFails} both call it. Inside the
     * runner's handler transaction, on the commanding thread: writes the probe row {@code ref}, arms
     * {@code Connection.commit()} to fail once with {@link TransactionSeams#COMMIT_STATE}, and succeeds.
     */
    static JobOutcome commitFails(FailingDataSource.Control control, JdbcClient jdbc, UUID ref) {
        TransactionSeams.insertProbe(jdbc, ref);
        control.fail(Seam.CONNECTION_COMMIT, TransactionSeams.COMMIT_STATE, 1);
        return JobOutcome.done();
    }

    /**
     * Enqueues one job of {@value #KIND} and runs one batch of one job on the calling thread, which must be the
     * harness's commanding thread with nothing armed (a control section's {@code begin}).
     */
    public static Run enqueueAndRunOne(ApplicationContext context) {
        JobQueue queue = context.getBean(JobQueue.class);
        JobRunner runner = context.getBean(JobRunner.class);
        JdbcClient jdbc = context.getBean(JdbcClient.class);
        TransactionTemplate transaction = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
        UUID ref = UUID.randomUUID();
        HANDLED.set(0);
        UUID id = AccessContextHolder.callInDepartmentTask(
                DEPARTMENT,
                "control-jobs-enqueue",
                PERMISSIONS,
                () -> transaction.execute(status ->
                        queue.enqueue(DEPARTMENT, KIND, new Probe(ref), null).orElseThrow()));
        int claimed = runner.runBatch(1);
        String status = jdbc.sql("SELECT status FROM job WHERE id = :id")
                .param("id", id)
                .query(String.class)
                .single();
        return new Run(claimed, HANDLED.get(), status, TransactionSeams.probeExists(jdbc, ref));
    }
}
