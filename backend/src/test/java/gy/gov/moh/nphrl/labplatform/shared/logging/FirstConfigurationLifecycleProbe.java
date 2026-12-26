package gy.gov.moh.nphrl.labplatform.shared.logging;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.core.ContextBase;
import ch.qos.logback.core.CoreConstants;
import ch.qos.logback.core.LifeCycleManager;
import ch.qos.logback.core.spi.LifeCycle;
import ch.qos.logback.core.status.Status;
import gy.gov.moh.nphrl.labplatform.ProfileFilesWithoutDotEnv;
import gy.gov.moh.nphrl.labplatform.shared.logging.FirstLoggingConfigurator.Components;
import gy.gov.moh.nphrl.labplatform.shared.logging.SeamedFirstConfigurator.CountingConsoleAppender;
import gy.gov.moh.nphrl.labplatform.shared.logging.SeamedFirstConfigurator.CountingRedactingAppender;
import gy.gov.moh.nphrl.labplatformtest.first.FailedConfigLoadProbe;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import org.slf4j.LoggerFactory;
import org.slf4j.event.Level;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.logging.LoggingSystem;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * The child JVM's main class for {@code FirstConfigurationLifecycleIT} (main-application plan, Amendment 22, step
 * M2.6n). The process's first configuration is built at its first SLF4J use by {@link SeamedFirstConfigurator} (the
 * product's construction with the test's seam; its service file is on this child's class path only). Its one argument
 * is the case:
 *
 * <ul>
 *   <li>{@value #REPLACEMENT}: the counting construction, then a bare {@code SpringApplication} under default
 *       properties with no configuration files (Spring Boot's configuration replaces the first one);
 *   <li>{@value #FAILED_REPLACEMENT}: the same, but {@code logging.config} names a file that gives the encoder a
 *       pattern, so Spring Boot's configuration is refused;
 *   <li>{@value #CANNOT_BE_BUILT} and {@value #CANNOT_BE_BUILT_DELAYED}: the failing construction, a
 *       {@code java.util.logging} record with a marker, then (at once, or after 1,000 ms) a bare start, which is
 *       refused.
 * </ul>
 *
 * For the two hand-over cases it writes its facts to {@value #FACTS} in its working directory (names and booleans or
 * counts only), and every line it logs after the start carries its markers in an exception's message only, with a
 * fixed message text. It catches only the refusal it expects, and prints nothing but {@link SyntheticMarkers#LIFECYCLE_DONE}.
 */
@MarkerBoundary
public final class FirstConfigurationLifecycleProbe {

    public static final String REPLACEMENT = "replacement";

    public static final String FAILED_REPLACEMENT = "failed-replacement";

    public static final String CANNOT_BE_BUILT = "cannot-be-built";

    public static final String CANNOT_BE_BUILT_DELAYED = "cannot-be-built-delayed";

    /** Step M2.6o: a second live application whose configuration load fails; its second argument is the name's kind. */
    public static final String SECOND_APPLICATION = "second-application";

    /** Step M2.6o: a line written after Spring Boot's logging shutdown handler has run. */
    public static final String SHUTDOWN = "shutdown";

    /** The probe's own line before the logging shutdown: the proof that its standard output is captured. */
    public static final String BEFORE_SHUTDOWN = "a line before the logging shutdown";

    static final String FACTS = "lifecycle-facts.properties";

    static final String LOGBACK_WITH_A_PATTERN = "logback-with-a-pattern.xml";

    /** An application logger and an invented library logger; and a java.util.logging logger of the invented library. */
    static final String APPLICATION = "gy.gov.moh.nphrl.labplatform.invented.Lifecycle";

    static final String LIBRARY = "com.example.invented.library.Lifecycle";

    static final String NON_STARTED_WARNING = "Attempted to append to non started appender";

    private FirstConfigurationLifecycleProbe() {}

    public static void main(String[] arguments) throws Exception {
        String mode = arguments.length >= 1 ? arguments[0] : "";
        switch (mode) {
            case REPLACEMENT, FAILED_REPLACEMENT -> handOver(mode.equals(FAILED_REPLACEMENT));
            case CANNOT_BE_BUILT, CANNOT_BE_BUILT_DELAYED -> cannotBeBuilt(mode.equals(CANNOT_BE_BUILT_DELAYED));
            case SECOND_APPLICATION -> secondApplication(arguments[1]);
            case SHUTDOWN -> shutdown();
            default -> throw new IllegalArgumentException("the case, and for a second application the name's kind");
        }
        System.out.println(SyntheticMarkers.LIFECYCLE_DONE.boundaryText());
    }

    // ==== A hand-over, successful or refused ====

    private static void handOver(boolean refused) throws Exception {
        LoggerContext context = (LoggerContext) LoggerFactory.getILoggerFactory();
        Components old = SeamedFirstConfigurator.last();
        if (old == null) {
            throw new IllegalStateException("the seamed first configuration did not run");
        }
        CountingRedactingAppender redacting = (CountingRedactingAppender) old.redacting;
        CountingConsoleAppender console = (CountingConsoleAppender) old.console;
        Map<String, LifeCycle> components = new LinkedHashMap<>();
        components.put("floor", old.floor);
        components.put("redacting", redacting);
        components.put("console", console);
        components.put("encoder", old.encoder);
        components.put("layout", old.layout());
        components.put("threshold", old.threshold);
        Object oldRegistry = context.getObject(CoreConstants.PATTERN_RULE_REGISTRY_FOR_SUPPLIERS);

        Properties facts = new Properties();
        components.forEach((name, component) ->
                facts.setProperty("before.started." + name, String.valueOf(component.isStarted())));

        // Not vacuous (second reading, finding 5): one line through the first configuration before the start, so
        // that the counting appenders are shown to count.
        LoggerFactory.getLogger(APPLICATION).info("a line before the hand-over");
        facts.setProperty("before.calls.redacting", String.valueOf(redacting.calls.get()));
        facts.setProperty("before.calls.console", String.valueOf(console.calls.get()));

        List<String> arguments = bareArguments();
        if (refused) {
            Path file = Path.of(LOGBACK_WITH_A_PATTERN).toAbsolutePath();
            Files.writeString(file, """
                    <configuration>
                      <include resource="org/springframework/boot/logging/logback/defaults.xml"/>
                      <appender name="CONSOLE" class="ch.qos.logback.core.ConsoleAppender">
                        <encoder class="gy.gov.moh.nphrl.labplatform.shared.logging.ScrubbingEncoder">
                          <charset>UTF-8</charset>
                          <pattern>%.15m%n</pattern>
                        </encoder>
                      </appender>
                      <root level="INFO"><appender-ref ref="CONSOLE"/></root>
                    </configuration>
                    """, StandardCharsets.UTF_8);
            arguments.add("--logging.config=" + file.toUri());
        }

        SpringApplication application = new SpringApplication(Bare.class);
        application.setWebApplicationType(WebApplicationType.NONE);
        application.setRegisterShutdownHook(false);
        ConfigurableApplicationContext open = null;
        try {
            open = application.run(arguments.toArray(String[]::new));
            facts.setProperty("start.refused", "false");
        } catch (RuntimeException refusal) {
            // Expected for the refused case only; never printed by the probe.
            facts.setProperty("start.refused", "true");
        }
        try {
            long redactingAtReturn = redacting.calls.get();
            long consoleAtReturn = console.calls.get();

            // (i) stopped
            components.forEach(
                    (name, component) -> facts.setProperty("stopped." + name, String.valueOf(!component.isStarted())));

            // (ii) off every active route
            boolean onALogger = false;
            for (Logger logger : context.getLoggerList()) {
                for (var it = logger.iteratorForAppenders(); it.hasNext(); ) {
                    Object appender = it.next();
                    onALogger |= appender == redacting || appender == console;
                }
            }
            facts.setProperty("route.loggers", String.valueOf(onALogger));
            facts.setProperty(
                    "route.turboFilters",
                    String.valueOf(context.getTurboFilterList().stream().anyMatch(filter -> filter == old.floor)));
            Set<LifeCycle> registered = lifeCycleRegistrations(context);
            facts.setProperty(
                    "route.lifeCycleManager",
                    String.valueOf(components.values().stream()
                            .anyMatch(component -> registered.stream().anyMatch(other -> other == component))));
            facts.setProperty(
                    "route.registry",
                    String.valueOf(
                            context.getObject(CoreConstants.PATTERN_RULE_REGISTRY_FOR_SUPPLIERS) == oldRegistry));

            // (iii) no delivery afterwards
            logEverywhere();
            facts.setProperty("delivered.redacting", String.valueOf(redacting.calls.get() - redactingAtReturn));
            facts.setProperty("delivered.console", String.valueOf(console.calls.get() - consoleAtReturn));
            List<Status> statuses = context.getStatusManager().getCopyOfStatusList();
            facts.setProperty(
                    "nonStartedWarnings",
                    String.valueOf(statuses.stream()
                            .filter(status -> status.getOrigin() == redacting || status.getOrigin() == console)
                            .filter(status ->
                                    String.valueOf(status.getMessage()).startsWith(NON_STARTED_WARNING))
                            .count()));
            facts.setProperty(
                    "statusesOfTheOldConsole",
                    String.valueOf(statuses.stream()
                            .filter(status -> status.getOrigin() == console)
                            .count()));

            // The chain after the start.
            Logger root = context.getLogger(Logger.ROOT_LOGGER_NAME);
            List<String> rootAppenders = new ArrayList<>();
            boolean oldOnRoot = false;
            for (var it = root.iteratorForAppenders(); it.hasNext(); ) {
                var appender = it.next();
                rootAppenders.add(appender.getClass().getName() + ":" + appender.getName());
                oldOnRoot |= appender == redacting;
            }
            facts.setProperty("chain.rootAppenders", String.valueOf(rootAppenders));
            facts.setProperty("chain.oldOnRoot", String.valueOf(oldOnRoot));
        } finally {
            if (open != null) {
                open.close();
            }
        }
        try (OutputStream out = Files.newOutputStream(Path.of(FACTS))) {
            facts.store(out, null);
        }
    }

    /**
     * Logs at every level through an application logger, an invented library logger and {@code java.util.logging},
     * each with a fixed message and an exception whose message holds the step's markers.
     */
    private static void logEverywhere() {
        for (String name : List.of(APPLICATION, LIBRARY)) {
            org.slf4j.Logger logger = LoggerFactory.getLogger(name);
            for (Level level : Level.values()) {
                logger.atLevel(level)
                        .setCause(MarkerAssertions.exception(
                                IllegalStateException.class, SyntheticMarkers.LIFECYCLE_VALUES))
                        .log("a line after the hand-over");
            }
        }
        java.util.logging.Logger jul = java.util.logging.Logger.getLogger(LIBRARY);
        for (java.util.logging.Level level : List.of(
                java.util.logging.Level.SEVERE,
                java.util.logging.Level.WARNING,
                java.util.logging.Level.INFO,
                java.util.logging.Level.FINE,
                java.util.logging.Level.FINEST)) {
            jul.log(
                    level,
                    "a java.util.logging record after the hand-over",
                    MarkerAssertions.exception(IllegalStateException.class, SyntheticMarkers.LIFECYCLE_VALUES));
        }
    }

    /** The context's life-cycle registrations, read by reflection (no accessor; change (e)'s way, for the object map). */
    @SuppressWarnings("unchecked")
    private static Set<LifeCycle> lifeCycleRegistrations(LoggerContext context) throws ReflectiveOperationException {
        Field managerField = ContextBase.class.getDeclaredField("lifeCycleManager");
        managerField.setAccessible(true);
        Object manager = managerField.get(context);
        if (manager == null) {
            return Set.of();
        }
        Field componentsField = LifeCycleManager.class.getDeclaredField("components");
        componentsField.setAccessible(true);
        Set<LifeCycle> copy = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
        copy.addAll((Set<LifeCycle>) componentsField.get(manager));
        return copy;
    }

    // ==== A first configuration that cannot be built ====

    private static void cannotBeBuilt(boolean delayed) throws InterruptedException {
        LoggerFactory.getILoggerFactory();
        // Lost through the bridge that stays (change (b)): logback has no appender and no turbo filter now.
        java.util.logging.Logger.getLogger(LIBRARY)
                .log(java.util.logging.Level.SEVERE, SyntheticMarkers.LIFECYCLE_JUL_NOTE.boundaryText());
        if (delayed) {
            Thread.sleep(1_000);
        }
        List<String> arguments = bareArguments();
        SpringApplication application = new SpringApplication(Bare.class);
        application.setWebApplicationType(WebApplicationType.NONE);
        application.setRegisterShutdownHook(false);
        try {
            application.run(arguments.toArray(String[]::new)).close();
            throw new AssertionError("the start was expected to be refused");
        } catch (RuntimeException refusal) {
            // Expected: Spring Boot refuses the start (change (b), point 3); the probe never prints it.
        }
    }

    // ==== A second live application (step M2.6o) ====

    /**
     * Fact 6: while a first application runs, a second one whose configuration load fails. Its failure line goes through
     * the first application's configuration. The facts: the first application's components are unchanged (the same
     * objects, still started), and, as a known fact of Spring Boot, the failed start's {@code cleanUp} has marked the
     * shared logger context uninitialised.
     */
    private static void secondApplication(String kind) throws Exception {
        LoggerContext context = (LoggerContext) LoggerFactory.getILoggerFactory();
        Properties facts = new Properties();
        try (ConfigurableApplicationContext first = bare().run(bareArguments().toArray(String[]::new))) {
            List<Object> before = snapshot(context);
            facts.setProperty("first.started", String.valueOf(started(before)));
            facts.setProperty("first.marked", String.valueOf(context.getObject(LoggingSystem.class.getName()) != null));

            FailedConfigLoadProbe.startAndFail(kind);

            List<Object> after = snapshot(context);
            facts.setProperty("first.sameObjects", String.valueOf(sameObjects(before, after)));
            facts.setProperty("first.stillStarted", String.valueOf(started(after)));
            facts.setProperty(
                    "first.markedAfter", String.valueOf(context.getObject(LoggingSystem.class.getName()) != null));
        }
        try (OutputStream out = Files.newOutputStream(Path.of(FACTS))) {
            facts.store(out, null);
        }
    }

    /** The first application's chain: root's appenders, each one's appenders, the console's encoder, the turbo filters. */
    private static List<Object> snapshot(LoggerContext context) {
        List<Object> objects = new ArrayList<>();
        Logger root = context.getLogger(Logger.ROOT_LOGGER_NAME);
        for (var it = root.iteratorForAppenders(); it.hasNext(); ) {
            var appender = it.next();
            objects.add(appender);
            if (appender instanceof RedactingAppender redacting) {
                for (var inner = redacting.iteratorForAppenders(); inner.hasNext(); ) {
                    var console = inner.next();
                    objects.add(console);
                    if (console instanceof ch.qos.logback.core.OutputStreamAppender<?> stream) {
                        objects.add(stream.getEncoder());
                    }
                }
            }
        }
        objects.addAll(context.getTurboFilterList());
        return objects;
    }

    private static boolean sameObjects(List<Object> before, List<Object> after) {
        if (before.size() != after.size() || before.size() < 4) {
            return false;
        }
        for (int i = 0; i < before.size(); i++) {
            if (before.get(i) != after.get(i)) {
                return false;
            }
        }
        return true;
    }

    private static boolean started(List<Object> objects) {
        return objects.stream().allMatch(object -> object instanceof LifeCycle life && life.isStarted());
    }

    // ==== The logging shutdown (step M2.6o) ====

    /**
     * Fact 12: Spring Boot's logging shutdown handler (the one {@code LoggingApplicationListener} registers) stops the
     * logger context, which detaches every appender. A line written afterwards finds no appender and is lost. The
     * probe's own line before the shutdown is the proof that its output is captured; the facts: logback's warning
     * names the logger only.
     */
    private static void shutdown() throws Exception {
        LoggerContext context = (LoggerContext) LoggerFactory.getILoggerFactory();
        Properties facts = new Properties();
        try (ConfigurableApplicationContext open = bare().run(bareArguments().toArray(String[]::new))) {
            LoggerFactory.getLogger(APPLICATION).info(BEFORE_SHUTDOWN);
            Runnable handler = LoggingSystem.get(FirstConfigurationLifecycleProbe.class.getClassLoader())
                    .getShutdownHandler();
            facts.setProperty("handler", String.valueOf(handler != null));
            if (handler != null) {
                handler.run();
            }
            LoggerFactory.getLogger(APPLICATION).error(SyntheticMarkers.LIFECYCLE_SHUTDOWN_NOTE.boundaryText());
            LoggerFactory.getLogger(LIBRARY).error(SyntheticMarkers.LIFECYCLE_SHUTDOWN_NOTE.boundaryText());
            java.util.logging.Logger.getLogger(LIBRARY)
                    .log(java.util.logging.Level.SEVERE, SyntheticMarkers.LIFECYCLE_SHUTDOWN_NOTE.boundaryText());
            List<Status> statuses = context.getStatusManager().getCopyOfStatusList();
            facts.setProperty(
                    "noAppenderWarnings",
                    String.valueOf(statuses.stream()
                            .filter(status ->
                                    String.valueOf(status.getMessage()).startsWith("No appenders present"))
                            .count()));
            facts.setProperty(
                    "statusHoldsMarker",
                    String.valueOf(statuses.stream()
                            .anyMatch(status -> String.valueOf(status.getMessage())
                                    .contains(SyntheticMarkers.LIFECYCLE_SHUTDOWN_NOTE.boundaryText()))));
            facts.setProperty("rootAppendersAfter", String.valueOf(appenderCount(context)));
        }
        try (OutputStream out = Files.newOutputStream(Path.of(FACTS))) {
            facts.store(out, null);
        }
    }

    private static long appenderCount(LoggerContext context) {
        long count = 0;
        for (var it = context.getLogger(Logger.ROOT_LOGGER_NAME).iteratorForAppenders(); it.hasNext(); it.next()) {
            count++;
        }
        return count;
    }

    // ==== Starts ====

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
