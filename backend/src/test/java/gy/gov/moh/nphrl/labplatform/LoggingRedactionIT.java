package gy.gov.moh.nphrl.labplatform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.encoder.PatternLayoutEncoder;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.util.LogbackMDCAdapter;
import ch.qos.logback.core.Appender;
import ch.qos.logback.core.ConsoleAppender;
import ch.qos.logback.core.status.Status;
import gy.gov.moh.nphrl.labplatform.shared.logging.FirstLoggingConfigurator;
import gy.gov.moh.nphrl.labplatform.shared.logging.IdentifierScrubber;
import gy.gov.moh.nphrl.labplatform.shared.logging.LibraryLevelFloor;
import gy.gov.moh.nphrl.labplatform.shared.logging.LoggingWiring;
import gy.gov.moh.nphrl.labplatform.shared.logging.MarkerAssertions;
import gy.gov.moh.nphrl.labplatform.shared.logging.MarkerBoundary;
import gy.gov.moh.nphrl.labplatform.shared.logging.RedactingAppender;
import gy.gov.moh.nphrl.labplatform.shared.logging.ScrubbingEncoder;
import gy.gov.moh.nphrl.labplatform.shared.logging.SyntheticMarkers;
import gy.gov.moh.nphrl.labplatform.shared.logging.TestEncoders;
import gy.gov.moh.nphrl.labplatform.shared.logging.TurboFilterChain;
import io.micrometer.core.instrument.binder.logging.LogbackMetrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.logging.Handler;
import java.util.stream.Stream;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import org.slf4j.Marker;
import org.slf4j.bridge.SLF4JBridgeHandler;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.logging.LogLevel;
import org.springframework.boot.logging.LoggingSystem;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

/**
 * The wiring of plan M2.6b (Amendment 13): beside {@code LoggingPinsIT}, the same bare Spring Boot start with no
 * configuration files, so logging is initialised by Spring Boot exactly as at production startup (each start first
 * marks logging uninitialised, as a closed application leaves it, so that a context another test class keeps alive in
 * this JVM cannot make Spring Boot skip the initialisation). In every profile, and again after a second start in the
 * same JVM, the turbo filter chain holds {@link TurboFilterChain}'s invariant (the level floor once and first, any other
 * filter on its named list), and the context holds exactly the redacting appender and the scrubbing console; through
 * the real console, a throwable's message and the identifiers do not reach the output on the application's loggers or
 * on libraries', and a {@code java.util.logging} record below INFO does not reach it at all. The configuration file
 * itself is read as a document and refuses a sink beside the redacting appender. All values are synthetic.
 */
@MarkerBoundary
@ExtendWith(OutputCaptureExtension.class)
class LoggingRedactionIT {

    static final String PATIENT = "P-7F3K9Q";
    static final String ACCESSION = "NPHRL-261208-0012";
    // The values with free text the scrubber does not know (only the withheld message keeps it out) are the registry's
    // SyntheticMarkers.REDACTION_VALUES (Amendment 14, correction 2).

    /** One of ours, three libraries that report failures, and an invented one. */
    static final List<String> LOGGER_NAMES = List.of(
            "gy.gov.moh.nphrl.labplatform.LoggingRedactionIT",
            "org.hibernate.orm.jdbc",
            "com.zaxxer.hikari.pool.ProxyConnection",
            "org.springframework.transaction.support.TransactionTemplate",
            "com.example.invented.Reporter");

    private static final String LOGBACK_PACKAGE = "gy.gov.moh.nphrl.labplatform.shared.logging.";

    // ---- The wiring ----

    @ParameterizedTest
    @ValueSource(strings = {"dev", "demo", "ci", "test", "default"})
    void theWiringIsInPlaceInEveryProfileAndAfterASecondStart(String profile) {
        for (int start = 1; start <= 2; start++) {
            try (ConfigurableApplicationContext context = start(profile)) {
                assertTheWiring(profile + ", start " + start);
                assertThat(context.getEnvironment().getActiveProfiles()).contains(profile);
            }
        }
    }

    /**
     * Whatever ran before in this JVM (found at M2.6g's gate, after {@code FlywayQueryOutputIT}): with an application
     * still open that has bound Micrometer's filter, as a start of the whole application does, a further start
     * initialises logging itself (Spring Boot's mark of an initialised logger context is a new object) and its chain
     * holds the invariant. Order-independent: the open application is made here.
     */
    @Test
    void aStartBesideAnOpenApplicationWithMetricsInitialisesLoggingItself() {
        LoggerContext loggerContext = loggerContext();
        try (ConfigurableApplicationContext open = start("default")) {
            LogbackMetrics metrics = new LogbackMetrics(List.of(), loggerContext);
            metrics.bindTo(new SimpleMeterRegistry());
            try {
                TurboFilterChain.assertHolds(loggerContext, "an open application with Micrometer's filter bound");
                Object mark = loggerContext.getObject(LoggingSystem.class.getName());
                assertThat(mark)
                        .as("the open application marked logging initialised")
                        .isNotNull();

                try (ConfigurableApplicationContext second = start("default")) {
                    assertThat(loggerContext.getObject(LoggingSystem.class.getName()))
                            .as("the second start initialised logging itself")
                            .isNotNull()
                            .isNotSameAs(mark);
                    assertTheWiring("beside an open application with Micrometer's filter bound");
                }
            } finally {
                metrics.close();
            }
        }
    }

    private static void assertTheWiring(String when) {
        LoggerContext context = loggerContext();

        // Not "the floor alone": a start of the whole application appends Micrometer's filter after the floor, and a
        // logger context that such a start configured keeps it (TurboFilterChain); the invariant is what the floor
        // needs.
        TurboFilterChain.assertHolds(context, when);

        Logger root = context.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
        List<Appender<ILoggingEvent>> rootAppenders = appendersOf(root.iteratorForAppenders());
        assertThat(rootAppenders).as("root appenders, %s", when).singleElement().isInstanceOf(RedactingAppender.class);
        RedactingAppender redacting = (RedactingAppender) rootAppenders.getFirst();
        assertThat(redacting.getName()).isEqualTo("REDACTING");
        assertThat(redacting.isStarted()).isTrue();

        List<Appender<ILoggingEvent>> behind = appendersOf(redacting.iteratorForAppenders());
        assertThat(behind)
                .as("appenders behind REDACTING, %s", when)
                .singleElement()
                .isInstanceOf(ConsoleAppender.class);
        ConsoleAppender<ILoggingEvent> console = (ConsoleAppender<ILoggingEvent>) behind.getFirst();
        assertThat(console.getName()).isEqualTo("CONSOLE");
        assertThat(console.isStarted()).isTrue();
        assertThat(console.getEncoder()).as("the console's encoder, %s", when).isInstanceOf(ScrubbingEncoder.class);
        ScrubbingEncoder encoder = (ScrubbingEncoder) console.getEncoder();
        assertThat(encoder.isStarted()).as("the encoder started, %s", when).isTrue();
        assertThat(encoder.getPattern())
                .as("the encoder's fixed pattern, %s", when)
                .isEqualTo(ScrubbingEncoder.consolePattern())
                .doesNotContain("${");

        for (Logger logger : context.getLoggerList()) {
            if (logger != root) {
                assertThat(logger.iteratorForAppenders().hasNext())
                        .as("%s has an appender of its own, %s", logger.getName(), when)
                        .isFalse();
            }
        }

        // java.util.logging's root is global to the JVM, not a property of a logger context: asserted apart from the
        // description (Amendment 22, change (e)), and BEFORE the first configuration below is built, whose bridge
        // install then finds this one bridge and changes nothing (FirstLoggingConfigurator.installJulBridge).
        Handler[] julHandlers =
                java.util.logging.LogManager.getLogManager().getLogger("").getHandlers();
        assertThat(List.of(julHandlers))
                .as("the java.util.logging root's handlers, %s", when)
                .singleElement()
                .isInstanceOf(SLF4JBridgeHandler.class);

        // Step M2.6k: the same chain through LoggingWiring, against a first configuration built on a context of its
        // own. Only the chain's items are compared (topology, appenders, filters, console, encoder, lift decisions):
        // the context's listeners, properties, object map and logger levels belong to the comparison in a child JVM
        // (LoggingWiringIT), because this JVM is shared with other tests (fact 6). The assertions above stay: they
        // pin the intended wiring by itself, which a comparison of two constructions cannot.
        assertThat(LoggingWiring.differences(
                        chainOf(describedFirstConfiguration()), chainOf(LoggingWiring.describe(context))))
                .as("the chain's differences from the first configuration, %s", when)
                .isEmpty();
    }

    /**
     * The description of a first configuration on a fresh logger context of its own, as logback's auto-configuration
     * builds it; the context is stopped once described, so no started appender of it stays in this shared JVM (second
     * reading, finding 8).
     */
    private static LoggingWiring.Description describedFirstConfiguration() {
        LoggerContext fresh = new LoggerContext();
        fresh.setName("logging-redaction-first-configuration");
        fresh.setMDCAdapter(new LogbackMDCAdapter());
        FirstLoggingConfigurator configurator = new FirstLoggingConfigurator();
        configurator.setContext(fresh);
        configurator.configure(fresh);
        try {
            return LoggingWiring.describe(fresh);
        } finally {
            fresh.stop();
        }
    }

    /** The chain's items of a description: the topology, the appenders (with filters and encoders) and the lifts. */
    private static LoggingWiring.Description chainOf(LoggingWiring.Description description) {
        SortedMap<String, String> chain = new TreeMap<>();
        description.items().forEach((item, value) -> {
            if (item.startsWith("topology.")
                    || item.startsWith("appender[")
                    || item.startsWith("lift.")
                    || (item.startsWith("logger[") && item.endsWith("].appenders"))) {
                chain.put(item, value);
            }
        });
        return new LoggingWiring.Description(chain);
    }

    // ---- Through the real console ----

    @Test
    void aThrowablesMessageAndTheIdentifiersDoNotReachTheConsole(CapturedOutput output) {
        try (ConfigurableApplicationContext context = start("default")) {
            for (String name : LOGGER_NAMES) {
                int start = output.getAll().length();

                LoggerFactory.getLogger(name).error("failure reported", new IllegalStateException(values("failed ")));
                LoggerFactory.getLogger(name).warn("record " + PATIENT + " in sample " + ACCESSION);

                String written = output.getAll().substring(start);
                assertThat(written)
                        .as(name)
                        .contains("failure reported")
                        .contains(IllegalStateException.class.getName())
                        .contains("[message withheld")
                        .contains("record " + IdentifierScrubber.PATIENT_CODE + " in sample "
                                + IdentifierScrubber.ACCESSION_NUMBER);
                MarkerAssertions.lacks(written, SyntheticMarkers.REDACTION_VALUES);
            }
        }
    }

    @Test
    void aJulRecordBelowInfoIsNotWrittenAndOneAboveItIsScrubbed(CapturedOutput output) {
        try (ConfigurableApplicationContext context = start("default")) {
            String name = "org.postgresql.core.v3.QueryExecutorImpl";
            // Held, so the level Spring Boot propagates to it is not lost to garbage collection.
            java.util.logging.Logger jul = java.util.logging.Logger.getLogger(name);
            LoggingSystem loggingSystem = LoggingSystem.get(getClass().getClassLoader());
            try (LoggingPins.Raised raised = LoggingPins.raise(loggingSystem, Map.of(name, LogLevel.TRACE))) {
                // Not vacuous: the record at FINEST does reach the bridge.
                assertThat(jul.isLoggable(java.util.logging.Level.FINEST)).isTrue();
                int start = output.getAll().length();

                jul.log(
                        java.util.logging.Level.FINEST,
                        "FE=> Bind {0}",
                        SyntheticMarkers.JUL_FINEST_VALUES.boundaryText());
                jul.log(java.util.logging.Level.SEVERE, SyntheticMarkers.JUL_SEVERE_VALUES.boundaryText());

                String written = output.getAll().substring(start);
                // The record below INFO: neither its marker nor its fixed wording; the one above it: scrubbed.
                MarkerAssertions.lacks(written, SyntheticMarkers.JUL_FINEST_VALUES);
                assertThat(written).doesNotContain("FE=> Bind");
                MarkerAssertions.holdsReplaced(written, SyntheticMarkers.JUL_SEVERE_VALUES);
                assertThat(written).doesNotContain(PATIENT);
            }
        }
    }

    /**
     * Amendment 13, correction 2: a layout that throws (a marker whose {@code toString()} throws an exception holding the
     * values), through a REAL console appender with {@link ScrubbingEncoder}, with Spring Boot's status listener active
     * (this start): the fixed line is written; no status added holds a value in its text or its throwable (message,
     * causes, suppressed); the console holds no value. Not vacuous: with the plain pattern encoder in its place (the
     * control), a value is in the status list's throwable and on standard error, printed by Spring Boot's listener.
     */
    @Test
    void aLayoutThatThrowsGivesTheFixedLineAndNoValueReachesTheStatusesOrTheConsole(CapturedOutput output) {
        try (ConfigurableApplicationContext context = start("default")) {
            LoggerContext loggerContext = loggerContext();

            Set<Status> before = statuses(loggerContext);
            int start = output.getAll().length();
            throughARealConsole(loggerContext, TestEncoders.withPattern("%marker %m%n"), "Ours");
            List<Status> added = addedSince(loggerContext, before);
            String written = output.getAll().substring(start);

            assertThat(written).contains(ScrubbingEncoder.WITHHELD);
            MarkerAssertions.lacks(written, SyntheticMarkers.REDACTION_VALUES);
            assertThat(added).allSatisfy(status -> {
                MarkerAssertions.lacks(status.getMessage(), SyntheticMarkers.REDACTION_VALUES);
                MarkerAssertions.lacks(textsOf(status.getThrowable()), SyntheticMarkers.REDACTION_VALUES);
            });

            // The control: the plain pattern encoder lets the failure out, message and all.
            Set<Status> beforeControl = statuses(loggerContext);
            int errStart = output.getErr().length();
            PatternLayoutEncoder plain = new PatternLayoutEncoder();
            plain.setPattern("%marker %m%n");
            throughARealConsole(loggerContext, plain, "Control");
            List<Status> controlStatuses = addedSince(loggerContext, beforeControl);
            String controlErr = output.getErr().substring(errStart);

            assertThat(controlStatuses)
                    .as("the control's status holds the value in its throwable")
                    .anySatisfy(
                            status -> assertThat(textsOf(status.getThrowable())).contains(PATIENT));
            assertThat(controlErr).as("the control's standard error").contains(PATIENT);
        }
    }

    /**
     * Logs one ERROR event with a throwing marker through a new console appender with {@code encoder}, which already has
     * a pattern that prints the marker.
     */
    private static void throughARealConsole(LoggerContext context, PatternLayoutEncoder encoder, String name) {
        encoder.setContext(context);
        encoder.setCharset(StandardCharsets.UTF_8);
        encoder.start();
        ConsoleAppender<ILoggingEvent> console = new ConsoleAppender<>();
        console.setContext(context);
        console.setName("LAYOUT_FAILURE_" + name);
        console.setEncoder(encoder);
        console.start();
        Logger logger = context.getLogger("gy.gov.moh.nphrl.labplatform.LayoutFailure" + name);
        logger.setAdditive(false);
        logger.addAppender(console);
        try {
            logger.atError().addMarker(new ThrowingMarker()).log("layout check");
        } finally {
            logger.detachAppender(console);
            logger.setAdditive(true);
            console.stop();
        }
    }

    // ---- Correction 3: the console pattern is fixed ----

    /** Logging properties that Spring Boot turns into system properties, by the system property's name. */
    static final List<String> LOGGING_SYSTEM_PROPERTIES = List.of(
            "CONSOLE_LOG_PATTERN",
            "LOG_LEVEL_PATTERN",
            "LOG_DATEFORMAT_PATTERN",
            "LOG_CORRELATION_PATTERN",
            "LOG_EXCEPTION_CONVERSION_WORD",
            "APPLICATION_NAME",
            "LOGGED_APPLICATION_NAME",
            "PID",
            "LOG_FILE",
            "LOG_PATH",
            "CONSOLE_LOG_STRUCTURED_FORMAT");

    static Stream<Arguments> patternProperties() {
        return Stream.of(
                Arguments.of("logging.pattern.console", "%.15msg%n", "CONSOLE_LOG_PATTERN"),
                Arguments.of("logging.pattern.console", "%replace(%m){'^..',''}%n", "CONSOLE_LOG_PATTERN"),
                Arguments.of("logging.pattern.level", "%.15m", "LOG_LEVEL_PATTERN"),
                Arguments.of("logging.pattern.dateformat", "'" + ACCESSION + "'", "LOG_DATEFORMAT_PATTERN"),
                Arguments.of("logging.pattern.correlation", "%.15m", "LOG_CORRELATION_PATTERN"),
                Arguments.of("logging.exception-conversion-word", "%.30m", "LOG_EXCEPTION_CONVERSION_WORD"));
    }

    /**
     * Each of Spring Boot's pattern properties, on a first start and a re-initialisation: a WARN whose text holds an
     * accession number and a patient code prints the same line as without the property (apart from its time), with the
     * replacement texts and no fragment of either. Not vacuous: Spring Boot did apply the property (its system property
     * holds the value).
     */
    @ParameterizedTest(name = "{0}={1}")
    @MethodSource("patternProperties")
    void aPatternPropertyHasNoEffectOnAConsoleLine(
            String property, String value, String systemProperty, CapturedOutput output) {
        Map<String, String> saved = saveAndClear(LOGGING_SYSTEM_PROPERTIES);
        try {
            String plain = withoutTime(warnLine(output, Map.of(), "pattern check"));
            assertThat(plain).contains(" " + System.getProperty("PID") + " --- ");
            System.clearProperty(systemProperty);

            for (int start = 1; start <= 2; start++) {
                String line = warnLine(output, Map.of(property, value), "pattern check");

                assertThat(System.getProperty(systemProperty))
                        .as("Spring Boot applied %s", property)
                        .isEqualTo(value);
                assertThat(withoutTime(line)).as("start %d", start).isEqualTo(plain);
                assertNoFragment(line);
            }
        } finally {
            restore(saved);
        }
    }

    /**
     * Privacy review N3: {@code logging.file.name} and {@code logging.structured.format.console} have no effect either,
     * on a first start and a re-initialisation: no file is written, no second appender appears (the wiring holds while
     * the context runs), and the console line is the same apart from its time. Not vacuous: Spring Boot applied each
     * (its system property holds the value).
     */
    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"logging.file.name", "logging.structured.format.console"})
    void aFileOrStructuredFormatPropertyHasNoEffect(String property, @TempDir Path directory, CapturedOutput output) {
        Path file = directory.resolve("labplatform-test.log");
        String value = property.equals("logging.file.name") ? file.toString() : "ecs";
        String systemProperty = property.equals("logging.file.name") ? "LOG_FILE" : "CONSOLE_LOG_STRUCTURED_FORMAT";
        Map<String, String> saved = saveAndClear(LOGGING_SYSTEM_PROPERTIES);
        try {
            String plain = withoutTime(warnLine(output, Map.of(), "format check"));
            for (int start = 1; start <= 2; start++) {
                String line = warnLine(output, Map.of(property, value), "format check");

                assertThat(System.getProperty(systemProperty))
                        .as("Spring Boot applied %s", property)
                        .isEqualTo(value);
                assertThat(withoutTime(line)).as("start %d", start).isEqualTo(plain);
                assertNoFragment(line);
                assertThat(file).as("no log file").doesNotExist();
            }
        } finally {
            restore(saved);
        }
    }

    /** {@code spring.application.name} of an accession-number shape: the replacement text and no fragment. */
    @Test
    void anIdentifierShapedApplicationNameIsScrubbed(CapturedOutput output) {
        Map<String, String> saved = saveAndClear(LOGGING_SYSTEM_PROPERTIES);
        try {
            for (int start = 1; start <= 2; start++) {
                String line = warnLine(output, Map.of("spring.application.name", ACCESSION), "name check");

                assertThat(line)
                        .as("start %d", start)
                        .contains("[" + IdentifierScrubber.ACCESSION_NUMBER + "] ")
                        .doesNotContain(ACCESSION)
                        .doesNotContain(lastEight(ACCESSION));
            }
        } finally {
            restore(saved);
        }
    }

    /**
     * The system property {@code PID} set (Spring Boot keeps one that exists) to an accession-number shape and to a
     * conversion, on a first start and a re-initialisation: the line holds the decimal process id and nothing of the
     * property, and the message is whole before scrubbing (its identifiers are replaced, no fragment). The case with
     * {@code PID} absent, outside Spring Boot, is in {@code ScrubbingEncoderTest}.
     */
    @ParameterizedTest
    @ValueSource(strings = {ACCESSION, "%replace(%m){'^..',''}"})
    void theProcessIdIsTheProcessesWhateverThePidProperty(String pid, CapturedOutput output) {
        Map<String, String> saved = saveAndClear(LOGGING_SYSTEM_PROPERTIES);
        try {
            System.setProperty("PID", pid);
            for (int start = 1; start <= 2; start++) {
                String line = warnLine(output, Map.of(), "pid check");

                assertThat(System.getProperty("PID"))
                        .as("Spring Boot kept the property")
                        .isEqualTo(pid);
                assertThat(line)
                        .as("start %d", start)
                        .contains(" " + ProcessHandle.current().pid() + " --- ")
                        .doesNotContain("%replace");
                assertNoFragment(line);
            }
        } finally {
            restore(saved);
        }
    }

    /**
     * A configuration document that gives the encoder a {@code <pattern>} stops the start, on a first start and a
     * re-initialisation, with the fixed text, which does not quote the pattern. Afterwards an ordinary start has the
     * whole wiring again (later tests in this JVM log through it).
     */
    @Test
    void aConfigurationThatGivesTheEncoderAPatternStopsTheStart(@TempDir Path directory) throws IOException {
        Path configuration = directory.resolve("logback-with-a-pattern.xml");
        Files.writeString(configuration, """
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
                """);
        try {
            for (int start = 1; start <= 2; start++) {
                Throwable failure = catchThrowable(() -> start(
                                "default",
                                Map.of("logging.config", configuration.toUri().toString()))
                        .close());

                assertThat(failure).as("start %d stopped", start).isNotNull();
                assertThat(textsOf(failure))
                        .as("start %d", start)
                        .contains(ScrubbingEncoder.PATTERN_REFUSED)
                        .doesNotContain("%.15m");
            }
        } finally {
            try (ConfigurableApplicationContext context = start("default")) {
                assertTheWiring("after the refused configuration");
            }
        }
    }

    /**
     * Starts, checks the wiring while the context runs, logs a WARN with both identifiers and {@code text}, closes, and
     * returns that line of the console.
     */
    private static String warnLine(CapturedOutput output, Map<String, ?> properties, String text) {
        int start = output.getAll().length();
        try (ConfigurableApplicationContext context = start("default", properties)) {
            assertTheWiring("with " + properties.keySet());
            LoggerFactory.getLogger(LoggingRedactionIT.class)
                    .warn(text + " record " + PATIENT + " in sample " + ACCESSION);
        }
        List<String> lines = output.getAll()
                .substring(start)
                .lines()
                .filter(line -> line.contains(text + " record "))
                .toList();
        assertThat(lines).as("the WARN line").hasSize(1);
        String line = lines.getFirst();
        assertThat(line)
                .contains(text + " record " + IdentifierScrubber.PATIENT_CODE + " in sample "
                        + IdentifierScrubber.ACCESSION_NUMBER);
        return line;
    }

    /** The line without its first field, the time. */
    private static String withoutTime(String line) {
        return line.substring(line.indexOf(' '));
    }

    /** Neither identifier, nor the last eight characters of either, nor the six after {@code P-}. */
    private static void assertNoFragment(String line) {
        assertThat(line)
                .doesNotContain(PATIENT)
                .doesNotContain(PATIENT.substring(2))
                .doesNotContain(ACCESSION)
                .doesNotContain(lastEight(ACCESSION));
    }

    private static String lastEight(String value) {
        return value.substring(value.length() - 8);
    }

    private static Map<String, String> saveAndClear(List<String> names) {
        Map<String, String> saved = new java.util.HashMap<>();
        for (String name : names) {
            saved.put(name, System.getProperty(name));
            System.clearProperty(name);
        }
        return saved;
    }

    private static void restore(Map<String, String> saved) {
        saved.forEach((name, value) -> {
            if (value == null) {
                System.clearProperty(name);
            } else {
                System.setProperty(name, value);
            }
        });
    }

    // ---- The configuration file, read as a document ----

    @Test
    void theConfigurationFileKeepsEverySinkBehindTheRedactingAppender() throws Exception {
        Document document;
        try (InputStream xml = getClass().getClassLoader().getResourceAsStream("logback-spring.xml")) {
            assertThat(xml).as("logback-spring.xml on the class path").isNotNull();
            document = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(xml);
        }

        List<Element> includes = elements(document, "include");
        assertThat(includes)
                .as("the only include is Spring Boot's defaults.xml")
                .singleElement()
                .satisfies(include -> assertThat(include.getAttribute("resource"))
                        .isEqualTo("org/springframework/boot/logging/logback/defaults.xml"));

        assertThat(elements(document, "turboFilter"))
                .singleElement()
                .satisfies(filter ->
                        assertThat(filter.getAttribute("class")).isEqualTo(LibraryLevelFloor.class.getName()));

        List<Element> appenderRefs = elements(document, "appender-ref");
        List<Element> outside = appenderRefs.stream()
                .filter(ref -> enclosingAppender(ref) == null)
                .toList();
        assertThat(outside)
                .as("exactly one appender-ref outside an appender: the root's, to REDACTING")
                .singleElement()
                .satisfies(ref -> {
                    assertThat(((Element) ref.getParentNode()).getTagName()).isEqualTo("root");
                    assertThat(ref.getAttribute("ref")).isEqualTo("REDACTING");
                });
        for (Element logger : elements(document, "logger")) {
            assertThat(logger.getElementsByTagName("appender-ref").getLength())
                    .as("logger %s has an appender-ref", logger.getAttribute("name"))
                    .isZero();
        }
        for (Element ref : appenderRefs) {
            Element appender = enclosingAppender(ref);
            if (appender != null) {
                assertThat(appender.getAttribute("name"))
                        .as("appender-ref %s sits inside REDACTING", ref.getAttribute("ref"))
                        .isEqualTo("REDACTING");
            }
        }

        List<Element> appenders = elements(document, "appender");
        assertThat(appenders).extracting(a -> a.getAttribute("name")).contains("REDACTING", "CONSOLE");
        for (Element appender : appenders) {
            if (appender.getAttribute("name").equals("REDACTING")) {
                assertThat(appender.getAttribute("class")).isEqualTo(RedactingAppender.class.getName());
                continue;
            }
            List<Element> encoders = children(appender, "encoder");
            assertThat(encoders)
                    .as("appender %s has a ScrubbingEncoder", appender.getAttribute("name"))
                    .singleElement()
                    .satisfies(encoder ->
                            assertThat(encoder.getAttribute("class")).isEqualTo(ScrubbingEncoder.class.getName()));
        }
        for (Element encoder : elements(document, "encoder")) {
            assertThat(encoder.getElementsByTagName("outputPatternAsHeader").getLength())
                    .as("an encoder sets outputPatternAsHeader")
                    .isZero();
            assertThat(encoder.hasAttribute("outputPatternAsHeader")).isFalse();
            // Correction 3: the pattern is the encoder's own constant; since M2.6v the file gives no charset either.
            assertThat(encoder.getElementsByTagName("pattern").getLength())
                    .as("an encoder is given a pattern")
                    .isZero();
            assertThat(encoder.hasAttribute("pattern")).isFalse();
        }
        // The classes named in the file are the ones in shared/logging (a rename fails here, not at startup).
        assertThat(LibraryLevelFloor.class.getName()).startsWith(LOGBACK_PACKAGE);
    }

    // ---- Helpers ----

    private static ConfigurableApplicationContext start(String profile) {
        return start(profile, Map.of());
    }

    /** A bare start, with {@code properties} as Spring Boot's default properties (the lowest precedence). */
    private static ConfigurableApplicationContext start(String profile, Map<String, ?> properties) {
        SpringApplication application = new SpringApplication(LoggingOnly.class);
        application.setWebApplicationType(WebApplicationType.NONE);
        application.setRegisterShutdownHook(false);
        application.setDefaultProperties(new java.util.HashMap<String, Object>(properties));
        // As a closed application leaves it: Spring Boot skips initialising logging while the logger context is marked
        // initialised, which another test class's context, still alive in this JVM's cache, keeps it (found at M2.6g's
        // gate, after FlywayQueryOutputIT). A new LoggingSystem's cleanUp only removes that mark, clears the statuses
        // and removes Spring Boot's own suppressing filter; the JUL bridge is reinstalled by the start.
        LoggingSystem.get(LoggingRedactionIT.class.getClassLoader()).cleanUp();
        // No configuration files (so no .env import) and no beans, as in LoggingPinsIT.
        ConfigurableApplicationContext context = application.run(
                "--spring.profiles.active=" + profile,
                "--spring.config.name=" + ProfileFilesWithoutDotEnv.NO_CONFIG_FILES);
        try {
            // The run-time check beside the scan: nothing in the started environment came from .env.
            ProfileFilesWithoutDotEnv.assertNothingFromDotEnv(context.getEnvironment());
        } catch (RuntimeException | Error failure) {
            context.close();
            throw failure;
        }
        return context;
    }

    private static LoggerContext loggerContext() {
        return (LoggerContext) LoggerFactory.getILoggerFactory();
    }

    /** {@code before} and the values (patient code, accession number, free text), as an exception's message. */
    private static String values(String before) {
        return SyntheticMarkers.compose(before, SyntheticMarkers.REDACTION_VALUES)
                .boundaryText();
    }

    private static List<Appender<ILoggingEvent>> appendersOf(Iterator<Appender<ILoggingEvent>> iterator) {
        List<Appender<ILoggingEvent>> appenders = new ArrayList<>();
        iterator.forEachRemaining(appenders::add);
        return appenders;
    }

    private static Set<Status> statuses(LoggerContext context) {
        Set<Status> statuses = Collections.newSetFromMap(new IdentityHashMap<>());
        statuses.addAll(context.getStatusManager().getCopyOfStatusList());
        return statuses;
    }

    private static List<Status> addedSince(LoggerContext context, Set<Status> before) {
        return context.getStatusManager().getCopyOfStatusList().stream()
                .filter(status -> !before.contains(status))
                .toList();
    }

    /** The class names and messages of a throwable, its causes and its suppressed throwables, to any depth. */
    static String textsOf(Throwable throwable) {
        StringBuilder texts = new StringBuilder();
        collect(throwable, texts, Collections.newSetFromMap(new IdentityHashMap<>()));
        return texts.toString();
    }

    private static void collect(Throwable throwable, StringBuilder texts, Set<Throwable> seen) {
        if (throwable == null || !seen.add(throwable)) {
            return;
        }
        texts.append(throwable.getClass().getName())
                .append(": ")
                .append(throwable.getMessage())
                .append('\n');
        collect(throwable.getCause(), texts, seen);
        for (Throwable suppressed : throwable.getSuppressed()) {
            collect(suppressed, texts, seen);
        }
    }

    private static List<Element> elements(Document document, String tag) {
        return elementsOf(document.getElementsByTagName(tag));
    }

    private static List<Element> elementsOf(NodeList nodes) {
        List<Element> elements = new ArrayList<>();
        for (int i = 0; i < nodes.getLength(); i++) {
            elements.add((Element) nodes.item(i));
        }
        return elements;
    }

    private static List<Element> children(Element parent, String tag) {
        List<Element> children = new ArrayList<>();
        for (Node child = parent.getFirstChild(); child != null; child = child.getNextSibling()) {
            if (child instanceof Element element && element.getTagName().equals(tag)) {
                children.add(element);
            }
        }
        return children;
    }

    /** The nearest {@code appender} element around {@code node}, or null. */
    private static Element enclosingAppender(Node node) {
        for (Node parent = node.getParentNode(); parent != null; parent = parent.getParentNode()) {
            if (parent instanceof Element element && element.getTagName().equals("appender")) {
                return element;
            }
        }
        return null;
    }

    /** No beans: only Spring Boot's startup (environment, logging) runs. */
    @Configuration(proxyBeanMethods = false)
    static class LoggingOnly {}

    /** A marker whose {@code toString()} throws an exception holding the values (Amendment 13, correction 2). */
    static final class ThrowingMarker implements Marker {

        private static final long serialVersionUID = 1L;

        @Override
        public String getName() {
            return "throwing";
        }

        @Override
        public void add(Marker reference) {}

        @Override
        public boolean remove(Marker reference) {
            return false;
        }

        @Override
        @Deprecated
        public boolean hasChildren() {
            return false;
        }

        @Override
        public boolean hasReferences() {
            return false;
        }

        @Override
        public Iterator<Marker> iterator() {
            return Collections.emptyIterator();
        }

        @Override
        public boolean contains(Marker other) {
            return false;
        }

        @Override
        public boolean contains(String name) {
            return false;
        }

        @Override
        public String toString() {
            throw new IllegalStateException(values("marker "));
        }
    }
}
