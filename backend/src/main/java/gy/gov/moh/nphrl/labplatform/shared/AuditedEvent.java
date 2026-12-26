package gy.gov.moh.nphrl.labplatform.shared;

import java.util.UUID;

/**
 * A published event that the audit log records with its actor (plan Amendment 27 (c) and K3; A27-U0; the actor rule of
 * the main-application plan, section 5d, part (a)). Created bare in A27-U0 so that tracks 2 and 3 could compile their
 * events first; from step M4.5 (unit M4-C1b) the audit log applies the rule to every implementing event, and
 * {@code AuditActorRuleTest} checks every implementing record. Implemented today by {@code SampleRegistered},
 * {@code ResultRecorded}, {@code NotificationAcknowledged}, {@code ExportGenerated}, {@code ReadAudited} and
 * {@code ImportBatchStaged} (stage 5, S5.10h), and, as
 * the first system event (step M4.16a), {@link RetentionPurged}.
 *
 * <p><b>The actor rule.</b> An event that records a person's act carries that person as its actor, set by the producer
 * from the user who asked for the act (for work a request hands to a job: the user id the request put in the job's
 * payload or wrote on its own row). The audit log uses the event's actor and never the scope of the thread it runs on.
 * A null actor means "by the system" and is allowed only for an event type whose {@link #systemAllowed()} is true; such
 * a type is on {@code AuditActorRuleTest}'s reviewed list {@code SYSTEM_EVENT_TYPES} with its reason. The audit log
 * refuses (rolls the publishing transaction back) a null actor from any other type, an actor on a system event, and a
 * system event whose {@link #source()} is not a code ({@code EventCodes}); it writes a system event's source into the
 * row's {@code diff} under the key {@code "source"}.
 *
 * <ul>
 *   <li>{@link #actorId()}: the user who caused the event; an event of the system (a retention purge, a job) has none
 *       and returns null, and then must say so by {@link #systemAllowed()}.
 *   <li>{@link #systemAllowed()}: true only for an event that may have no actor; false by default.
 *   <li>{@link #source()}: for an event without an actor, the fixed code of what caused it (for example
 *       {@code "retention"}), which the audit row keeps in its {@code diff} under the key {@code "source"}; null by
 *       default.
 * </ul>
 *
 * <p><b>The rule for implementing records.</b> An event that implements this interface has {@code UUID actorId} as a
 * component or implements {@code UUID actorId()} explicitly, and overrides the other two only as explicit methods. No
 * record component may be named {@code systemAllowed} or {@code source}, for two reasons (both confirmed by compiling
 * on JDK 21, Amendment 27, K3):
 * <ul>
 *   <li>a component of another type (for example {@code RetentionSource source}) generates an accessor whose return type
 *       clashes with the interface's method, and the record does not compile;
 *   <li>a component of the same type ({@code String source}, {@code boolean systemAllowed}) compiles and silently
 *       replaces the interface's default by a per-instance value.
 * </ul>
 * {@code AuditActorRuleTest} (M4.5) checks this rule on every record of the main output that implements this interface,
 * by reflection, and requires a fixture for each in {@code PublishedEventsArchitectureTest.fixtures()}.
 */
public interface AuditedEvent {

    /** The user who caused the event, or null for an event of the system ({@link #systemAllowed()} true). */
    UUID actorId();

    /** Whether the event may have no actor; false unless an event of the system says otherwise. */
    default boolean systemAllowed() {
        return false;
    }

    /** For an event without an actor, the fixed code of what caused it; null by default. */
    default String source() {
        return null;
    }
}
