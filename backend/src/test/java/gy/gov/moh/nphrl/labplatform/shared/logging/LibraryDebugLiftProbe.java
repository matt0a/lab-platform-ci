package gy.gov.moh.nphrl.labplatform.shared.logging;

import gy.gov.moh.nphrl.labplatform.shared.logging.SyntheticMarkers.Marker;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * The child JVM's main class for {@code LibraryDebugLiftIT} (plan M2.6f): a bare Spring Boot start (logging initialised
 * by Spring Boot as at production startup, no beans, no configuration files), then one line of each kind the test looks
 * for, on library loggers and on one of the application's, then {@link SyntheticMarkers#LIFT_PROBE_DONE}. The
 * command-line arguments are handed to Spring Boot (the log levels); no marker is among them (Amendment 14, correction
 * 2: every marker is a registry constant, written here, never passed). All values are synthetic.
 */
@MarkerBoundary
public final class LibraryDebugLiftProbe {

    /** A library logger a developer raises, with its DEBUG and TRACE marker. */
    record Liftable(String logger, Marker debug, Marker trace) {}

    /** A logger on (or under) the deny-list, with its DEBUG marker, logged through SLF4J. */
    record Denied(String logger, Marker debug) {}

    /**
     * A record logged through {@code java.util.logging}: at FINE (DEBUG), as Tomcat logs, or at FINER, what Tomcat's
     * JULI ({@code DirectJDKLog.trace}), AspectJ's default trace and JBoss Logging's JDK provider send for a TRACE line,
     * and what {@code jul-to-slf4j}'s bridge hands to logback as DEBUG (Amendment 14, correction 1).
     */
    record JulProbe(String logger, Marker marker, boolean finer) {}

    /** The three library loggers a developer raises. */
    static final List<Liftable> LIFTABLE = List.of(
            new Liftable("org.hibernate.SQL", SyntheticMarkers.LIFT_DEBUG_SQL, SyntheticMarkers.LIFT_TRACE_SQL),
            new Liftable(
                    "org.springframework.security.web.FilterChainProxy",
                    SyntheticMarkers.LIFT_DEBUG_CHAIN,
                    SyntheticMarkers.LIFT_TRACE_CHAIN),
            new Liftable(
                    "com.example.invented.library.Reporter",
                    SyntheticMarkers.LIFT_DEBUG_INVENTED,
                    SyntheticMarkers.LIFT_TRACE_INVENTED));

    /** Spring MVC's package of the two body processors. */
    static final String MVC = "org.springframework.web.servlet.mvc.method.annotation.";

    static final List<Denied> DENIED = List.of(
            new Denied("org.hibernate.orm.core", SyntheticMarkers.LIFT_DENIED_CORE),
            new Denied("org.hibernate.orm.resource.registry", SyntheticMarkers.LIFT_DENIED_REGISTRY),
            new Denied("org.postgresql.Driver", SyntheticMarkers.LIFT_DENIED_DRIVER),
            new Denied(MVC + "RequestResponseBodyMethodProcessor", SyntheticMarkers.LIFT_DENIED_BODY),
            new Denied(MVC + "HttpEntityMethodProcessor", SyntheticMarkers.LIFT_DENIED_ENTITY),
            new Denied(MVC + "RequestPartMethodArgumentResolver", SyntheticMarkers.LIFT_DENIED_PART));

    /** The invented library logger of the route rule, not on the deny-list. */
    static final String JUL_TRACER = "com.example.invented.library.JulTracer";

    /**
     * Records logged through {@code java.util.logging}, each with its own marker: ALL ABSENT under the lift (Amendment
     * 14, correction 1: nothing below INFO passes from that route, whatever the logger's name), ALL PRESENT under the
     * unprotected configuration. Tomcat's (by the names Tomcat logs under; correction 5's three at FINE, the three trace
     * lines at FINER), the invented logger's, and real logger names of other sources of the route: Angus Activation's
     * {@code LogSupport}, AspectJ's default trace, the JDK's XML signature and HTTP client.
     */
    static final List<JulProbe> JUL_PROBES = List.of(
            new JulProbe("org.apache.catalina.connector.Request", SyntheticMarkers.LIFT_JUL_REQUEST, false),
            new JulProbe("org.apache.tomcat.util.http.Parameters", SyntheticMarkers.LIFT_JUL_PARAMETERS, false),
            new JulProbe(
                    "org.apache.catalina.core.ContainerBase.[Tomcat].[localhost].[/]",
                    SyntheticMarkers.LIFT_JUL_CONTAINER,
                    false),
            new JulProbe("org.apache.coyote.http11.Http11InputBuffer", SyntheticMarkers.LIFT_JUL_INPUT_BUFFER, true),
            new JulProbe("org.apache.tomcat.util.http.Rfc6265CookieProcessor", SyntheticMarkers.LIFT_JUL_COOKIE, true),
            new JulProbe("org.apache.catalina.connector.CoyoteAdapter", SyntheticMarkers.LIFT_JUL_ADAPTER, true),
            new JulProbe(JUL_TRACER, SyntheticMarkers.LIFT_JUL_INVENTED_FINE, false),
            new JulProbe(JUL_TRACER, SyntheticMarkers.LIFT_JUL_INVENTED_FINER, true),
            new JulProbe("angus.activation", SyntheticMarkers.LIFT_JUL_ANGUS_FINE, false),
            new JulProbe("angus.activation", SyntheticMarkers.LIFT_JUL_ANGUS_FINER, true),
            new JulProbe("org.aspectj.weaver.Probe", SyntheticMarkers.LIFT_JUL_ASPECTJ_FINE, false),
            new JulProbe("org.aspectj.weaver.Probe", SyntheticMarkers.LIFT_JUL_ASPECTJ_FINER, true),
            new JulProbe("org.jcp.xml.dsig.internal.dom.Probe", SyntheticMarkers.LIFT_JUL_DSIG_FINE, false),
            new JulProbe("org.jcp.xml.dsig.internal.dom.Probe", SyntheticMarkers.LIFT_JUL_DSIG_FINER, true),
            new JulProbe("sun.net.www.protocol.http.HttpURLConnection", SyntheticMarkers.LIFT_JUL_HTTP_FINE, false),
            new JulProbe("sun.net.www.protocol.http.HttpURLConnection", SyntheticMarkers.LIFT_JUL_HTTP_FINER, true));

    /**
     * The FINER record on the invented logger: in the unprotected configuration it is printed on a line at DEBUG, which
     * states the bridge's mapping (FINER to DEBUG; only FINEST and below become TRACE) as a test. The same registry
     * constant as the record's own (one constant, used by the record and by the test).
     */
    static final Marker MAPPING_MARKER = SyntheticMarkers.LIFT_JUL_INVENTED_FINER;

    static final String INVENTED = "com.example.invented.library.Reporter";

    private LibraryDebugLiftProbe() {}

    public static void main(String[] args) {
        SpringApplication application = new SpringApplication(Bare.class);
        application.setWebApplicationType(WebApplicationType.NONE);
        application.setRegisterShutdownHook(false);
        try (ConfigurableApplicationContext context = application.run(args)) {
            for (Liftable liftable : LIFTABLE) {
                Logger logger = LoggerFactory.getLogger(liftable.logger());
                logger.debug(liftable.debug().boundaryText());
                logger.trace(liftable.trace().boundaryText());
            }
            for (Denied denied : DENIED) {
                LoggerFactory.getLogger(denied.logger()).debug(denied.debug().boundaryText());
            }
            for (JulProbe probe : JUL_PROBES) {
                java.util.logging.Logger jul = java.util.logging.Logger.getLogger(probe.logger());
                if (probe.finer()) {
                    jul.finer(probe.marker().boundaryText());
                } else {
                    jul.fine(probe.marker().boundaryText());
                }
            }
            Logger invented = LoggerFactory.getLogger(INVENTED);
            // The identifiers as parameters of a DEBUG line: the line keeps its words, the identifiers are scrubbed.
            invented.debug(
                    "{} record {} in sample {}",
                    SyntheticMarkers.LIFT_IDENTIFIERS.boundaryText(),
                    SyntheticMarkers.IdentifierShaped.PATIENT.boundaryText(),
                    SyntheticMarkers.IdentifierShaped.ACCESSION.boundaryText());
            invented.debug(
                    SyntheticMarkers.LIFT_THROWABLE.boundaryText(),
                    new IllegalStateException(SyntheticMarkers.LIFT_HIDDEN_VALUES.boundaryText()));
            // Shaped like JdbcTemplate's DEBUG line for an ignored SQL warning (Spring 7.0.10), whose message part is
            // the warning's text. Its free text is the accepted exposure under a lift.
            LoggerFactory.getLogger("org.springframework.jdbc.core.JdbcTemplate")
                    .debug(
                            "SQLWarning ignored: SQL state '01000', error code '0', message [{}]",
                            SyntheticMarkers.LIFT_EXPOSED_VALUES.boundaryText());
            LoggerFactory.getLogger("gy.gov.moh.nphrl.labplatform.LiftProbe")
                    .debug(SyntheticMarkers.LIFT_APPLICATION_DEBUG.boundaryText());
        }
        System.out.println(SyntheticMarkers.LIFT_PROBE_DONE.boundaryText());
    }

    /**
     * No beans: only Spring Boot's start (environment, logging) runs. Deliberately not annotated as a configuration, so
     * that the component scan of the application's own test contexts never picks it up.
     */
    static class Bare {}
}
