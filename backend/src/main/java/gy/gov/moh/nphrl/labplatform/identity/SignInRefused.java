package gy.gov.moh.nphrl.labplatform.identity;

import gy.gov.moh.nphrl.labplatform.shared.AuditedEvent;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * A sign-in of a known person was refused (main-application plan M3.11b, section 5a (g)): published by
 * {@code SignInAudit} inside its own {@code REQUIRES_NEW} transaction, committed before the refusal is thrown, so the
 * audit log's {@code SIGN_IN_REFUSED} row survives the sign-in's rollback. Ids, a code and a time only: never the
 * typed username, a password or anything about the request.
 *
 * <p>An {@link AuditedEvent} (Amendment 27 (h)): the actor is always the account the sign-in named (the event is
 * published only for a known account), never a system event; given by an explicit {@link #actorId()}.
 *
 * @param eventId a fresh id per refusal (each refusal is its own fact)
 * @param userId the account the sign-in named
 * @param reason why it was refused
 * @param occurredAt when (UTC)
 */
public record SignInRefused(UUID eventId, UUID userId, SignInRefusalReason reason, Instant occurredAt)
        implements AuditedEvent {

    public SignInRefused {
        Objects.requireNonNull(eventId, "eventId");
        Objects.requireNonNull(userId, "userId");
        Objects.requireNonNull(reason, "reason");
        Objects.requireNonNull(occurredAt, "occurredAt");
    }

    /** The account the refused sign-in named; never null. */
    @Override
    public UUID actorId() {
        return userId;
    }
}
