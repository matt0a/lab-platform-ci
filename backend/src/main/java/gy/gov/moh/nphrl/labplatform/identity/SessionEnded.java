package gy.gov.moh.nphrl.labplatform.identity;

import gy.gov.moh.nphrl.labplatform.shared.AuditedEvent;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * A session lifetime ended by anything but the reaper (main-application plan M3.10): a sign-out, a newer sign-in in the
 * same browser, an expiry found by the user's own request or activity, a disable, a sign-in refused after its session
 * started. Published by the session service inside the transaction that ends the row under its lock, so the audit log's
 * {@code SIGNED_OUT} row is written exactly once per lifetime. Ids, a code and a time only.
 *
 * <p>An {@link AuditedEvent} (Amendment 27 (h)) whose actor is always the session's user, so it is never a system event
 * ({@link #systemAllowed()} keeps its default, false). An end found by the reaper is the other type,
 * {@link SessionReaped}, a system event: the audit log's actor rule takes "may have no actor" per type, so the two
 * cases are two types (section 5a (g) names one action, {@code SIGNED_OUT}, for both).
 *
 * @param eventId derived from the session id, so a retried transaction writes one audit row
 * @param sessionId the lifetime ({@code user_session.id})
 * @param userId the session's user (the actor)
 * @param reason why it ended (never {@code IDLE} or {@code EXPIRED} from the reaper: those are {@link SessionReaped})
 * @param occurredAt the end's time (UTC): when the platform ended the session, not when its deadline passed (Errata
 *     G3)
 */
public record SessionEnded(UUID eventId, UUID sessionId, UUID userId, SessionEndReason reason, Instant occurredAt)
        implements AuditedEvent {

    public SessionEnded {
        Objects.requireNonNull(eventId, "eventId");
        Objects.requireNonNull(sessionId, "sessionId");
        Objects.requireNonNull(userId, "userId");
        Objects.requireNonNull(reason, "reason");
        Objects.requireNonNull(occurredAt, "occurredAt");
    }

    /** The session's user; never null. */
    @Override
    public UUID actorId() {
        return userId;
    }
}
