package gy.gov.moh.nphrl.labplatform.jobs;

import gy.gov.moh.nphrl.labplatform.identity.Permission;
import java.util.Set;

/**
 * Runs the jobs of one kind (plans M2.4, M2.6). A handler is a bean of the module that owns the work; it reads the
 * payload type it declares and runs in a department task scope of the job's department holding exactly its
 * {@link #taskPermissions()}, with the reason {@code "job-" + kind}.
 *
 * <p>Processing is at least once: a handler may run more than once for the same job (after a crash between its commit
 * and the job's completion, or after its lease lapsed), so it must be safe to repeat.
 *
 * <p>A handler in main sources must be on the job-handler allow-list of {@code DataAccessArchitectureTest}, which names
 * its kind and its permission set (M2.6).
 *
 * @param <P> the payload record
 */
public interface JobHandler<P extends Record> {

    /**
     * The kind this handler runs, as passed to {@link JobQueue#enqueue}: a kebab-case code of at most 60 characters.
     * The runner refuses to start with a malformed kind or with two handlers for one kind.
     */
    String kind();

    /**
     * The permissions of the job's task scope, in the job's department only: a constant set in the handler's own code,
     * read once when the runner starts. Nothing in a job's row or payload can widen it. Department-level permissions
     * only ({@link Permission#DEPARTMENT_LEVEL}), and at least one; the runner refuses to start otherwise.
     */
    Set<Permission> taskPermissions();

    /** The record the payload is read into. */
    Class<P> payloadType();

    /**
     * Runs one job and says how it ended (plan M2.5a): {@link JobOutcome#done()}, or {@link JobOutcome#doneWith} when
     * the job is finished without doing its usual work. Runs in a transaction of its own; throw to fail the attempt (its
     * writes roll back and it is retried, M2.6). Never return null: the runner treats null as a failed attempt and rolls
     * the handler's writes back.
     *
     * <p>The runner stores only an exception's simple class name, never logs a handler's throwable and never hands it to
     * the transaction infrastructure (it catches everything the handler throws inside the transaction; Amendment 11). An
     * {@link Error} is rethrown, the same object, out of the runner, where whoever catches it decides what is logged.
     * So a handler's exception messages still never carry an identifier (patient code, accession number, login) or
     * anything read from a payload or a row.
     */
    JobOutcome handle(P payload);
}
