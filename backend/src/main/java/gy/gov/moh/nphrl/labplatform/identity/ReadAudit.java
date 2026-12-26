package gy.gov.moh.nphrl.labplatform.identity;

import gy.gov.moh.nphrl.labplatform.shared.AuditedEntityType;
import gy.gov.moh.nphrl.labplatform.shared.AuditedPage;
import gy.gov.moh.nphrl.labplatform.shared.AuditedRecord;
import gy.gov.moh.nphrl.labplatform.shared.Problems;
import gy.gov.moh.nphrl.labplatform.shared.UuidV7;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.DefaultTransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.context.request.RequestContextHolder;

/**
 * Records patient-level reads in the audit log (main-application plan, section 5d, parts (a) to (c); step M4.5).
 *
 * <p><b>When.</b> A controller calls it after the read service has returned, so the read's transaction has committed
 * and given its connection back, and before the answer is written. Each call writes one audit row in a transaction of
 * its own ({@code REQUIRES_NEW}): it publishes {@link ReadAudited}, the audit module's listener inserts the row in that
 * transaction, and the transaction commits before the call returns. So a served answer always has a committed row,
 * and a row means "served or about to be served". A {@code HEAD} request runs the {@code GET} handler (Spring MVC
 * answers it so), so it writes the same row although no body is served: over-recording, like a server that stops
 * between the commit and the answer ({@code backend/ENVIRONMENT.md}, "Audit log").
 *
 * <p><b>Fails closed.</b> A call inside an active transaction is refused (it would otherwise be called from a service by
 * mistake), and so is a call without a request or outside a user scope: the actor is the signed-in user of the scope,
 * never a value a caller passes. If the row cannot be committed because the database fails (a
 * {@link DataAccessException} or a {@link TransactionException}), the call throws
 * {@link Problems#auditUnavailable()}'s 503 instead, and the answer is never written. Any {@link ErrorResponseException}
 * (for example a session guard's 401 or a request budget's 503) passes through unchanged.
 *
 * <p><b>Three entry points, called only by controllers</b> (M4.5, M4.5a): {@link #detail} and {@link #list} audit the
 * body about to be served and return it as an {@link Audited}, the only way to obtain one; {@link #denied} records a
 * refused lookup. Each refuses, first, an active transaction, a missing request and a missing user scope.
 */
@Component
public class ReadAudit {

    private static final Logger log = LoggerFactory.getLogger(ReadAudit.class);

    /** A transaction of the row's own, never the caller's. */
    private static final TransactionDefinition OWN_TRANSACTION =
            new DefaultTransactionDefinition(TransactionDefinition.PROPAGATION_REQUIRES_NEW);

    private final ApplicationEventPublisher publisher;
    private final PlatformTransactionManager transactions;
    private final DepartmentDirectory departments;

    ReadAudit(
            ApplicationEventPublisher publisher,
            PlatformTransactionManager transactions,
            DepartmentDirectory departments) {
        this.publisher = publisher;
        this.transactions = transactions;
        this.departments = departments;
    }

    /**
     * Audits one record about to be served ({@code SAMPLE_VIEWED}, {@code RESULT_VIEWED}, or a found
     * {@code SAMPLE_LOOKED_UP}) and returns it wrapped, the same instance. The row's entity and department are the
     * body's own ({@link AuditedRecord}); the caller passes neither.
     *
     * @throws IllegalArgumentException for a list kind, a body without an id, or a body of another kind than the
     *     kind of read expects; nothing is written
     * @throws IllegalStateException inside an active transaction, without a request, or outside a user scope
     * @throws ErrorResponseException {@link Problems#auditUnavailable()} if the body's department code is not a known
     *     department, or the row could not be committed; no wrapper exists then
     */
    public <T extends AuditedRecord> Audited<T> detail(ReadKind kind, T body) {
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(body, "body");
        if (kind.isList()) {
            throw new IllegalArgumentException(kind + " audits a page, not one record");
        }
        requireReadContext();
        UUID entityId = body.auditedEntityId();
        if (entityId == null) {
            throw new IllegalArgumentException("an audited record names its id");
        }
        if (body.auditedEntityType() != kind.entityType()) {
            throw new IllegalArgumentException(
                    kind + " audits a " + kind.entityType() + ", not a " + body.auditedEntityType());
        }
        UUID departmentId = departmentId(body.auditedDepartmentCode());
        if (kind == ReadKind.SAMPLE_LOOKED_UP) {
            record(kind, departmentId, entityId, null, true, null, null, null, null, null);
        } else {
            record(kind, departmentId, entityId, 1, null, null, null, null, null, null);
        }
        return new Audited<>(body);
    }

    /**
     * Audits one page about to be served ({@code RESULTS_LISTED}) and returns it wrapped, the same instance. The row
     * counts {@link AuditedPage#auditedItems()}; its entity is the page's parent, if the kind has one; its department is
     * the requested one, which every item's department must equal; the ids of the items are recorded nowhere.
     *
     * @param departmentCode the requested department's code, from the parsed query
     * @param filters the list's filters, from the parsed query the controller gave the service
     * @param page which page was served
     * @throws IllegalArgumentException for a detail kind, an item of another kind or another department, a parent where
     *     the kind expects none, or a missing parent or one of another kind where it expects one; nothing is written
     * @throws IllegalStateException inside an active transaction, without a request, or outside a user scope
     * @throws ErrorResponseException {@link Problems#auditUnavailable()} if the department code is not a known
     *     department, or the row could not be committed; no wrapper exists then
     */
    public <T extends AuditedPage<?>> Audited<T> list(
            ReadKind kind, String departmentCode, ReadFilters filters, ReadPage page, T body) {
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(filters, "filters");
        Objects.requireNonNull(page, "page");
        Objects.requireNonNull(body, "body");
        if (!kind.isList()) {
            throw new IllegalArgumentException(kind + " audits one record, not a page");
        }
        requireReadContext();
        requirePageShape(kind.itemType(), kind.parentType(), departmentCode, body);
        UUID departmentId = departmentId(departmentCode);
        record(
                kind,
                departmentId,
                body.auditedParentId(),
                body.auditedItems().size(),
                null,
                filters.testCode(),
                filters.resultStatus(),
                filters.firstDay(),
                filters.lastDay(),
                page);
        return new Audited<>(body);
    }

    /**
     * The checks of {@link #list} on a page, for a kind of read that expects items of {@code itemType} and a parent of
     * {@code parentType} (null: no parent). Package-private so that a test can check a kind that expects a parent,
     * which no kind of today does.
     */
    static void requirePageShape(
            AuditedEntityType itemType, AuditedEntityType parentType, String departmentCode, AuditedPage<?> body) {
        List<? extends AuditedRecord> items = Objects.requireNonNull(body.auditedItems(), "auditedItems");
        for (AuditedRecord item : items) {
            Objects.requireNonNull(item, "item");
            if (item.auditedEntityType() != itemType) {
                throw new IllegalArgumentException(
                        "a page of " + itemType + " holds an item of another kind: " + item.auditedEntityType());
            }
            if (!Objects.equals(item.auditedDepartmentCode(), departmentCode)) {
                throw new IllegalArgumentException("a page holds an item of another department than the requested one");
            }
        }
        if (parentType == null) {
            if (body.auditedParentId() != null || body.auditedParentType() != null) {
                throw new IllegalArgumentException("this kind of page has no parent");
            }
        } else {
            if (body.auditedParentId() == null) {
                throw new IllegalArgumentException("this kind of page names its parent");
            }
            if (body.auditedParentType() != parentType) {
                throw new IllegalArgumentException(
                        "the parent is a " + parentType + ", not a " + body.auditedParentType());
            }
        }
    }

    /**
     * The id of the department with this code, read through {@link DepartmentDirectory} (its own read-only
     * transaction). Fails closed: an unknown code, or a database failure while reading, is the 503 problem.
     */
    private UUID departmentId(String code) {
        List<DepartmentDirectory.Department> known;
        try {
            known = departments.findAll();
        } catch (DataAccessException | TransactionException failed) {
            log.warn("The departments could not be read to audit a read; answered 503 audit-unavailable");
            throw Problems.auditUnavailable();
        }
        return known.stream()
                .filter(department -> department.code().equals(code))
                .map(DepartmentDirectory.Department::id)
                .findFirst()
                .orElseThrow(() -> {
                    log.warn("An audited answer names a department that is not known; answered 503 audit-unavailable");
                    return Problems.auditUnavailable();
                });
    }

    /**
     * Records a refused lookup ({@code SAMPLE_LOOKED_UP} with {@code found: false}): an unknown accession number,
     * another department's sample (the same 404), or a 403. No entity and no department; the accession number sent is
     * never recorded. Returns nothing: those problems carry no identifier.
     *
     * @throws IllegalArgumentException for any kind other than {@code SAMPLE_LOOKED_UP}
     * @throws ErrorResponseException {@link Problems#auditUnavailable()} if the row could not be committed
     */
    public void denied(ReadKind kind) {
        Objects.requireNonNull(kind, "kind");
        if (kind != ReadKind.SAMPLE_LOOKED_UP) {
            throw new IllegalArgumentException("only a lookup records a refusal");
        }
        record(kind, null, null, null, false, null, null, null, null, null);
    }

    /**
     * The recording core: refuses to run inside an active transaction, without a request, or outside a user scope; then
     * writes and commits one row in a transaction of its own. The components follow {@link ReadAudited}'s per-kind
     * table, which refuses any other shape.
     */
    void record(
            ReadKind kind,
            UUID departmentId,
            UUID entityId,
            Integer count,
            Boolean found,
            String testCode,
            String resultStatus,
            LocalDate firstDay,
            LocalDate lastDay,
            ReadPage page) {
        Objects.requireNonNull(kind, "kind");
        UUID actorId = requireReadContext();
        UUID eventId = UuidV7.next();
        Instant occurredAt = Instant.now().truncatedTo(ChronoUnit.MICROS);
        try {
            TransactionStatus own = transactions.getTransaction(OWN_TRANSACTION);
            try {
                publisher.publishEvent(new ReadAudited(
                        eventId,
                        occurredAt,
                        actorId,
                        kind,
                        departmentId,
                        entityId,
                        count,
                        found,
                        testCode,
                        resultStatus,
                        firstDay,
                        lastDay,
                        page));
            } catch (RuntimeException | Error failure) {
                rollBack(own, failure);
                throw failure;
            }
            transactions.commit(own);
        } catch (ErrorResponseException answered) {
            throw answered;
        } catch (DataAccessException | TransactionException failed) {
            // Fixed text only, no cause: nothing of the request is repeated.
            log.warn("A read's audit row could not be committed; answered 503 audit-unavailable");
            throw Problems.auditUnavailable();
        }
    }

    /**
     * The conditions of every entry point, checked first (before the department is read): no active transaction, a
     * request, a user scope. Returns the scope's user, the row's actor.
     */
    private static UUID requireReadContext() {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException(
                    "A read is audited after its transaction has ended, never inside one (fail closed).");
        }
        if (RequestContextHolder.getRequestAttributes() == null) {
            throw new IllegalStateException("A read is audited only while answering a request (fail closed).");
        }
        return AccessContextHolder.current()
                .filter(context -> context.scope() instanceof ExecutionScope.UserScope)
                .flatMap(AccessContext::userId)
                .orElseThrow(() -> new IllegalStateException("A read is audited only in a user scope (fail closed)."));
    }

    /** Rolls the own transaction back; a failure of the rollback itself is added to the first failure, not thrown. */
    private void rollBack(TransactionStatus own, Throwable failure) {
        try {
            transactions.rollback(own);
        } catch (RuntimeException | Error rollbackFailure) {
            failure.addSuppressed(rollbackFailure);
        }
    }
}
