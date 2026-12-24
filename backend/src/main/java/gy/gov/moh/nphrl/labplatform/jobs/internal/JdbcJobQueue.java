package gy.gov.moh.nphrl.labplatform.jobs.internal;

import gy.gov.moh.nphrl.labplatform.identity.AccessContext;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.ExecutionScope;
import gy.gov.moh.nphrl.labplatform.jobs.JobOutcome;
import gy.gov.moh.nphrl.labplatform.jobs.JobQueue;
import gy.gov.moh.nphrl.labplatform.jobs.JobsClock;
import gy.gov.moh.nphrl.labplatform.shared.UuidV7;
import java.sql.Types;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * The PostgreSQL {@link JobQueue} (plans M2.4 and M2.5): the only class that reads and writes {@code job} (V36).
 * Allow-listed for native SQL in {@code DataAccessArchitectureTest}; {@code PortabilityArchitectureTest} keeps every
 * other main class off the table.
 *
 * <p><b>Enqueue (M2.4).</b> One insert in the caller's transaction ({@code PROPAGATION_MANDATORY}: without one it
 * fails), after the scope check: a {@code DepartmentTaskScope} of exactly the job's department, or a {@code UserScope}
 * that can see it; no scope fails closed and a system scope is refused. {@code ON CONFLICT (department_id, dedupe_key)
 * WHERE dedupe_key IS NOT NULL DO NOTHING} (V37, Amendment 11): a key repeated in the same department adds nothing and
 * returns empty; the same key in another department is another job.
 *
 * <p><b>Claim (M2.5).</b> {@link #claim(int)} runs in a transaction of its own ({@code PROPAGATION_REQUIRES_NEW}),
 * committed before it returns, so before any handler runs. One of the two cross-department operations on the table (the
 * other is maintenance, M2.7): it reads every department's due rows and returns them to the runner, which runs each in
 * a task scope of the job's own department (M2.6). In this order:
 *
 * <ol>
 *   <li><b>Exhausted expired leases fail, without a handler call.</b> {@code RUNNING} rows whose lease has expired
 *       ({@code lease_expires_at <= now}) and whose {@code attempts} has reached {@code labplatform.jobs.max-attempts}
 *       are locked ({@code FOR UPDATE SKIP LOCKED}) and set {@code FAILED}, {@code last_error = LEASE_EXPIRED_AT_LIMIT},
 *       {@code finished_at = now}, with the lease cleared.
 *   <li><b>Due work is claimed.</b> Up to {@code batchSize} rows, {@code QUEUED} with {@code run_after <= now} or
 *       {@code RUNNING} with an expired lease and {@code attempts} below the maximum (abandoned work), oldest
 *       {@code run_after} first, then by id (a stable order), are locked ({@code FOR UPDATE SKIP LOCKED}, so concurrent
 *       claimers never wait for or share a row) and set {@code RUNNING} with a new random lease token,
 *       {@code lease_expires_at = now + labplatform.jobs.lease} and {@code attempts + 1}.
 * </ol>
 *
 * <p><b>Fencing (M2.5).</b> {@link #complete}, {@link #retry} and {@link #fail} each run in a transaction of their own
 * and update only {@code WHERE id = :id AND lease_token = :token AND status = 'RUNNING'}. Zero rows means the lease was
 * lost (the job was reclaimed, or failed by rule 1, which clears the token): the outcome is discarded, logged with the
 * job's id and kind only, and the call returns false.
 *
 * <p><b>Time.</b> Every time written or compared comes from {@link JobsClock}, truncated to microseconds; never from
 * the database's {@code now()}. Only the random lease token is made by the database ({@code gen_random_uuid()}).
 *
 * <p>No log line holds a payload, a dedupe key or a lease token.
 */
@Component
class JdbcJobQueue implements JobQueue {

    private static final Logger log = LoggerFactory.getLogger(JdbcJobQueue.class);

    /** Kebab-case, as the {@code job_kind_check} constraint. */
    static final Pattern KIND = Pattern.compile("[a-z][a-z0-9]*(-[a-z0-9]+)*");

    /** A short code, as the {@code job_last_error_code_check} constraint: no spaces, so no message text. */
    static final Pattern CODE = Pattern.compile("[A-Za-z][A-Za-z0-9_.-]{0,63}");

    /** At most 60, so that the scope reason {@code "job-" + kind} (M2.6) fits 64 (plan M2.5a; V37's CHECK). */
    static final int MAX_KIND_LENGTH = 60;

    static final int MAX_DEDUPE_KEY_LENGTH = 200;

    /** The code of a job failed by the claim's rule 1. */
    static final String LEASE_EXPIRED_AT_LIMIT = "LEASE_EXPIRED_AT_LIMIT";

    private static final String FENCE = "WHERE id = :id AND lease_token = :token AND status = 'RUNNING'";

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final JobsClock clock;
    private final JobsProperties properties;
    private final TransactionTemplate callersTransaction;
    private final TransactionTemplate ownTransaction;

    JdbcJobQueue(
            JdbcClient jdbc,
            JsonMapper json,
            PlatformTransactionManager transactionManager,
            JobsClock clock,
            JobsProperties properties) {
        this.jdbc = jdbc;
        this.json = json;
        this.clock = clock;
        this.properties = properties;
        this.callersTransaction = new TransactionTemplate(transactionManager);
        this.callersTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_MANDATORY);
        this.ownTransaction = new TransactionTemplate(transactionManager);
        this.ownTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    // ---- enqueue (M2.4) ----

    @Override
    public Optional<UUID> enqueue(UUID departmentId, String kind, Record payload, String dedupeKey) {
        return callersTransaction.execute(status -> insert(departmentId, kind, payload, dedupeKey));
    }

    private Optional<UUID> insert(UUID departmentId, String kind, Record payload, String dedupeKey) {
        Objects.requireNonNull(departmentId, "departmentId");
        Objects.requireNonNull(payload, "payload");
        requireKind(kind);
        requireDedupeKey(dedupeKey);
        requireScopeCovers(departmentId);

        OffsetDateTime now = now();
        return jdbc.sql("""
                        INSERT INTO job (id, department_id, kind, payload, dedupe_key, status, attempts, run_after,
                                         created_at)
                        VALUES (:id, :departmentId, :kind, CAST(:payload AS jsonb), :dedupeKey, 'QUEUED', 0, :now,
                                :now)
                        ON CONFLICT (department_id, dedupe_key) WHERE dedupe_key IS NOT NULL DO NOTHING
                        RETURNING id
                        """)
                .param("id", UuidV7.next())
                .param("departmentId", departmentId)
                .param("kind", kind)
                .param("payload", json.writeValueAsString(payload))
                .param("dedupeKey", dedupeKey, Types.VARCHAR)
                .param("now", now)
                .query(UUID.class)
                .optional();
    }

    // ---- claim (M2.5) ----

    /**
     * Fails the exhausted expired leases, then claims up to {@code batchSize} due jobs, in a transaction of its own
     * that is committed before this returns.
     *
     * @return the claimed jobs, oldest {@code run_after} first, then by id
     * @throws IllegalStateException if called while an access scope or a transaction is open on this thread: the claim
     *     reads every department and must commit before any job runs, so it belongs to the worker alone (M2-U2 privacy
     *     review)
     */
    List<ClaimedJob> claim(int batchSize) {
        if (batchSize < 1) {
            throw new IllegalArgumentException("batchSize must be at least 1");
        }
        if (AccessContextHolder.current().isPresent()
                || TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("A claim runs without an access scope and outside any transaction.");
        }
        return ownTransaction.execute(status -> {
            OffsetDateTime now = now();
            failExhaustedExpiredLeases(now);
            return claimDue(now, batchSize);
        });
    }

    /** Rule 1. */
    private void failExhaustedExpiredLeases(OffsetDateTime now) {
        List<FailedJob> failed = jdbc.sql("""
                        WITH exhausted AS (
                            SELECT id FROM job
                             WHERE status = 'RUNNING' AND lease_expires_at <= :now AND attempts >= :maxAttempts
                             FOR UPDATE SKIP LOCKED
                        )
                        UPDATE job j
                           SET status = 'FAILED', last_error = :code, finished_at = :now,
                               lease_token = NULL, lease_expires_at = NULL
                          FROM exhausted
                         WHERE j.id = exhausted.id
                        RETURNING j.id, j.kind
                        """)
                .param("now", now)
                .param("maxAttempts", properties.maxAttempts())
                .param("code", LEASE_EXPIRED_AT_LIMIT)
                .query((rs, row) -> new FailedJob(rs.getObject("id", UUID.class), rs.getString("kind")))
                .list();
        for (FailedJob job : failed) {
            log.warn("Job {} ({}) failed: its lease expired at the attempt limit", job.id(), job.kind());
        }
    }

    /** Rule 2. */
    private List<ClaimedJob> claimDue(OffsetDateTime now, int batchSize) {
        return jdbc.sql("""
                        WITH due AS (
                            SELECT id FROM job
                             WHERE (status = 'QUEUED' AND run_after <= :now)
                                OR (status = 'RUNNING' AND lease_expires_at <= :now AND attempts < :maxAttempts)
                             ORDER BY run_after, id
                             LIMIT :batchSize
                             FOR UPDATE SKIP LOCKED
                        ), claimed AS (
                            UPDATE job j
                               SET status = 'RUNNING', lease_token = gen_random_uuid(), lease_expires_at = :expires,
                                   attempts = j.attempts + 1
                              FROM due
                             WHERE j.id = due.id
                            RETURNING j.id, j.department_id, j.kind, j.payload::text AS payload, j.attempts,
                                      j.lease_token, j.run_after
                        )
                        SELECT id, department_id, kind, payload, attempts, lease_token
                          FROM claimed
                         ORDER BY run_after, id
                        """)
                .param("now", now)
                .param("maxAttempts", properties.maxAttempts())
                .param("batchSize", batchSize)
                .param("expires", now.plus(properties.lease()))
                .query((rs, row) -> new ClaimedJob(
                        rs.getObject("id", UUID.class),
                        rs.getObject("department_id", UUID.class),
                        rs.getString("kind"),
                        rs.getString("payload"),
                        rs.getInt("attempts"),
                        rs.getObject("lease_token", UUID.class)))
                .list();
    }

    // ---- fenced outcomes (M2.5) ----

    /**
     * {@code DONE}, with {@code finished_at = now}, {@code outcome_code} from the handler's outcome (null for
     * {@link JobOutcome#done()}; plan M2.5a), {@code last_error} cleared (a job that failed once and then succeeded shows
     * no error) and the lease cleared, under the claim's lease.
     *
     * @return false if the lease was lost: nothing was written
     */
    boolean complete(ClaimedJob job, JobOutcome outcome) {
        Objects.requireNonNull(outcome, "outcome");
        return fenced(job, "completion", """
                UPDATE job
                   SET status = 'DONE', finished_at = :now, outcome_code = :code, last_error = NULL,
                       lease_token = NULL, lease_expires_at = NULL
                """ + FENCE, outcome.code().orElse(null), null);
    }

    /**
     * Back to {@code QUEUED}, due {@code delay} from now, with the error code and the lease cleared, under the claim's
     * lease. The runner chooses the delay (M2.6).
     *
     * @return false if the lease was lost: nothing was written
     */
    boolean retry(ClaimedJob job, Duration delay, String errorCode) {
        Objects.requireNonNull(delay, "delay");
        if (delay.isNegative()) {
            throw new IllegalArgumentException("delay must not be negative");
        }
        requireCode(errorCode);
        return fenced(job, "retry", """
                UPDATE job
                   SET status = 'QUEUED', run_after = :runAfter, last_error = :code,
                       lease_token = NULL, lease_expires_at = NULL
                """ + FENCE, errorCode, delay);
    }

    /**
     * {@code FAILED}, with {@code finished_at = now}, the error code and the lease cleared, under the claim's lease.
     *
     * @return false if the lease was lost: nothing was written
     */
    boolean fail(ClaimedJob job, String errorCode) {
        requireCode(errorCode);
        return fenced(job, "failure", """
                UPDATE job
                   SET status = 'FAILED', finished_at = :now, last_error = :code,
                       lease_token = NULL, lease_expires_at = NULL
                """ + FENCE, errorCode, null);
    }

    private boolean fenced(ClaimedJob job, String outcome, String sql, String code, Duration delay) {
        Objects.requireNonNull(job, "job");
        Boolean written = ownTransaction.execute(status -> {
            OffsetDateTime now = now();
            JdbcClient.StatementSpec statement =
                    jdbc.sql(sql).param("id", job.id()).param("token", job.leaseToken());
            if (sql.contains(":code")) {
                // Null only for a completion with done(): outcome_code is then written as null.
                statement = statement.param("code", code, Types.VARCHAR);
            }
            if (sql.contains(":now")) {
                statement = statement.param("now", now);
            }
            if (delay != null) {
                statement = statement.param("runAfter", now.plus(delay));
            }
            return statement.update() == 1;
        });
        if (!Boolean.TRUE.equals(written)) {
            log.warn("Job {} ({}): lease lost, {} discarded", job.id(), job.kind(), outcome);
            return false;
        }
        return true;
    }

    // ---- checks ----

    private OffsetDateTime now() {
        Instant instant = clock.now().truncatedTo(ChronoUnit.MICROS);
        return instant.atOffset(ZoneOffset.UTC);
    }

    private static void requireKind(String kind) {
        Objects.requireNonNull(kind, "kind");
        if (kind.length() > MAX_KIND_LENGTH || !KIND.matcher(kind).matches()) {
            throw new IllegalArgumentException("kind must be a kebab-case code of at most 60 characters");
        }
    }

    /** Null is allowed (no deduplication). The key itself is never echoed in the message. */
    private static void requireDedupeKey(String dedupeKey) {
        if (dedupeKey == null) {
            return;
        }
        if (dedupeKey.isBlank()
                || dedupeKey.length() > MAX_DEDUPE_KEY_LENGTH
                || dedupeKey.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException(
                    "dedupeKey must be 1 to 200 characters, not blank, without control characters");
        }
    }

    /** The code itself is never echoed in the message. */
    private static void requireCode(String code) {
        Objects.requireNonNull(code, "code");
        if (!CODE.matcher(code).matches()) {
            throw new IllegalArgumentException("a job's code is a letter then at most 63 letters, digits, _ . or -");
        }
    }

    /**
     * Fails closed without a scope ({@link AccessContextHolder#require()}); refuses a scope that does not cover the
     * department with the fixed message of the other services, naming neither the department nor the user.
     */
    private static void requireScopeCovers(UUID departmentId) {
        AccessContext access = AccessContextHolder.require();
        boolean covered = switch (access.scope()) {
            case ExecutionScope.DepartmentTaskScope task -> task.departmentId().equals(departmentId);
            case ExecutionScope.UserScope user -> access.canSeeDepartment(departmentId);
            case ExecutionScope.SystemScope system -> false;
        };
        if (!covered) {
            throw new AccessDeniedException("Not permitted in this department.");
        }
    }

    private record FailedJob(UUID id, String kind) {}
}
