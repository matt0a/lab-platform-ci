package gy.gov.moh.nphrl.labplatform.imports.internal;

import java.time.Duration;
import java.util.Objects;
import java.util.function.LongSupplier;

/**
 * One of the upload's deadlines (main-application plan 5c (c): {@code R}, {@code D}, {@code D - write-allowance}) on a
 * monotonic clock (code review of unit S5-U4d, round 1, finding 1): the time is a count of nanoseconds from
 * {@code nanos} ({@link System#nanoTime()} in the application), never the wall clock, so a step of the system clock
 * (time synchronisation, a laptop waking from sleep) moves no deadline. Nanosecond counts are compared by their
 * difference, as {@link System#nanoTime()} requires.
 *
 * <p><b>The edges</b> are those of the earlier {@code Instant.isAfter} checks: exactly at the deadline has not passed
 * it; one nanosecond later has.
 *
 * @param atNanos the deadline, in {@code nanos}' units
 * @param nanos the monotonic source the deadline is read against
 */
record Deadline(long atNanos, LongSupplier nanos) {

    /** The application's monotonic source. */
    static final LongSupplier SYSTEM = System::nanoTime;

    Deadline {
        Objects.requireNonNull(nanos, "nanos");
    }

    /** The deadline {@code length} after {@code startNanos} (read from {@code nanos}). */
    static Deadline after(long startNanos, Duration length, LongSupplier nanos) {
        return new Deadline(startNanos + length.toNanos(), nanos);
    }

    /** The deadline {@code length} earlier, on the same source. */
    Deadline minus(Duration length) {
        return new Deadline(atNanos - length.toNanos(), nanos);
    }

    /** Whether the deadline has passed: strictly after it. */
    boolean passed() {
        return nanos.getAsLong() - atNanos > 0;
    }

    /** The time left before the deadline (negative once it has passed). */
    Duration left() {
        return Duration.ofNanos(atNanos - nanos.getAsLong());
    }
}
