package gy.gov.moh.nphrl.labplatform.identity;

import gy.gov.moh.nphrl.labplatform.shared.AuditedEvent;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * A session lifetime started (main-application plan M3.10): published by the session service inside the transaction
 * that inserts the session row, so the audit log's {@code SIGNED_IN} row commits or rolls back with it. Ids, a code and
 * a time only: never the token, the binding or a login name.
 *
 * <p>An {@link AuditedEvent} (Amendment 27 (h)): a sign-in is a person's act, so the actor is always the user and the
 * event is never a system event ({@link #systemAllowed()} keeps its default, false). The actor is given by an explicit
 * {@link #actorId()}, not by a component of that name, as {@code AuditedEvent}'s rule for records says.
 *
 * @param eventId derived from the session id, so a retried transaction writes one audit row
 * @param sessionId the lifetime ({@code user_session.id})
 * @param userId the user who signed in (the actor)
 * @param method how the session was started
 * @param occurredAt the start's time (UTC)
 */
public record SessionStarted(UUID eventId, UUID sessionId, UUID userId, SessionMethod method, Instant occurredAt)
        implements AuditedEvent {

    public SessionStarted {
        Objects.requireNonNull(eventId, "eventId");
        Objects.requireNonNull(sessionId, "sessionId");
        Objects.requireNonNull(userId, "userId");
        Objects.requireNonNull(method, "method");
        Objects.requireNonNull(occurredAt, "occurredAt");
    }

    /** The user who signed in; never null. */
    @Override
    public UUID actorId() {
        return userId;
    }
}
