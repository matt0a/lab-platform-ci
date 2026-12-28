package gy.gov.moh.nphrl.labplatform.identity;

import gy.gov.moh.nphrl.labplatform.shared.AuditedEvent;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * A session lifetime ended by the reaper (main-application plan M3.10, section 5a (c), "{@code reap(now)}"): found past
 * a deadline by a pass of the reaper, on its schedule or at startup after downtime. Published by the session service
 * inside the transaction that ends the row under its lock, so the audit log's {@code SIGNED_OUT} row is written exactly
 * once per lifetime. Ids, a code and a time only.
 *
 * <p>A system event (Amendment 27 (h): "a session ended by the reaper is a system event with its fixed source"): no
 * person asked for it, so it has no actor ({@link #actorId()} is null), {@link #systemAllowed()} is true for the type,
 * and its {@link #source()} is the fixed code {@value #SOURCE}, which the audit row keeps in its {@code diff}. It is on
 * {@code AuditActorRuleTest}'s reviewed list of system events. Every other end is a {@link SessionEnded}, whose actor
 * is the session's user.
 *
 * @param eventId derived from the session id, so a retried transaction writes one audit row (the same id as a
 *     {@link SessionEnded} of the same lifetime would have, so the two can never both be written)
 * @param sessionId the lifetime ({@code user_session.id})
 * @param userId the session's user, kept on the event but not as its actor
 * @param reason {@code IDLE} or {@code EXPIRED}, by the deadlines' order (Errata G3)
 * @param occurredAt when the reaper ended the session (UTC), not when its deadline passed (Errata G3)
 */
public record SessionReaped(UUID eventId, UUID sessionId, UUID userId, SessionEndReason reason, Instant occurredAt)
        implements AuditedEvent {

    /** The fixed source of an end found by the reaper, kept in the audit row's {@code diff} under {@code "source"}. */
    public static final String SOURCE = "session-reaper";

    public SessionReaped {
        Objects.requireNonNull(eventId, "eventId");
        Objects.requireNonNull(sessionId, "sessionId");
        Objects.requireNonNull(userId, "userId");
        Objects.requireNonNull(reason, "reason");
        Objects.requireNonNull(occurredAt, "occurredAt");
        if (reason != SessionEndReason.IDLE && reason != SessionEndReason.EXPIRED) {
            throw new IllegalArgumentException("The reaper ends a session only for IDLE or EXPIRED.");
        }
    }

    /** None: no person ended it. */
    @Override
    public UUID actorId() {
        return null;
    }

    /** True for the type: the reaper's end is a system event. */
    @Override
    public boolean systemAllowed() {
        return true;
    }

    /** {@value #SOURCE}. */
    @Override
    public String source() {
        return SOURCE;
    }
}
