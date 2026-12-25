package gy.gov.moh.nphrl.labplatform.jobs.internal;

import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.Permission;
import gy.gov.moh.nphrl.labplatform.jobs.JobHandler;
import gy.gov.moh.nphrl.labplatform.jobs.JobOutcome;
import java.time.Duration;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * Runs claimed jobs (plan M2.6, with Amendment 9): trusted permissions, scoped dispatch, retry and give up.
 *
 * <p><b>At startup</b> (the constructor, so a fault stops the application): every {@link JobHandler} bean must have a
 * kind that is a kebab-case code of at most 60 characters ({@code "job-" + kind} must fit a scope reason's 64), no two
 * handlers may share a kind, and each must declare a non-empty set of department-level permissions
 * ({@link Permission#DEPARTMENT_LEVEL}). The set is copied once here and used for every job of the kind: nothing in a
 * job's row or payload can widen it.
 *
 * <p><b>{@link #runBatch(int)}</b> runs up to {@code max} due jobs, one at a time: each is claimed alone (M2.5; a
 * committed transaction of its own) just before it runs, so no job waits under a claim while another runs (plan S5.J).
 * Per job:
 *
 * <ol>
 *   <li>No handler for its kind: the job fails with {@code NO_HANDLER} (fenced).
 *   <li>Scope: {@code AccessContextHolder.callInDepartmentTask(job's department, "job-" + kind, the handler's set, …)},
 *       so the handler holds exactly that set in exactly that department.
 *   <li>Handler transaction ({@code REQUIRES_NEW}): the payload is read into the handler's type with the application's
 *       mapper and the handler runs. A {@code null} outcome is turned into a failure <em>inside</em> this transaction,
 *       before it commits, so the handler's writes roll back exactly as when it throws. The callback catches every
 *       {@link Throwable} of the handler, marks the transaction rollback-only and returns normally, so the transaction
 *       infrastructure never receives, and never logs, a handler's throwable (Amendment 11, Change 6). An
 *       {@link Error} is held outside the callback and, after the completion, thrown (the same object) out of
 *       {@link #runBatch}: the batch stops there; that job is claimed again after its lease, and no later job had been
 *       claimed. If that completion also failed, its class name is logged first, in one line, and is not attached to
 *       the {@code Error}.
 *   <li>Success: the fenced completion stores the outcome ({@code DONE}, its code or null, {@code last_error}
 *       cleared). Failure: the handler's transaction has rolled back, and a separate fenced transaction records a retry
 *       ({@code QUEUED}, due after 30 s, 2 min, 10 min, then 1 h for every later attempt) or, when the job's
 *       {@code attempts} has reached {@code labplatform.jobs.max-attempts}, {@code FAILED}.
 *   <li>If writing the outcome fails (a database error), the failure is logged with the job's id, kind and the
 *       exception's simple class name, and the batch goes on with its next claim; the job stays claimed until its lease
 *       lapses and is then claimed again (M2-U2 privacy review).
 * </ol>
 *
 * <p><b>The writers' rule for {@code last_error}</b> (Amendment 9, correction 3): a constant of this source
 * ({@code NO_HANDLER}, {@code NO_OUTCOME}, {@code HANDLER_EXCEPTION}) or the simple class name of the exception the
 * handler threw; when that name does not fit the code pattern (an anonymous class has none; a name may be too long),
 * {@code HANDLER_EXCEPTION}. Never an exception's message, even when the message itself has the form of a code.
 * {@code JobRunner} itself never logs an exception or its message, a payload or a lease token: its log lines carry the
 * job's id, kind, attempt, code, delay and the simple class name of a completion's failure only. A handler's throwable
 * never reaches Spring's transaction template, whose logger is also pinned at INFO in {@code logback-spring.xml} as a
 * second line. What the data layer's libraries write about their own failures is not covered here (Amendment 11,
 * Change 7: step M2.6a).
 *
 * <p>Allow-listed in {@code DataAccessArchitectureTest} to open department task scopes: one scope per job, holding
 * exactly the running handler's declared set (the sets are listed on that test's job-handler allow-list).
 */
@Component
class JobRunner {

    private static final Logger log = LoggerFactory.getLogger(JobRunner.class);

    /** The scope reason's prefix; the reason is {@code "job-" + kind}. */
    static final String REASON_PREFIX = "job-";

    static final String NO_HANDLER = "NO_HANDLER";
    static final String NO_OUTCOME = "NO_OUTCOME";
    static final String HANDLER_EXCEPTION = "HANDLER_EXCEPTION";

    /** The back-off after the failed attempts 1, 2, 3 and 4; every later attempt waits the last value. */
    static final List<Duration> BACKOFF =
            List.of(Duration.ofSeconds(30), Duration.ofMinutes(2), Duration.ofMinutes(10), Duration.ofHours(1));

    /** The form of {@code last_error} (as {@code JdbcJobQueue.CODE} and V36's CHECK). */
    private static final Pattern CODE = JdbcJobQueue.CODE;

    private final JdbcJobQueue queue;
    private final JsonMapper json;
    private final JobsProperties properties;
    private final TransactionTemplate handlerTransaction;
    private final Map<String, Registered<?>> handlers;

    /** The application's runner: every {@link JobHandler} bean (from M2.9 the alert email handler; none at all too). */
    @Autowired
    JobRunner(
            JdbcJobQueue queue,
            ObjectProvider<JobHandler<?>> handlers,
            JsonMapper json,
            PlatformTransactionManager transactionManager,
            JobsProperties properties) {
        this(queue, handlers.orderedStream().toList(), json, transactionManager, properties);
    }

    JobRunner(
            JdbcJobQueue queue,
            List<JobHandler<?>> handlers,
            JsonMapper json,
            PlatformTransactionManager transactionManager,
            JobsProperties properties) {
        this.queue = queue;
        this.json = json;
        this.properties = properties;
        this.handlerTransaction = new TransactionTemplate(transactionManager);
        this.handlerTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.handlers = register(handlers);
    }

    /**
     * Runs up to {@code max} due jobs, claiming each one only when it is about to run (plan S5.J): one claim of one job
     * ({@code queue.claim(1)}), that job run, then the next claim. The batch ends after {@code max} jobs, or at the first
     * claim that finds no due job (it never polls again within the batch). So a job never waits under a claim behind
     * other jobs of the same batch: its lease starts when it starts, so jobs before it that ran long can neither let
     * another worker take it over nor use up one of its attempts.
     *
     * @return how many jobs were claimed (each claimed job was run, or its run was cut short as described above)
     * @throws IllegalStateException if called while an access scope or a transaction is open on this thread (each job
     *     opens its own scope, and scopes do not nest)
     * @throws IllegalArgumentException if {@code max} is below 1
     */
    int runBatch(int max) {
        if (AccessContextHolder.current().isPresent()
                || TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("The job runner runs without an access scope and outside any transaction.");
        }
        if (max < 1) {
            throw new IllegalArgumentException("max must be at least 1");
        }
        int claimed = 0;
        while (claimed < max) {
            List<ClaimedJob> next = queue.claim(1);
            if (next.isEmpty()) {
                break;
            }
            claimed++;
            ClaimedJob job = next.getFirst();
            try {
                run(job);
            } catch (RuntimeException failure) {
                // Writing the job's outcome failed (a database error, for example): the next job still runs, and this
                // one stays claimed until its lease lapses and it is claimed again. The class name only, never the
                // message (M2-U2 privacy review).
                log.warn(
                        "Job {} ({}) could not be finished ({}); it is claimed again after its lease",
                        job.id(),
                        job.kind(),
                        FailureNames.simpleName(failure));
            }
        }
        return claimed;
    }

    /**
     * Runs one claimed job (Amendment 11, Change 6). The transaction callback never throws what the handler threw: it
     * catches every {@link Throwable}, marks the transaction rollback-only and returns normally, so the transaction
     * infrastructure is never given a handler's throwable to log. An {@link Error} is kept in {@code held}, a local of
     * this method, never in the callback's return value (a completion that throws would lose a returned value), and
     * after the completion it comes first, also when the completion itself throws an {@code Error}: it is thrown, the
     * same object, out of this method and of {@link #runBatch}, past the per-job catch, so no further job is claimed or
     * run; the completion's failure is then logged by its class name only and not attached to it.
     */
    private void run(ClaimedJob job) {
        Registered<?> handler = handlers.get(job.kind());
        if (handler == null) {
            log.warn("Job {} ({}) has no handler; failed ({})", job.id(), job.kind(), NO_HANDLER);
            queue.fail(job, NO_HANDLER);
            return;
        }
        AtomicReference<Error> held = new AtomicReference<>();
        Attempt attempt;
        try {
            attempt = AccessContextHolder.callInDepartmentTask(
                    job.departmentId(),
                    REASON_PREFIX + job.kind(),
                    handler.permissions(),
                    () -> handlerTransaction.execute(status -> {
                        try {
                            return Attempt.succeeded(handler.run(json, job.payloadJson()));
                        } catch (Error error) {
                            held.set(error);
                            status.setRollbackOnly();
                            return Attempt.failed(HANDLER_EXCEPTION);
                        } catch (Throwable failure) {
                            status.setRollbackOnly();
                            return Attempt.failed(codeOf(failure));
                        }
                    }));
        } catch (Throwable completionFailure) {
            // The completion failed: a RuntimeException or an Error (M2-U2 review round 1). A held Error comes first.
            Error error = held.get();
            if (error != null) {
                // One line for the completion's failure, not attached to the Error; then the Error itself.
                log.warn(
                        "Job {} ({}): the transaction after the handler's error could not be completed ({})",
                        job.id(),
                        job.kind(),
                        FailureNames.simpleName(completionFailure));
                throw error;
            }
            // Nothing held: a RuntimeException goes to the per-job catch, an Error leaves runBatch (never swallowed).
            throw completionFailure;
        }
        Error error = held.get();
        if (error != null) {
            throw error;
        }
        if (attempt.outcome() != null) {
            queue.complete(job, attempt.outcome());
        } else {
            recordFailure(job, attempt.failureCode());
        }
    }

    /** What the handler's transaction ended with: an outcome, or the code of a failure. */
    private record Attempt(JobOutcome outcome, String failureCode) {

        static Attempt succeeded(JobOutcome outcome) {
            return new Attempt(outcome, null);
        }

        static Attempt failed(String code) {
            return new Attempt(null, code);
        }
    }

    private void recordFailure(ClaimedJob job, String code) {
        if (job.attempts() >= properties.maxAttempts()) {
            log.warn("Job {} ({}) attempt {} failed ({}); given up", job.id(), job.kind(), job.attempts(), code);
            queue.fail(job, code);
            return;
        }
        Duration delay = backoff(job.attempts());
        log.warn("Job {} ({}) attempt {} failed ({}); retry in {}", job.id(), job.kind(), job.attempts(), code, delay);
        queue.retry(job, delay, code);
    }

    /**
     * Each registered kind with the permission set copied for it at startup, the set every job of the kind runs with
     * (plan M2.9, Amendment 11, Change 4). For the context test that asserts it equals the exact expected map kept
     * beside the job-handler allow-list, so a handler that widens its {@code taskPermissions()} fails a test.
     *
     * @return an unmodifiable map, empty when no handler is registered
     */
    Map<String, Set<Permission>> registeredPermissions() {
        Map<String, Set<Permission>> byKind = new HashMap<>();
        handlers.forEach((kind, registered) -> byKind.put(kind, registered.permissions()));
        return Map.copyOf(byKind);
    }

    /** The wait after the failed attempt {@code attempt} (1-based). */
    static Duration backoff(int attempt) {
        return BACKOFF.get(Math.min(Math.max(attempt, 1), BACKOFF.size()) - 1);
    }

    /** The writers' rule: a constant, or the throwable's simple class name when it fits; never its message. */
    static String codeOf(Throwable failure) {
        if (failure instanceof NoOutcome) {
            return NO_OUTCOME;
        }
        String name = failure.getClass().getSimpleName();
        return CODE.matcher(name).matches() ? name : HANDLER_EXCEPTION;
    }

    private static Map<String, Registered<?>> register(List<JobHandler<?>> handlers) {
        Map<String, Registered<?>> byKind = new HashMap<>();
        for (JobHandler<?> handler : handlers) {
            String kind = handler.kind();
            if (kind == null
                    || kind.length() > JdbcJobQueue.MAX_KIND_LENGTH
                    || !JdbcJobQueue.KIND.matcher(kind).matches()) {
                // The kind itself is not repeated; the handler's class is code, not data.
                throw new IllegalStateException(
                        "Job handler " + handler.getClass().getName()
                                + " has a kind that is not a kebab-case code of at most 60 characters.");
            }
            Set<Permission> declared = handler.taskPermissions();
            if (declared == null || declared.isEmpty() || !Permission.DEPARTMENT_LEVEL.containsAll(declared)) {
                throw new IllegalStateException(
                        "Job handler " + handler.getClass().getName()
                                + " must declare at least one permission, and department-level permissions only.");
            }
            Registered<?> registered = Registered.of(handler, declared);
            if (byKind.putIfAbsent(kind, registered) != null) {
                throw new IllegalStateException("Two job handlers declare the kind " + kind + ": "
                        + byKind.get(kind).handler().getClass().getName() + " and "
                        + handler.getClass().getName() + ".");
            }
        }
        return Map.copyOf(byKind);
    }

    /** A handler with the permission set copied at startup. */
    private record Registered<P extends Record>(JobHandler<P> handler, Set<Permission> permissions) {

        static <P extends Record> Registered<P> of(JobHandler<P> handler, Set<Permission> declared) {
            return new Registered<>(handler, Collections.unmodifiableSet(EnumSet.copyOf(declared)));
        }

        /** Reads the payload and runs the handler; inside the handler's transaction. */
        JobOutcome run(JsonMapper json, String payloadJson) {
            P payload = json.readValue(payloadJson, handler.payloadType());
            JobOutcome outcome = handler.handle(payload);
            if (outcome == null) {
                throw new NoOutcome();
            }
            return outcome;
        }
    }

    /** A handler returned null: a fault, recorded as a failed attempt with {@code NO_OUTCOME}. */
    private static final class NoOutcome extends RuntimeException {
        NoOutcome() {
            super("The job handler returned no outcome.", null, false, false);
        }
    }
}
