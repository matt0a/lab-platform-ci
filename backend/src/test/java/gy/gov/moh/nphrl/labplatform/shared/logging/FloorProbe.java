package gy.gov.moh.nphrl.labplatform.shared.logging;

import gy.gov.moh.nphrl.labplatform.shared.logging.SyntheticMarkers.Marker;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Level;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The harness event of rule (v) of Amendment 13, correction 6 (plan step M2.6d1): the floor in every window. One method,
 * {@link #emit}, writes the same two events wherever it is called: {@code ReporterWindow} calls it when it opens a
 * protected window, {@code UnprotectedControlMain} when it opens a control section.
 *
 * <ul>
 *   <li>a DEBUG event through SLF4J on the invented library logger {@value #SLF4J_LOGGER}, text {@value #SLF4J_WORDING}
 *       followed by the marker;
 *   <li>a FINE record through {@code java.util.logging} on {@value #JUL_LOGGER}, text {@value #JUL_WORDING} followed by
 *       the marker. The reporter contexts set the root logger at TRACE, which Spring Boot 4.1.2 carries over to
 *       {@code java.util.logging} (its {@code LogbackLoggingSystem} adds logback's {@code LevelChangePropagator} when the
 *       bridge is installed), so the record is published to the bridge.
 * </ul>
 *
 * <p><b>Counted.</b> Each emitted event is counted. The SLF4J event is counted whenever the call is made: the floor
 * answers the logger's level question itself, so asking it first would tell nothing. The {@code java.util.logging} record
 * is counted only when its logger lets a FINE record through to its handlers ({@code isLoggable}, which the floor does
 * not decide), so a window whose JUL levels were not carried over fails its count instead of passing its absence
 * vacuously. A protected window asserts that both counts grew by one in it, then that both events are absent from its
 * output, with their fixed wording; a control section asserts both present.
 *
 * <p><b>Why it is a fair control of the floor.</b> {@code LibraryLevelFloor} decides by the logger's name and the
 * event's level only; an invented library name gets exactly the decision a Hibernate or Spring logger gets. What it does
 * not prove: that a case's OWN library lines below INFO were refused; those are rows of their own.
 */
@MarkerBoundary
public final class FloorProbe {

    /** The invented library logger of the SLF4J event. */
    public static final String SLF4J_LOGGER = "com.example.invented.library.ReporterWindowFloor";

    /** The invented library logger of the {@code java.util.logging} record. */
    public static final String JUL_LOGGER = "com.example.invented.library.ReporterWindowFloorJul";

    /** The fixed wording of the SLF4J event, before the marker. */
    public static final String SLF4J_WORDING = "Floor probe through SLF4J at DEBUG: ";

    /** The fixed wording of the {@code java.util.logging} record, before the marker. */
    public static final String JUL_WORDING = "Floor probe through java.util.logging at FINE: ";

    private static final Logger SLF4J = LoggerFactory.getLogger(SLF4J_LOGGER);

    private static final java.util.logging.Logger JUL = java.util.logging.Logger.getLogger(JUL_LOGGER);

    private static final AtomicLong SLF4J_EMITTED = new AtomicLong();
    private static final AtomicLong JUL_EMITTED = new AtomicLong();

    private FloorProbe() {}

    /** Writes the two events, each with {@code marker} after its fixed wording, and counts them. */
    public static void emit(Marker marker) {
        SLF4J.debug(SyntheticMarkers.compose(SLF4J_WORDING, marker).boundaryText());
        SLF4J_EMITTED.incrementAndGet();
        if (JUL.isLoggable(Level.FINE)) {
            JUL.log(Level.FINE, SyntheticMarkers.compose(JUL_WORDING, marker).boundaryText());
            JUL_EMITTED.incrementAndGet();
        }
    }

    /** How many SLF4J events {@link #emit} has written in this JVM. */
    public static long slf4jEmitted() {
        return SLF4J_EMITTED.get();
    }

    /** How many {@code java.util.logging} records {@link #emit} has handed to a logger that publishes FINE. */
    public static long julEmitted() {
        return JUL_EMITTED.get();
    }
}
