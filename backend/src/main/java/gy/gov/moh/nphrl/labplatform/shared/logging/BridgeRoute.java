package gy.gov.moh.nphrl.labplatform.shared.logging;

/**
 * Whether the event being decided came to logback through the {@code java.util.logging} bridge (plan M2.6f, Amendment
 * 14, correction 1). Under a developer's lift, a library event at DEBUG from that route is refused whatever its logger's
 * name: {@code jul-to-slf4j} turns a record at FINER (what Tomcat, AspectJ, JBoss Logging's JDK provider and others call
 * TRACE) into DEBUG, and no list of names can cover every library and JDK class that logs that way.
 *
 * <p><b>How the route is recognised.</b> {@link LibraryLevelFloor#decide} and {@link RedactingAppender}'s drop run on
 * the logging thread, inside the call the bridge makes: {@code SLF4JBridgeHandler.publish} calls logback's
 * {@code Logger.log(...)} (or a plain level method), which asks the turbo filters and then calls the appenders, all
 * synchronously (logback-classic 1.5.38, {@code Logger.filterAndLog_0_Or3Plus}, {@code callAppenders}). So the current
 * stack holds a frame of class {@value #BRIDGE_CLASS}, method {@value #BRIDGE_METHOD}, exactly when the event came that
 * way. A subclass that inherits {@code publish}, or overrides it and calls {@code super.publish}, keeps that frame.
 *
 * <p><b>What it rests on</b> (named in {@code ENVIRONMENT.md} beside the lift): the one bridge class Spring Boot installs;
 * no override of {@code publish} that does not call it; no hand-over to another thread before the redacting appender.
 *
 * <p><b>Fail closed.</b> {@link #cameThroughBridge} is the one guarded call the floor and the appender share: getting the
 * walker and walking are both inside it, and if anything throws, the answer is "through the bridge", so the event is
 * refused. Plain class with no Spring dependency, as the rest of this package.
 */
final class BridgeRoute {

    static final String BRIDGE_CLASS = "org.slf4j.bridge.SLF4JBridgeHandler";
    static final String BRIDGE_METHOD = "publish";

    /** A look at the current call: true if it came through the bridge. May throw; use {@link #cameThroughBridge}. */
    @FunctionalInterface
    interface Check {
        boolean throughBridge() throws Exception;
    }

    /** The real check: the JDK's {@link StackWalker} (obtained inside the check), looking for the bridge's frame. */
    static final Check STACK = () -> StackWalker.getInstance()
            .walk(frames -> frames.anyMatch(
                    frame -> BRIDGE_CLASS.equals(frame.getClassName()) && BRIDGE_METHOD.equals(frame.getMethodName())));

    private BridgeRoute() {}

    /**
     * The one guarded call: {@code check}'s answer, or {@code true} (refuse) if it throws anything, an {@link Error}
     * included.
     */
    static boolean cameThroughBridge(Check check) {
        try {
            return check.throughBridge();
        } catch (Throwable failure) {
            return true;
        }
    }
}
