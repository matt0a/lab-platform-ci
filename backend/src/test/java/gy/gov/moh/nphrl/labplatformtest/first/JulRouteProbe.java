package gy.gov.moh.nphrl.labplatformtest.first;

import gy.gov.moh.nphrl.labplatform.ProfileFilesWithoutDotEnv;
import gy.gov.moh.nphrl.labplatform.shared.logging.MarkerAssertions;
import gy.gov.moh.nphrl.labplatform.shared.logging.MarkerBoundary;
import gy.gov.moh.nphrl.labplatform.shared.logging.SyntheticMarkers;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogManager;
import java.util.logging.Logger;
import java.util.logging.SimpleFormatter;
import java.util.logging.StreamHandler;
import org.slf4j.LoggerFactory;
import org.slf4j.bridge.SLF4JBridgeHandler;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * A child JVM's main class for {@code FirstConfigurationIT}'s {@code java.util.logging} cases (main-application plan,
 * Amendment 22, step M2.6p). Its first argument is the case:
 *
 * <ul>
 *   <li>{@value #BEFORE_AND_AFTER}: a JUL record at SEVERE whose thrown exception's message is
 *       {@link SyntheticMarkers#JUL_BEFORE_NOTE}, written BEFORE any SLF4J use; then the first SLF4J use
 *       ({@code LoggerFactory.getILoggerFactory()}); then a SEVERE record with {@link SyntheticMarkers#JUL_AFTER_NOTE}
 *       in its thrown exception, and an INFO record whose message holds {@link SyntheticMarkers#JUL_INFO_VALUES}.
 *   <li>{@value #CUSTOM_HANDLER}: before any SLF4J use, JUL's root handlers replaced by one {@link StreamHandler} to
 *       standard error (not a console handler); the first SLF4J use; a bare {@code SpringApplication}; a SEVERE record
 *       with {@link SyntheticMarkers#JUL_CUSTOM_NOTE} in its thrown exception. It prints whether JUL's root holds a
 *       bridge after the first configuration and after Spring Boot's start ({@value #BRIDGE_AFTER_FIRST},
 *       {@value #BRIDGE_AFTER_START}).
 *   <li>{@value #NONE} (run with {@code -Dorg.springframework.boot.logging.LoggingSystem=none}): a bare
 *       {@code SpringApplication} also given {@code --logging.level.org.hibernate.orm.jdbc.bind=TRACE}; then an ERROR
 *       through SLF4J and a SEVERE JUL record, each with {@link SyntheticMarkers#NONE_NOTE} in its thrown exception, and
 *       a library DEBUG line whose message is {@link SyntheticMarkers#NONE_DEBUG_NOTE}. It prints the level of the
 *       pinned logger {@code org.hibernate.orm.jdbc.bind} ({@value #BIND_LEVEL}).
 * </ul>
 *
 * Its printed facts are fixed words and levels; it prints {@link SyntheticMarkers#JUL_ROUTE_DONE} at the end.
 */
@MarkerBoundary
public final class JulRouteProbe {

    public static final String BEFORE_AND_AFTER = "before-and-after";

    public static final String CUSTOM_HANDLER = "custom-handler";

    public static final String NONE = "none";

    public static final String BRIDGE_AFTER_FIRST = "bridge after the first configuration: ";

    public static final String BRIDGE_AFTER_START = "bridge after Spring Boot's start: ";

    public static final String BIND_LEVEL = "level of org.hibernate.orm.jdbc.bind: ";

    public static final String FLOOR_PRESENT = "a library level floor in the turbo filter list: ";

    /** The fixed message of the JUL record under {@code LoggingSystem=none}, its own (second reading, finding 2). */
    public static final String NONE_JUL_MESSAGE = "a java.util.logging record under no logging system";

    /** An invented library's JUL logger and SLF4J logger, and an application logger. */
    public static final String LIBRARY = "com.example.invented.library.JulRoute";

    public static final String APPLICATION = "gy.gov.moh.nphrl.labplatform.invented.JulRoute";

    /** The fixed message of the SEVERE records and the ERROR line. */
    public static final String SEVERE_MESSAGE = "a record with a thrown exception";

    private JulRouteProbe() {}

    public static void main(String[] arguments) {
        String mode = arguments.length == 1 ? arguments[0] : "";
        switch (mode) {
            case BEFORE_AND_AFTER -> beforeAndAfter();
            case CUSTOM_HANDLER -> customHandler();
            case NONE -> loggingSystemNone();
            default -> throw new IllegalArgumentException("one argument: the case");
        }
        System.out.println(SyntheticMarkers.JUL_ROUTE_DONE.boundaryText());
    }

    private static void beforeAndAfter() {
        Logger jul = Logger.getLogger(LIBRARY);
        jul.log(
                Level.SEVERE,
                SEVERE_MESSAGE,
                MarkerAssertions.exception(IllegalStateException.class, SyntheticMarkers.JUL_BEFORE_NOTE));
        LoggerFactory.getILoggerFactory();
        jul.log(
                Level.SEVERE,
                SEVERE_MESSAGE,
                MarkerAssertions.exception(IllegalStateException.class, SyntheticMarkers.JUL_AFTER_NOTE));
        jul.log(Level.INFO, SyntheticMarkers.JUL_INFO_VALUES.boundaryText());
    }

    private static void customHandler() {
        java.util.logging.Logger root = LogManager.getLogManager().getLogger("");
        for (Handler handler : root.getHandlers()) {
            root.removeHandler(handler);
        }
        StreamHandler own = new StreamHandler(System.err, new SimpleFormatter());
        root.addHandler(own);

        LoggerFactory.getILoggerFactory();
        System.out.println(BRIDGE_AFTER_FIRST + hasBridge(root));
        try (ConfigurableApplicationContext ignored = bare().run(bareArguments().toArray(String[]::new))) {
            System.out.println(BRIDGE_AFTER_START + hasBridge(root));
            Logger.getLogger(LIBRARY)
                    .log(
                            Level.SEVERE,
                            SEVERE_MESSAGE,
                            MarkerAssertions.exception(IllegalStateException.class, SyntheticMarkers.JUL_CUSTOM_NOTE));
            own.flush();
        }
    }

    private static void loggingSystemNone() {
        List<String> arguments = bareArguments();
        arguments.add("--logging.level.org.hibernate.orm.jdbc.bind=TRACE");
        try (ConfigurableApplicationContext ignored = bare().run(arguments.toArray(String[]::new))) {
            ch.qos.logback.classic.Logger bind =
                    (ch.qos.logback.classic.Logger) LoggerFactory.getLogger("org.hibernate.orm.jdbc.bind");
            System.out.println(BIND_LEVEL + bind.getLevel());
            ch.qos.logback.classic.LoggerContext context =
                    (ch.qos.logback.classic.LoggerContext) LoggerFactory.getILoggerFactory();
            System.out.println(FLOOR_PRESENT
                    + context.getTurboFilterList().stream()
                            .anyMatch(
                                    filter -> filter.getClass().getSimpleName().equals("LibraryLevelFloor")));
            LoggerFactory.getLogger(APPLICATION)
                    .error(
                            SEVERE_MESSAGE,
                            MarkerAssertions.exception(IllegalStateException.class, SyntheticMarkers.NONE_NOTE));
            Logger.getLogger(LIBRARY)
                    .log(
                            Level.SEVERE,
                            NONE_JUL_MESSAGE,
                            MarkerAssertions.exception(IllegalStateException.class, SyntheticMarkers.NONE_JUL_NOTE));
            // The library logger raised to DEBUG directly (no logging.* setting works here), so that only the floor
            // stands between this line and the console.
            ((ch.qos.logback.classic.Logger) LoggerFactory.getLogger(LIBRARY))
                    .setLevel(ch.qos.logback.classic.Level.DEBUG);
            LoggerFactory.getLogger(LIBRARY).debug(SyntheticMarkers.NONE_DEBUG_NOTE.boundaryText());
        }
    }

    private static boolean hasBridge(java.util.logging.Logger root) {
        return Arrays.stream(root.getHandlers()).anyMatch(SLF4JBridgeHandler.class::isInstance);
    }

    /** A bare application: no web server, no shutdown hook. */
    private static SpringApplication bare() {
        SpringApplication application = new SpringApplication(Bare.class);
        application.setWebApplicationType(WebApplicationType.NONE);
        application.setRegisterShutdownHook(false);
        return application;
    }

    /** The arguments of every bare start of this probe: no configuration files, no Compose. */
    private static List<String> bareArguments() {
        List<String> arguments = new ArrayList<>();
        // DotEnvStandInScanTest's rule: the configuration name is joined alone, in an add(...) of the argument list.
        arguments.add("--spring.config.name=" + ProfileFilesWithoutDotEnv.NO_CONFIG_FILES);
        arguments.add("--spring.docker.compose.enabled=false");
        return arguments;
    }

    /** No beans and no auto-configuration; deliberately not annotated as a configuration. */
    static class Bare {}
}
