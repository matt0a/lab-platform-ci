package gy.gov.moh.nphrl.labplatform;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noMethods;
import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaAccess;
import com.tngtech.archunit.core.domain.JavaAnnotation;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaCodeUnitAccess;
import com.tngtech.archunit.core.domain.JavaMethod;
import com.tngtech.archunit.core.domain.JavaMethodCall;
import com.tngtech.archunit.core.domain.properties.HasAnnotations;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.ConditionEvents;
import com.tngtech.archunit.lang.SimpleConditionEvent;
import com.tngtech.archunit.lang.conditions.ArchConditions;
import gy.gov.moh.nphrl.labplatform.identity.Permission;
import gy.gov.moh.nphrl.labplatform.jobs.JobHandler;
import gy.gov.moh.nphrl.labplatform.jobs.JobOutcome;
import gy.gov.moh.nphrl.labplatform.results.ArchitectureViolationFixtures;
import jakarta.annotation.security.RolesAllowed;
import jakarta.persistence.NamedNativeQueries;
import jakarta.persistence.NamedNativeQuery;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.RecordComponent;
import java.math.BigDecimal;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.springframework.core.ResolvableType;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.NativeQuery;
import org.springframework.data.jpa.repository.Query;
import org.springframework.security.access.annotation.Secured;
import org.springframework.security.access.prepost.PostAuthorize;
import org.springframework.security.access.prepost.PreAuthorize;
import tools.jackson.databind.JsonNode;

/**
 * Architecture rules that keep data access inside the scoping rules (plan §2.2, §2.6), on production classes.
 * Each rule is also run against a deliberately wrong test-only class ({@link ArchitectureViolationFixtures}) to
 * prove it can fail.
 *
 * <ul>
 *   <li><b>System scopes</b> are opened only by allow-listed infrastructure entry points, and nobody outside
 *       {@code AccessContextHolder} uses the raw {@code open*Scope} handles: callers use the run/call wrappers,
 *       which close the scope in {@code finally}. ({@code openUserScope} is reserved for the access context filter
 *       by {@code ScopingArchitectureTest}.)
 *   <li><b>The department filter</b> is enabled, disabled and bound only by {@code DepartmentFilterBinder}; nobody
 *       else unwraps the Hibernate session.
 *   <li><b>Native SQL</b> ({@code JdbcClient}, {@code JdbcTemplate}, {@code DataSource}, {@code createNativeQuery},
 *       native {@code @Query}/{@code @NativeQuery}/{@code @NamedNativeQuery}) is not covered by the filter, so it is
 *       allowed only in listed classes, each of which must add {@code department_id = ANY(:allowed)} itself and
 *       prove it with mixed-department tests.
 *   <li><b>HQL bulk DML</b> ({@code deleteAllInBatch}, {@code @Modifying}, {@code executeUpdate}) bypasses the
 *       write guard (no entity events); Hibernate 7.4 does apply the department filter to it (proved in
 *       {@code DepartmentWriteGuardIT}), but it stays forbidden in production code so every write goes through
 *       the guarded entity path.
 * </ul>
 */
class DataAccessArchitectureTest {

    private static final String HOLDER = "gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder";
    private static final String BINDER = "gy.gov.moh.nphrl.labplatform.identity.internal.DepartmentFilterBinder";
    private static final String IDENTITY_LOOKUP = "gy.gov.moh.nphrl.labplatform.identity.internal.IdentityLookup";
    private static final String DEV_USER_SEEDER = "gy.gov.moh.nphrl.labplatform.identity.internal.DevUserSeeder";
    private static final String CONFIG_LOADER = "gy.gov.moh.nphrl.labplatform.config.internal.ConfigLoader";
    private static final String SYNTHETIC_SEEDER = "gy.gov.moh.nphrl.labplatform.seed.internal.SyntheticSeeder";
    private static final String SEED_JDBC = "gy.gov.moh.nphrl.labplatform.seed.internal.SeedJdbc";
    private static final String ROLLUP_BUILDS = "gy.gov.moh.nphrl.labplatform.analytics.internal.RollupBuilds";
    private static final String EVENT_REGISTRY_MAINTENANCE =
            "gy.gov.moh.nphrl.labplatform.analytics.internal.EventRegistryMaintenance";

    /**
     * The daily retention job (main-application plan, section 5d, part (g); step M4.16a), on both lists. As a system
     * scope entry point: below. As native SQL: one {@code SELECT pg_try_advisory_xact_lock(hashtextextended(:lockName,
     * 0))} per target and run, inside the target's own transaction, in the job's system scope; it reads no table and no
     * department data and returns a yes or no; the targets' deletions are their own entries. Proven by
     * {@code RetentionJobIT} (two runs at once: the second skips the locked target).
     */
    private static final String RETENTION_JOB = "gy.gov.moh.nphrl.labplatform.retention.internal.RetentionJob";

    private static final String ROLLUP_UPDATE_LISTENER =
            "gy.gov.moh.nphrl.labplatform.analytics.internal.RollupUpdateListener";
    private static final String QC_BACKFILL = "gy.gov.moh.nphrl.labplatform.qc.internal.QcBackfill";
    private static final String QC_ALERT_LISTENER = "gy.gov.moh.nphrl.labplatform.alerts.internal.QcAlertListener";

    private static final String CRE_ALERT_LISTENER = "gy.gov.moh.nphrl.labplatform.alerts.internal.CreAlertListener";

    private static final String JOB_RUNNER = "gy.gov.moh.nphrl.labplatform.jobs.internal.JobRunner";

    private static final String ALERT_EMAIL_JOB_HANDLER =
            "gy.gov.moh.nphrl.labplatform.alerts.internal.AlertEmailJobHandler";

    private static final String ALERT_EMAIL_PAYLOAD = "gy.gov.moh.nphrl.labplatform.alerts.internal.AlertEmailPayload";

    /**
     * Named infrastructure entry points allowed to open a {@code SystemScope} (plan §2.2): the dev user seeder (S1.5),
     * the startup config loader (S1.7), the synthetic seed (S1.10: {@code SyntheticSeeder}, reason {@code seed};
     * dev tooling that exists only with {@code labplatform.seed.enabled=true}, runs only in dev/demo/ci and writes
     * every department's demo data) and the daily rollup builds (S2.4a: {@code RollupBuilds}, reasons
     * {@code rollups-init} for the resumable initial build at startup, {@code rollups-rebuild} for a full rebuild after
     * seeding or on demand, {@code rollups-nightly} for the 02:00 rebuild of the last 90 days; they recompute every
     * department's rollups from raw results, one key per transaction), the QC backfill (S2.3b: {@code QcBackfill},
     * reason {@code qc-backfill}; it evaluates every department's stored QC readings at startup and after a seed, one
     * test per transaction, through the JPA entities) and the event registry recovery (S2.4b:
     * {@code EventRegistryMaintenance}, reason {@code registry-resubmit}; it reads and updates only the publication
     * registry, and redelivered events run in their listeners' own department task scopes) and the daily retention job
     * (main-application plan M4.16a: {@code RetentionJob}, reason {@code retention}; it runs every registered retention
     * target, each in a transaction of its own, and every target deletes only its own old rows across departments by
     * design). Every addition is a reviewed change to this list.
     */
    static final Set<String> SYSTEM_SCOPE_ALLOW_LIST = Set.of(
            DEV_USER_SEEDER,
            CONFIG_LOADER,
            SYNTHETIC_SEEDER,
            ROLLUP_BUILDS,
            QC_BACKFILL,
            EVENT_REGISTRY_MAINTENANCE,
            RETENTION_JOB);

    /**
     * Sample registration (S1.8): inserts a shared, non-department patient with {@code ON CONFLICT DO NOTHING}
     * (concurrent first use waits instead of failing), increments the lab-wide per-day accession counter (no
     * department data), and asks yes/no whether an accession number is taken anywhere (numbers are unique across
     * departments; it returns no row and the answer is identical whichever department holds the number). Runs only
     * after {@code SAMPLE_REGISTER} was checked in the department. Proven by {@code SamplesAndResultsIsolationIT} and
     * {@code SampleRegistrationIT}.
     */
    private static final String ACCESSIONING_SQL = "gy.gov.moh.nphrl.labplatform.accessioning.internal.AccessioningSql";

    /**
     * The audit log writer (S1.8): insert-only {@code INSERT ... ON CONFLICT (event_id) DO NOTHING} into
     * {@code audit_event} in the publishing transaction (plan §2.2). It never reads.
     */
    private static final String AUDIT_LOG = "gy.gov.moh.nphrl.labplatform.audit.internal.AuditLog";

    /**
     * Idempotent creates (S1.8b): {@code INSERT ... ON CONFLICT (user_id, idem_key) DO NOTHING} to claim a key (a
     * concurrent claim waits instead of failing), only after the department was checked; and the lookup of the
     * caller's own record by (own user id, key), deliberately unfiltered so a replay after lost department access is
     * answered 404 instead of running as a new create. The service checks the caller's permission in the record's
     * department before returning anything of it. Proven by {@code IdempotentCreatesIT}.
     */
    private static final String IDEMPOTENCY_STORE = "gy.gov.moh.nphrl.labplatform.identity.internal.IdempotencyStore";

    /**
     * Operation keys (S1.13b): {@code SELECT ... FOR UPDATE} of the caller's own operation by (own user id, key), the
     * first lock of every create, abandon and acknowledgement of a key, deliberately unfiltered for the same reason as
     * {@code IdempotencyStore}'s lookup (a use after lost department access must be answered 404, never run as
     * something else; the service checks the create permission in the operation's department before using or
     * returning anything of it); a yes/no whether a key belongs to another user (to answer 404 instead of 400; reads
     * nothing of the row); and a transaction-scoped advisory lock on (user, department, kind) that serialises key
     * issuing. Writes of {@code operation} go through the {@code OperationRecord} entity (filter and write guard).
     * Since M1.5a also the four statements of the operation lease ({@code operation_lease}, V35), a table with no JPA
     * entity (so no department filter and no write guard; written only here): {@code startLease} (insert at issue,
     * {@code clock_timestamp()} plus the lease), {@code lockLease} ({@code SELECT ... FOR UPDATE} of the lease row
     * only), {@code renewLease} (the heartbeat: {@code lockLease}, then in a statement of its own
     * {@code GREATEST(active_until, clock_timestamp() + lease)} only while the operation is ISSUED, by an
     * {@code EXISTS} read that locks nothing) and {@code leaseActive} ({@code active_until > clock_timestamp()}, false
     * without a row). Each carries {@code user_id = :userId AND department_id = :departmentId} of the operation and
     * runs only after the service checked the caller's create permission in that department; none returns more than a
     * yes/no or the operation's own id. Proven by {@code OperationsIT}, {@code IdempotentCreatesIT} and
     * {@code OperationLeaseIT}.
     */
    private static final String OPERATION_STORE = "gy.gov.moh.nphrl.labplatform.identity.internal.OperationStore";

    /**
     * Daily rollups (S2.4a): the only writer of {@code daily_result_stats} and {@code rollup_build_progress}, which
     * have no JPA entity (so no department filter and no write guard; the documented exception for tables written only
     * through allow-listed JDBC). Every statement on department data carries {@code department_id = ANY(:allowed)},
     * computed from the current scope (the scope's departments, or all of them for a system scope), and a key of a
     * department the scope cannot see is refused before any SQL runs; every method fails closed without a scope or
     * transaction. It aggregates {@code result} with its {@code sample} and the coded {@code patient}'s region into
     * counts and sums only, takes the per-key advisory lock, and maintains the progress markers. The database-wide key
     * lists and the marker reset additionally require a {@code SystemScope} (the builds and the seed hook). Proven by
     * {@code RollupServiceIT} (mixed-department fixtures, foreign department refused, fail closed) and
     * {@code RollupStartupIT}.
     */
    private static final String ROLLUP_JDBC = "gy.gov.moh.nphrl.labplatform.analytics.internal.RollupJdbc";

    /**
     * The per-test QC lock (S2.3a): {@code SELECT pg_advisory_xact_lock(hashtextextended('qc:' || department || ':'
     * || test, 0))}, the same expression as the seed's {@code SeedJdbc.lockQcTest}. It reads no table and returns
     * nothing; the QC evaluation service takes it only after checking the caller's permission in the department.
     * Every read and write of QC rows stays on JPA (filter and write guard). The bounded wait around that one
     * statement goes through {@code BoundedLockWaits} (S2.13). Proven by {@code QcEvaluationServiceIT} and
     * {@code QcLockTimeoutIT}.
     */
    private static final String QC_TEST_LOCK = "gy.gov.moh.nphrl.labplatform.qc.internal.QcTestLock";

    /**
     * Bounded lock waits (S2.13, D49; first built for QC entry in S2.6a): reads and sets the transaction-local
     * {@code lock_timeout} setting with {@code current_setting} and {@code set_config(..., true)}. It reads no table
     * and no department data. Proven by {@code EntryLockTimeoutIT}, {@code QcEntryLockTimeoutIT} and
     * {@code QcLockTimeoutIT} (including that no pooled connection keeps the setting).
     */
    private static final String BOUNDED_LOCK_WAITS = "gy.gov.moh.nphrl.labplatform.shared.BoundedLockWaits";

    /**
     * The {@code results.*} metrics (S2.5): read-only sums of {@code daily_result_stats} and turnaround time
     * percentiles over {@code result} with its {@code sample} and the coded {@code patient}'s region. Every table in
     * every statement carries {@code department_id = ANY(:allowed)} from the current scope besides the requested
     * department, which the scope must be able to see before any SQL runs; fails closed without a scope or
     * transaction. Returns counts, sums and percentiles per group only. Proven by {@code MetricsIsolationIT}
     * (mixed-department fixtures, single-department user, Director, Director-warmed cache).
     */
    private static final String RESULT_METRICS_JDBC =
            "gy.gov.moh.nphrl.labplatform.analytics.internal.ResultMetricsJdbc";

    /**
     * The {@code qc.*} metrics (S2.5): read-only counts over {@code qc_run} and {@code qc_measurement} and the
     * values of numeric {@code qc_lot}s, scoped like {@code ResultMetricsJdbc}. Outside the QC module's write path, so
     * it depends on {@code QcReadiness} ({@code QcReadinessArchitectureTest}) and refuses to read while QC results are
     * being prepared or a covered reading is unevaluated. Proven by {@code MetricsIsolationIT} and
     * {@code QcMetricsIT}.
     */
    private static final String QC_METRICS_JDBC = "gy.gov.moh.nphrl.labplatform.analytics.internal.QcMetricsJdbc";

    /**
     * The {@code amr.*} metrics (S3b.7): read-only counts of Microbiology cultures ({@code result} with its
     * {@code sample} and the reference {@code facility}) and of first isolates ({@code result_isolate}, {@code result},
     * {@code sample}); the patient key is used inside the first-isolate statement only (deduplication) and never
     * selected. Every department-owned table carries {@code department_id = ANY(:allowed)} from the current scope (the
     * explicit list, so never Microbiology for the Admin) besides the requested department, which the scope must be able
     * to see before any SQL runs; fails closed without a scope, outside a transaction or below REPEATABLE READ. Never
     * cached (D29). Proven by {@code AmrMetricsIT}. Since S3b.13 also the antibiogram: the first isolates' letters
     * (since stage 7's step M7.5 the unscoped view {@code ast_counted_result}, left-joined with
     * {@code department_id = ANY(:allowed)} and the requested department on the view's alias, which this rule does not
     * read: {@code AmrSqlTest} pins both), counted per form version, organism, specimen group and antibiotic; the
     * isolate id stays inside the statement. Proven by {@code AmrAntibiogramIT}.
     */
    private static final String AMR_METRICS_JDBC = "gy.gov.moh.nphrl.labplatform.analytics.internal.AmrMetricsJdbc";

    /**
     * The exports (S3.1): read-only count (of {@code result} alone) and rows of one department's results with their
     * {@code sample} and the coded {@code patient}'s region, sex and age band. Both statements carry
     * {@code department_id = ANY(:allowed)} on {@code result} (the rows also on {@code sample}) from the current scope
     * besides the requested department, which the scope
     * must be able to see before any SQL runs; fails closed without a scope or transaction. Selects only the
     * allow-listed export columns (no patient code, accession number, row id or user). Proven by {@code ExportsIT}
     * (mixed-department fixtures, exact row sets for a department user and the Director). Since S3b.12 also the
     * Microbiology culture export's count and rows: {@code result}, {@code sample} (joined by id; its facility id, read
     * for the {@code facility} filter and named through {@code Facilities}), the coded {@code patient}'s sex, and the
     * culture's {@code result_isolate} rows as one ordered aggregate; {@code department_id = ANY(:allowed)} on
     * {@code result}, {@code sample} (checked per row) and {@code result_isolate}. No isolate, result or sample id is
     * selected. Proven by {@code CultureExportsIT}.
     */
    private static final String EXPORT_JDBC = "gy.gov.moh.nphrl.labplatform.exports.internal.ExportJdbc";

    /**
     * The alerts writer (S3.3, S3b.11): insert-only {@code INSERT ... ON CONFLICT DO NOTHING} of {@code alert_event}
     * (a QC run subject, and from S3b.11 a result subject for {@code CRE}) and {@code notification} on their unique
     * keys (the plan's idempotent fan-out), plus the read of an existing alert's or notification's id after a conflict.
     * Each insert selects the row it is about, one {@code qc_run}, {@code result} or {@code alert_event} by id and
     * department, for its {@code is_synthetic} (main-application plan 5d, M4.33c), and reads nothing else of it: pinned
     * for {@code qc_run} by {@code QcReadinessArchitectureTest}; for {@code result} and {@code alert_event} by review
     * until step M4.34c. It never updates or deletes. Every method first requires a transaction and a {@code DepartmentTaskScope} of exactly the row's
     * department holding {@code ALERT_READ} (only the alerts listeners' tasks), since native SQL bypasses the filter
     * and the write guard; every statement carries {@code department_id = ANY(:allowed)}. Proven by {@code QcAlertsIT},
     * {@code CreAlertsIT}, {@code AlertProvenanceIT} and {@code AlertSchemaIT}.
     */
    private static final String ALERT_JDBC = "gy.gov.moh.nphrl.labplatform.alerts.internal.AlertJdbc";

    /**
     * The alert recipients (S3.3, D52): a read-only query of {@code app_user}, {@code user_department_role},
     * {@code role}, {@code role_permission} and {@code permission} returning the user ids and role codes of the enabled
     * lab heads of one department and the enabled Director accounts (for a restricted department, only those whose role
     * holds {@code RESTRICTED_DEPARTMENT_ACCESS}). It reads no department-owned rows, and only in a
     * {@code DepartmentTaskScope} of that department holding {@code ALERT_READ} (checked before any SQL). Proven by
     * {@code QcAlertsIT} and {@code RestrictedDepartmentAlertsIT}.
     */
    private static final String ALERT_RECIPIENT_LOOKUP =
            "gy.gov.moh.nphrl.labplatform.identity.internal.AlertRecipientLookup";

    /**
     * The job queue (main-application plans M2.4, M2.5): the only reader and writer of {@code job} (V36), a
     * department-owned table with no JPA entity (so no department filter and no write guard; the documented exception for
     * tables written only through allow-listed JDBC). Its statements:
     *
     * <ul>
     *   <li><b>Enqueue (M2.4).</b> {@code INSERT ... ON CONFLICT (department_id, dedupe_key) WHERE dedupe_key IS NOT NULL DO NOTHING
     *       RETURNING id}, in the caller's transaction ({@code PROPAGATION_MANDATORY}), only after the current scope was
     *       checked to cover the job's department (a {@code DepartmentTaskScope} of exactly it, or a {@code UserScope}
     *       that can see it; no scope fails closed, a system scope is refused). It writes that one department and reads
     *       back only its own id. Proven by {@code JdbcJobQueueIT}.
     *   <li><b>Claim (M2.5), cross-department by design.</b> One of the only two cross-department operations on the
     *       table (the other is maintenance, M2.7, an entry of its own). In a transaction of its own, committed before any
     *       handler runs, and refused inside a caller's transaction or access scope (M2.6): first it sets {@code FAILED} ({@code LEASE_EXPIRED_AT_LIMIT}) every {@code RUNNING} row whose
     *       lease expired at the attempt limit, returning only their ids and kinds (logged); then it locks up to a batch
     *       of due rows of every department ({@code QUEUED} and due, or {@code RUNNING} with an expired lease below the
     *       limit; {@code FOR UPDATE SKIP LOCKED}), sets them {@code RUNNING} under a new lease token, and returns their
     *       id, department, kind, payload, attempts and token to the runner only, which runs each in a task scope of the
     *       job's own department with its handler's fixed permission set (M2.6). It reads and writes no other table.
     *   <li><b>Fenced outcomes (M2.5).</b> {@code complete}, {@code retry} and {@code fail}: one {@code UPDATE} each of
     *       one row, {@code WHERE id = :id AND lease_token = :token AND status = 'RUNNING'}, so only the current claim's
     *       holder can write an outcome; they return only whether a row was updated. Proven by {@code JobLeaseIT}. From
     *       M2.5a (V37) the completion also writes {@code outcome_code}, the handler's {@code JobOutcome} code or null,
     *       and clears {@code last_error}.
     * </ul>
     */
    private static final String JDBC_JOB_QUEUE = "gy.gov.moh.nphrl.labplatform.jobs.internal.JdbcJobQueue";

    /**
     * The job table's maintenance (main-application plan M2.7, with Amendment 15): the only other class that runs SQL
     * against {@code job} (V36), and the second of its two cross-department operations (the first is the claim).
     * Read and written by it, in every department by design:
     *
     * <ul>
     *   <li><b>The daily purge.</b> Two {@code DELETE}s in one transaction of its own, refused inside a caller's
     *       transaction or access scope: {@code DONE} rows whose {@code finished_at} is older than
     *       {@code labplatform.jobs.purge-done-after} (7 days) and {@code FAILED} rows older than
     *       {@code labplatform.jobs.purge-failed-after} (30 days). {@code QUEUED} and {@code RUNNING} rows are never
     *       deleted. It returns and logs two counts only. Proven by {@code JobMaintenanceIT}.
     *   <li><b>Recent failures.</b> One {@code SELECT count(*)} of the {@code FAILED} rows that finished within the last
     *       24 hours, for the health contributor {@code jobs}, which shows that count and nothing else. Proven by
     *       {@code JobMaintenanceIT}.
     * </ul>
     *
     * It reads and writes no other table, and selects no column of a row.
     */
    private static final String JOB_MAINTENANCE = "gy.gov.moh.nphrl.labplatform.jobs.internal.JobMaintenance";

    /**
     * The retention target {@code projection-acks} (main-application plan M4.16a): one
     * {@code DELETE FROM projection_ack WHERE completed_at < :cutoff AND department_id = ANY(:allowed)}, in the retention
     * job's transaction, refused outside a transaction or a system scope; {@code allowed} is every department (read from
     * {@code department}, reference data), as a system scope covers them all. A pending acknowledgement is never deleted.
     * It returns a count only. Proven by {@code RetentionJobIT}.
     */
    private static final String PROJECTION_ACK_RETENTION =
            "gy.gov.moh.nphrl.labplatform.analytics.internal.ProjectionAckRetention";

    /**
     * A load's row (main-application plan 5c (d), S5.3): inserts a load, reads it, and moves its status by the one
     * compare-and-set {@code UPDATE}. Every statement carries {@code department_id = :department AND department_id =
     * ANY(:allowed)} after {@code ImportScope.requireDepartment} (a transaction; a user scope that sees the department,
     * or a task scope of exactly it; a system scope refused). Proven by {@code ImportBatchJdbcIT}.
     */
    private static final String IMPORT_BATCH_JDBC = "gy.gov.moh.nphrl.labplatform.imports.internal.ImportBatchJdbc";

    /** A load's staged rows (S5.3): scoped exactly as {@link #IMPORT_BATCH_JDBC}. Proven by {@code ImportBatchJdbcIT}. */
    private static final String IMPORT_ROW_JDBC = "gy.gov.moh.nphrl.labplatform.imports.internal.ImportRowJdbc";

    /**
     * The seed's deletes of synthetic loads (plan 5c (l), S5.3; {@code imports.SyntheticLoads}): database-wide like the
     * seed's own reset, and only in the seed's system scope, a transaction and the seed's reset profiles, else refused
     * before any statement. Touches only {@code is_synthetic} loads and their rows. Proven by
     * {@code SyntheticLoadsJdbcTest} (the refusals) and {@code ImportBatchJdbcIT} (the deletes).
     */
    private static final String SYNTHETIC_LOADS_JDBC =
            "gy.gov.moh.nphrl.labplatform.imports.internal.SyntheticLoadsJdbc";

    /**
     * The write manifest of loads and a reverse's check and delete (plan 5c (f), (g), S5.9b): inserts and reads
     * {@code import_write} (append-only, class B: never updated or deleted), locks and reads the load's results, finds
     * the ones an {@code alert_event} or {@code result_isolate} row refers to, and deletes the results with their
     * components. Every method first requires a transaction and a department task scope of exactly the load's
     * department (a user scope, another department's task and any system scope refused before any statement), and
     * every statement carries {@code department_id = :department AND department_id = ANY(:allowed)}. Proven by
     * {@code ImportedResultsWriteIT}.
     */
    private static final String IMPORT_WRITE_JDBC = "gy.gov.moh.nphrl.labplatform.results.internal.ImportWriteJdbc";

    /**
     * The upload's statements on its transaction itself (plan 5c (j), S5.10): the department's staging lock,
     * {@code pg_advisory_xact_lock} on a key that holds a department id only. It reads and writes no table and no
     * department data, and runs only in a transaction. Later steps add the transaction's own bounds here (S5.10k), with
     * no list change. Proven by {@code ImportUploadIT}.
     */
    private static final String IMPORT_TRANSACTION_SQL =
            "gy.gov.moh.nphrl.labplatform.imports.internal.ImportTransactionSql";

    /**
     * The session store (main-application plan M3.10, a stated addition, section 5a's inventory row): the only class
     * that reads or writes {@code user_session} ({@code ScopingArchitectureTest} pins that), and it reads
     * {@code app_user}'s enabled flag. Neither table is department-owned and neither holds lab data, so there is no
     * department to filter by: it reads one session by its token hash or id, a user's own live sessions, or the live
     * sessions past a deadline (the reaper), ends them, and deletes ended rows past their retention; it never lists
     * sessions for anyone. Proven by {@code SessionServiceIT}.
     */
    private static final String SESSION_SERVICE = "gy.gov.moh.nphrl.labplatform.identity.internal.SessionService";

    /**
     * The session-check connections (main-application plan M3.10a, a stated addition, section 5a's compatibility row
     * M3.10a): a private pool that runs the one read {@code SessionService.stillValid} hands it, of {@code user_session}
     * joined to {@code app_user}, on its own connections (read-only, auto-commit, no lock). No department data. Only
     * {@code SessionService} may use it ({@code ScopingArchitectureTest}). Proven by {@code SessionCheckConnectionsIT}.
     */
    private static final String SESSION_CHECK_CONNECTIONS =
            "gy.gov.moh.nphrl.labplatform.identity.internal.SessionCheckConnections";

    /**
     * The interpretation settings (main-application plan, stage 7, step M7.1, Codex round 1, finding 10): one
     * {@code INSERT ... ON CONFLICT DO NOTHING} of {@code interpretation_setting} on its unique key, then the
     * {@code SELECT} of that row's id by the key; it never updates or deletes, reads no other table and selects no
     * other column. Every call first requires a transaction ({@code PROPAGATION_MANDATORY}, the result save's) and
     * {@code RESULT_ENTER} in the setting's department in the current scope; both statements bind the department as a
     * parameter and carry {@code department_id = ANY(:allowed)} with that one department. Proven by
     * {@code InterpretationSettingsIT} (a Haem/Chem user is refused and nothing is written; no transaction is refused).
     */
    private static final String INTERPRETATION_SETTINGS_JDBC =
            "gy.gov.moh.nphrl.labplatform.results.internal.InterpretationSettingsJdbc";

    /**
     * Classes allowed to run native SQL. Additions (analytics metrics, exports) must filter by
     * {@code department_id = ANY(:allowed)} and be proven against mixed-department fixtures, or (like the S1.8
     * entries above) read no department data at all, with the reason written next to the entry. The one other
     * exception is the synthetic seed's {@code SeedJdbc} (S1.10; JDBC batch inserts as planned in S1.9): every
     * method fails closed unless it runs in the seed's {@code SystemScope("seed")} and transaction, which sees all
     * departments by design (its refusal check and reset are database-wide and touch only {@code is_synthetic} rows);
     * proven in {@code SyntheticSeedIT}. As approved dev tooling it reaches other modules' tables directly: it reads
     * {@code app_user} (data-entry login ids), writes and resets {@code patient}, {@code sample} and {@code result}
     * (S1.9), {@code result_isolate} (S3b.8) and {@code qc_lot}, {@code qc_run} and {@code qc_measurement} (S1.10),
     * writes and resets the <b>synthetic rows only</b> of {@code facility} (the seed's three made-up facilities, S3b.8,
     * D66; real facilities are the config loader's), reads the patient codes in use, resets synthetic
     * {@code result_component} and {@code qc_corrective_action} (S2.6b) rows and (main-application plan, stage 7, M7.2)
     * synthetic {@code ast_result} and {@code ast_test} rows, writes those two with the seeded letters and reads
     * Microbiology's form-statement row of {@code interpretation_setting} by its key (M7.3), counts non-synthetic rows
     * in every
     * {@code is_synthetic} table but {@code facility} and takes advisory locks. Any other table is a reviewed change.
     */
    static final Set<String> NATIVE_SQL_ALLOW_LIST = Set.of(
            IDENTITY_LOOKUP,
            ACCESSIONING_SQL,
            AUDIT_LOG,
            IDEMPOTENCY_STORE,
            OPERATION_STORE,
            QC_TEST_LOCK,
            BOUNDED_LOCK_WAITS,
            SEED_JDBC,
            ROLLUP_JDBC,
            RESULT_METRICS_JDBC,
            QC_METRICS_JDBC,
            AMR_METRICS_JDBC,
            EXPORT_JDBC,
            ALERT_JDBC,
            ALERT_RECIPIENT_LOOKUP,
            JDBC_JOB_QUEUE,
            JOB_MAINTENANCE,
            RETENTION_JOB,
            PROJECTION_ACK_RETENTION,
            IMPORT_BATCH_JDBC,
            IMPORT_ROW_JDBC,
            SYNTHETIC_LOADS_JDBC,
            IMPORT_WRITE_JDBC,
            IMPORT_TRANSACTION_SQL,
            SESSION_SERVICE,
            SESSION_CHECK_CONNECTIONS,
            INTERPRETATION_SETTINGS_JDBC);

    private static final Set<String> JDBC_TYPES = Set.of(
            "org.springframework.jdbc.core.simple.JdbcClient",
            "org.springframework.jdbc.core.JdbcTemplate",
            "org.springframework.jdbc.core.JdbcOperations",
            "org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate",
            "org.springframework.jdbc.core.namedparam.NamedParameterJdbcOperations",
            "org.springframework.jdbc.core.simple.SimpleJdbcInsert",
            "javax.sql.DataSource",
            "java.sql.Connection",
            "java.sql.Statement");

    private static final JavaClasses PRODUCTION = new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .importPackages("gy.gov.moh.nphrl.labplatform");

    static final ArchRule SYSTEM_SCOPE_ONLY_FROM_ALLOW_LIST = noClasses()
            .that(DescribedPredicate.not(named(union(SYSTEM_SCOPE_ALLOW_LIST, Set.of(HOLDER)))))
            .should()
            .callMethodWhere(callTo(HOLDER, Set.of("runInSystemScope", "callInSystemScope", "openSystemScope")))
            .because("system scopes see every department and are opened only by named infrastructure entry points");

    static final ArchRule NO_RAW_SCOPE_HANDLES = noClasses()
            .that()
            .doNotHaveFullyQualifiedName(HOLDER)
            .should()
            .callMethodWhere(callTo(HOLDER, Set.of("openSystemScope", "openDepartmentTaskScope")))
            .because("the run/call wrappers close the scope in finally; raw handles can leak a scope");

    static final ArchRule FILTER_SWITCHED_ONLY_BY_THE_BINDER = noClasses()
            .that()
            .doNotHaveFullyQualifiedName(BINDER)
            .should()
            .callMethodWhere(callTo("org.hibernate.SharedSessionContract", Set.of("enableFilter", "disableFilter")))
            .orShould()
            .callMethodWhere(callTo("jakarta.persistence.EntityManager", Set.of("unwrap")))
            .orShould()
            .callMethodWhere(callTo("jakarta.persistence.EntityManagerFactory", Set.of("unwrap")))
            .because("the department filter is bound from the access scope at transaction start, nowhere else");

    static final ArchRule NATIVE_SQL_ONLY_FROM_ALLOW_LIST = noClasses()
            .that(DescribedPredicate.not(named(NATIVE_SQL_ALLOW_LIST)))
            .should()
            .dependOnClassesThat(named(JDBC_TYPES))
            .orShould()
            .callMethodWhere(callStartingWith("jakarta.persistence.EntityManager", "createNative"))
            .orShould()
            .callMethodWhere(callStartingWith("org.hibernate.query.QueryProducer", "createNative"))
            .because("native SQL is not covered by the department filter");

    static final ArchRule NO_NATIVE_QUERY_ANNOTATIONS = noMethods()
            .should()
            .beAnnotatedWith(nativeQueryAnnotation())
            .orShould()
            .beMetaAnnotatedWith(NativeQuery.class)
            .because("native repository queries are not covered by the department filter");

    static final ArchRule NO_NAMED_NATIVE_QUERIES = noClasses()
            .should()
            .beAnnotatedWith(NamedNativeQuery.class)
            .orShould()
            .beAnnotatedWith(NamedNativeQueries.class)
            .because("native queries are not covered by the department filter");

    static final ArchRule NO_BULK_DML = noClasses()
            .should()
            .callMethodWhere(callTo(
                    "org.springframework.data.jpa.repository.JpaRepository",
                    Set.of("deleteAllInBatch", "deleteAllByIdInBatch", "deleteInBatch")))
            .orShould()
            .callMethodWhere(callTo("jakarta.persistence.Query", Set.of("executeUpdate")))
            .orShould()
            .callMethodWhere(callTo("org.hibernate.query.QueryProducer", Set.of("createMutationQuery")))
            .orShould()
            .callMethodWhere(callStartingWith("org.hibernate.query.QueryProducer", "createNamedMutation"))
            .orShould()
            .callMethodWhere(callTo("org.hibernate.query.MutationQuery", Set.of("executeUpdate")))
            .orShould()
            .callMethodWhere(specificationBulkDml())
            .because("bulk DML bypasses the department write guard");

    static final ArchRule NO_MODIFYING_QUERIES = noMethods()
            .should()
            .beMetaAnnotatedWith(Modifying.class)
            .because("bulk DML bypasses the department write guard");

    static final ArchRule NO_STATELESS_SESSIONS = noClasses()
            .should()
            .dependOnClassesThat(
                    named(Set.of("org.hibernate.StatelessSession", "org.hibernate.StatelessSessionBuilder")))
            .orShould()
            .callMethodWhere(DescribedPredicate.describe(
                    "a call of a stateless-session method of org.hibernate.SessionFactory",
                    call -> call.getName().contains("Stateless")
                            && call.getTargetOwner().isAssignableTo("org.hibernate.SessionFactory")))
            .because("a stateless session has no persistence-context events, so the write guard never runs");

    /**
     * Async listeners allowed to open a department task scope (plan §2.2): the rollup update listener
     * ({@code ResultRecorded}, S2.4b; {@code RESULT_READ} only) and the QC alert listener ({@code QcRunRejectRulesAdded},
     * S3.3; {@code ALERT_READ} and {@code QC_READ} only) and the CRE alert listener
     * ({@code ResistancePhenotypesRecorded}, S3b.11; {@code ALERT_READ} and {@code RESULT_READ} only). Every addition
     * names its permission set. In the alert tasks, {@code ALERT_READ} authorises the inserts of alerts and
     * notifications; {@code AlertJdbc} and {@code AlertRecipientLookup} accept it only inside a
     * {@code DepartmentTaskScope} of the row's department, which only these allow-listed listeners open, so a user's
     * {@code ALERT_READ} never authorises a write (privacy review of S3.3, round 1).
     *
     * <p>The job runner (main-application plan M2.6, {@code jobs.internal.JobRunner}): one scope per claimed job, in the
     * job's department, with the reason {@code "job-" + kind}, holding exactly the running handler's declared
     * {@code taskPermissions()}, copied once at startup (department-level only and never empty, or the application does
     * not start). The sets are listed per kind on {@link #JOB_HANDLER_ALLOW_LIST}. Proven by {@code JobRunnerIT}.
     */
    static final Set<String> DEPARTMENT_TASK_ALLOW_LIST =
            Set.of(ROLLUP_UPDATE_LISTENER, QC_ALERT_LISTENER, CRE_ALERT_LISTENER, JOB_RUNNER);

    /**
     * Job handlers in main sources (main-application plan M2.6): every implementation of {@code jobs.JobHandler} must
     * be listed here, each entry naming its kind and its permission set, because the runner opens the job's task scope
     * with exactly that set. Test handlers are in test sources and not covered.
     *
     * <ul>
     *   <li>{@code alerts.internal.AlertEmailJobHandler} (plan M2.9): kind {@code alert-email}, {@code {ALERT_READ}}
     *       in the job's department only: the department-scoped read of the notification and the recheck of the
     *       recipient ({@code AlertRecipients}), then the email port. Payload {@code AlertEmailPayload}.
     * </ul>
     *
     * <p>The sets are also an asserted map, {@link #JOB_HANDLER_PERMISSIONS} (Amendment 11, Change 4).
     */
    static final Set<String> JOB_HANDLER_ALLOW_LIST = Set.of(ALERT_EMAIL_JOB_HANDLER);

    /**
     * The exact permission set of every job kind, as the runner must have copied it at startup (plan M2.9, Amendment
     * 11, Change 4): {@code JobHandlersIT} asserts that {@code JobRunner.registeredPermissions()} equals this map, so a
     * handler that widens its {@code taskPermissions()}, or a new kind, fails a test until this map (and the allow-list
     * above) is changed by a reviewed plan step.
     */
    static final Map<String, Set<Permission>> JOB_HANDLER_PERMISSIONS =
            Map.of("alert-email", Set.of(Permission.ALERT_READ));

    /**
     * The {@code String} components each job payload may have, each with its reason (plan M2.9, Amendment 11, Change 4;
     * D194, Amendment 15): every other component of an allow-listed handler's payload is an id, an enum, a number, a
     * boolean or a time ({@link #payloadTypeProblems}). A payload type not listed here may have no {@code String} at
     * all.
     */
    static final Map<String, Map<String, String>> JOB_PAYLOAD_TEXTS = Map.of(
            ALERT_EMAIL_PAYLOAD,
            Map.of(
                    "recipientRole",
                    "the recipient's role as text (AlertMessages.roleName: Lab head or Director), never a login name",
                    "subject",
                    "built by AlertMessages when the alert is raised, from the test or department name and the rule"
                            + " code; no patient code, accession number, facility, organism or user-typed text",
                    "body",
                    "built by AlertMessages when the alert is raised, from the department and test names, the rule"
                            + " code or the culture form's CRE label, and a time; no patient code, accession number,"
                            + " facility, organism, login name or corrective-action text"));

    /** Component types a payload may hold without a reason: ids, numbers, booleans and times (and every enum). */
    private static final Set<Class<?>> PAYLOAD_PLAIN_TYPES = Set.of(
            UUID.class,
            boolean.class,
            Boolean.class,
            int.class,
            Integer.class,
            long.class,
            Long.class,
            short.class,
            Short.class,
            double.class,
            Double.class,
            BigDecimal.class,
            Instant.class,
            LocalDate.class,
            OffsetDateTime.class,
            Duration.class);

    /**
     * The payload record a job handler class declares ({@code JobHandler<P>}'s type argument), resolved from its
     * class; {@code JobHandlersIT} checks that each handler bean's {@code payloadType()} is this type.
     */
    static Class<?> payloadTypeOf(Class<?> handlerClass) {
        Class<?> payload = ResolvableType.forClass(handlerClass)
                .as(JobHandler.class)
                .getGeneric(0)
                .resolve();
        if (payload == null) {
            throw new IllegalStateException(handlerClass.getName() + " does not name its payload type.");
        }
        return payload;
    }

    /**
     * What is wrong with a payload record's components (empty when nothing is): a component that is not an id, an
     * enum, a number, a boolean or a time, unless it is a {@code String} named in {@code namedTexts}; and a name in
     * {@code namedTexts} that is not a {@code String} component of the record (a stale entry).
     */
    static List<String> payloadTypeProblems(Class<?> payloadType, Map<String, String> namedTexts) {
        List<String> problems = new ArrayList<>();
        if (!payloadType.isRecord()) {
            problems.add(payloadType.getName() + " is not a record");
            return problems;
        }
        Set<String> strings = new HashSet<>();
        for (RecordComponent component : payloadType.getRecordComponents()) {
            Class<?> type = component.getType();
            if (type == String.class) {
                strings.add(component.getName());
                if (!namedTexts.containsKey(component.getName())) {
                    problems.add(component.getName() + ": a String not named with its reason");
                }
            } else if (!type.isEnum() && !PAYLOAD_PLAIN_TYPES.contains(type)) {
                problems.add(component.getName() + ": " + type.getName()
                        + " is not an id, an enum, a number, a boolean or a time");
            }
        }
        namedTexts.keySet().stream()
                .filter(name -> !strings.contains(name))
                .forEach(name -> problems.add(name + ": named, but not a String component"));
        return problems;
    }

    static final ArchRule JOB_HANDLERS_ONLY_FROM_ALLOW_LIST = jobHandlersOnlyFrom(JOB_HANDLER_ALLOW_LIST);

    private static final String JOB_QUEUE = "gy.gov.moh.nphrl.labplatform.jobs.JobQueue";

    /**
     * Job producers in main sources (main-application plan M2.10, Amendment 11, Change 5): only these classes may call
     * {@code jobs.JobQueue.enqueue}, because a job runs with its handler's permission set, which can be wider than the
     * enqueuing caller's. Each producer enqueues inside the transaction of its business change.
     *
     * <ul>
     *   <li>{@code alerts.internal.QcAlertHandler}: kind {@code alert-email}, one job per notification it creates, in
     *       the notifications' {@code REQUIRES_NEW} transaction, in the QC alert task's scope of the event's department.
     *   <li>{@code alerts.internal.CreAlertHandler}: kind {@code alert-email}, the same, in the CRE alert task's scope.
     * </ul>
     */
    static final Set<String> JOB_PRODUCER_ALLOW_LIST = Set.of(
            "gy.gov.moh.nphrl.labplatform.alerts.internal.QcAlertHandler",
            "gy.gov.moh.nphrl.labplatform.alerts.internal.CreAlertHandler");

    static final ArchRule JOB_ENQUEUES_ONLY_FROM_ALLOW_LIST = jobEnqueuesOnlyFrom(JOB_PRODUCER_ALLOW_LIST);

    /**
     * The producer rule for a given list (the production list, or a fixture's, to prove it passes). It looks at every
     * access, not only at calls: a method reference {@code queue::enqueue} handed to other code enqueues as well
     * (ArchUnit imports it as a {@code JavaMethodReference}, an access but not a call; code review of M2-U4).
     */
    static ArchRule jobEnqueuesOnlyFrom(Set<String> allowed) {
        return noClasses()
                .that(DescribedPredicate.not(named(allowed)))
                .should()
                .accessTargetWhere(accessTo(JOB_QUEUE, "enqueue"))
                .because("a job runs with its handler's permission set; every producer is reviewed (plan M2.10)")
                // A fixture's own list leaves no class to check; production always has classes (as the handler rule).
                .allowEmptyShould(true);
    }

    /** The job-handler rule for a given list (the production list, or a fixture's, to prove it passes). */
    static ArchRule jobHandlersOnlyFrom(Set<String> allowed) {
        return classes()
                .that()
                .implement(JobHandler.class)
                .should(ArchConditions.be(named(allowed)))
                .because("a job handler's permission set is the scope its jobs run in; every handler is reviewed")
                .allowEmptyShould(true);
    }

    static final ArchRule DEPARTMENT_TASKS_ONLY_FROM_ALLOW_LIST = noClasses()
            .that(DescribedPredicate.not(named(union(DEPARTMENT_TASK_ALLOW_LIST, Set.of(HOLDER)))))
            .should()
            .callMethodWhere(callTo(HOLDER, Set.of("runInDepartmentTask", "callInDepartmentTask")))
            .because("department task scopes are opened only by reviewed async listeners");

    /**
     * The audit read service (S3.5), the only class allowed to read the unfiltered audit log; it requires
     * {@code AUDIT_READ} through an all-departments grant first ({@code AccessContext.requireGlobalPermission}, D55),
     * proven by {@code AuditEventsApiIT}. Writes stay with the audit listener.
     */
    static final Set<String> AUDIT_READ_ALLOW_LIST =
            Set.of("gy.gov.moh.nphrl.labplatform.audit.internal.AuditEventService");

    static final ArchRule AUDIT_READS_ONLY_FROM_ALLOW_LIST = noClasses()
            .that(DescribedPredicate.not(named(AUDIT_READ_ALLOW_LIST)))
            .should()
            .callMethodWhere(DescribedPredicate.describe(
                    "a read of AuditEventRepository (find*, count, exists*)",
                    call -> call.getName().matches("find.*|count.*|exists.*")
                            && call.getTargetOwner()
                                    .isAssignableTo(
                                            "gy.gov.moh.nphrl.labplatform.audit.internal.AuditEventRepository")))
            .because("audit_event has no department filter; reads need AUDIT_READ from an all-departments grant");

    private static final String USER_LOGINS = "gy.gov.moh.nphrl.labplatform.identity.UserLogins";

    /**
     * Role logins (S3.5) are for the audit log page only (privacy review of S3.5, round 1): besides the interface itself
     * and its implementation, only the audit read service may depend on {@code UserLogins} (call it, hold it, take it as
     * a parameter). The lookup also refuses without a global {@code AUDIT_READ}; this keeps new callers from appearing
     * unreviewed.
     */
    static final Set<String> USER_LOGINS_ALLOW_LIST = Set.of(
            USER_LOGINS,
            "gy.gov.moh.nphrl.labplatform.identity.internal.UserLoginLookup",
            "gy.gov.moh.nphrl.labplatform.audit.internal.AuditEventService");

    static final ArchRule USER_LOGINS_ONLY_FROM_ALLOW_LIST = noClasses()
            .that(DescribedPredicate.not(named(USER_LOGINS_ALLOW_LIST)))
            .should()
            .dependOnClassesThat()
            .haveFullyQualifiedName(USER_LOGINS)
            .because("role logins are shown only on the audit log page, to holders of a global AUDIT_READ");

    @Test
    void userLoginsAreUsedOnlyByTheAuditReadService() {
        USER_LOGINS_ONLY_FROM_ALLOW_LIST.check(PRODUCTION);
        assertFails(USER_LOGINS_ONLY_FROM_ALLOW_LIST, ArchitectureViolationFixtures.LoginReader.class);
        assertFails(USER_LOGINS_ONLY_FROM_ALLOW_LIST, ArchitectureViolationFixtures.LoginHolder.class);
        assertThat(PRODUCTION
                        .get("gy.gov.moh.nphrl.labplatform.audit.internal.AuditEventService")
                        .getDirectDependenciesFromSelf())
                .as("the allow-listed service really is the caller")
                .anyMatch(dependency -> dependency.getTargetClass().getName().equals(USER_LOGINS));
    }

    private static final String IDENTIFIED_VIEW_GATE = "gy.gov.moh.nphrl.labplatform.identity.IdentifiedViewGate";
    private static final String ACCESS_CONTEXT = "gy.gov.moh.nphrl.labplatform.identity.AccessContext";

    /**
     * The identified view (main-application plan M3.8, D139): the classes allowed to ask whether the caller may see
     * identified patient details, through {@code IdentifiedViewGate} or {@code AccessContext.canSeeIdentified}. Empty:
     * no names exist yet, and no screen shows any. A stage that shows names adds its class here as a reviewed change.
     */
    static final Set<String> IDENTIFIED_VIEW_ALLOW_LIST = Set.of();

    static final ArchRule IDENTIFIED_VIEW_ONLY_FROM_ALLOW_LIST = noClasses()
            .that(DescribedPredicate.not(
                    named(union(IDENTIFIED_VIEW_ALLOW_LIST, Set.of(IDENTIFIED_VIEW_GATE, ACCESS_CONTEXT)))))
            .should()
            .dependOnClassesThat()
            .haveFullyQualifiedName(IDENTIFIED_VIEW_GATE)
            .orShould()
            .callMethodWhere(callTo(ACCESS_CONTEXT, Set.of("canSeeIdentified")))
            .because("the identified view is a gate, off; only reviewed classes may ask it (D139)");

    @Test
    void theIdentifiedViewIsAskedOnlyByAllowListedClasses() {
        assertThat(IDENTIFIED_VIEW_ALLOW_LIST).as("no class may ask yet").isEmpty();
        IDENTIFIED_VIEW_ONLY_FROM_ALLOW_LIST.check(PRODUCTION);
        assertFails(IDENTIFIED_VIEW_ONLY_FROM_ALLOW_LIST, ArchitectureViolationFixtures.IdentifiedViewReader.class);
        assertFails(IDENTIFIED_VIEW_ONLY_FROM_ALLOW_LIST, ArchitectureViolationFixtures.IdentifiedViewChecker.class);
        assertThat(PRODUCTION.contain(IDENTIFIED_VIEW_GATE))
                .as("the gate exists")
                .isTrue();
        assertThat(PRODUCTION.get(IDENTIFIED_VIEW_GATE).getMethodCallsFromSelf())
                .as("the gate really asks the access context")
                .anyMatch(call -> call.getTargetOwner().getName().equals(ACCESS_CONTEXT)
                        && call.getName().equals("canSeeIdentified"));
    }

    /**
     * The identified view cannot be asked around its gate (unit M3-U3, review 1, finding 3): outside the identity module
     * no production class reads the constant {@code Permission.IDENTIFIED_VIEW}, so nobody writes
     * {@code hasPermission(dept, IDENTIFIED_VIEW)} or {@code permissionsIn(dept).contains(IDENTIFIED_VIEW)} (a system
     * scope holds it in every department; a user's authorities are the union of the user's departments). An enum
     * {@code switch} naming it compiles to a synthetic class of the caller's package that reads it, so it is caught too.
     * {@link #PERMISSION_BY_NAME_ONLY_IN_IDENTITY} closes the way by name, {@code Permission.valueOf}.
     *
     * <p><b>Out of reach, left to review</b> (code confirm round 2, suggestion 4): a loop over
     * {@code Permission.values()} or {@code EnumSet.allOf(Permission.class)} that picks the view by name or position,
     * {@code Enum.valueOf(Permission.class, ...)} and reflection; and every class inside the identity module itself,
     * which may read the constant: a later controller or service placed in that module could read it around the gate,
     * and only review keeps such a class out.
     */
    static final ArchRule IDENTIFIED_VIEW_CONSTANT_ONLY_IN_IDENTITY = noClasses()
            .that()
            .resideOutsideOfPackage("gy.gov.moh.nphrl.labplatform.identity..")
            .should()
            .accessField(Permission.class, Permission.IDENTIFIED_VIEW.name())
            .because("the identified view is asked only through IdentifiedViewGate (D139, main-application plan M3.8)");

    /**
     * No {@code @PreAuthorize} or {@code @PostAuthorize} expression and no {@code @Secured} or {@code @RolesAllowed}
     * value in production code names {@code IDENTIFIED_VIEW} (unit M3-U3, review 1, finding 3; the last two added by the
     * code confirm round 2, suggestion 4): {@code hasAuthority('IDENTIFIED_VIEW')} would pass in every department for a
     * user who holds the view in one, since a user's authorities are the union over the user's departments. Out of
     * reach, left to review: an expression that builds the name from pieces, a custom security annotation, and the
     * identity module's own classes (see {@link #IDENTIFIED_VIEW_CONSTANT_ONLY_IN_IDENTITY}).
     */
    static final ArchRule NO_AUTHORIZATION_EXPRESSION_NAMES_THE_IDENTIFIED_VIEW = classes()
            .should(notNameInAnAuthorizationExpression(Permission.IDENTIFIED_VIEW.name()))
            .because("an authority check is user-wide; the identified view is per department, through the gate");

    /**
     * Outside the identity module no production class calls or references {@code Permission.valueOf(String)} (code
     * confirm round 2, suggestion 4): it reaches {@code IDENTIFIED_VIEW} by name without reading the field, around
     * {@link #IDENTIFIED_VIEW_CONSTANT_ONLY_IN_IDENTITY}. Calls and method references ({@code Permission::valueOf}) are
     * both read. Out of reach, left to review: {@code Enum.valueOf(Permission.class, ...)}, a loop over
     * {@code Permission.values()}, reflection, and the identity module's own classes.
     */
    static final ArchRule PERMISSION_BY_NAME_ONLY_IN_IDENTITY = classes()
            .that()
            .resideOutsideOfPackage("gy.gov.moh.nphrl.labplatform.identity..")
            .should(notReachPermissionByName())
            .because("a permission named by text could be the identified view, asked around its gate (D139)");

    @Test
    void theIdentifiedViewConstantIsReadOnlyInTheIdentityModule() {
        IDENTIFIED_VIEW_CONSTANT_ONLY_IN_IDENTITY.check(PRODUCTION);
        assertFailsOnce(
                IDENTIFIED_VIEW_CONSTANT_ONLY_IN_IDENTITY,
                ArchitectureViolationFixtures.IdentifiedViewPermissionReader.class);
        assertPasses(
                IDENTIFIED_VIEW_CONSTANT_ONLY_IN_IDENTITY,
                ArchitectureViolationFixtures.IdentifiedViewAuthorityCheck.class);
        assertThat(PRODUCTION.get(ACCESS_CONTEXT).getFieldAccessesFromSelf())
                .as("positive control: the identity module itself reads it (canSeeIdentified)")
                .anyMatch(access -> access.getTarget().getName().equals(Permission.IDENTIFIED_VIEW.name()));
    }

    @Test
    void noAuthorizationExpressionNamesTheIdentifiedView() {
        NO_AUTHORIZATION_EXPRESSION_NAMES_THE_IDENTIFIED_VIEW.check(PRODUCTION);
        assertFailsOnce(
                NO_AUTHORIZATION_EXPRESSION_NAMES_THE_IDENTIFIED_VIEW,
                ArchitectureViolationFixtures.IdentifiedViewAuthorityCheck.class);
        assertFailsOnce(
                NO_AUTHORIZATION_EXPRESSION_NAMES_THE_IDENTIFIED_VIEW,
                ArchitectureViolationFixtures.IdentifiedViewSecuredCheck.class);
        assertFailsOnce(
                NO_AUTHORIZATION_EXPRESSION_NAMES_THE_IDENTIFIED_VIEW,
                ArchitectureViolationFixtures.IdentifiedViewRolesAllowedCheck.class);
        assertPasses(
                NO_AUTHORIZATION_EXPRESSION_NAMES_THE_IDENTIFIED_VIEW,
                ArchitectureViolationFixtures.IdentifiedViewPermissionReader.class);
        assertPasses(
                NO_AUTHORIZATION_EXPRESSION_NAMES_THE_IDENTIFIED_VIEW,
                ArchitectureViolationFixtures.PermissionByName.class);
        for (Class<?> annotated : List.of(
                ArchitectureViolationFixtures.IdentifiedViewSecuredCheck.class,
                ArchitectureViolationFixtures.IdentifiedViewRolesAllowedCheck.class)) {
            assertPasses(IDENTIFIED_VIEW_CONSTANT_ONLY_IN_IDENTITY, annotated);
            assertPasses(PERMISSION_BY_NAME_ONLY_IN_IDENTITY, annotated);
        }
        assertThat(PRODUCTION.stream()
                        .flatMap(javaClass -> javaClass.getMethods().stream())
                        .anyMatch(method -> method.isAnnotatedWith(PreAuthorize.class)))
                .as("positive control: production code has @PreAuthorize expressions for the rule to read")
                .isTrue();
    }

    @Test
    void permissionByNameIsUsedOnlyInTheIdentityModule() {
        PERMISSION_BY_NAME_ONLY_IN_IDENTITY.check(PRODUCTION);
        assertFailsOnce(PERMISSION_BY_NAME_ONLY_IN_IDENTITY, ArchitectureViolationFixtures.PermissionByName.class);
        assertFailsOnce(
                PERMISSION_BY_NAME_ONLY_IN_IDENTITY, ArchitectureViolationFixtures.PermissionByNameReference.class);
        assertPasses(
                PERMISSION_BY_NAME_ONLY_IN_IDENTITY,
                ArchitectureViolationFixtures.IdentifiedViewPermissionReader.class);
        assertPasses(IDENTIFIED_VIEW_CONSTANT_ONLY_IN_IDENTITY, ArchitectureViolationFixtures.PermissionByName.class);
        assertPasses(
                IDENTIFIED_VIEW_CONSTANT_ONLY_IN_IDENTITY,
                ArchitectureViolationFixtures.PermissionByNameReference.class);
    }

    /**
     * Violated by every call or method reference from a class to {@code Permission.valueOf}: one violation each.
     */
    private static ArchCondition<JavaClass> notReachPermissionByName() {
        return new ArchCondition<>("not call or reference Permission.valueOf") {
            @Override
            public void check(JavaClass javaClass, ConditionEvents events) {
                Stream.<JavaAccess<?>>concat(
                                javaClass.getMethodCallsFromSelf().stream(),
                                javaClass.getMethodReferencesFromSelf().stream())
                        .filter(access -> access.getTargetOwner().isEquivalentTo(Permission.class)
                                && access.getName().equals("valueOf"))
                        .forEach(access -> events.add(SimpleConditionEvent.violated(access, access.getDescription())));
            }
        };
    }

    /**
     * Violated by a class, or a method of it, annotated with an authorization expression ({@code @PreAuthorize},
     * {@code @PostAuthorize}) whose text contains {@code text}, or with {@code @Secured} or {@code @RolesAllowed} one of
     * whose values contains it: one violation per annotated element.
     */
    private static ArchCondition<JavaClass> notNameInAnAuthorizationExpression(String text) {
        return new ArchCondition<>(
                "not name " + text + " in a @PreAuthorize, @PostAuthorize, @Secured or @RolesAllowed annotation") {
            @Override
            public void check(JavaClass javaClass, ConditionEvents events) {
                List<String> elements = new ArrayList<>();
                if (annotationNames(javaClass, text)) {
                    elements.add(javaClass.getName());
                }
                for (JavaMethod method : javaClass.getMethods()) {
                    if (annotationNames(method, text)) {
                        elements.add(method.getFullName());
                    }
                }
                for (String element : elements) {
                    events.add(SimpleConditionEvent.violated(
                            javaClass, element + " names " + text + " in an authorization expression"));
                }
            }
        };
    }

    /** Whether one of the four authorization annotations on {@code element} names {@code text}. */
    private static boolean annotationNames(HasAnnotations<?> element, String text) {
        return expressionNames(
                        element.tryGetAnnotationOfType(PreAuthorize.class).map(PreAuthorize::value), text)
                || expressionNames(
                        element.tryGetAnnotationOfType(PostAuthorize.class).map(PostAuthorize::value), text)
                || expressionNames(
                        element.tryGetAnnotationOfType(Secured.class).map(secured -> String.join(",", secured.value())),
                        text)
                || expressionNames(
                        element.tryGetAnnotationOfType(RolesAllowed.class)
                                .map(roles -> String.join(",", roles.value())),
                        text);
    }

    private static boolean expressionNames(java.util.Optional<String> expression, String text) {
        return expression.filter(value -> value.contains(text)).isPresent();
    }

    /** Exactly one finding, naming the fixture (a rule that fails for a reason of its own would show more). */
    private static void assertFailsOnce(ArchRule rule, Class<?> fixture) {
        List<String> details = rule.evaluate(new ClassFileImporter().importClasses(fixture))
                .getFailureReport()
                .getDetails();
        assertThat(details)
                .as("%s must be caught exactly once by: %s", fixture.getSimpleName(), rule.getDescription())
                .hasSize(1)
                .allMatch(line -> line.contains(fixture.getName()));
    }

    @Test
    void systemScopesAreOpenedOnlyByAllowListedEntryPoints() {
        SYSTEM_SCOPE_ONLY_FROM_ALLOW_LIST.check(PRODUCTION);
        assertFails(SYSTEM_SCOPE_ONLY_FROM_ALLOW_LIST, ArchitectureViolationFixtures.RogueSystemScope.class);
    }

    @Test
    void rawScopeHandlesAreUsedOnlyInsideTheHolder() {
        NO_RAW_SCOPE_HANDLES.check(PRODUCTION);
        assertFails(NO_RAW_SCOPE_HANDLES, ArchitectureViolationFixtures.RawScopeHandles.class);
    }

    @Test
    void theDepartmentFilterIsSwitchedOnlyByTheBinder() {
        FILTER_SWITCHED_ONLY_BY_THE_BINDER.check(PRODUCTION);
        assertFails(FILTER_SWITCHED_ONLY_BY_THE_BINDER, ArchitectureViolationFixtures.FilterToggler.class);
    }

    @Test
    void nativeSqlIsUsedOnlyByAllowListedClasses() {
        NATIVE_SQL_ONLY_FROM_ALLOW_LIST.check(PRODUCTION);
        assertFails(NATIVE_SQL_ONLY_FROM_ALLOW_LIST, ArchitectureViolationFixtures.JdbcUser.class);
        assertFails(NATIVE_SQL_ONLY_FROM_ALLOW_LIST, ArchitectureViolationFixtures.NativeQueryUser.class);
    }

    @Test
    void noNativeQueryAnnotations() {
        NO_NATIVE_QUERY_ANNOTATIONS.check(PRODUCTION);
        NO_NAMED_NATIVE_QUERIES.check(PRODUCTION);
        assertThat(NO_NATIVE_QUERY_ANNOTATIONS
                        .evaluate(new ClassFileImporter()
                                .importClasses(ArchitectureViolationFixtures.NativeQueryDeclarations.class))
                        .getFailureReport()
                        .getDetails())
                .hasSize(2)
                .anyMatch(line -> line.contains("nativeQuery()"))
                .anyMatch(line -> line.contains("nativeQueryAnnotation()"))
                .noneMatch(line -> line.contains("jpqlQuery()"));
    }

    @Test
    void noBulkDml() {
        NO_BULK_DML.check(PRODUCTION);
        NO_MODIFYING_QUERIES.check(PRODUCTION);
        assertFails(NO_BULK_DML, ArchitectureViolationFixtures.BulkDml.class);
        assertFails(NO_MODIFYING_QUERIES, ArchitectureViolationFixtures.ModifyingDeclarations.class);
    }

    @Test
    void patientsCannotBeListedOrProbedThroughTheRepository() {
        Class<?> patients = gy.gov.moh.nphrl.labplatform.accessioning.internal.PatientRepository.class;

        assertThat(org.springframework.data.repository.CrudRepository.class.isAssignableFrom(patients))
                .isFalse();
        assertThat(org.springframework.data.repository.ListCrudRepository.class.isAssignableFrom(patients))
                .isFalse();
        assertThat(java.util.Arrays.stream(patients.getMethods()).map(java.lang.reflect.Method::getName))
                .containsExactlyInAnyOrder("save", "saveAndFlush", "flush", "findByPatientCode");
    }

    @Test
    void bulkDmlGapsAreClosed() {
        assertFails(NO_BULK_DML, ArchitectureViolationFixtures.SpecificationBulkDml.class);
        assertFails(NO_BULK_DML, ArchitectureViolationFixtures.MutationQueryUser.class);
        assertFails(NO_BULK_DML, ArchitectureViolationFixtures.NamedMutationUser.class);
        assertPasses(NO_BULK_DML, ArchitectureViolationFixtures.EntityDeleteWithSpecificationRepository.class);
    }

    @Test
    void noStatelessSessions() {
        NO_STATELESS_SESSIONS.check(PRODUCTION);
        assertFails(NO_STATELESS_SESSIONS, ArchitectureViolationFixtures.StatelessSessionOpener.class);
        assertFails(NO_STATELESS_SESSIONS, ArchitectureViolationFixtures.StatelessSessionHolder.class);
    }

    @Test
    void departmentTasksAreOpenedOnlyByAllowListedListeners() {
        DEPARTMENT_TASKS_ONLY_FROM_ALLOW_LIST.check(PRODUCTION);
        assertFails(DEPARTMENT_TASKS_ONLY_FROM_ALLOW_LIST, ArchitectureViolationFixtures.RogueDepartmentTask.class);
    }

    @Test
    void jobHandlersInMainSourcesAreAllowListed() {
        JOB_HANDLERS_ONLY_FROM_ALLOW_LIST.check(PRODUCTION);
        assertFails(JOB_HANDLERS_ONLY_FROM_ALLOW_LIST, RogueJobHandler.class);
        assertPasses(jobHandlersOnlyFrom(Set.of(RogueJobHandler.class.getName())), RogueJobHandler.class);
        assertThat(PRODUCTION.contain(JOB_RUNNER)).as("the job runner exists").isTrue();
        for (String handler : JOB_HANDLER_ALLOW_LIST) {
            assertThat(PRODUCTION.contain(handler))
                    .as("the allow-listed %s exists", handler)
                    .isTrue();
            assertThat(PRODUCTION.get(handler).isAssignableTo(JobHandler.class))
                    .as("%s is a job handler", handler)
                    .isTrue();
        }
        assertThat(JOB_HANDLER_PERMISSIONS)
                .as("one permission set per allow-listed handler")
                .hasSameSizeAs(JOB_HANDLER_ALLOW_LIST);
    }

    /**
     * Plan M2.10 (Amendment 11, Change 5): {@code JobQueue.enqueue} is called in main sources only by the allow-listed
     * producers, and each of them really calls it. Planted violations: a class off the list that enqueues by a call,
     * and one that hands on the method reference {@code queue::enqueue}.
     */
    @Test
    void jobsAreEnqueuedOnlyByAllowListedProducers() {
        JOB_ENQUEUES_ONLY_FROM_ALLOW_LIST.check(PRODUCTION);
        assertFails(JOB_ENQUEUES_ONLY_FROM_ALLOW_LIST, RogueProducer.class);
        assertPasses(jobEnqueuesOnlyFrom(Set.of(RogueProducer.class.getName())), RogueProducer.class);
        assertFails(JOB_ENQUEUES_ONLY_FROM_ALLOW_LIST, RogueMethodReferenceProducer.class);
        assertPasses(
                jobEnqueuesOnlyFrom(Set.of(RogueMethodReferenceProducer.class.getName())),
                RogueMethodReferenceProducer.class);
        for (String producer : JOB_PRODUCER_ALLOW_LIST) {
            assertThat(PRODUCTION.contain(producer))
                    .as("the allow-listed %s exists", producer)
                    .isTrue();
            assertThat(PRODUCTION.get(producer).getMethodCallsFromSelf())
                    .as("%s calls JobQueue.enqueue", producer)
                    .anyMatch(call -> call.getName().equals("enqueue")
                            && call.getTargetOwner().isAssignableTo(JOB_QUEUE));
        }
    }

    /** Planted violation: a class off the producer allow-list that enqueues a job. Never called. */
    static final class RogueProducer {

        record Payload(UUID id) {}

        void enqueue(gy.gov.moh.nphrl.labplatform.jobs.JobQueue queue, UUID department) {
            queue.enqueue(department, "rogue-kind", new Payload(department), null);
        }
    }

    /**
     * Planted violation: a class off the producer allow-list that never calls {@code JobQueue.enqueue} itself but hands
     * the method reference {@code queue::enqueue} to other code, which then enqueues. Never called.
     */
    static final class RogueMethodReferenceProducer {

        /** The shape of {@code JobQueue.enqueue}, so that the reference can be handed on. */
        interface Enqueuer {
            java.util.Optional<UUID> enqueue(UUID departmentId, String kind, Record payload, String dedupeKey);
        }

        Enqueuer enqueuer(gy.gov.moh.nphrl.labplatform.jobs.JobQueue queue) {
            return queue::enqueue;
        }
    }

    /**
     * Amendment 11, Change 4: every allow-listed handler's payload record holds ids, enums, numbers, booleans or times
     * only, and each {@code String} component is named with its reason in {@link #JOB_PAYLOAD_TEXTS}. Planted
     * violations: a payload that gains a free-text {@code String}, one holding a list, a map, an {@code Object} or a
     * JSON tree, and a named text that is not a component.
     */
    @Test
    void jobPayloadsHoldIdsCodesNumbersTimesAndNamedTextsOnly() throws ClassNotFoundException {
        for (String handler : JOB_HANDLER_ALLOW_LIST) {
            Class<?> payload = payloadTypeOf(Class.forName(handler));
            assertThat(payloadTypeProblems(payload, JOB_PAYLOAD_TEXTS.getOrDefault(payload.getName(), Map.of())))
                    .as("the payload of %s", handler)
                    .isEmpty();
        }
        List<String> allowListedPayloads = JOB_HANDLER_ALLOW_LIST.stream()
                .map(DataAccessArchitectureTest::payloadTypeOfName)
                .toList();
        assertThat(allowListedPayloads)
                .as("texts are named only for payloads of allow-listed handlers")
                .containsAll(JOB_PAYLOAD_TEXTS.keySet());

        Map<String, String> alertTexts = JOB_PAYLOAD_TEXTS.get(ALERT_EMAIL_PAYLOAD);
        assertThat(payloadTypeProblems(PayloadWithFreeText.class, alertTexts))
                .containsExactly("comment: a String not named with its reason");
        assertThat(payloadTypeProblems(PayloadWithContainers.class, Map.of()))
                .hasSize(4)
                .anyMatch(problem -> problem.startsWith("codes: java.util.List"))
                .anyMatch(problem -> problem.startsWith("fields: java.util.Map"))
                .anyMatch(problem -> problem.startsWith("anything: java.lang.Object"))
                .anyMatch(problem -> problem.startsWith("tree: tools.jackson.databind.JsonNode"));
        assertThat(payloadTypeProblems(PayloadWithIdsOnly.class, Map.of("subject", "stale")))
                .containsExactly("subject: named, but not a String component");
        assertThat(payloadTypeProblems(PayloadWithIdsOnly.class, Map.of())).isEmpty();
        assertThat(payloadTypeOf(RogueJobHandler.class)).isEqualTo(RogueJobHandler.Payload.class);
    }

    private static String payloadTypeOfName(String handler) {
        try {
            return payloadTypeOf(Class.forName(handler)).getName();
        } catch (ClassNotFoundException missing) {
            throw new IllegalStateException("An allow-listed job handler is missing.", missing);
        }
    }

    /** Planted violation: the alert email payload with a free-text component added. Never enqueued. */
    record PayloadWithFreeText(
            UUID notificationId,
            UUID recipientUserId,
            String recipientRole,
            String subject,
            String body,
            String comment) {}

    /** Planted violation: containers and untyped values, which could carry anything. Never enqueued. */
    record PayloadWithContainers(
            UUID id, List<String> codes, Map<String, String> fields, Object anything, JsonNode tree) {}

    /** Passes: ids, an enum, numbers, a boolean and times only. Never enqueued. */
    record PayloadWithIdsOnly(
            UUID id, Permission permission, int count, long total, boolean flag, Instant at, Duration delay) {}

    @Test
    void theAuditLogIsReadOnlyByTheAllowListedReadService() {
        AUDIT_READS_ONLY_FROM_ALLOW_LIST.check(PRODUCTION);
        assertFails(AUDIT_READS_ONLY_FROM_ALLOW_LIST, ArchitectureViolationFixtures.AuditReader.class);
        assertPasses(AUDIT_READS_ONLY_FROM_ALLOW_LIST, ArchitectureViolationFixtures.AuditWriter.class);
    }

    /**
     * The tables of the imports module, as whole names in any case (plan 5c (l), K5; second reader's finding 15): the
     * characters before and after are not letters, digits or underscores, so {@code import_row_archive} is not
     * {@code import_row}.
     */
    static final Pattern IMPORT_TABLE_NAME = Pattern.compile("(?i)(?<![a-z0-9_])import_(?:batch|row)(?![a-z0-9_])");

    /**
     * The three classes of the imports module that may name its tables, none other of that package (main-application plan
     * 5c, step S5.10u; Erratum 7, E185, rule 1 (d)): {@code LoadByIdRuleTest} holds every method of these three to the
     * lookup of a load, so a statement on a load or its rows in any other class would be seen by nothing.
     */
    private static final Set<String> IMPORT_TABLE_CLASSES =
            Set.of(IMPORT_BATCH_JDBC, IMPORT_ROW_JDBC, SYNTHETIC_LOADS_JDBC);

    /**
     * The one class outside the imports module that may name them: the seed's table registry, whose
     * {@code IMPORT_BATCH} entry is the literal {@code "import_batch"} (its refusal check and schema comparison).
     * {@code SeedJdbc} builds its statements from the entry at run time, without the literal (plan 5c (l), K5).
     */
    static final String SEED_TABLE_REGISTRY = "gy.gov.moh.nphrl.labplatform.seed.internal.SeedJdbc$SeedTable";

    /**
     * Plan 5c (l), K5 (S5.3; narrowed in S5.10u): only {@link #IMPORT_TABLE_CLASSES} and the seed's table registry hold a
     * string literal naming {@code import_batch} or {@code import_row} ({@link ClassFileStrings}): no other module, and
     * no other class of the imports module (the test after this one), reads or writes a load or
     * its staged rows, and no figure reads a staged row. Positive checks: the registry and the imports module's SQL
     * classes really name the tables, so the scan is not vacuous, and the real seed passes. Planted violations: a class
     * in {@code results} naming {@code import_batch}, and one naming {@code import_row}; a class naming only
     * {@code import_row_archive} is not taken for either.
     */
    @Test
    void theImportTablesAreNamedOnlyByTheImportsModuleAndTheSeedTableRegistry() throws IOException {
        Set<String> naming = classesNamingImportTables(PRODUCTION);

        assertThat(importTableViolations(naming))
                .as("classes naming import_batch or import_row")
                .isEmpty();
        assertThat(naming)
                .as("the scan sees the registry and the imports module's SQL")
                .contains(SEED_TABLE_REGISTRY, IMPORT_BATCH_JDBC, IMPORT_ROW_JDBC, SYNTHETIC_LOADS_JDBC);
        assertThat(PRODUCTION.get(SEED_TABLE_REGISTRY).getPackageName())
                .isEqualTo("gy.gov.moh.nphrl.labplatform.seed.internal");

        assertThat(importTableViolations(namingAmong(
                        ArchitectureViolationFixtures.ImportBatchReader.class,
                        ArchitectureViolationFixtures.ImportRowReader.class,
                        ArchitectureViolationFixtures.ImportRowArchiveReader.class)))
                .containsExactlyInAnyOrder(
                        ArchitectureViolationFixtures.ImportBatchReader.class.getName(),
                        ArchitectureViolationFixtures.ImportRowReader.class.getName());
    }

    /**
     * S5.10u (Erratum 7, E185, rule 1 (d)): a class of the imports module of the kind of {@code ImportTransactionSql}, with
     * a statement on {@code import_row}, is reported although it stands in {@code imports.internal}. It is named by its
     * text, since that package's classes are closed to this one.
     */
    @Test
    void anotherClassOfTheImportsModuleMayNotNameTheImportTables() throws ClassNotFoundException {
        Class<?> planted = Class.forName(
                "gy.gov.moh.nphrl.labplatform.imports.internal.LoadByIdRuleFixtures$HoldsAStatementOnTheRows");

        assertThat(importTableViolations(namingAmong(planted))).containsExactly(planted.getName());
    }

    /** The whole-name rule on its own: what is a name of an imports table, and what is not. */
    @Test
    void theImportTableNameIsMatchedAsAWholeName() {
        for (String naming : List.of(
                "SELECT id FROM import_batch WHERE true",
                "DELETE FROM public.import_row r",
                "import_batch",
                "INSERT INTO IMPORT_ROW (batch_id) VALUES (?)",
                "JOIN \"import_batch\" b ON true",
                "import_row,import_batch")) {
            assertThat(IMPORT_TABLE_NAME.matcher(naming).find()).as(naming).isTrue();
        }
        for (String notNaming : List.of(
                "SELECT id FROM import_row_archive",
                "my_import_batch",
                "import_batches",
                "import_row2",
                "IMPORT_BATCH_STAGED",
                "importBatch",
                "import-batch")) {
            assertThat(IMPORT_TABLE_NAME.matcher(notNaming).find())
                    .as(notNaming)
                    .isFalse();
        }
    }

    /** The classes among {@code naming} that may not name the tables. */
    private static Set<String> importTableViolations(Set<String> naming) {
        Set<String> violations = new java.util.TreeSet<>();
        for (String name : naming) {
            if (!IMPORT_TABLE_CLASSES.contains(name) && !name.equals(SEED_TABLE_REGISTRY)) {
                violations.add(name);
            }
        }
        return violations;
    }

    /** The classes among {@code classes} holding a string literal that names an imports table. */
    private static Set<String> classesNamingImportTables(JavaClasses classes) throws IOException {
        Set<String> naming = new java.util.TreeSet<>();
        for (JavaClass javaClass : classes) {
            URI uri = javaClass.getSource().orElseThrow().getUri();
            try (InputStream in = uri.toURL().openStream()) {
                if (namesAnImportTable(ClassFileStrings.literals(in.readAllBytes()))) {
                    naming.add(javaClass.getName());
                }
            }
        }
        return naming;
    }

    private static Set<String> namingAmong(Class<?>... fixtures) {
        Set<String> naming = new java.util.TreeSet<>();
        for (Class<?> fixture : fixtures) {
            if (namesAnImportTable(ClassFileStrings.literals(fixture))) {
                naming.add(fixture.getName());
            }
        }
        return naming;
    }

    private static boolean namesAnImportTable(List<String> literals) {
        return literals.stream()
                .anyMatch(literal -> IMPORT_TABLE_NAME.matcher(literal).find());
    }

    /** Planted violation: a job handler that is not on the allow-list. Never called. */
    static final class RogueJobHandler implements JobHandler<RogueJobHandler.Payload> {

        record Payload(String code) {}

        @Override
        public String kind() {
            return "rogue-kind";
        }

        @Override
        public Set<Permission> taskPermissions() {
            return Set.of(Permission.RESULT_READ);
        }

        @Override
        public Class<Payload> payloadType() {
            return Payload.class;
        }

        @Override
        public JobOutcome handle(Payload payload) {
            throw new UnsupportedOperationException("architecture fixture, never called");
        }
    }

    private static void assertPasses(ArchRule rule, Class<?> fixture) {
        assertThat(rule.evaluate(new ClassFileImporter().importClasses(fixture)).hasViolation())
                .as("%s must not be caught by: %s", fixture.getSimpleName(), rule.getDescription())
                .isFalse();
    }

    /** {@code JpaSpecificationExecutor.delete/update} with a specification (not the entity delete). */
    private static DescribedPredicate<JavaMethodCall> specificationBulkDml() {
        return DescribedPredicate.describe(
                "a specification delete/update of JpaSpecificationExecutor",
                call -> (call.getName().equals("delete") || call.getName().equals("update"))
                        && call.getTargetOwner()
                                .isAssignableTo("org.springframework.data.jpa.repository.JpaSpecificationExecutor")
                        && call.getTarget().getRawParameterTypes().stream()
                                .anyMatch(type -> type.getName().endsWith("Specification")));
    }

    private static void assertFails(ArchRule rule, Class<?> fixture) {
        assertThat(rule.evaluate(new ClassFileImporter().importClasses(fixture))
                        .getFailureReport()
                        .getDetails())
                .as("%s must be caught by: %s", fixture.getSimpleName(), rule.getDescription())
                .anyMatch(line -> line.contains(fixture.getName()));
    }

    private static DescribedPredicate<JavaClass> named(Set<String> names) {
        return DescribedPredicate.describe("named one of " + names, javaClass -> names.contains(javaClass.getName()));
    }

    /** Any access (a call or a method reference) to {@code owner.methodName}, an implementation of it included. */
    private static DescribedPredicate<JavaAccess<?>> accessTo(String owner, String methodName) {
        return DescribedPredicate.describe(
                "an access (a call or a method reference) to " + owner + "." + methodName,
                access -> access instanceof JavaCodeUnitAccess<?>
                        && access.getName().equals(methodName)
                        && access.getTargetOwner().isAssignableTo(owner));
    }

    private static DescribedPredicate<JavaMethodCall> callTo(String owner, Set<String> methodNames) {
        return DescribedPredicate.describe(
                "a call of " + owner + "." + methodNames,
                call -> methodNames.contains(call.getName())
                        && call.getTargetOwner().isAssignableTo(owner));
    }

    private static DescribedPredicate<JavaMethodCall> callStartingWith(String owner, String prefix) {
        return DescribedPredicate.describe(
                "a call of " + owner + "." + prefix + "*",
                call -> call.getName().startsWith(prefix)
                        && call.getTargetOwner().isAssignableTo(owner));
    }

    private static DescribedPredicate<JavaAnnotation<?>> nativeQueryAnnotation() {
        return DescribedPredicate.describe(
                "@Query(nativeQuery = true)",
                annotation -> annotation.getRawType().isEquivalentTo(Query.class)
                        && Boolean.TRUE.equals(annotation.get("nativeQuery").orElse(false)));
    }

    private static Set<String> union(Set<String> first, Set<String> second) {
        Set<String> all = new java.util.HashSet<>(first);
        all.addAll(second);
        return all;
    }
}
