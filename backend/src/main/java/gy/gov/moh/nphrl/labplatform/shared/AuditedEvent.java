package gy.gov.moh.nphrl.labplatform.shared;

import java.util.UUID;

/**
 * A published event that the audit log records with its actor (plan Amendment 27 (c) and K3; A27-U0). This is the bare
 * type only, so that tracks 2 and 3 can compile their events before stage 4's unit M4-C1b, which holds its
 * enforcement ({@code AuditActorRuleTest}, M4.16a). No event implements it yet.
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
 * Nothing enforces this rule until stage 4's unit M4-C1b ({@code AuditActorRuleTest}, M4.16a, which checks every record
 * of the main output that implements this interface by reflection). Until then a reviewer checks it.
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
