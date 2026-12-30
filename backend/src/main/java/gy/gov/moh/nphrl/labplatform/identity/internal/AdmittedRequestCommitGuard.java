package gy.gov.moh.nphrl.labplatform.identity.internal;

import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.ExecutionScope;
import gy.gov.moh.nphrl.labplatform.identity.internal.SessionResults.AdmittedSession;
import gy.gov.moh.nphrl.labplatform.identity.internal.SessionService.Validity;
import gy.gov.moh.nphrl.labplatform.shared.RequestTooSlowException;
import gy.gov.moh.nphrl.labplatform.shared.SessionEndedAtCommitException;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.support.DataAccessUtils;
import org.springframework.orm.jpa.EntityManagerFactoryInfo;
import org.springframework.orm.jpa.EntityManagerHolder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionExecution;
import org.springframework.transaction.TransactionExecutionListener;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * The commit guard for admitted requests (main-application plan M3.11a, section 5a (c), "Requests already admitted";
 * research record M3.3 item 10). A {@link TransactionExecutionListener} bean, which Spring Boot adds to the JPA
 * transaction manager as it adds {@link DepartmentFilterBinder}.
 *
 * <p><b>What is covered.</b> A transaction that begins new (also a {@code REQUIRES_NEW} one nested inside another), is
 * not read-only, begins on a thread whose request was admitted by its session cookie ({@link AdmittedRequests}) while
 * the user scope is open, and is not one of the session service's own ({@link SessionTransactionMarker}). Not covered:
 * read-only transactions, participating transactions (their writes commit with the covered transaction around them),
 * task and system scopes, and requests by a token of compatibility C1 (no admitted session; until M3.28).
 *
 * <p><b>The check</b> ({@link #check}) runs in the {@code beforeCommit} of a synchronisation registered when the
 * transaction begins: one read through {@link SessionService#stillValid} on the session-check connections (never the
 * business transaction's connection), which compares the deadlines with the session clock's time after that read, then
 * the request budget, measured from the admission time to a time this guard also reads after the check: a wait for a
 * check connection counts on both, and a session still valid whose wait alone takes the request over its budget is
 * answered 503 {@code request-too-slow}. The session id, the binding and the admission time are the server's
 * ({@link AdmittedSession}, as {@code SessionService.admit} answered it), never anything the request sent.
 * <ul>
 *   <li>{@code VALID} within the budget: the commit goes on.
 *   <li>{@code ENDED} (signed out, replaced, past a deadline, unknown, or the user no longer active) and {@code CHANGED}
 *       (another binding on the session's own row, Errata G4 item 2): {@link SessionEndedAtCommitException}, 401
 *       {@code session-ended}.
 *   <li>{@code UNAVAILABLE} (no connection or no answer in time), {@code VALID} past the budget, and any runtime failure
 *       of the check itself (the session service not resolvable, a fault in the read): {@link RequestTooSlowException},
 *       503 {@code request-too-slow}, never allowed (unit M3-U4's privacy review, duty "any failure refuses the write").
 *       A failure of the check is written as one fixed, rate-limited line naming the exception's class only
 *       ({@link SessionCheckRefusals}); an {@link Error} is not caught and rolls the transaction back as it goes up.
 * </ul>
 * Both answers are runtime exceptions and not {@code TransactionException}s (Amendment 23 (h)), so the manager rolls the
 * transaction back and hands the exception to the caller unchanged. The check is a plain JDBC read on its own pool, not
 * a Spring transaction, so it never triggers this guard.
 *
 * <p><b>{@code afterBegin} only decides and registers, and never throws</b> (step M3.11c, Errata E4). It reads two
 * thread-locals, the access context and the transaction's flags, then registers the synchronisation; it resolves no
 * bean and reads no database ({@code CommitGuardConstructionTest} pins every call it makes). The manager calls the
 * listeners' {@code afterBegin} after the transaction is begun and its resources are bound to the thread, with no try
 * around the call (spring-tx 7.0.12 {@code AbstractPlatformTransactionManager} 520-528): an exception there would leave
 * the begun transaction and its connection open and skip the listeners after this one. So that work runs inside a catch
 * of every {@link RuntimeException}, which registers nothing, writes one fixed WARN line ({@link #REGISTRATION_FAILED},
 * no exception text) and lets the transaction begin. <b>The refusal is moved to the commit:</b> this listener's own
 * {@link #beforeCommit(TransactionExecution)}, which the manager calls for every new transaction after the
 * synchronisations' {@code beforeCommit} and before its commit (772-781), decides again whether the transaction is
 * covered and refuses a covered one with no guard synchronisation registered, with {@link RequestTooSlowException}; an
 * exception there rolls the transaction back (813-818). The catch covers {@code afterBegin}'s decision and registration
 * only: nothing catches a failure of the check in the synchronisation's {@code beforeCommit} and lets the commit go on
 * (Errata 4, X73). The session service is resolved lazily, through an {@link ObjectProvider}, inside the check: the
 * guard is built while Spring Boot builds the transaction manager's customiser, and {@code SessionService} itself needs
 * the transaction manager, so a direct dependency would be a start-up cycle (Errata G4 item 1).
 *
 * <p><b>Pending JPA writes are flushed before the check</b> (code review of unit M3-U4a, round 1, finding 6). Hibernate
 * would otherwise write what the persistence context still holds inside the commit ({@code JpaTransactionManager.doCommit},
 * spring-orm 7.0.12 533-555), after every synchronisation's {@code beforeCommit}, so after the check: any lock wait of
 * that flush (row locks, a foreign key's {@code KEY SHARE}, a unique conflict) would fall outside the budget and the
 * sign-out check. The synchronisation's {@code beforeCommit} therefore flushes the transaction's bound entity manager
 * first ({@link #flushPendingWrites}), the use spring-tx documents for that callback ({@code TransactionSynchronization}
 * 110: "flush transactional O/R Mapping sessions to the database"); a failure of that flush is translated by the JPA
 * dialect exactly as the commit's own would be (533-555) and rolls the transaction back.
 *
 * <p><b>The remaining boundary</b> is between this check and the database's commit: a sign-out, expiry or disable
 * committed in that gap does not stop the write (section 5a (c)). Apart from the two fixed lines named above (a failed
 * check, a failed registration), nothing is logged.
 */
@Component
class AdmittedRequestCommitGuard implements TransactionExecutionListener {

    /** The fixed line written when {@code afterBegin}'s work failed (no exception text, no id, no value). */
    static final String REGISTRATION_FAILED = "The commit guard could not register its session check when a"
            + " transaction began; a covered transaction is refused at its commit";

    private static final Logger log = LoggerFactory.getLogger(AdmittedRequestCommitGuard.class);

    private final ObjectProvider<SessionService> sessions;
    private final SessionClock clock;
    private final SessionHooks hooks;
    private final Duration budget;
    private final Consumer<TransactionSynchronization> registration;

    @Autowired
    AdmittedRequestCommitGuard(
            ObjectProvider<SessionService> sessions,
            SessionClock clock,
            SessionHooks hooks,
            RequestBudgetProperties properties) {
        this(sessions, clock, hooks, properties, TransactionSynchronizationManager::registerSynchronization);
    }

    /**
     * Test seam only (step M3.11c, Errata E4): the guard with its registration of the synchronisation replaced, so a
     * test can make registration fail inside a real transaction. Production uses the constructor above, which hands
     * {@code TransactionSynchronizationManager::registerSynchronization}.
     */
    AdmittedRequestCommitGuard(
            ObjectProvider<SessionService> sessions,
            SessionClock clock,
            SessionHooks hooks,
            RequestBudgetProperties properties,
            Consumer<TransactionSynchronization> registration) {
        this.sessions = sessions;
        this.clock = clock;
        this.hooks = hooks;
        this.budget = properties.requestBudget();
        this.registration = registration;
    }

    @Override
    public void afterBegin(TransactionExecution transaction, @Nullable Throwable beginFailure) {
        if (beginFailure != null) {
            return;
        }
        try {
            AdmittedSession admitted = coveredAdmission(transaction);
            if (admitted != null) {
                registration.accept(new Check(admitted));
            }
        } catch (RuntimeException failure) {
            log.warn(REGISTRATION_FAILED);
        }
    }

    /**
     * Refuses a covered transaction for which no guard synchronisation is registered (its registration failed in
     * {@link #afterBegin}), before the manager commits it.
     *
     * @throws RequestTooSlowException for such a transaction, which the manager then rolls back
     */
    @Override
    public void beforeCommit(TransactionExecution transaction) {
        if (coveredAdmission(transaction) != null && !checkRegistered()) {
            throw new RequestTooSlowException();
        }
    }

    /** The admitted session when {@code transaction} is covered, else null. */
    private static @Nullable AdmittedSession coveredAdmission(TransactionExecution transaction) {
        if (!transaction.isNewTransaction() || transaction.isReadOnly()) {
            return null;
        }
        if (SessionTransactionMarker.active()) {
            return null; // the session service's own transaction (the recursion rule)
        }
        AdmittedSession admitted = AdmittedRequests.current();
        if (admitted == null || !inUserScope()) {
            return null; // no session request on this thread, or a task or system scope inside it
        }
        return admitted;
    }

    /** Whether the current transaction holds a guard synchronisation. */
    private static boolean checkRegistered() {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            return false;
        }
        for (TransactionSynchronization synchronization : TransactionSynchronizationManager.getSynchronizations()) {
            if (synchronization instanceof Check) {
                return true;
            }
        }
        return false;
    }

    private static boolean inUserScope() {
        return AccessContextHolder.current()
                .map(context -> context.scope() instanceof ExecutionScope.UserScope)
                .orElse(false);
    }

    /**
     * The check of one covered transaction, before its commit: returns normally only for a live session, with the same
     * binding and an active user, within the request budget.
     *
     * @throws SessionEndedAtCommitException when the session ended or changed
     * @throws RequestTooSlowException when the check was unavailable or failed, or the budget passed
     */
    void check(AdmittedSession admitted) {
        hooks.beforeCommitCheck(admitted.sessionId());
        Validity validity;
        try {
            validity = sessions.getObject().stillValid(admitted.sessionId(), admitted.binding(), admitted.admittedAt());
        } catch (RuntimeException failure) {
            SessionCheckRefusals.failed(failure.getClass());
            throw new RequestTooSlowException();
        }
        switch (validity) {
            case VALID -> {
                // Read after the check, which may have waited for its connection: the wait counts on the budget.
                Instant now = clock.now();
                if (Duration.between(admitted.admittedAt(), now).compareTo(budget) > 0) {
                    throw new RequestTooSlowException();
                }
            }
            case ENDED, CHANGED -> throw new SessionEndedAtCommitException();
            case UNAVAILABLE -> throw new RequestTooSlowException();
            case null -> {
                SessionCheckRefusals.failed(NullPointerException.class);
                throw new RequestTooSlowException();
            }
        }
        hooks.afterCommitCheck(admitted.sessionId());
    }

    /** The before-commit check of one covered transaction. */
    private final class Check implements TransactionSynchronization {

        private final AdmittedSession admitted;

        Check(AdmittedSession admitted) {
            this.admitted = admitted;
        }

        @Override
        public void beforeCommit(boolean readOnly) {
            flushPendingWrites();
            check(admitted);
        }
    }

    /**
     * Flushes the current transaction's bound entity manager, so its pending writes reach the database before the check.
     * A failure is translated by the entity manager factory's JPA dialect, as {@code JpaTransactionManager.doCommit}
     * translates the commit's own flush failure, and is thrown: the transaction rolls back. Nothing is caught and kept.
     */
    static void flushPendingWrites() {
        for (Map.Entry<Object, Object> resource :
                TransactionSynchronizationManager.getResourceMap().entrySet()) {
            if (resource.getValue() instanceof EntityManagerHolder holder) {
                try {
                    holder.getEntityManager().flush();
                } catch (RuntimeException failure) {
                    if (resource.getKey() instanceof EntityManagerFactoryInfo factory
                            && factory.getJpaDialect() != null) {
                        throw DataAccessUtils.translateIfNecessary(failure, factory.getJpaDialect());
                    }
                    throw failure;
                }
            }
        }
    }
}
