package gy.gov.moh.nphrl.labplatform.shared;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Old rows of one retention target were purged (main-application plan, section 5d, part (g); step M4.16a). Published in
 * the transaction that deleted them, so the purge and its audit row ({@code RETENTION_PURGED}, written by the audit
 * module's listener in that transaction) commit or roll back together. Published by the daily retention job for every
 * run of every target, also when it deleted nothing, and by the daily purge of finished background jobs, twice per run
 * (the targets {@code jobs-done} and {@code jobs-failed}, each with its own cutoff and count).
 *
 * <p><b>A system event</b> under the actor rule ({@link AuditedEvent}): no person asked for it, so {@link #actorId()} is
 * null, {@link #systemAllowed()} is true, and {@link #source()} is the {@link #origin()}'s fixed code. It is on
 * {@code AuditActorRuleTest}'s reviewed list {@code SYSTEM_EVENT_TYPES}. It has no component named {@code source} or
 * {@code systemAllowed} (a component of type {@link RetentionSource} named {@code source} would not compile), and no
 * {@code actorId} component: {@code actorId()} is an explicit method.
 *
 * <p>A flat record of an id, times, one code, a count and an enum, as the published-event rule asks: never a row's
 * content or id.
 *
 * @param eventId UUIDv7 of this event (audit deduplication)
 * @param occurredAt when the purge ran (the purging job's clock)
 * @param target the target's fixed kebab-case code ({@link RetentionTarget#name()}, or {@code jobs-done} and
 *     {@code jobs-failed}); checked with {@link EventCodes#requireCode}
 * @param cutoff the instant before which rows were old enough to go
 * @param rows how many rows were deleted, 0 or more
 * @param origin what purged them
 */
public record RetentionPurged(
        UUID eventId, Instant occurredAt, String target, Instant cutoff, long rows, RetentionSource origin)
        implements AuditedEvent {

    public RetentionPurged {
        Objects.requireNonNull(eventId, "eventId");
        Objects.requireNonNull(occurredAt, "occurredAt");
        EventCodes.requireCode(target, "target");
        Objects.requireNonNull(cutoff, "cutoff");
        if (rows < 0) {
            throw new IllegalArgumentException("rows must not be negative");
        }
        Objects.requireNonNull(origin, "origin");
    }

    /** None: a purge is the system's, never a person's. */
    @Override
    public UUID actorId() {
        return null;
    }

    /** True: a purge has no actor. */
    @Override
    public boolean systemAllowed() {
        return true;
    }

    /** The {@link #origin()}'s fixed code ({@code retention} or {@code jobs}). */
    @Override
    public String source() {
        return origin.code();
    }
}
