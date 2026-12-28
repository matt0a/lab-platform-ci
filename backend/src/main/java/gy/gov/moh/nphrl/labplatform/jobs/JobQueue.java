package gy.gov.moh.nphrl.labplatform.jobs;

import java.util.Optional;
import java.util.UUID;

/**
 * Enqueues background work (plan M2.4): the port producers use. The default adapter stores jobs in PostgreSQL.
 *
 * <p><b>In the caller's transaction.</b> {@link #enqueue} joins the current transaction and fails without one, so the
 * job is committed or rolled back together with the business change that causes it. A producer enqueues inside the
 * transaction of its business change, never from an after-commit callback (where a finished transaction would still
 * satisfy the join and the job would be lost; plan Amendment 11, Change 5).
 *
 * <p><b>Reviewed producers only.</b> Calls to {@link #enqueue} in main sources are allowed only from the producer
 * allow-list of {@code DataAccessArchitectureTest} (plan M2.10), because a job runs with its handler's permission set,
 * which can be wider than the enqueuing user's.
 *
 * <p><b>Scoped.</b> Refused unless the current access scope is a department task scope of exactly
 * {@code departmentId}, or a user scope that can see {@code departmentId}; without a scope it fails closed.
 */
public interface JobQueue {

    /**
     * Adds a job, due at once.
     *
     * <p>A refused or malformed enqueue (any exception below except the first) marks the caller's transaction
     * rollback-only, as it runs inside that transaction: a producer that catches the exception and carries on gets
     * {@link org.springframework.transaction.UnexpectedRollbackException} when the transaction commits, and its business
     * change is not saved either.
     *
     * @param departmentId the department the job concerns
     * @param kind a kebab-case code (at most 60 characters, e.g. {@code alert-email}; plan M2.5a) naming its
     *     {@link JobHandler}
     * @param payload the handler's input, serialised as a JSON object. It holds record ids, codes, and texts the server
     *     builds from its own templates out of fields that identify no patient (D194); never a patient code, an
     *     accession number, a person's name, a login name or anything a user typed. The comments V36 wrote on the table
     *     {@code job} and on its column {@code payload} are older and stricter than this rule and are corrected by the
     *     next migration that touches {@code job}
     * @param dedupeKey null, or a key (1 to 200 characters, not blank, no control characters) that is unique within the
     *     department (V37): a repeated key in the same department adds nothing; the same key in another department is
     *     another job. The key deduplicates only against jobs still in the table: once the daily purge has removed the
     *     earlier job (a done job after 7 days, a given-up one after 30, by default; M2.7), the same key adds a new
     *     job. Built by the server from record ids (for example {@code alert-email/<notification id>}); never a
     *     patient code, an accession number or anything a user typed
     * @return the new job's id, or empty if a job with {@code dedupeKey} already exists in {@code departmentId}
     * @throws org.springframework.transaction.IllegalTransactionStateException without a transaction
     * @throws IllegalStateException without an access scope
     * @throws org.springframework.security.access.AccessDeniedException if the scope does not cover the department
     * @throws IllegalArgumentException if the kind or the dedupe key is malformed
     */
    Optional<UUID> enqueue(UUID departmentId, String kind, Record payload, String dedupeKey);
}
