package gy.gov.moh.nphrl.labplatform.identity.internal;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Objects;

/**
 * The session's clock (main-application plan M3.10): its own bean type, so a test fixes or moves the time of sessions
 * without touching any other clock of the application (the queue's {@code JobsClock}, the analytics' {@code Clock}).
 * Times are cut to the microsecond, the precision of {@code timestamptz}, so what is compared in Java is what is
 * stored.
 */
public class SessionClock {

    private final Clock clock;

    public SessionClock(Clock clock) {
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /** Now, to the microsecond (UTC). */
    public Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }
}
