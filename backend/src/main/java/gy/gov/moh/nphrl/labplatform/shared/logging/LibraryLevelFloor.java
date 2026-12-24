package gy.gov.moh.nphrl.labplatform.shared.logging;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.turbo.TurboFilter;
import ch.qos.logback.core.spi.FilterReply;
import java.util.List;
import java.util.Objects;
import java.util.function.Predicate;
import org.slf4j.Marker;

/**
 * No library line below INFO (plan M2.6b, Amendment 13, measure 3): a turbo filter that denies an event below INFO
 * unless its logger's name is {@value #APPLICATION_PACKAGE} or starts with it and a dot (a name such as
 * {@code gy.gov.moh.nphrl.labplatformExternal} is a library's). It is consulted before an event exists, whatever levels
 * are configured or raised, so a library that asks whether DEBUG is on is told no and does not build its text. A library
 * that logs through {@code java.util.logging} may build its text first; it is refused when the bridge hands it over.
 *
 * <p>{@link RedactingAppender} drops such an event as well, should one arrive, by the same test ({@link #refuses}).
 *
 * <p><b>The developer's lift (plan M2.6f, Amendment 14, D191).</b> The filter can be ASKED to lift, by the property
 * {@code lifted} that logback sets from the configuration file ({@code <lifted>true</lifted>}); only the test
 * resources' {@code logback-dev-debug.xml} asks. When logback starts the filter, a filter that was asked looks for the
 * marker class ({@link DevDebugLift#MARKER_CLASS}, in the test sources) by name through its own class loader. Found:
 * this filter instance lets a library's DEBUG pass for as long as it lives, unless the logger is on
 * {@link #DENIED_AT_DEBUG} or under an entry of it, or (Amendment 14, correction 1) the event came through the
 * {@code java.util.logging} bridge ({@link BridgeRoute}), and adds the status WARN {@value DevDebugLift#LIFTED}. Not
 * found: it stays at INFO and adds the status ERROR {@link DevDebugLift#NO_LIFT_IN_THIS_BUILD}, on which Spring Boot
 * stops the start. A library event at TRACE never passes. Under a lift, a library event at DEBUG passes only if its
 * logger is not on the deny-list and it did not come through the {@code java.util.logging} bridge: a record at FINER
 * reaches logback as DEBUG, so a library that logs that way could otherwise send what it calls a trace line as DEBUG; no
 * line below INFO passes from that route. The decision is made once, at {@link #start()}, and does not
 * change afterwards (a later {@code setLifted} has no effect on a started filter); there is no static, no system
 * property, no profile check and no state shared between application contexts.
 *
 * <p>No property or profile of the packaged application switches any of this off: it holds neither the lifting
 * configuration nor the marker. The decision does not depend on the filter having been started (a filter added without
 * {@code start()} is not lifted). Plain class with no Spring dependency: logback creates it from
 * {@code logback-spring.xml} before any application context exists.
 */
public final class LibraryLevelFloor extends TurboFilter {

    /** The application's own package: its loggers, and only they, may log below INFO without a lift. */
    public static final String APPLICATION_PACKAGE = "gy.gov.moh.nphrl.labplatform";

    private static final String APPLICATION_PREFIX = APPLICATION_PACKAGE + ".";

    /** The lowest level a library's event may have. */
    static final Level THRESHOLD = Level.INFO;

    /**
     * Logger categories refused at DEBUG even by a lifted filter (Amendment 14), each with every logger under it: known
     * to print a record's field values or an exception's text at DEBUG in the resolved versions.
     *
     * <ul>
     *   <li>{@code org.hibernate.orm.core}: Hibernate 7.4.13's {@code EntityPrinter} writes the state of every entity
     *       at flush through this category (the class's own name is not the logger's);
     *   <li>{@code org.hibernate.orm.resource.registry}: clean-up failures with the exception's message as text;
     *   <li>{@code org.postgresql}: the driver, everything under it;
     *   <li>{@code RequestResponseBodyMethodProcessor}, {@code HttpEntityMethodProcessor} and (Amendment 14, correction
     *       1) {@code RequestPartMethodArgumentResolver} of Spring MVC: request and response bodies. The three are the
     *       subclasses of {@code AbstractMessageConverterMethodArgumentResolver} in Spring 7.0.10, whose
     *       "Read ... to [...]" line (and the processors' "Writing [...]") is written under the subclass's name;
     *   <li>(Amendment 14, correction 1) all of Tomcat: {@code org.apache.catalina}, {@code org.apache.coyote} and
     *       {@code org.apache.tomcat}. Tomcat logs through {@code java.util.logging}, and its JULI
     *       ({@code DirectJDKLog}) sends what it calls a TRACE line at FINER, which {@code jul-to-slf4j}'s bridge turns
     *       into a DEBUG event (it maps only FINEST and below to TRACE). So under a lift, with the root at TRACE, Tomcat's
     *       trace lines would pass as DEBUG: {@code Http11InputBuffer}'s "Received [<the raw request bytes>]" (the
     *       request line, the {@code Authorization} header, cookies, a small body), {@code Rfc6265CookieProcessor}'s
     *       cookie text, {@code CoyoteAdapter}'s requested session id and path parameters. The three roots replace
     *       correction 5's narrower entries ({@code connector.Request}, {@code util.http.Parameters},
     *       {@code core.ContainerBase}), which they cover. With {@code org.postgresql} (the driver, which also logs
     *       through {@code java.util.logging}), the two families known to print credentials or record values that way
     *       are denied by name as well as by route ({@link BridgeRoute}). The other libraries and JDK classes that log
     *       through {@code java.util.logging} (JAXB, Jakarta and Angus Activation, istack, SnakeYAML, AspectJ's default
     *       trace, JBoss Logging's JDK provider, the JDK's own loggers) are not listed: the route rule covers them.
     *   <li>(Amendment 14, correction 2: lines that print the process's settings wholesale, or a client's whole
     *       exchange) {@code org.hibernate.orm.factory}: Hibernate 7.4.13's {@code SessionFactoryLogging} writes at
     *       DEBUG {@code HHH90020001: Instantiating factory [...] with settings: {...}}, every system property among the
     *       settings ({@code MergedSettings} puts {@code Environment.getProperties()} in), the whole command line
     *       ({@code sun.java.command}) included; the logger's other DEBUG lines print only the factory's UUID.
     *   <li>{@code org.springframework.boot.env}: {@code YamlProcessor} writes a whole YAML document at DEBUG on
     *       {@code OriginTrackedYamlLoader}'s logger when a second application starts in the same JVM (Spring Boot's
     *       start-up suppression applies only to the first); and the package's property sources ({@code .env}'s, the
     *       configuration files', the configuration tree's) print every property in {@code toString()} when their
     *       class's DEBUG is on.
     *   <li>{@code org.apache.hc} and {@code com.github.dockerjava.zerodep.shaded.org.apache.hc}: Apache HttpClient's
     *       wire and header logs ({@code org.apache.hc.client5.http.wire}, {@code …http.headers}, the HTTP/2 frame
     *       payloads) print every header and body of an exchange, a registry's credentials in {@code X-Registry-Auth}
     *       included; the Docker client's shaded copy (docker-java-transport-zerodep 3.7.1, on a lifted start's class
     *       path through Testcontainers) logs under those unshaded names, and its own classes (connection management,
     *       authentication, {@code GGSSchemeBase}'s token line) under the shaded root.
     *   <li>{@code org.springframework.boot.devtools.livereload}: LiveReload's {@code Connection} writes a browser's
     *       whole request header at DEBUG, cookies included. Off by default in devtools 4.1.2 and deprecated; denied as
     *       cheap cover.
     * </ul>
     *
     * The step's first task, a lifted development run (as worded by correction 5, C1: one sign-in and one request that
     * carries the issued bearer token, with {@code org.springframework.security} at DEBUG, besides the other actions
     * Amendment 14 names), adds any other category that printed the token, a password, a session id or a field's value,
     * or names it as accepted with its reason; the list can miss a line (Amendment 14, "What this does not prove").
     */
    static final List<String> DENIED_AT_DEBUG = List.of(
            "org.hibernate.orm.core",
            "org.hibernate.orm.resource.registry",
            "org.postgresql",
            "org.springframework.web.servlet.mvc.method.annotation.RequestResponseBodyMethodProcessor",
            "org.springframework.web.servlet.mvc.method.annotation.HttpEntityMethodProcessor",
            "org.springframework.web.servlet.mvc.method.annotation.RequestPartMethodArgumentResolver",
            "org.apache.catalina",
            "org.apache.coyote",
            "org.apache.tomcat",
            "org.hibernate.orm.factory",
            "org.springframework.boot.env",
            "org.apache.hc",
            "com.github.dockerjava.zerodep.shaded.org.apache.hc",
            "org.springframework.boot.devtools.livereload");

    private final Predicate<ClassLoader> markerLookup;
    private final BridgeRoute.Check route;
    private boolean liftAsked;
    private volatile Boolean decision;

    /** The filter logback creates: the real look-up of the marker class and the real check of the route. */
    public LibraryLevelFloor() {
        this(DevDebugLift.MARKER_VISIBLE);
    }

    /** The seam for the unit tests: another look-up of the marker class. */
    LibraryLevelFloor(Predicate<ClassLoader> markerLookup) {
        this(markerLookup, BridgeRoute.STACK);
    }

    /** The seam for the unit tests of the route rule: another check of the route (one that throws, for example). */
    LibraryLevelFloor(Predicate<ClassLoader> markerLookup, BridgeRoute.Check route) {
        this.markerLookup = Objects.requireNonNull(markerLookup, "markerLookup");
        this.route = Objects.requireNonNull(route, "route");
    }

    /** Asks for the lift (logback sets it from {@code <lifted>}); has no effect once the filter has started. */
    public void setLifted(boolean lifted) {
        if (decision == null) {
            this.liftAsked = lifted;
        }
    }

    /** Makes the decision, once: lifted only if asked and the marker is visible through this class's loader. */
    @Override
    public void start() {
        if (decision == null) {
            boolean granted = DevDebugLift.granted(liftAsked, markerLookup, LibraryLevelFloor.class.getClassLoader());
            decision = granted;
            if (granted) {
                addWarn(DevDebugLift.LIFTED);
            } else if (liftAsked) {
                addError(DevDebugLift.NO_LIFT_IN_THIS_BUILD);
            }
        }
        super.start();
    }

    /** True if this filter decided, when it started, to let a library's DEBUG pass. */
    boolean isLifted() {
        return Boolean.TRUE.equals(decision);
    }

    @Override
    public FilterReply decide(Marker marker, Logger logger, Level level, String format, Object[] params, Throwable t) {
        return refuses(logger == null ? null : logger.getName(), level, isLifted(), route)
                ? FilterReply.DENY
                : FilterReply.NEUTRAL;
    }

    /** True if an event at {@code level} on {@code loggerName} is below INFO and not the application's own. */
    static boolean refuses(String loggerName, Level level) {
        return refuses(loggerName, level, false, BridgeRoute.STACK);
    }

    /**
     * True if an event at {@code level} on {@code loggerName} is refused: below INFO and not the application's own,
     * except, when {@code lifted}, a DEBUG event of a logger that is not on {@link #DENIED_AT_DEBUG} nor under an entry
     * of it, and that did not come through the {@code java.util.logging} bridge (Amendment 14, correction 1). A library
     * event at TRACE is refused whatever {@code lifted} is. {@code route} is consulted only in that last case (a library
     * logger, DEBUG, lifted, not denied), so without a lift nothing is walked; if it throws, the event is refused.
     */
    static boolean refuses(String loggerName, Level level, boolean lifted, BridgeRoute.Check route) {
        if (level == null || level.isGreaterOrEqual(THRESHOLD) || isApplicationLogger(loggerName)) {
            return false;
        }
        if (!lifted || !level.isGreaterOrEqual(Level.DEBUG)) {
            return true;
        }
        if (deniedAtDebug(loggerName)) {
            return true;
        }
        return BridgeRoute.cameThroughBridge(route);
    }

    /** True for a name on {@link #DENIED_AT_DEBUG}, or one that starts with an entry and a dot; true for null. */
    static boolean deniedAtDebug(String loggerName) {
        if (loggerName == null) {
            return true;
        }
        for (String denied : DENIED_AT_DEBUG) {
            if (loggerName.equals(denied) || loggerName.startsWith(denied + ".")) {
                return true;
            }
        }
        return false;
    }

    /** True for {@value #APPLICATION_PACKAGE} itself and for a name that starts with it and a dot. */
    static boolean isApplicationLogger(String loggerName) {
        return loggerName != null
                && (loggerName.equals(APPLICATION_PACKAGE) || loggerName.startsWith(APPLICATION_PREFIX));
    }
}
