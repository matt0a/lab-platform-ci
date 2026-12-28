package gy.gov.moh.nphrl.labplatform.identity.internal;

import gy.gov.moh.nphrl.labplatform.identity.SignInRefusalReason;
import gy.gov.moh.nphrl.labplatform.identity.SignInRefused;
import gy.gov.moh.nphrl.labplatform.shared.UuidV7;
import java.util.Objects;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Records a refused sign-in of a known person (main-application plan M3.11, section 5a (g)): one
 * {@code SIGN_IN_REFUSED} audit row per refusal, written in its own {@code REQUIRES_NEW} transaction and committed
 * before the caller throws the refusal, so it survives whatever the sign-in's own transaction does. The audit module
 * writes the row from the {@link SignInRefused} event, synchronously inside that transaction.
 *
 * <p>A typed username that matches no account is never recorded (the caller does not call this for it). Nothing is
 * logged.
 */
@Component
class SignInAudit {

    private final ApplicationEventPublisher events;
    private final SessionClock clock;
    private final TransactionTemplate requiresNew;

    SignInAudit(ApplicationEventPublisher events, SessionClock clock, PlatformTransactionManager transactionManager) {
        this.events = events;
        this.clock = clock;
        this.requiresNew = new TransactionTemplate(transactionManager);
        this.requiresNew.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /** Commits one {@code SIGN_IN_REFUSED} row for {@code userId}, in a transaction of its own. */
    void refused(UUID userId, SignInRefusalReason reason) {
        Objects.requireNonNull(userId, "userId");
        Objects.requireNonNull(reason, "reason");
        requiresNew.executeWithoutResult(
                status -> events.publishEvent(new SignInRefused(UuidV7.next(), userId, reason, clock.now())));
    }
}
