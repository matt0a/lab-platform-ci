package gy.gov.moh.nphrl.labplatform.shared.logging;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.LoggingEvent;
import ch.qos.logback.classic.util.LogbackMDCAdapter;
import ch.qos.logback.core.read.ListAppender;
import gy.gov.moh.nphrl.labplatform.LabPlatformApplication;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.LogRecord;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestReporter;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.bridge.SLF4JBridgeHandler;

/**
 * {@link LibraryLevelFloor} (plan M2.6b, Amendment 13, measure 3) in a logback context of its own, with the root logger
 * and every parent of each logger at TRACE: below INFO only the application's own loggers are enabled; INFO, WARN and
 * ERROR pass for every logger; {@link RedactingAppender} drops by the same test. A {@code java.util.logging} record at
 * FINEST, handed over by the bridge, is refused; whether its parameter was formatted on the way (the boundary of
 * measure 3) is recorded, not asserted.
 */
class LibraryLevelFloorTest {

    static final List<String> LIBRARIES = List.of(
            "org.hibernate.SQL",
            "org.postgresql.core.v3.QueryExecutorImpl",
            "org.springframework.jdbc.core.JdbcTemplate",
            "com.example.invented.library.Reporter",
            "gy.gov.moh.nphrl.labplatformExternal.X");

    static final List<String> APPLICATION =
            List.of("gy.gov.moh.nphrl.labplatform", "gy.gov.moh.nphrl.labplatform.results.internal.ResultService");

    private final LoggerContext context = new LoggerContext();
    private final ListAppender<ILoggingEvent> written = new ListAppender<>();

    LibraryLevelFloorTest() {
        context.setName("floor-test");
        context.setMDCAdapter(new LogbackMDCAdapter());
        LibraryLevelFloor floor = new LibraryLevelFloor();
        floor.setContext(context);
        floor.start();
        context.addTurboFilter(floor);
        written.setContext(context);
        written.start();
        Logger root = context.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
        root.setLevel(Level.TRACE);
        root.addAppender(written);
        for (String name : concat(LIBRARIES, APPLICATION)) {
            atTraceWithEveryParent(name);
        }
    }

    @AfterEach
    void stop() {
        context.stop();
    }

    @Test
    void theApplicationPackageIsTheApplicationsPackage() {
        assertThat(LibraryLevelFloor.APPLICATION_PACKAGE).isEqualTo(LabPlatformApplication.class.getPackageName());
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "org.hibernate.SQL",
                "org.postgresql.core.v3.QueryExecutorImpl",
                "org.springframework.jdbc.core.JdbcTemplate",
                "com.example.invented.library.Reporter",
                "gy.gov.moh.nphrl.labplatformExternal.X"
            })
    void aLibraryLoggerIsNeitherDebugNorTraceEnabledWhateverItsLevel(String name) {
        Logger logger = context.getLogger(name);
        // Not vacuous: the logger and every parent of it are at TRACE.
        assertThat(logger.getEffectiveLevel()).isEqualTo(Level.TRACE);

        assertThat(logger.isDebugEnabled()).as("%s debug", name).isFalse();
        assertThat(logger.isTraceEnabled()).as("%s trace", name).isFalse();
        logger.debug("debug line");
        logger.trace("trace line");
        logger.atDebug().log("fluent debug line");
        assertThat(written.list).as("nothing below INFO written").isEmpty();

        assertInfoWarnAndErrorPass(logger);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {"gy.gov.moh.nphrl.labplatform", "gy.gov.moh.nphrl.labplatform.results.internal.ResultService"})
    void theApplicationsLoggersAreDebugAndTraceEnabled(String name) {
        Logger logger = context.getLogger(name);

        assertThat(logger.isDebugEnabled()).as("%s debug", name).isTrue();
        assertThat(logger.isTraceEnabled()).as("%s trace", name).isTrue();
        logger.debug("debug line");
        logger.trace("trace line");
        assertThat(written.list).extracting(ILoggingEvent::getLevel).containsExactly(Level.DEBUG, Level.TRACE);

        written.list.clear();
        assertInfoWarnAndErrorPass(logger);
    }

    @Test
    void theNameTestKeepsThePackageBoundary() {
        assertThat(LibraryLevelFloor.isApplicationLogger("gy.gov.moh.nphrl.labplatform"))
                .isTrue();
        assertThat(LibraryLevelFloor.isApplicationLogger("gy.gov.moh.nphrl.labplatform.x.Y"))
                .isTrue();
        assertThat(LibraryLevelFloor.isApplicationLogger("gy.gov.moh.nphrl.labplatformExternal.X"))
                .isFalse();
        assertThat(LibraryLevelFloor.isApplicationLogger("gy.gov.moh.nphrl.labplatformExternal"))
                .isFalse();
        assertThat(LibraryLevelFloor.isApplicationLogger("gy.gov.moh.nphrl")).isFalse();
        assertThat(LibraryLevelFloor.isApplicationLogger("x.gy.gov.moh.nphrl.labplatform.Y"))
                .isFalse();
        assertThat(LibraryLevelFloor.isApplicationLogger(org.slf4j.Logger.ROOT_LOGGER_NAME))
                .isFalse();
        assertThat(LibraryLevelFloor.isApplicationLogger(null)).isFalse();
    }

    @Test
    void theAppendersOwnDropMakesTheSameDistinction() {
        ListAppender<ILoggingEvent> behind = new ListAppender<>();
        behind.setContext(context);
        behind.start();
        RedactingAppender redacting = new RedactingAppender();
        redacting.setContext(context);
        redacting.setName("REDACTING");
        redacting.addAppender(behind);
        redacting.start();
        List<Level> levels = List.of(Level.TRACE, Level.DEBUG, Level.INFO, Level.WARN, Level.ERROR);

        for (String name : concat(LIBRARIES, APPLICATION)) {
            for (Level level : levels) {
                behind.list.clear();
                // Handed straight to the appender, as an event that got past the turbo filter would be.
                redacting.doAppend(new LoggingEvent("fqcn", context.getLogger(name), level, "event", null, null));

                boolean library = LIBRARIES.contains(name);
                boolean expected = !library || level.isGreaterOrEqual(Level.INFO);
                assertThat(behind.list).as("%s at %s handed on", name, level).hasSize(expected ? 1 : 0);
            }
        }
        redacting.stop();
    }

    /**
     * Correction 3: the copy hands the logger's name on scrubbed, but the floor and the appender's own drop test the
     * ORIGINAL name, so an application logger whose name ends in an identifier shape is still the application's.
     */
    @Test
    void anApplicationLoggerWhoseNameEndsInAnIdentifierShapeStillPasses() {
        String name = "gy.gov.moh.nphrl.labplatform.results.internal.P-7F3K9Q";
        atTraceWithEveryParent(name);
        Logger logger = context.getLogger(name);

        assertThat(logger.isDebugEnabled()).as("the floor").isTrue();
        logger.debug("debug line");
        assertThat(written.list).extracting(ILoggingEvent::getLevel).containsExactly(Level.DEBUG);

        ListAppender<ILoggingEvent> behind = new ListAppender<>();
        behind.setContext(context);
        behind.start();
        RedactingAppender redacting = new RedactingAppender();
        redacting.setContext(context);
        redacting.setName("REDACTING");
        redacting.addAppender(behind);
        redacting.start();
        redacting.doAppend(new LoggingEvent("fqcn", logger, Level.DEBUG, "event", null, null));

        assertThat(behind.list)
                .as("the appender's drop")
                .singleElement()
                .satisfies(copy -> assertThat(copy.getLoggerName())
                        .isEqualTo("gy.gov.moh.nphrl.labplatform.results.internal." + IdentifierScrubber.PATIENT_CODE));
        redacting.stop();
    }

    @Test
    void aJulRecordAtFinestIsRefusedWhenTheBridgeHandsItOver(TestReporter reporter) {
        String name = "org.postgresql.core.v3.QueryExecutorImpl";
        java.util.logging.Logger jul = java.util.logging.Logger.getLogger(name);
        java.util.logging.Level levelBefore = jul.getLevel();
        boolean parentHandlersBefore = jul.getUseParentHandlers();
        ContextBridge bridge = new ContextBridge(context);
        Counted parameter = new Counted();
        try {
            // The JUL logger's level raised, as Spring Boot's level propagation does when the logback level is raised.
            jul.setLevel(java.util.logging.Level.FINEST);
            jul.setUseParentHandlers(false);
            jul.addHandler(bridge);
            assertThat(jul.isLoggable(java.util.logging.Level.FINEST)).isTrue();

            jul.log(java.util.logging.Level.FINEST, "FE=> Bind value {0}", parameter);
            assertThat(written.list).as("nothing written for the FINEST record").isEmpty();

            // Not vacuous: a SEVERE record on the same logger passes the floor and is written.
            jul.log(java.util.logging.Level.SEVERE, "a severe record");
            assertThat(written.list).singleElement().satisfies(event -> {
                assertThat(event.getLoggerName()).isEqualTo(name);
                assertThat(event.getLevel()).isEqualTo(Level.ERROR);
            });
        } finally {
            jul.removeHandler(bridge);
            jul.setUseParentHandlers(parentHandlersBefore);
            jul.setLevel(levelBefore);
        }
        // The boundary of measure 3, recorded and not asserted: the bridge formats a record's parameters before logback
        // can refuse it, so a library logging through java.util.logging may BUILD such a text; nothing of it is
        // written.
        reporter.publishEntry(
                "parameter of the refused FINEST record formatted upstream", String.valueOf(parameter.calls.get() > 0));
    }

    // ---- The developer's lift (plan M2.6f, Amendment 14), through the seam ----

    /** Library loggers a developer raises; DEBUG passes them under a granted lift. */
    static final List<String> LIFTABLE = List.of(
            "org.hibernate.SQL",
            "org.springframework.security.web.FilterChainProxy",
            "com.example.invented.library.Reporter");

    /** Each deny-list entry and a name under it: refused at DEBUG even under a granted lift. */
    static final List<String> DENIED = List.of(
            "org.hibernate.orm.core",
            "org.hibernate.orm.core.EntityPrinter",
            "org.hibernate.orm.resource.registry",
            "org.hibernate.orm.resource.registry.Statement",
            "org.postgresql",
            "org.postgresql.Driver",
            "org.springframework.web.servlet.mvc.method.annotation.RequestResponseBodyMethodProcessor",
            "org.springframework.web.servlet.mvc.method.annotation.RequestResponseBodyMethodProcessor.x",
            "org.springframework.web.servlet.mvc.method.annotation.HttpEntityMethodProcessor",
            "org.springframework.web.servlet.mvc.method.annotation.HttpEntityMethodProcessor.x",
            // Amendment 14, correction 1: the third body processor.
            "org.springframework.web.servlet.mvc.method.annotation.RequestPartMethodArgumentResolver",
            "org.springframework.web.servlet.mvc.method.annotation.RequestPartMethodArgumentResolver.x",
            // Amendment 14, correction 1: all of Tomcat, each root with real loggers under it, named as Tomcat names
            // them (the class name; a container's name after ContainerBase's). Correction 5's three are among them.
            "org.apache.catalina",
            "org.apache.catalina.connector.CoyoteAdapter",
            "org.apache.catalina.connector.Request",
            "org.apache.catalina.core.ContainerBase.[Tomcat].[localhost].[/]",
            "org.apache.coyote",
            "org.apache.coyote.http11.Http11InputBuffer",
            "org.apache.tomcat",
            "org.apache.tomcat.util.http.Rfc6265CookieProcessor",
            "org.apache.tomcat.util.http.Parameters",
            // Amendment 14, correction 2: the lines that print the process's settings wholesale, or a client's whole
            // exchange, each root with a name under it (real ones where the libraries have them).
            "org.hibernate.orm.factory",
            "org.hibernate.orm.factory.Probe",
            "org.springframework.boot.env",
            "org.springframework.boot.env.OriginTrackedYamlLoader",
            "org.apache.hc",
            "org.apache.hc.client5.http.wire",
            "org.apache.hc.client5.http.headers",
            "com.github.dockerjava.zerodep.shaded.org.apache.hc",
            "com.github.dockerjava.zerodep.shaded.org.apache.hc.client5.http.impl.auth.GGSSchemeBase",
            "org.springframework.boot.devtools.livereload",
            "org.springframework.boot.devtools.livereload.Connection");

    /**
     * Amendment 14, correction 2: near-misses of its five entries, which stay lifted (the package boundary, a sibling,
     * a shorter name). {@code org.hibernate.SQL}, the line a developer wants, is in {@link #LIFTABLE}.
     */
    static final List<String> NEAR_MISSES = List.of(
            "org.hibernate.orm.factoryx",
            "org.hibernate.orm.facto",
            "org.apache.hcx",
            "com.github.dockerjava.zerodep.shaded.org.apache.hcx",
            "org.springframework.boot.envx",
            "org.springframework.boot.context.config.ConfigDataEnvironment",
            "org.springframework.boot.devtools.restart.Restarter");

    /** A logback context of its own with a floor asked to lift or not, and a look-up that finds the marker or not. */
    private static final class Lifted implements AutoCloseable {

        final LoggerContext context = new LoggerContext();
        final ListAppender<ILoggingEvent> written = new ListAppender<>();
        final LibraryLevelFloor floor;

        Lifted(boolean asked, boolean markerFound) {
            this(asked, markerFound, BridgeRoute.STACK);
        }

        Lifted(boolean asked, boolean markerFound, BridgeRoute.Check route) {
            context.setName("lift-test");
            context.setMDCAdapter(new LogbackMDCAdapter());
            floor = new LibraryLevelFloor(loader -> markerFound, route);
            floor.setContext(context);
            floor.setLifted(asked);
            floor.start();
            context.addTurboFilter(floor);
            written.setContext(context);
            written.start();
            Logger root = context.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
            root.setLevel(Level.TRACE);
            root.addAppender(written);
        }

        Logger atTrace(String name) {
            String[] parts = name.split("\\.");
            StringBuilder prefix = new StringBuilder();
            for (String part : parts) {
                prefix.append(prefix.isEmpty() ? "" : ".").append(part);
                context.getLogger(prefix.toString()).setLevel(Level.TRACE);
            }
            return context.getLogger(name);
        }

        List<String> statuses(int level) {
            return context.getStatusManager().getCopyOfStatusList().stream()
                    .filter(status -> status.getLevel() == level)
                    .map(ch.qos.logback.core.status.Status::getMessage)
                    .toList();
        }

        @Override
        public void close() {
            context.stop();
        }
    }

    @Test
    void askedToLiftWithTheMarkerFoundDebugPassesTraceAndTheDenyListDoNot() {
        try (Lifted lifted = new Lifted(true, true)) {
            assertThat(lifted.floor.isLifted()).isTrue();
            for (String name : LIFTABLE) {
                Logger logger = lifted.atTrace(name);
                assertThat(logger.isDebugEnabled()).as("%s debug", name).isTrue();
                assertThat(logger.isTraceEnabled()).as("%s trace", name).isFalse();
                lifted.written.list.clear();
                logger.debug("debug line");
                logger.trace("trace line");
                assertThat(lifted.written.list)
                        .as(name)
                        .extracting(ILoggingEvent::getLevel)
                        .containsExactly(Level.DEBUG);
            }
            for (String name : DENIED) {
                Logger logger = lifted.atTrace(name);
                assertThat(logger.isDebugEnabled())
                        .as("%s debug (deny-list)", name)
                        .isFalse();
                assertThat(logger.isTraceEnabled()).as("%s trace", name).isFalse();
            }
            // A name that only starts like an entry is not under it.
            assertThat(lifted.atTrace("org.postgresqlx.Driver").isDebugEnabled())
                    .isTrue();
            // Amendment 14, correction 1: near-misses of the Tomcat roots stay lifted (the package boundary), and so
            // does a sibling under org.apache. (Correction 5's near-miss, connector.RequestFacade, is now under the
            // org.apache.catalina root and so denied.)
            for (String nearMiss : List.of(
                    "org.apache.catalinax.Thing",
                    "org.apache.coyotex.Thing",
                    "org.apache.tomcatx.Thing",
                    "org.apache.commons.compress.archivers.Lister")) {
                assertThat(lifted.atTrace(nearMiss).isDebugEnabled())
                        .as("%s: starts like an entry without the dot, or a sibling under org.apache", nearMiss)
                        .isTrue();
            }
            for (String nearMiss : NEAR_MISSES) {
                Logger logger = lifted.atTrace(nearMiss);
                assertThat(logger.isDebugEnabled())
                        .as("%s: a near-miss of correction 2's entries stays lifted", nearMiss)
                        .isTrue();
                lifted.written.list.clear();
                logger.debug("debug line");
                assertThat(lifted.written.list).as(nearMiss).hasSize(1);
            }
            // The application's own loggers keep DEBUG and TRACE.
            assertThat(lifted.atTrace("gy.gov.moh.nphrl.labplatform.x.Y").isTraceEnabled())
                    .isTrue();
            assertThat(lifted.statuses(ch.qos.logback.core.status.Status.WARN)).contains(DevDebugLift.LIFTED);
            assertThat(lifted.statuses(ch.qos.logback.core.status.Status.ERROR)).isEmpty();
        }
    }

    @Test
    void askedToLiftWithoutTheMarkerStaysAtInfoAndRecordsTheError() {
        try (Lifted lifted = new Lifted(true, false)) {
            assertThat(lifted.floor.isLifted()).isFalse();
            for (String name : LIFTABLE) {
                Logger logger = lifted.atTrace(name);
                assertThat(logger.isDebugEnabled()).as("%s debug", name).isFalse();
                logger.debug("debug line");
            }
            assertThat(lifted.written.list).isEmpty();
            assertThat(lifted.statuses(ch.qos.logback.core.status.Status.ERROR))
                    .containsExactly(DevDebugLift.NO_LIFT_IN_THIS_BUILD);
            assertThat(lifted.statuses(ch.qos.logback.core.status.Status.WARN)).doesNotContain(DevDebugLift.LIFTED);
        }
    }

    @Test
    void notAskedTheMarkerChangesNothing() {
        try (Lifted lifted = new Lifted(false, true)) {
            assertThat(lifted.floor.isLifted()).isFalse();
            for (String name : LIFTABLE) {
                assertThat(lifted.atTrace(name).isDebugEnabled()).as(name).isFalse();
            }
            assertThat(lifted.statuses(ch.qos.logback.core.status.Status.WARN)).doesNotContain(DevDebugLift.LIFTED);
            assertThat(lifted.statuses(ch.qos.logback.core.status.Status.ERROR)).isEmpty();
        }
    }

    @Test
    void theDecisionIsFinalOnceTheFilterHasStarted() {
        try (Lifted lifted = new Lifted(false, true)) {
            lifted.floor.setLifted(true);
            lifted.floor.start();
            assertThat(lifted.floor.isLifted())
                    .as("asked only after it started")
                    .isFalse();
        }
        try (Lifted lifted = new Lifted(true, true)) {
            lifted.floor.setLifted(false);
            assertThat(lifted.floor.isLifted()).as("unasked after it started").isTrue();
        }
    }

    @Test
    void theAppendersDropFollowsTheSameLift() {
        List<Level> levels = List.of(Level.TRACE, Level.DEBUG, Level.INFO);
        for (boolean[] setting : new boolean[][] {{true, true}, {true, false}, {false, true}}) {
            boolean asked = setting[0];
            boolean found = setting[1];
            LoggerContext ownContext = new LoggerContext();
            ownContext.setMDCAdapter(new LogbackMDCAdapter());
            ListAppender<ILoggingEvent> behind = new ListAppender<>();
            behind.setContext(ownContext);
            behind.start();
            RedactingAppender redacting = new RedactingAppender(loader -> found);
            redacting.setContext(ownContext);
            redacting.setName("REDACTING");
            redacting.setLifted(asked);
            redacting.addAppender(behind);
            redacting.start();
            boolean granted = asked && found;
            assertThat(redacting.isLifted()).isEqualTo(granted);
            if (asked && !found) {
                // Amendment 13, correction 5, B9: the appender's own status, at ERROR as the floor's (on an ERROR
                // Spring Boot stops the start; a WARN would only be printed).
                assertThat(ownContext.getStatusManager().getCopyOfStatusList())
                        .as("the appender's status for a lift without the marker")
                        .anySatisfy(status -> {
                            assertThat(status.getMessage()).isEqualTo(DevDebugLift.NO_LIFT_IN_THIS_BUILD);
                            assertThat(status.getLevel()).isEqualTo(ch.qos.logback.core.status.Status.ERROR);
                        });
            }
            for (String name : concat(concat(LIFTABLE, NEAR_MISSES), DENIED)) {
                for (Level level : levels) {
                    behind.list.clear();
                    redacting.doAppend(
                            new LoggingEvent("fqcn", ownContext.getLogger(name), level, "event", null, null));
                    boolean liftable = LIFTABLE.contains(name) || NEAR_MISSES.contains(name);
                    boolean expected = level == Level.INFO || (granted && level == Level.DEBUG && liftable);
                    assertThat(behind.list)
                            .as("asked %s, found %s: %s at %s", asked, found, name, level)
                            .hasSize(expected ? 1 : 0);
                }
            }
            redacting.stop();
            ownContext.stop();
        }
    }

    /**
     * The real look-up: in the test JVM the marker (test sources) is visible to the floor's class loader, so a real
     * floor asked to lift is lifted; through a class loader that holds only the main classes it is not visible.
     */
    @Test
    void theRealLookUpFindsTheMarkerHereAndNotWithoutTheTestClasses() throws Exception {
        assertThat(DevDebugLift.markerVisible(LibraryLevelFloor.class.getClassLoader()))
                .isTrue();
        assertThat(DevDebugLift.MARKER_CLASS).isEqualTo(DevDebugMarker.class.getName());

        java.net.URL mainClasses =
                DevDebugLift.class.getProtectionDomain().getCodeSource().getLocation();
        assertThat(mainClasses.toString()).as("the main classes' location").doesNotContain("test-classes");
        try (java.net.URLClassLoader mainOnly =
                new java.net.URLClassLoader(new java.net.URL[] {mainClasses}, ClassLoader.getPlatformClassLoader())) {
            assertThat(DevDebugLift.markerVisible(mainOnly))
                    .as("the marker without the test classes")
                    .isFalse();
            // Not vacuous: that loader does see the main classes.
            assertThat(Class.forName(DevDebugLift.class.getName(), false, mainOnly))
                    .isNotNull();
        }

        LoggerContext ownContext = new LoggerContext();
        LibraryLevelFloor real = new LibraryLevelFloor();
        real.setContext(ownContext);
        real.setLifted(true);
        real.start();
        assertThat(real.isLifted())
                .as("a real floor asked to lift in the test JVM")
                .isTrue();
        ownContext.stop();
    }

    private void assertInfoWarnAndErrorPass(Logger logger) {
        assertThat(logger.isInfoEnabled()).isTrue();
        assertThat(logger.isWarnEnabled()).isTrue();
        assertThat(logger.isErrorEnabled()).isTrue();
        logger.info("info line");
        logger.warn("warn line");
        logger.error("error line");
        assertThat(written.list)
                .extracting(ILoggingEvent::getLevel)
                .containsExactly(Level.INFO, Level.WARN, Level.ERROR);
    }

    /** The logger and each of its parents at TRACE. */
    private void atTraceWithEveryParent(String name) {
        String[] parts = name.split("\\.");
        StringBuilder prefix = new StringBuilder();
        for (String part : parts) {
            prefix.append(prefix.isEmpty() ? "" : ".").append(part);
            context.getLogger(prefix.toString()).setLevel(Level.TRACE);
        }
    }

    private static List<String> concat(List<String> first, List<String> second) {
        return java.util.stream.Stream.concat(first.stream(), second.stream()).toList();
    }

    /** The bridge Spring Boot installs, handing records to this test's own logback context. */
    // ---- The route rule under a lift (Amendment 14, correction 1) ----

    /** An invented library logger, not on the deny-list: the route alone decides for it. */
    static final String JUL_TRACER = "com.example.invented.library.JulTracer";

    /**
     * The floor, lifted, in a context with the bridge installed: a record logged through {@code java.util.logging} at
     * FINE and at FINER (both reach logback as DEBUG) is refused; the same logger's DEBUG through SLF4J passes; an INFO
     * record through the bridge passes (the route rule is about lines below INFO only).
     */
    @Test
    void aLiftedFloorRefusesWhatComesThroughTheJavaUtilLoggingBridgeAndPassesSlf4j() {
        try (Lifted lifted = new Lifted(true, true);
                JulThroughBridge jul = new JulThroughBridge(JUL_TRACER, lifted.context)) {
            Logger slf4j = lifted.atTrace(JUL_TRACER);
            assertThat(lifted.floor.isLifted()).isTrue();

            jul.logger.fine("fine through the bridge");
            jul.logger.finer("finer through the bridge");
            assertThat(lifted.written.list)
                    .as("FINE and FINER through the bridge")
                    .isEmpty();

            slf4j.debug("debug through slf4j");
            jul.logger.info("info through the bridge");
            assertThat(lifted.written.list)
                    .extracting(ILoggingEvent::getFormattedMessage, ILoggingEvent::getLevel)
                    .containsExactly(
                            org.assertj.core.groups.Tuple.tuple("debug through slf4j", Level.DEBUG),
                            org.assertj.core.groups.Tuple.tuple("info through the bridge", Level.INFO));
        }
    }

    /** The same through the appender's own drop alone: a context of its own, no floor. */
    @Test
    void theAppendersDropAloneRefusesWhatComesThroughTheJavaUtilLoggingBridge() {
        LoggerContext ownContext = new LoggerContext();
        ownContext.setMDCAdapter(new LogbackMDCAdapter());
        ListAppender<ILoggingEvent> behind = new ListAppender<>();
        behind.setContext(ownContext);
        behind.start();
        RedactingAppender redacting = new RedactingAppender(loader -> true);
        redacting.setContext(ownContext);
        redacting.setName("REDACTING");
        redacting.setLifted(true);
        redacting.addAppender(behind);
        redacting.start();
        Logger root = ownContext.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
        root.setLevel(Level.TRACE);
        root.addAppender(redacting);
        try (JulThroughBridge jul = new JulThroughBridge(JUL_TRACER, ownContext)) {
            assertThat(redacting.isLifted()).isTrue();

            jul.logger.fine("fine through the bridge");
            jul.logger.finer("finer through the bridge");
            assertThat(behind.list).as("FINE and FINER through the bridge").isEmpty();

            ownContext.getLogger(JUL_TRACER).debug("debug through slf4j");
            assertThat(behind.list)
                    .extracting(ILoggingEvent::getFormattedMessage)
                    .containsExactly("debug through slf4j");
        } finally {
            redacting.stop();
            ownContext.stop();
        }
    }

    /** The walk made to throw (the seam on the check): the event is refused, by the floor and by the appender. */
    @Test
    void aRouteCheckThatThrowsRefusesTheEvent() {
        BridgeRoute.Check throwing = () -> {
            throw new IllegalStateException("the walk failed (test only)");
        };
        try (Lifted lifted = new Lifted(true, true, throwing)) {
            Logger slf4j = lifted.atTrace(JUL_TRACER);
            assertThat(slf4j.isDebugEnabled())
                    .as("the floor, when the check throws")
                    .isFalse();
            slf4j.debug("debug through slf4j");
            assertThat(lifted.written.list).isEmpty();
        }

        LoggerContext ownContext = new LoggerContext();
        ownContext.setMDCAdapter(new LogbackMDCAdapter());
        ListAppender<ILoggingEvent> behind = new ListAppender<>();
        behind.setContext(ownContext);
        behind.start();
        RedactingAppender redacting = new RedactingAppender(loader -> true, throwing);
        redacting.setContext(ownContext);
        redacting.setName("REDACTING");
        redacting.setLifted(true);
        redacting.addAppender(behind);
        redacting.start();
        try {
            redacting.doAppend(
                    new LoggingEvent("fqcn", ownContext.getLogger(JUL_TRACER), Level.DEBUG, "event", null, null));
            assertThat(behind.list).as("the appender, when the check throws").isEmpty();
            // Not vacuous: an INFO event is handed on (the check is consulted only for a lifted library DEBUG).
            redacting.doAppend(
                    new LoggingEvent("fqcn", ownContext.getLogger(JUL_TRACER), Level.INFO, "event", null, null));
            assertThat(behind.list).hasSize(1);
        } finally {
            redacting.stop();
            ownContext.stop();
        }
    }

    /**
     * A {@code java.util.logging} logger whose records go, for the test's life, only to a bridge into {@code target}
     * (a subclass of {@link SLF4JBridgeHandler} that inherits its {@code publish}, so the bridge's frame is the real
     * one), at FINEST, as Spring Boot's level propagation sets it when the logback level is raised. Restored on close.
     */
    static final class JulThroughBridge implements AutoCloseable {

        final java.util.logging.Logger logger;
        private final ContextBridge bridge;
        private final java.util.logging.Level levelBefore;
        private final boolean parentHandlersBefore;

        JulThroughBridge(String name, LoggerContext target) {
            logger = java.util.logging.Logger.getLogger(name);
            levelBefore = logger.getLevel();
            parentHandlersBefore = logger.getUseParentHandlers();
            bridge = new ContextBridge(target);
            logger.setLevel(java.util.logging.Level.FINEST);
            logger.setUseParentHandlers(false);
            logger.addHandler(bridge);
        }

        @Override
        public void close() {
            logger.removeHandler(bridge);
            logger.setUseParentHandlers(parentHandlersBefore);
            logger.setLevel(levelBefore);
        }
    }

    static final class ContextBridge extends SLF4JBridgeHandler {

        private final LoggerContext target;

        ContextBridge(LoggerContext target) {
            this.target = target;
        }

        @Override
        protected org.slf4j.Logger getSLF4JLogger(LogRecord record) {
            return target.getLogger(record.getLoggerName());
        }
    }

    /** A parameter whose {@code toString()} counts its calls. */
    static final class Counted {

        final AtomicInteger calls = new AtomicInteger();

        @Override
        public String toString() {
            calls.incrementAndGet();
            return "counted";
        }
    }
}
