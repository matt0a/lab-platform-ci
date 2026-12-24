package gy.gov.moh.nphrl.labplatform.identity;

import gy.gov.moh.nphrl.labplatform.shared.Problems;
import gy.gov.moh.nphrl.labplatform.shared.UuidV7;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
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
 * and a row means "served or about to be served".
 *
 * <p><b>Fails closed.</b> A call inside an active transaction is refused (it would otherwise be called from a service by
 * mistake), and so is a call without a request or outside a user scope: the actor is the signed-in user of the scope,
 * never a value a caller passes. If the row cannot be committed because the database fails (a
 * {@link DataAccessException} or a {@link TransactionException}), the call throws
 * {@link Problems#auditUnavailable()}'s 503 instead, and the answer is never written. Any {@link ErrorResponseException}
 * (for example a session guard's 401 or a request budget's 503) passes through unchanged.
 *
 * <p>This step (M4.5) holds the recording core and {@link #denied}; the entry points that return the audited answer,
 * {@code detail} and {@code list}, are step M4.5a's.
 */
@Component
public class ReadAudit {

    private static final Logger log = LoggerFactory.getLogger(ReadAudit.class);

    /** A transaction of the row's own, never the caller's. */
    private static final TransactionDefinition OWN_TRANSACTION =
            new DefaultTransactionDefinition(TransactionDefinition.PROPAGATION_REQUIRES_NEW);

    private final ApplicationEventPublisher publisher;
    private final PlatformTransactionManager transactions;

    ReadAudit(ApplicationEventPublisher publisher, PlatformTransactionManager transactions) {
        this.publisher = publisher;
        this.transactions = transactions;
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
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException(
                    "A read is audited after its transaction has ended, never inside one (fail closed).");
        }
        if (RequestContextHolder.getRequestAttributes() == null) {
            throw new IllegalStateException("A read is audited only while answering a request (fail closed).");
        }
        UUID actorId = AccessContextHolder.current()
                .filter(context -> context.scope() instanceof ExecutionScope.UserScope)
                .flatMap(AccessContext::userId)
                .orElseThrow(() -> new IllegalStateException("A read is audited only in a user scope (fail closed)."));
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

    /** Rolls the own transaction back; a failure of the rollback itself is added to the first failure, not thrown. */
    private void rollBack(TransactionStatus own, Throwable failure) {
        try {
            transactions.rollback(own);
        } catch (RuntimeException | Error rollbackFailure) {
            failure.addSuppressed(rollbackFailure);
        }
    }
}
