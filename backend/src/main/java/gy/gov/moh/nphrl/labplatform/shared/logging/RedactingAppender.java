package gy.gov.moh.nphrl.labplatform.shared.logging;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.LoggerContextVO;
import ch.qos.logback.core.Appender;
import ch.qos.logback.core.UnsynchronizedAppenderBase;
import ch.qos.logback.core.spi.AppenderAttachable;
import ch.qos.logback.core.spi.AppenderAttachableImpl;
import ch.qos.logback.core.spi.FilterReply;
import java.util.Iterator;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;

/**
 * The appender in front of every sink (plan M2.6a, Amendment 13, measure 1): it hands each event on to its attached
 * appenders (nested {@code <appender-ref>} elements in the logging configuration) as a {@link RedactedEvent}, a copy
 * in which no throwable's message and no argument object remains.
 *
 * <p>It never throws. If the copy cannot be made, it hands on a fallback event with the logger's name, the level and
 * the text {@value RedactedEvent#REDACTION_FAILED}, and nothing of the original; the failure itself is neither logged
 * nor printed (it may carry the event's data), only its class name goes to logback's status list. An attached
 * appender that throws is ignored the same way. The appender's own filters, if any, see the copy, never the original.
 *
 * <p>An event logged while this appender is already handing one on in the same thread (for example by a
 * {@code toString()} that logs) is dropped rather than redacted inside the first.
 *
 * <p>An event below INFO from a logger outside the application's package is dropped before anything else (plan M2.6b,
 * measure 3), by the same test as {@link LibraryLevelFloor}, which normally refuses it before it becomes an event. The
 * test reads the ORIGINAL logger name, before the copy scrubs it (correction 3). If the level cannot be read, the event
 * counts as ERROR and is not dropped. If only the logger's name cannot be read, it counts as the root logger, which is
 * not the application's: an event below INFO is then dropped, one at INFO or above is handed on (as the fallback event
 * if the copy fails too). The drop follows the developer's lift as the floor does (plan M2.6f, {@link #setLifted}): a
 * lifted appender lets a library's DEBUG through, never an event at TRACE, never a logger of {@link LibraryLevelFloor}'s
 * deny-list, and (Amendment 14, correction 1) never an event that came through the {@code java.util.logging} bridge
 * ({@link BridgeRoute}, the same guarded check as the floor's; it runs here on the logging thread, inside the bridge's
 * call, so the bridge's frame is on the stack).
 *
 * <p>In the logging configuration this appender stands in front of every sink, and every sink's encoder is
 * {@link ScrubbingEncoder}, which scrubs identifiers from the rendered line (plan M2.6b, measure 2).
 *
 * <p>When the hand-on has returned, the copy is released ({@link RedactedEvent#release()}, correction 2): it keeps the
 * caller data if that was worked out and drops its reference to the original event, so a copy that an attached
 * appender holds on to reaches nothing of the original.
 *
 * <p>Plain class with no Spring dependency: logback creates it from {@code logback-spring.xml} before any application
 * context exists. Stopping it stops and detaches the attached appenders.
 */
public class RedactingAppender extends UnsynchronizedAppenderBase<ILoggingEvent>
        implements AppenderAttachable<ILoggingEvent> {

    private static final int REPORTED_FAILURES = 4;

    private final AppenderAttachableImpl<ILoggingEvent> appenders = new AppenderAttachableImpl<>();
    private final ThreadLocal<Boolean> handingOn = new ThreadLocal<>();
    private final AtomicInteger failures = new AtomicInteger();
    private final Predicate<ClassLoader> markerLookup;
    private final BridgeRoute.Check route;
    private boolean liftAsked;
    private volatile Boolean liftDecision;

    /**
     * The appender logback creates: the real look-up of the development marker (plan M2.6f) and the real check of the
     * {@code java.util.logging} route (Amendment 14, correction 1).
     */
    public RedactingAppender() {
        this(DevDebugLift.MARKER_VISIBLE);
    }

    /** The seam for the unit tests: another look-up of the development marker. */
    RedactingAppender(Predicate<ClassLoader> markerLookup) {
        this(markerLookup, BridgeRoute.STACK);
    }

    /** The seam for the unit tests of the route rule: another check of the route (one that throws, for example). */
    RedactingAppender(Predicate<ClassLoader> markerLookup, BridgeRoute.Check route) {
        this.markerLookup = Objects.requireNonNull(markerLookup, "markerLookup");
        this.route = Objects.requireNonNull(route, "route");
    }

    /**
     * Asks for the developer's lift of the appender's own drop (plan M2.6f, Amendment 14), as {@link LibraryLevelFloor}
     * is asked: logback sets it from {@code <lifted>true</lifted>}, which only the test resources'
     * {@code logback-dev-debug.xml} holds. Has no effect once the appender has started.
     */
    public void setLifted(boolean lifted) {
        if (liftDecision == null) {
            this.liftAsked = lifted;
        }
    }

    /** True if this appender decided, when it started, to let a library's DEBUG through its own drop. */
    boolean isLifted() {
        return Boolean.TRUE.equals(liftDecision);
    }

    @Override
    public void start() {
        if (liftDecision == null) {
            // The same property and look-up as the floor; the floor's WARN is the one start-up notice of a lift.
            boolean granted = DevDebugLift.granted(liftAsked, markerLookup, RedactingAppender.class.getClassLoader());
            liftDecision = granted;
            if (!granted && liftAsked) {
                addError(DevDebugLift.NO_LIFT_IN_THIS_BUILD);
            }
        }
        if (!appenders.iteratorForAppenders().hasNext()) {
            addWarn("No appender is attached to [" + name + "]; its events go nowhere.");
        }
        super.start();
    }

    @Override
    public void stop() {
        super.stop();
        appenders.detachAndStopAllAppenders();
    }

    /** Hands {@code event} on as its redacted copy, or as the fallback event. Never throws. */
    @Override
    public void doAppend(ILoggingEvent event) {
        if (!isStarted() || event == null || Boolean.TRUE.equals(handingOn.get())) {
            return;
        }
        handingOn.set(Boolean.TRUE);
        try {
            append(event);
        } catch (Throwable ignored) {
            // Never throws; append() already catches everything, this is the last line.
        } finally {
            handingOn.remove();
        }
    }

    @Override
    protected void append(ILoggingEvent event) {
        if (LibraryLevelFloor.refuses(loggerNameOf(event), levelOf(event), isLifted(), route)) {
            return; // plan M2.6b, measure 3 (M2.6f: unless lifted): a library's event below INFO goes nowhere
        }
        RedactedEvent copy = null;
        try {
            copy = redact(event);
            if (getFilterChainDecision(copy) == FilterReply.DENY) {
                return;
            }
            appenders.appendLoopOnAppenders(copy);
        } catch (Throwable failure) {
            report("an attached appender or filter failed", failure);
        } finally {
            if (copy != null) {
                copy.release(); // correction 2: the copy keeps nothing of the original once the hand-on is over
            }
        }
    }

    private RedactedEvent redact(ILoggingEvent event) {
        try {
            return RedactedEvent.of(event);
        } catch (Throwable failure) {
            report("redaction failed and the fallback event was handed on", failure);
            return RedactedEvent.fallback(loggerNameOf(event), levelOf(event), contextView());
        }
    }

    /** Reports a failure by its class name only, a few times, to logback's status list; never its message. */
    private void report(String what, Throwable failure) {
        try {
            if (failures.incrementAndGet() <= REPORTED_FAILURES) {
                addError("[" + name + "]: " + what + " (" + failure.getClass().getName() + ").");
            }
        } catch (Throwable ignored) {
            // Never throws.
        }
    }

    private static String loggerNameOf(ILoggingEvent event) {
        try {
            String loggerName = event.getLoggerName();
            return loggerName == null ? org.slf4j.Logger.ROOT_LOGGER_NAME : loggerName;
        } catch (Throwable failure) {
            return org.slf4j.Logger.ROOT_LOGGER_NAME;
        }
    }

    private static Level levelOf(ILoggingEvent event) {
        try {
            Level level = event.getLevel();
            return level == null ? Level.ERROR : level;
        } catch (Throwable failure) {
            return Level.ERROR;
        }
    }

    private LoggerContextVO contextView() {
        try {
            return getContext() instanceof LoggerContext loggerContext
                    ? loggerContext.getLoggerContextRemoteView()
                    : null;
        } catch (Throwable failure) {
            return null;
        }
    }

    @Override
    public void addAppender(Appender<ILoggingEvent> appender) {
        appenders.addAppender(appender);
    }

    @Override
    public Iterator<Appender<ILoggingEvent>> iteratorForAppenders() {
        return appenders.iteratorForAppenders();
    }

    @Override
    public Appender<ILoggingEvent> getAppender(String appenderName) {
        return appenders.getAppender(appenderName);
    }

    @Override
    public boolean isAttached(Appender<ILoggingEvent> appender) {
        return appenders.isAttached(appender);
    }

    @Override
    public void detachAndStopAllAppenders() {
        appenders.detachAndStopAllAppenders();
    }

    @Override
    public boolean detachAppender(Appender<ILoggingEvent> appender) {
        return appenders.detachAppender(appender);
    }

    @Override
    public boolean detachAppender(String appenderName) {
        return appenders.detachAppender(appenderName);
    }
}
