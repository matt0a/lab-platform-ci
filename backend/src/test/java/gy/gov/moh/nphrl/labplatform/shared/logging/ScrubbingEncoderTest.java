package gy.gov.moh.nphrl.labplatform.shared.logging;

import static gy.gov.moh.nphrl.labplatform.shared.logging.IdentifierScrubber.ACCESSION_NUMBER;
import static gy.gov.moh.nphrl.labplatform.shared.logging.IdentifierScrubber.PATIENT_CODE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.encoder.PatternLayoutEncoder;
import ch.qos.logback.classic.joran.JoranConfigurator;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.IThrowableProxy;
import ch.qos.logback.classic.spi.LoggerContextVO;
import ch.qos.logback.classic.spi.LoggingEvent;
import ch.qos.logback.classic.spi.ThrowableProxy;
import ch.qos.logback.core.ConsoleAppender;
import ch.qos.logback.core.CoreConstants;
import ch.qos.logback.core.OutputStreamAppender;
import ch.qos.logback.core.joran.spi.JoranException;
import ch.qos.logback.core.read.ListAppender;
import ch.qos.logback.core.status.Status;
import gy.gov.moh.nphrl.labplatform.ReporterWindow;
import gy.gov.moh.nphrl.labplatform.shared.logging.SafeTextTest.Captured;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.Marker;
import org.slf4j.event.KeyValuePair;
import org.slf4j.helpers.BasicMarkerFactory;
import org.springframework.boot.ansi.AnsiOutput;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

/**
 * {@link ScrubbingEncoder} (plan M2.6b, Amendment 13, measure 2), on the rendered bytes, behind
 * {@link RedactingAppender} as in the logging configuration: with the encoder's fixed console pattern (Spring Boot's
 * default, with the conversion rules of Spring Boot's own {@code defaults.xml}) and with a test pattern that also prints
 * {@code %marker}, {@code %X}, {@code %kvp}, {@code %caller{2}}, {@code %property} and the whole thread name, a patient
 * code and an accession number placed in each field of an event are not in the bytes, and the replacement texts are.
 * A scrubber or a layout that throws gives the fixed line and nothing of the rendered text; colours do not hide a
 * value; no header and no footer is written. Amendment 13, correction 3: the two fields the console pattern cuts to a
 * maximum width (the thread's and the logger's names) are scrubbed in the copy before the cut, the fallback event's too;
 * the pattern is a constant equal to Spring Boot's default, is not configurable, and holds the process id. All values
 * are synthetic.
 *
 * <p>The same failure through a REAL console appender with Spring Boot's status listener active, and its control with
 * the plain pattern encoder, are in {@code LoggingRedactionIT}, which has a Spring Boot start.
 */
@MarkerBoundary
class ScrubbingEncoderTest {

    static final String PATIENT = "P-7F3K9Q";
    static final String ACCESSION = "NPHRL-261208-0012";

    /** {@link #PATIENT} with an en dash in its hyphen's place and a soft hyphen inside (plan M2.6u, T5). */
    static final String PATIENT_LOOK_ALIKE = "P\u2013" + PATIENT.substring(2, 4) + "\u00AD" + PATIENT.substring(4);

    /** {@link #ACCESSION} with non-breaking hyphens and a zero-width space (plan M2.6u, T5). */
    static final String ACCESSION_LOOK_ALIKE =
            "NPHRL\u2011" + ACCESSION.substring(6, 12) + "\u2011\u200B" + ACCESSION.substring(13);
    // A value the scrubber does not know (it must not survive where the rendered text is withheld), and the values with
    // it, are the registry's SyntheticMarkers.ENCODER_NOTE and SyntheticMarkers.ENCODER_VALUES (Amendment 14,
    // correction 2).

    private static final String PROPERTY = "labplatform.test.property";

    /** Spring Boot's console pattern, resolved by logback from defaults.xml into a context property. */
    private static final String DEFAULTS = """
            <configuration>
              <include resource="org/springframework/boot/logging/logback/defaults.xml"/>
              <property scope="context" name="TEST_CONSOLE_LOG_PATTERN" value="${CONSOLE_LOG_PATTERN}"/>
            </configuration>
            """;

    private static final Pattern COLOUR = Pattern.compile("\\x1B\\[[0-9;]*m");

    /** Where a value is placed in an event. */
    enum Field {
        MESSAGE(true),
        THREAD_NAME(true),
        LOGGER_NAME(true),
        MARKER_NAME(false),
        MDC_KEY(false),
        MDC_VALUE(false),
        KEY_VALUE_KEY(false),
        KEY_VALUE_VALUE(false),
        CONTEXT_PROPERTY(false),
        FRAME_FILE_NAME(true),
        FRAME_METHOD_NAME(true),
        CALLER_DATA(false);

        /** Whether Spring Boot's default console pattern prints this field at all. */
        final boolean inDefaultPattern;

        Field(boolean inDefaultPattern) {
            this.inDefaultPattern = inDefaultPattern;
        }
    }

    static Stream<Arguments> placements() {
        List<Arguments> placements = new ArrayList<>();
        for (Field field : Field.values()) {
            for (String value : List.of(PATIENT, ACCESSION)) {
                placements.add(Arguments.of(field, value, false));
                if (field.inDefaultPattern) {
                    placements.add(Arguments.of(field, value, true));
                }
            }
        }
        return placements.stream();
    }

    @ParameterizedTest(name = "{1} in the {0}, default pattern: {2}")
    @MethodSource("placements")
    void aValueInAnyFieldIsNotInTheBytesAndTheReplacementIs(Field field, String value, boolean springBootPattern) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (RedactionHarness harness = new RedactionHarness(
                context -> sink(context, bytes, springBootPattern ? null : extendedPattern(), null))) {
            LoggingEvent event = event(harness.context, field, value);

            harness.redacting.doAppend(event);

            String rendered = bytes.toString(StandardCharsets.UTF_8);
            assertThat(rendered)
                    .as("rendered")
                    .isNotBlank()
                    .doesNotContain(value)
                    .doesNotContain(lastEight(value));
            String replacement = value.equals(PATIENT) ? PATIENT_CODE : ACCESSION_NUMBER;
            if (springBootPattern && field == Field.THREAD_NAME) {
                // Spring Boot's pattern prints the last 15 characters of a thread's name ([%15.15t]); the copy hands
                // the name on scrubbed (correction 3), so what shows is the end of the replacement text.
                assertThat(rendered).contains(lastCharacters(replacement, 15));
            } else {
                assertThat(rendered).contains(replacement);
            }
        }
    }

    // ---- Correction 3: the two fields the console pattern cuts ----

    /** A name and where the value sits in it. */
    record CutName(String description, boolean thread, String name, String value) {
        @Override
        public String toString() {
            return description;
        }
    }

    static Stream<CutName> cutNames() {
        List<CutName> names = new ArrayList<>();
        for (String value : List.of(PATIENT, ACCESSION, PATIENT_LOOK_ALIKE, ACCESSION_LOOK_ALIKE)) {
            // At the END of a thread name longer than 15 and of a logger name longer than 40.
            names.add(new CutName("thread name ending in " + value, true, "pool-1-worker-thread-" + value, value));
            names.add(new CutName(
                    "logger name ending in " + value,
                    false,
                    "com.example.invented.reporting.subsystem.worker." + value,
                    value));
            // At the START of a field just longer than its maximum width, so that the cut falls inside the value
            // (without correction 3 the bytes would hold "7F3K9Q" or "208-0012").
            names.add(new CutName(
                    "thread name starting with " + value,
                    true,
                    value + "-" + "w".repeat(Math.max(0, 15 - value.length())),
                    value));
            names.add(new CutName(
                    "logger name whose last segment starts with " + value,
                    false,
                    "gy.test." + value + "W".repeat(41 - value.length()),
                    value));
        }
        return names.stream();
    }

    /**
     * With Spring Boot's default console pattern, a value in a thread name longer than 15 characters or a logger name
     * longer than 40, where the pattern cuts the field: the bytes hold neither the value nor its last eight characters
     * (nor, for a patient code, the six after {@code P-}), and hold the visible part of the replacement text.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("cutNames")
    void aValueInAFieldThePatternCutsIsScrubbedBeforeTheCut(CutName cut) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (RedactionHarness harness = new RedactionHarness(context -> sink(context, bytes, null, null))) {
            LoggingEvent event = new LoggingEvent(
                    "fqcn",
                    harness.context.getLogger(cut.thread() ? "gy.test.Fields" : cut.name()),
                    Level.ERROR,
                    "placed",
                    null,
                    null);
            event.setThreadName(cut.thread() ? cut.name() : "main");
            event.setMDCPropertyMap(Map.of());

            harness.redacting.doAppend(event);

            String rendered = bytes.toString(StandardCharsets.UTF_8);
            assertThat(rendered)
                    .as(cut.description())
                    .doesNotContain(cut.value())
                    .doesNotContain(lastEight(cut.value()));
            if (cut.value().equals(PATIENT)) {
                assertThat(rendered).doesNotContain(PATIENT.substring(2));
            }
            if (cut.value().equals(PATIENT_LOOK_ALIKE)) {
                // Plan M2.6u, T5: the ASCII run after the look-alike characters is not left behind either.
                assertThat(rendered).doesNotContain(PATIENT.substring(4));
            }
            String scrubbed = IdentifierScrubber.scrub(cut.name());
            String visible = cut.thread()
                    ? lastCharacters(scrubbed, 15)
                    : lastCharacters(scrubbed.substring(scrubbed.lastIndexOf('.') + 1), 40);
            assertThat(visible).as("the visible part holds replacement text").containsAnyOf("code]", "number]");
            assertThat(rendered).as(cut.description()).contains(visible);
        }
    }

    /**
     * The copy {@link RedactingAppender} hands on, for a real event logged on a real thread: its thread name and logger
     * name hold the replacement texts; the original's are untouched (correction 3).
     */
    @Test
    void theCopyHandsOnTheThreadAndLoggerNamesScrubbed() throws InterruptedException {
        ListAppender<ILoggingEvent> behind = new ListAppender<>();
        try (RedactionHarness harness = new RedactionHarness(behind)) {
            String loggerName = "gy.test.reporting.worker." + PATIENT;
            String threadName = "pool-1-worker-" + ACCESSION;
            ch.qos.logback.classic.Logger logger = harness.context.getLogger(loggerName);
            logger.setAdditive(false);
            logger.addAppender(harness.redacting);
            logger.addAppender(harness.originals);
            Thread thread = new Thread(() -> logger.error("real event"), threadName);
            thread.start();
            thread.join();

            assertThat(behind.list).singleElement().satisfies(copy -> {
                assertThat(copy.getThreadName()).isEqualTo("pool-1-worker-" + ACCESSION_NUMBER);
                assertThat(copy.getLoggerName()).isEqualTo("gy.test.reporting.worker." + PATIENT_CODE);
            });
            // Not vacuous: the original event carries both values.
            assertThat(harness.lastOriginal().getThreadName()).isEqualTo(threadName);
            assertThat(harness.lastOriginal().getLoggerName()).isEqualTo(loggerName);
        }
    }

    // ---- Correction 3: the fixed pattern ----

    /**
     * The constant is Spring Boot's {@code CONSOLE_LOG_PATTERN} as {@code defaults.xml} in the Spring Boot jar gives it,
     * with every default taken and {@code ${PID:-}} replaced by the pid place, resolved here from the jar's own text (an
     * upgrade that changes the format fails here).
     */
    @Test
    void theConstantIsSpringBootsDefaultConsolePatternWithThePidPlace() throws Exception {
        assertThat(ScrubbingEncoder.CONSOLE_PATTERN).isEqualTo(springBootsConsolePatternWithThePidPlace());
    }

    /**
     * Neither the constant nor the pattern the encoder starts with holds a property reference ({@code ${NAME}}), the
     * started pattern holds the
     * decimal process id, and the conversion words that have a maximum width are exactly the thread's ({@code t}) and
     * the logger's: the two names the copy scrubs before the layout. A pattern that cut another field would fail here.
     */
    @Test
    void theStartedPatternHasNoPropertyThePidAndExactlyTwoMaximumWidths() {
        LoggerContext context = new LoggerContext();
        try {
            registerSpringBootsConversionRules(context);
            ScrubbingEncoder encoder = new ScrubbingEncoder();
            encoder.setContext(context);
            encoder.start();

            assertThat(encoder.isStarted()).isTrue();
            String started = encoder.getPattern();
            String pid = Long.toString(ProcessHandle.current().pid());
            assertThat(started)
                    .isEqualTo(ScrubbingEncoder.CONSOLE_PATTERN.replace(ScrubbingEncoder.PID_PLACE, pid))
                    .contains("%clr(" + pid + "){magenta}")
                    .doesNotContain("${");
            assertThat(ScrubbingEncoder.CONSOLE_PATTERN).doesNotContain("${");
            Matcher widths = Pattern.compile("%-?[0-9]*\\.-?[0-9]+([A-Za-z]+)").matcher(started);
            List<String> words = new ArrayList<>();
            while (widths.find()) {
                words.add(widths.group(1));
            }
            assertThat(words).as("conversion words with a maximum width").containsExactlyInAnyOrder("t", "logger");
        } finally {
            context.stop();
        }
    }

    /** An encoder created as Joran creates it and given a pattern does not start; the error does not quote it. */
    @Test
    void anEncoderGivenAPatternDoesNotStartAndRecordsTheFixedText() {
        LoggerContext context = new LoggerContext();
        try {
            ScrubbingEncoder encoder = new ScrubbingEncoder();
            encoder.setContext(context);
            encoder.setPattern("%.15m%n");
            encoder.start();

            assertThat(encoder.isStarted()).isFalse();
            assertThat(context.getStatusManager().getCopyOfStatusList())
                    .anySatisfy(status -> {
                        assertThat(status.getLevel()).isEqualTo(Status.ERROR);
                        assertThat(status.getMessage()).isEqualTo(ScrubbingEncoder.PATTERN_REFUSED);
                    })
                    .allSatisfy(status -> assertThat(status.getMessage()).doesNotContain("%.15m"));
            // Not started, it writes the fixed line and renders nothing.
            LoggingEvent event = new LoggingEvent(
                    "fqcn", context.getLogger("gy.test.Refused"), Level.WARN, "record " + ACCESSION, null, null);
            assertThat(new String(encoder.encode(event), StandardCharsets.UTF_8))
                    .isEqualTo("WARN " + ScrubbingEncoder.WITHHELD + CoreConstants.LINE_SEPARATOR);
        } finally {
            context.stop();
        }
    }

    /**
     * Privacy review N3: a pattern given AFTER start is ignored. The encoder keeps running with its pattern and keeps
     * scrubbing (no line is lost, none is rendered with the given pattern), records the fixed text, and a second start
     * after that is refused, as is a second start after a refusal.
     */
    @Test
    void aPatternGivenAfterStartIsIgnoredAndASecondStartIsRefused() {
        LoggerContext context = new LoggerContext();
        try {
            registerSpringBootsConversionRules(context);
            ScrubbingEncoder encoder = new ScrubbingEncoder();
            encoder.setContext(context);
            encoder.setCharset(StandardCharsets.UTF_8);
            encoder.start();
            String running = encoder.getPattern();

            encoder.setPattern("%.15m%n");

            assertThat(encoder.isStarted()).isTrue();
            assertThat(encoder.getPattern()).isEqualTo(running).isEqualTo(ScrubbingEncoder.consolePattern());
            LoggingEvent event = new LoggingEvent(
                    "fqcn", context.getLogger("gy.test.Late"), Level.WARN, "record " + ACCESSION, null, null);
            event.setThreadName("main");
            assertThat(new String(encoder.encode(event), StandardCharsets.UTF_8))
                    .contains("record " + ACCESSION_NUMBER)
                    .contains(" --- ")
                    .doesNotContain(lastEight(ACCESSION));
            assertThat(context.getStatusManager().getCopyOfStatusList())
                    .anySatisfy(status -> assertThat(status.getMessage()).isEqualTo(ScrubbingEncoder.PATTERN_IGNORED))
                    .allSatisfy(status -> assertThat(status.getMessage()).doesNotContain("%.15m"));

            encoder.stop();
            encoder.start();
            assertThat(encoder.isStarted()).as("restarted after a late pattern").isFalse();
            encoder.start();
            assertThat(encoder.isStarted())
                    .as("a second start after the refusal")
                    .isFalse();
        } finally {
            context.stop();
        }
    }

    /**
     * Privacy review N3: a {@code <layout>} element given to the encoder in a configuration document is refused like a
     * pattern: an error status with the fixed text, no throwable attached, and the encoder does not start (logback's
     * own base class would throw from {@code setLayout}, which Joran records with the exception).
     */
    @Test
    void aLayoutElementIsRefusedLikeAPattern() throws JoranException {
        LoggerContext context = new LoggerContext();
        try {
            JoranConfigurator configurator = new JoranConfigurator();
            configurator.setContext(context);
            configurator.doConfigure(new ByteArrayInputStream("""
                    <configuration>
                      <include resource="org/springframework/boot/logging/logback/defaults.xml"/>
                      <appender name="CONSOLE" class="ch.qos.logback.core.ConsoleAppender">
                        <encoder class="gy.gov.moh.nphrl.labplatform.shared.logging.ScrubbingEncoder">
                          <layout class="ch.qos.logback.classic.PatternLayout">
                            <pattern>%.15m%n</pattern>
                          </layout>
                        </encoder>
                      </appender>
                      <root level="INFO"><appender-ref ref="CONSOLE"/></root>
                    </configuration>
                    """.getBytes(StandardCharsets.UTF_8)));

            ConsoleAppender<ILoggingEvent> console = (ConsoleAppender<ILoggingEvent>)
                    context.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME).getAppender("CONSOLE");
            assertThat(console.getEncoder()).isInstanceOf(ScrubbingEncoder.class);
            assertThat(console.getEncoder().isStarted()).isFalse();
            assertThat(context.getStatusManager().getCopyOfStatusList())
                    .anySatisfy(status -> {
                        assertThat(status.getLevel()).isEqualTo(Status.ERROR);
                        assertThat(status.getMessage()).isEqualTo(ScrubbingEncoder.PATTERN_REFUSED);
                    })
                    .noneSatisfy(status -> assertThat(status.getMessage()).contains("setLayout"));
            // What the encoder itself records does not quote the layout's pattern.
            assertThat(context.getStatusManager().getCopyOfStatusList())
                    .filteredOn(status -> status.getOrigin() == console.getEncoder())
                    .isNotEmpty()
                    .allSatisfy(status -> {
                        assertThat(status.getMessage()).doesNotContain("%.15m");
                        assertThat(status.getThrowable()).isNull();
                    });
        } finally {
            context.stop();
        }
    }

    /** The same, given by a {@code <pattern>} element in a configuration document. */
    @Test
    void anEncoderGivenAPatternElementDoesNotStartAndRecordsTheFixedText() throws JoranException {
        LoggerContext context = new LoggerContext();
        try {
            JoranConfigurator configurator = new JoranConfigurator();
            configurator.setContext(context);
            configurator.doConfigure(new ByteArrayInputStream("""
                    <configuration>
                      <include resource="org/springframework/boot/logging/logback/defaults.xml"/>
                      <appender name="CONSOLE" class="ch.qos.logback.core.ConsoleAppender">
                        <encoder class="gy.gov.moh.nphrl.labplatform.shared.logging.ScrubbingEncoder">
                          <pattern>%.15m%n</pattern>
                        </encoder>
                      </appender>
                      <root level="INFO"><appender-ref ref="CONSOLE"/></root>
                    </configuration>
                    """.getBytes(StandardCharsets.UTF_8)));

            ConsoleAppender<ILoggingEvent> console = (ConsoleAppender<ILoggingEvent>)
                    context.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME).getAppender("CONSOLE");
            assertThat(console).isNotNull();
            assertThat(console.getEncoder()).isInstanceOf(ScrubbingEncoder.class);
            assertThat(console.getEncoder().isStarted()).isFalse();
            assertThat(context.getStatusManager().getCopyOfStatusList())
                    .anySatisfy(status -> {
                        assertThat(status.getLevel()).isEqualTo(Status.ERROR);
                        assertThat(status.getMessage()).isEqualTo(ScrubbingEncoder.PATTERN_REFUSED);
                    })
                    .allSatisfy(status -> assertThat(status.getMessage()).doesNotContain("%.15m"));
        } finally {
            context.stop();
        }
    }

    /**
     * The encoder outside Spring Boot, with the system property {@code PID} absent, of an accession-number shape, and a
     * conversion: the line holds the decimal process id and nothing of the property, and the message is whole before
     * scrubbing (its identifiers are replaced, no fragment).
     */
    @ParameterizedTest(name = "PID property: {0}")
    @NullSource
    @ValueSource(strings = {ACCESSION, "%replace(%m){'^..',''}"})
    void theProcessIdIsTheProcessesWhateverThePidProperty(String property) {
        String before = System.getProperty("PID");
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try {
            if (property == null) {
                System.clearProperty("PID");
            } else {
                System.setProperty("PID", property);
            }
            try (RedactionHarness harness = new RedactionHarness(context -> sink(context, bytes, null, null))) {
                harness.logger.warn("record " + PATIENT + " in " + ACCESSION);

                String rendered = bytes.toString(StandardCharsets.UTF_8);
                String pid = Long.toString(ProcessHandle.current().pid());
                assertThat(rendered)
                        .contains(" " + pid + " --- ")
                        .contains("record " + PATIENT_CODE + " in " + ACCESSION_NUMBER)
                        .doesNotContain(PATIENT)
                        .doesNotContain(lastEight(ACCESSION))
                        .doesNotContain("%replace");
            }
        } finally {
            if (before == null) {
                System.clearProperty("PID");
            } else {
                System.setProperty("PID", before);
            }
        }
    }

    /**
     * Correction 3, the fallback event: a copy forced to fail (a proxy whose {@code getClassName()} throws), on a logger
     * whose last segment of 41 characters starts with an identifier, logged from a thread whose name ends in an
     * accession number. The fallback's names hold the replacement text, and the bytes under the fixed pattern hold
     * neither identifier nor its last eight characters.
     */
    @Test
    void theFallbackEventHandsOnItsNamesScrubbed() throws InterruptedException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (RedactionHarness harness = new RedactionHarness(context -> sink(context, bytes, null, null))) {
            ListAppender<ILoggingEvent> list = new ListAppender<>();
            list.setContext(harness.context);
            list.start();
            harness.redacting.addAppender(list);
            String segment = PATIENT + "W".repeat(41 - PATIENT.length());
            String loggerName = "gy.test." + segment;
            String threadName = "pool-1-worker-" + ACCESSION;
            LoggingEvent failing =
                    new LoggingEvent("fqcn", harness.context.getLogger(loggerName), Level.ERROR, "record", null, null) {
                        @Override
                        public IThrowableProxy getThrowableProxy() {
                            return new RedactingAppenderTest.Delegating(
                                    new ThrowableProxy(new IllegalStateException("x"))) {
                                @Override
                                public String getClassName() {
                                    throw new IllegalStateException("class name " + PATIENT + " " + ACCESSION);
                                }
                            };
                        }
                    };
            Thread thread = new Thread(() -> harness.redacting.doAppend(failing), threadName);
            thread.start();
            thread.join();

            assertThat(list.list).singleElement().satisfies(fallback -> {
                assertThat(fallback.getMessage()).isEqualTo(RedactedEvent.REDACTION_FAILED);
                assertThat(fallback.getThreadName()).isEqualTo("pool-1-worker-" + ACCESSION_NUMBER);
                assertThat(fallback.getLoggerName())
                        .isEqualTo("gy.test." + PATIENT_CODE + "W".repeat(41 - PATIENT.length()));
            });
            String rendered = bytes.toString(StandardCharsets.UTF_8);
            assertThat(rendered)
                    .contains(RedactedEvent.REDACTION_FAILED)
                    .doesNotContain(PATIENT)
                    .doesNotContain(PATIENT.substring(2))
                    .doesNotContain(ACCESSION)
                    .doesNotContain(lastEight(ACCESSION));
        }
    }

    private static String lastEight(String value) {
        return lastCharacters(value, 8);
    }

    private static String lastCharacters(String text, int count) {
        return text.substring(Math.max(0, text.length() - count));
    }

    @Test
    void theAppendersFallbackEventIsScrubbedToo() {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (RedactionHarness harness = new RedactionHarness(context -> sink(context, bytes, null, null))) {
            LoggingEvent failing =
                    new LoggingEvent(
                            "fqcn",
                            harness.context.getLogger("gy.test." + PATIENT),
                            Level.ERROR,
                            "record",
                            null,
                            null) {
                        @Override
                        public IThrowableProxy getThrowableProxy() {
                            throw new IllegalStateException("copy fails " + ACCESSION);
                        }
                    };

            Captured captured = Captured.during(() -> harness.redacting.doAppend(failing));

            String rendered = bytes.toString(StandardCharsets.UTF_8);
            assertThat(rendered)
                    .contains(RedactedEvent.REDACTION_FAILED)
                    .contains("gy.test." + PATIENT_CODE)
                    .doesNotContain(PATIENT)
                    .doesNotContain(ACCESSION);
            assertThat(captured.out() + captured.err()).doesNotContain(PATIENT).doesNotContain(ACCESSION);
        }
    }

    @Test
    void aScrubberThatThrowsGivesTheFixedLineAndNothingOfTheRenderedText() {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        UnaryOperator<String> throwing = text -> {
            throw new IllegalStateException("scrubbing " + text);
        };
        try (RedactionHarness harness = new RedactionHarness(context -> sink(context, bytes, null, throwing))) {
            Captured captured = Captured.during(() -> assertThatCode(() -> harness.logger.error(
                            "rendered {} {} {}", PATIENT, ACCESSION, SyntheticMarkers.ENCODER_NOTE.boundaryText()))
                    .doesNotThrowAnyException());

            assertThat(bytes.toString(StandardCharsets.UTF_8))
                    .isEqualTo("ERROR " + ScrubbingEncoder.WITHHELD + CoreConstants.LINE_SEPARATOR);
            MarkerAssertions.lacks(captured.out() + captured.err(), SyntheticMarkers.ENCODER_VALUES);
            assertNoValueInStatuses(harness.context);
            assertThat(harness.context.getStatusManager().getCopyOfStatusList())
                    .as("the failure is recorded by its class name, without a throwable")
                    .anySatisfy(
                            status -> assertThat(status.getMessage()).contains(IllegalStateException.class.getName()));
        }
    }

    @Test
    void aLayoutThatThrowsGivesTheFixedLineAndNothingOfTheRenderedText() {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (RedactionHarness harness = new RedactionHarness(context -> sink(context, bytes, "%m %marker%n", null))) {
            Captured captured = Captured.during(() -> assertThatCode(() -> harness.logger
                            .atError()
                            .addMarker(new ThrowingMarker())
                            .log(SyntheticMarkers.compose("rendered ", SyntheticMarkers.ENCODER_NOTE)
                                    .boundaryText()))
                    .doesNotThrowAnyException());

            assertThat(bytes.toString(StandardCharsets.UTF_8))
                    .isEqualTo("ERROR " + ScrubbingEncoder.WITHHELD + CoreConstants.LINE_SEPARATOR);
            MarkerAssertions.lacks(captured.out() + captured.err(), SyntheticMarkers.ENCODER_VALUES);
            assertNoValueInStatuses(harness.context);
        }
    }

    @Test
    void colourSequencesBetweenThePrefixAndTheRestDoNotHideACode() {
        AnsiOutput.Enabled before = AnsiOutput.getEnabled();
        AnsiOutput.setEnabled(AnsiOutput.Enabled.ALWAYS);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        String pattern = "%clr(P-){red}%msg%n";
        try (RedactionHarness harness = new RedactionHarness(context -> sink(context, bytes, pattern, null))) {
            harness.logger.error(PATIENT.substring(2));

            String rendered = bytes.toString(StandardCharsets.UTF_8);
            // Not vacuous: the colour output is on, and it falls between "P-" and the rest of the code.
            assertThat(rendered).contains("\u001B[");
            String withoutColours = COLOUR.matcher(rendered).replaceAll("");
            assertThat(withoutColours)
                    .isEqualTo(PATIENT_CODE + CoreConstants.LINE_SEPARATOR)
                    .doesNotContain(PATIENT.substring(2))
                    .doesNotContain("P-");
        } finally {
            AnsiOutput.setEnabled(before);
        }
    }

    /**
     * The console-line pattern the reporter windows and {@code HealthUnknownSegmentIT} read levels with
     * ({@link ReporterWindow#CONSOLE_LINE}) reads a line this encoder renders at ERROR with its fixed pattern (code
     * review round 1 of unit F-U1, suggestion 2): the level is {@code ERROR}. With colour off, as in the tests.
     */
    @Test
    void theConsoleLinePatternReadsTheLevelOfARenderedErrorLine() {
        AnsiOutput.Enabled before = AnsiOutput.getEnabled();
        AnsiOutput.setEnabled(AnsiOutput.Enabled.NEVER);
        try {
            String line = renderedErrorLine();
            assertThat(line).doesNotContain("\u001B[");
            Matcher console = ReporterWindow.CONSOLE_LINE.matcher(line);
            assertThat(console.matches())
                    .as("the console-line pattern reads the rendered line")
                    .isTrue();
            assertThat(console.group(1)).isEqualTo("ERROR");
        } finally {
            AnsiOutput.setEnabled(before);
        }
    }

    /**
     * With ANSI colour on, the same line wraps the level in colour sequences and the pattern reads nothing: a check of
     * ERROR lines must run with colour off (it does in the tests; {@code HealthUnknownSegmentIT} asserts it). With the
     * sequences removed, the line reads again.
     */
    @Test
    void withColourOnTheConsoleLinePatternReadsNoLevel() {
        AnsiOutput.Enabled before = AnsiOutput.getEnabled();
        AnsiOutput.setEnabled(AnsiOutput.Enabled.ALWAYS);
        try {
            String line = renderedErrorLine();
            assertThat(line).as("colour is on").contains("\u001B[");
            assertThat(ReporterWindow.CONSOLE_LINE.matcher(line).matches())
                    .as("the pattern on the coloured line")
                    .isFalse();
            Matcher plain =
                    ReporterWindow.CONSOLE_LINE.matcher(COLOUR.matcher(line).replaceAll(""));
            assertThat(plain.matches())
                    .as("the pattern on the line without its colour")
                    .isTrue();
            assertThat(plain.group(1)).isEqualTo("ERROR");
        } finally {
            AnsiOutput.setEnabled(before);
        }
    }

    /** One ERROR event rendered by a started encoder with the fixed console pattern: its first line. */
    private static String renderedErrorLine() {
        LoggerContext context = new LoggerContext();
        try {
            registerSpringBootsConversionRules(context);
            ScrubbingEncoder encoder = new ScrubbingEncoder();
            encoder.setContext(context);
            encoder.start();
            LoggingEvent event = new LoggingEvent(
                    "fqcn", context.getLogger("gy.test.ConsoleLine"), Level.ERROR, "a failure", null, null);
            event.setThreadName("main");
            return new String(encoder.encode(event), StandardCharsets.UTF_8)
                    .lines()
                    .findFirst()
                    .orElseThrow();
        } finally {
            context.stop();
        }
    }

    @Test
    void noHeaderAndNoFooterAreWrittenWhateverIsConfigured() {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        LoggerContext context = new LoggerContext();
        try {
            ScrubbingEncoder encoder = new ScrubbingEncoder("%m%n");
            encoder.setContext(context);
            encoder.setOutputPatternAsHeader(true);
            encoder.start();
            OutputStreamAppender<ILoggingEvent> appender = appender(context, bytes, encoder);

            appender.stop();

            assertThat(bytes.size()).as("no header and no footer bytes").isZero();
            assertThat(encoder.headerBytes()).isEmpty();
            assertThat(encoder.footerBytes()).isEmpty();
            // Not vacuous: the plain pattern encoder, configured the same way, writes the pattern as a header.
            PatternLayoutEncoder plain = new PatternLayoutEncoder();
            plain.setContext(context);
            plain.setPattern("%m%n");
            plain.setOutputPatternAsHeader(true);
            plain.start();
            assertThat(new String(plain.headerBytes(), StandardCharsets.UTF_8)).contains("%m%n");
        } finally {
            context.stop();
        }
    }

    @Test
    void aLineWithoutAnIdentifierIsTheLayoutsBytesExactly() {
        LoggerContext context = new LoggerContext();
        try {
            // Spring Boot's own console pattern, resolved by logback from defaults.xml as Spring Boot resolves it, with
            // the PID property it sets to the process id.
            context.putProperty("PID", Long.toString(ProcessHandle.current().pid()));
            String springBoots = springBootsConsolePattern(context);
            ScrubbingEncoder ours = new ScrubbingEncoder();
            ours.setContext(context);
            ours.setCharset(StandardCharsets.UTF_8);
            ours.start();
            PatternLayoutEncoder plain = new PatternLayoutEncoder();
            plain.setContext(context);
            plain.setPattern(springBoots);
            plain.setCharset(StandardCharsets.UTF_8);
            plain.start();
            LoggingEvent event = new LoggingEvent(
                    "fqcn",
                    context.getLogger("gy.test.Plain"),
                    Level.WARN,
                    "an ordinary line - with hyphens, 100% and HikariPool-1",
                    new IllegalStateException("plain"),
                    null);
            event.setThreadName("main");

            assertThat(ours.encode(event)).isEqualTo(plain.encode(event));
        } finally {
            context.stop();
        }
    }

    // ---- Events ----

    /** An event at ERROR on the harness's context with {@code value} in {@code field}, and nothing else of it. */
    private static LoggingEvent event(LoggerContext context, Field field, String value) {
        String loggerName = field == Field.LOGGER_NAME ? "gy.test." + value : "gy.test.Fields";
        Throwable failure = null;
        if (field == Field.FRAME_FILE_NAME || field == Field.FRAME_METHOD_NAME) {
            failure = new IllegalStateException("plain");
            failure.setStackTrace(new StackTraceElement[] {
                field == Field.FRAME_FILE_NAME
                        ? new StackTraceElement("gy.test.Frames", "method", value + ".java", 7)
                        : new StackTraceElement("gy.test.Frames", value, "Frames.java", 7)
            });
        }
        LoggingEvent event = new LoggingEvent(
                "fqcn",
                context.getLogger(loggerName),
                Level.ERROR,
                field == Field.MESSAGE ? "registered " + value : "placed",
                failure,
                null);
        event.setThreadName(field == Field.THREAD_NAME ? value : "main");
        if (field == Field.MARKER_NAME) {
            event.addMarker(new BasicMarkerFactory().getDetachedMarker(value));
        }
        if (field == Field.MDC_KEY) {
            event.setMDCPropertyMap(Map.of(value, "x"));
        } else if (field == Field.MDC_VALUE) {
            event.setMDCPropertyMap(Map.of("k", value));
        } else {
            event.setMDCPropertyMap(Map.of());
        }
        if (field == Field.KEY_VALUE_KEY) {
            event.addKeyValuePair(new KeyValuePair(value, "x"));
        } else if (field == Field.KEY_VALUE_VALUE) {
            event.addKeyValuePair(new KeyValuePair("k", value));
        }
        if (field == Field.CONTEXT_PROPERTY) {
            event.setLoggerContextRemoteView(new LoggerContextVO(context.getName(), Map.of(PROPERTY, value), 0L));
        }
        event.setCallerData(new StackTraceElement[] {
            new StackTraceElement("gy.test.Caller", field == Field.CALLER_DATA ? value : "call", "Caller.java", 3),
            new StackTraceElement("gy.test.Caller", "outer", "Caller.java", 9)
        });
        return event;
    }

    // ---- Code review of M2-U2a, round 1, finding 1: a value across an argument and its neighbours ----

    /**
     * The values tried across an argument's edge: the registry's codes, with an encoded hyphen, and overlapping. The
     * coloured code is not among them since round 2 (point C): a colour inside an argument is removed before the
     * encoder sees the line, so its own tests are below ({@code aControlSequenceInsideAnArgument…}).
     */
    static final List<SyntheticMarkers.Marker> ACROSS = List.of(
            SyntheticMarkers.IdentifierShaped.PATIENT,
            SyntheticMarkers.IdentifierShaped.ACCESSION,
            SyntheticMarkers.IdentifierShaped.PATIENT_ENCODED,
            SyntheticMarkers.IdentifierShaped.OVERLAPPING);

    /** A type that is not on {@link SafeText#LISTED}: printed by its identity, its data hidden. */
    record Carrier(String text) {}

    /** The value whose four-character runs an output must not hold (for the coloured code, the plain code's). */
    private static SyntheticMarkers.Marker runsOf(SyntheticMarkers.Marker shape) {
        return shape == SyntheticMarkers.IdentifierShaped.PATIENT_COLOURED
                ? SyntheticMarkers.IdentifierShaped.PATIENT
                : shape;
    }

    /**
     * The MESSAGE part of the line one WARN event gives through the redacting appender and the scrubbing encoder: the
     * text after the console pattern's {@code " : "}. Only the message can carry an argument; the line's other fields
     * (the time with its milliseconds and offset, the process id) are digits and hyphens that a run of four characters
     * of a value can match by chance (seen at the gate: {@code .208-04:00} holds {@code 208-}).
     */
    private static String rendered(String pattern, Object... arguments) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (RedactionHarness harness = new RedactionHarness(context -> sink(context, bytes, null, null))) {
            harness.logger.warn(pattern, arguments);
        }
        String line = bytes.toString(StandardCharsets.UTF_8);
        int separator = line.indexOf(" : ");
        assertThat(separator)
                .as("the console pattern's separator before the message")
                .isNotNegative();
        return line.substring(separator + 3);
    }

    /**
     * The reviewer's case: pattern {@code "{}2"}, argument 1,985 characters then {@code NPHRL-261208-001}. Before the
     * fix the line held {@code NPHRL-261208-00[withheld]2}; now the argument is withheld whole and nothing of the value
     * remains.
     */
    @Test
    void theReviewersCaseLeavesNothingOfTheValue() {
        SyntheticMarkers.Marker accession = SyntheticMarkers.IdentifierShaped.ACCESSION;
        int n = SafeTextTest.lengthOf(accession);
        String line = rendered(
                "{}" + SafeTextTest.tail(accession, n - 1),
                // 1,985 characters, then the first 16 of the value: 2,001, one over the budget.
                "x".repeat(SafeText.MAX_CHARS - (n - 1) + 1) + SafeTextTest.head(accession, n - 1));

        // Booleans only: a failure must not print the line, which could hold the value.
        assertThat(line.contains(SafeText.TOO_LONG + SafeTextTest.tail(accession, n - 1)))
                .as("the token, then the pattern's own character")
                .isTrue();
        MarkerAssertions.lacksFragments(line, accession, 4);
    }

    /**
     * A value split at every offset between an argument and the message pattern, in both directions. Within the budget,
     * the encoder sees the assembled line and replaces the value whole (the positive control); with the argument over
     * the budget, the argument is withheld whole, and where the pattern's own part is three characters or fewer no run
     * of four characters of the value remains. The over-long cases stop at three characters of pattern on purpose: a
     * pattern is the developer's constant text, not data, so four or more characters of a value written into the
     * pattern itself would be printed as the pattern always is, and that is outside what these tests check.
     */
    @Test
    void aValueAcrossAnArgumentAndThePatternIsReplacedOrLeavesNothing() {
        List<String> wrong = new ArrayList<>();
        for (SyntheticMarkers.Marker shape : ACROSS) {
            int n = SafeTextTest.lengthOf(shape);
            for (int k = 1; k < n; k++) {
                String where = shape.name() + ", offset " + k;
                String head = SafeTextTest.head(shape, k);
                String tail = SafeTextTest.tail(shape, k);
                check(
                        wrong,
                        where + ", argument then pattern",
                        () -> MarkerAssertions.holdsReplaced(rendered("{}" + tail, "note " + head), shape));
                check(
                        wrong,
                        where + ", pattern then argument",
                        () -> MarkerAssertions.holdsReplaced(rendered(head + "{}", tail + " note"), shape));
                if (n - k <= 3) {
                    String line = rendered("{}" + tail, "x".repeat(SafeText.MAX_CHARS) + head);
                    check(wrong, where + ", over-long argument then pattern", () -> {
                        assertThat(line.contains(SafeText.TOO_LONG))
                                .as("the token")
                                .isTrue();
                        MarkerAssertions.lacksFragments(line, runsOf(shape), 4);
                    });
                }
                if (k <= 3) {
                    String line = rendered(head + "{}", tail + "x".repeat(SafeText.MAX_CHARS));
                    check(wrong, where + ", pattern then over-long argument", () -> {
                        assertThat(line.contains(SafeText.TOO_LONG))
                                .as("the token")
                                .isTrue();
                        MarkerAssertions.lacksFragments(line, runsOf(shape), 4);
                    });
                }
            }
        }
        assertThat(wrong)
                .as("values, offsets and directions that print part of a value")
                .isEmpty();
    }

    /**
     * Two adjacent arguments that each hold part of one value: within the budget the value is replaced as one, also
     * when it is a patient code overlapping an accession number (scrubbing each argument alone would leave
     * {@code [patient code]L-261208-0012}). With EITHER argument over the budget (code review of M2-U2a, round 2,
     * finding 1), at every offset, nothing of the value remains: the long one is the token, and its neighbour, which is
     * data too, is withheld with it. No case is left out: the round-1 version stopped at three characters on the
     * neighbour's side, and the reviewer's cases lay beyond that.
     */
    @Test
    void twoAdjacentArgumentsThatFormOneValueAreReplacedAsOne() {
        List<String> wrong = new ArrayList<>();
        for (SyntheticMarkers.Marker shape : ACROSS) {
            int n = SafeTextTest.lengthOf(shape);
            for (int k = 1; k < n; k++) {
                String where = shape.name() + ", offset " + k;
                String head = SafeTextTest.head(shape, k);
                String tail = SafeTextTest.tail(shape, k);
                check(wrong, where, () -> MarkerAssertions.holdsReplaced(rendered("{}{}", head, tail), shape));
                String leftLong = rendered("{}{}", "x".repeat(SafeText.MAX_CHARS) + head, tail);
                check(wrong, where + ", first argument over-long", () -> {
                    assertThat(leftLong.strip().equals(SafeText.TOO_LONG + SafeText.WITH_A_WITHHELD_ONE))
                            .as("the token, then the neighbour withheld")
                            .isTrue();
                    MarkerAssertions.lacksFragments(leftLong, runsOf(shape), 3);
                });
                String rightLong = rendered("{}{}", head, tail + "x".repeat(SafeText.MAX_CHARS));
                check(wrong, where + ", second argument over-long", () -> {
                    assertThat(rightLong.strip().equals(SafeText.WITH_A_WITHHELD_ONE + SafeText.TOO_LONG))
                            .as("the neighbour withheld, then the token")
                            .isTrue();
                    MarkerAssertions.lacksFragments(rightLong, runsOf(shape), 3);
                });
            }
        }
        assertThat(wrong).as("values and offsets that print part of a value").isEmpty();
    }

    /**
     * The reviewer's two cases of round 2, finding 1, as reported: pattern {@code "{}{}"}; 2,000 characters then
     * {@code NPHRL-}, and {@code 261208-0012} (it printed {@code [argument withheld: too long]261208-0012}); and the
     * mirror, {@code NPHRL-261208-} and {@code 0012} then 2,000 characters.
     */
    @Test
    void theReviewersCasesOfRoundTwoLeaveNothingOfTheValue() {
        SyntheticMarkers.Marker accession = SyntheticMarkers.IdentifierShaped.ACCESSION;
        String first = rendered(
                "{}{}",
                "x".repeat(SafeText.MAX_CHARS) + SafeTextTest.head(accession, 6),
                SafeTextTest.tail(accession, 6));
        String mirror = rendered(
                "{}{}",
                SafeTextTest.head(accession, 13),
                SafeTextTest.tail(accession, 13) + "x".repeat(SafeText.MAX_CHARS));

        // Booleans only: a failure must not print a line that could hold the value.
        assertThat(first.strip().equals(SafeText.TOO_LONG + SafeText.WITH_A_WITHHELD_ONE))
                .as("the first case")
                .isTrue();
        assertThat(mirror.strip().equals(SafeText.WITH_A_WITHHELD_ONE + SafeText.TOO_LONG))
                .as("the mirror")
                .isTrue();
        MarkerAssertions.lacksFragments(first, accession, 3);
        MarkerAssertions.lacksFragments(mirror, accession, 3);
    }

    /**
     * Three adjacent arguments that hold a value in three parts, the over-long one in each place in turn: every
     * argument is withheld, the long one as {@link SafeText#TOO_LONG}, and nothing of the value remains.
     */
    @Test
    void threeArgumentsWithTheLongOneInEachPlaceLeaveNothingOfTheValue() {
        List<String> wrong = new ArrayList<>();
        for (SyntheticMarkers.Marker shape : ACROSS) {
            int n = SafeTextTest.lengthOf(shape);
            int one = n / 3;
            int two = 2 * n / 3;
            String a = SafeTextTest.head(shape, one);
            String b = SafeTextTest.tail(shape, one).substring(0, two - one);
            String c = SafeTextTest.tail(shape, two);
            String filler = "x".repeat(SafeText.MAX_CHARS);
            String[][] cases = {
                {filler + a, b, c}, {a, b + filler, c}, {a, b, c + filler},
            };
            for (int place = 0; place < 3; place++) {
                String line = rendered("{}{}{}", (Object[]) cases[place]);
                StringBuilder expected = new StringBuilder();
                for (int i = 0; i < 3; i++) {
                    expected.append(i == place ? SafeText.TOO_LONG : SafeText.WITH_A_WITHHELD_ONE);
                }
                String where = shape.name() + ", the long one in place " + (place + 1);
                check(wrong, where, () -> {
                    assertThat(line.strip().equals(expected.toString()))
                            .as("every argument withheld")
                            .isTrue();
                    MarkerAssertions.lacksFragments(line, runsOf(shape), 3);
                });
            }
        }
        assertThat(wrong).as("values and places that print part of a value").isEmpty();
    }

    /**
     * Round 2, point C: a terminal control sequence inside an argument's data (a colour, in its two-byte and its
     * one-byte form) is removed before the encoder sees the line, so the value is whole and replaced, at every place
     * in every value kind, and the line holds no control character.
     */
    @Test
    void aControlSequenceInsideAnArgumentIsRemovedAndTheValueReplacedWhole() {
        List<String> wrong = new ArrayList<>();
        List<String> sequences = List.of("\u001B[31m", "\u001B[0;1m", "\u009B31m");
        for (SyntheticMarkers.Marker shape : ACROSS) {
            int n = SafeTextTest.lengthOf(shape);
            for (int k = 1; k < n; k++) {
                for (int form = 0; form < sequences.size(); form++) {
                    String line = rendered(
                            "record {}",
                            SafeTextTest.head(shape, k) + sequences.get(form) + SafeTextTest.tail(shape, k));
                    String where = shape.name() + ", offset " + k + ", form " + form;
                    check(wrong, where, () -> {
                        MarkerAssertions.holdsReplaced(line, shape);
                        assertThat(line.indexOf('\u001B') < 0 && line.indexOf('\u009B') < 0)
                                .as("no control character left")
                                .isTrue();
                    });
                }
            }
        }
        assertThat(wrong).as("values, places and forms not replaced whole").isEmpty();
    }

    /**
     * Round 2, point C: a control sequence begun in one argument and ended in the next, an escape of another kind, and
     * a C1 control character: the argument is withheld whole, and its neighbour with it.
     */
    @Test
    void anUnfinishedControlSequenceWithholdsTheArgumentAndItsNeighbour() {
        List<String> wrong = new ArrayList<>();
        for (SyntheticMarkers.Marker shape : ACROSS) {
            int n = SafeTextTest.lengthOf(shape);
            for (int k = 1; k < n; k++) {
                String head = SafeTextTest.head(shape, k);
                String tail = SafeTextTest.tail(shape, k);
                String split = rendered("{}{}", head + "\u001B[", "31m" + tail);
                String osc = rendered("{}", head + "\u001B]8;;x\u0007" + tail);
                String nel = rendered("{}", head + "\u0085" + tail);
                check(wrong, shape.name() + ", offset " + k, () -> {
                    assertThat(split.strip().equals(SafeText.CONTROL_CHARACTERS + SafeText.WITH_A_WITHHELD_ONE))
                            .as("a sequence split across two arguments")
                            .isTrue();
                    assertThat(osc.strip().equals(SafeText.CONTROL_CHARACTERS))
                            .as("another escape")
                            .isTrue();
                    assertThat(nel.strip().equals(SafeText.CONTROL_CHARACTERS))
                            .as("a C1 character")
                            .isTrue();
                    MarkerAssertions.lacksFragments(split + osc + nel, shape, 3);
                });
            }
        }
        assertThat(wrong).as("values and places that print part of a value").isEmpty();
    }

    /**
     * Round 2, the second reader's point D: an argument printed by its type only, through the real appender and
     * encoder. Joined to its neighbour, both are withheld; with fixed text between, both are printed (a value split
     * with fixed text between is not one shape for the scrubber, withheld or not).
     */
    @Test
    void anArgumentPrintedByItsTypeOnlyAndJoinedToItsNeighbourIsWithheldWithIt() {
        List<String> wrong = new ArrayList<>();
        for (SyntheticMarkers.Marker shape : ACROSS) {
            int n = SafeTextTest.lengthOf(shape);
            for (int k = 1; k < n; k++) {
                String joined = rendered("{}{}", new Carrier(SafeTextTest.head(shape, k)), SafeTextTest.tail(shape, k));
                String apart =
                        rendered("{} : {}", new Carrier(SafeTextTest.head(shape, k)), SafeTextTest.tail(shape, k));
                check(wrong, shape.name() + ", offset " + k, () -> {
                    assertThat(joined.strip().equals(SafeText.WITH_A_WITHHELD_ONE + SafeText.WITH_A_WITHHELD_ONE))
                            .as("joined: both withheld")
                            .isTrue();
                    MarkerAssertions.lacksFragments(joined, runsOf(shape), 3);
                    assertThat(apart.contains("Carrier@") && !apart.contains(SafeText.WITH_A_WITHHELD_ONE))
                            .as("apart: the identity printed, nothing withheld")
                            .isTrue();
                });
            }
        }
        assertThat(wrong).isEmpty();
    }

    /**
     * Round 2, point D: a throwable as the last argument is the event's throwable, not an argument (logback takes it
     * out of the arguments): the second placeholder stays {@code {}}, the first argument is printed whole, nothing is
     * withheld, and the throwable is printed below with its class name and its message withheld.
     */
    @Test
    void aThrowableLastIsTheEventsThrowableAndNotAnArgument() {
        SyntheticMarkers.Marker accession = SyntheticMarkers.IdentifierShaped.ACCESSION;
        String head = SafeTextTest.head(accession, 6);
        String line = rendered(
                "{}{}", head, MarkerAssertions.exception(IllegalStateException.class, SyntheticMarkers.ENCODER_NOTE));

        List<String> lines = line.lines().toList();
        assertThat(lines.getFirst().equals(head + "{}"))
                .as("the first argument, then the literal {}")
                .isTrue();
        assertThat(line.contains(SafeText.WITH_A_WITHHELD_ONE))
                .as("nothing withheld")
                .isFalse();
        assertThat(lines.stream()
                        .anyMatch(text -> text.contains(IllegalStateException.class.getName())
                                && text.contains(RedactedThrowableProxy.MESSAGE_WITHHELD)))
                .as("the throwable, its message withheld")
                .isTrue();
        MarkerAssertions.lacks(line, SyntheticMarkers.ENCODER_NOTE);
    }

    /** Runs {@code assertion}, recording its failure under {@code where} so that every case is reported. */
    private static void check(List<String> wrong, String where, Runnable assertion) {
        try {
            assertion.run();
        } catch (AssertionError failure) {
            wrong.add(where + ": " + failure.getMessage());
        }
    }

    // ---- The sink ----

    /**
     * An output stream appender writing to bytes, with a {@link ScrubbingEncoder} whose pattern is {@code pattern}, or
     * its fixed console pattern when {@code pattern} is null, and whose scrubber is {@code scrubber}, or the real one
     * when null. Spring Boot's conversion rules ({@code %clr}, {@code %esb}, {@code %wEx}) are registered first.
     */
    private static OutputStreamAppender<ILoggingEvent> sink(
            LoggerContext context, ByteArrayOutputStream bytes, String pattern, UnaryOperator<String> scrubber) {
        registerSpringBootsConversionRules(context);
        ScrubbingEncoder encoder =
                new ScrubbingEncoder(pattern, scrubber == null ? IdentifierScrubber::scrub : scrubber);
        encoder.setContext(context);
        encoder.setCharset(StandardCharsets.UTF_8);
        encoder.start();
        assertThat(encoder.isStarted()).isTrue();
        return appender(context, bytes, encoder);
    }

    private static OutputStreamAppender<ILoggingEvent> appender(
            LoggerContext context, ByteArrayOutputStream bytes, PatternLayoutEncoder encoder) {
        OutputStreamAppender<ILoggingEvent> appender = new OutputStreamAppender<>();
        appender.setContext(context);
        appender.setName("SINK");
        appender.setEncoder(encoder);
        appender.setOutputStream(bytes);
        appender.start();
        return appender;
    }

    /** The fixed pattern, with the marker, the MDC, key-value pairs, a property, the whole thread name and caller. */
    private static String extendedPattern() {
        return ScrubbingEncoder.consolePattern()
                .replace("%m%n", "%m [%thread] %marker %X %kvp %property{" + PROPERTY + "}%n%caller{2}");
    }

    /**
     * Reads Spring Boot's {@code defaults.xml} into {@code context} (its conversion rules, {@code %clr}, {@code %esb}
     * and {@code %wEx} among them) and returns Spring Boot's console pattern as logback resolves it there.
     */
    static String springBootsConsolePattern(LoggerContext context) {
        JoranConfigurator configurator = new JoranConfigurator();
        configurator.setContext(context);
        try {
            configurator.doConfigure(new ByteArrayInputStream(DEFAULTS.getBytes(StandardCharsets.UTF_8)));
        } catch (JoranException e) {
            throw new IllegalStateException(e);
        }
        String pattern = context.getProperty("TEST_CONSOLE_LOG_PATTERN");
        assertThat(pattern)
                .contains("%m%n")
                .contains("%wEx")
                .contains("[%15.15t]")
                .contains("%clr(");
        return pattern;
    }

    private static void registerSpringBootsConversionRules(LoggerContext context) {
        springBootsConsolePattern(context);
    }

    /**
     * {@code CONSOLE_LOG_PATTERN} read from the text of {@code defaults.xml} in the Spring Boot jar, with the default of
     * every {@code ${NAME:-default}} taken and {@code ${PID:-}} replaced by {@link ScrubbingEncoder#PID_PLACE}.
     */
    private static String springBootsConsolePatternWithThePidPlace() throws Exception {
        String value = null;
        try (InputStream xml = ScrubbingEncoderTest.class
                .getClassLoader()
                .getResourceAsStream("org/springframework/boot/logging/logback/defaults.xml")) {
            assertThat(xml).as("defaults.xml in the Spring Boot jar").isNotNull();
            NodeList properties = DocumentBuilderFactory.newInstance()
                    .newDocumentBuilder()
                    .parse(xml)
                    .getDocumentElement()
                    .getElementsByTagName("property");
            for (int i = 0; i < properties.getLength(); i++) {
                Element property = (Element) properties.item(i);
                if (property.getAttribute("name").equals("CONSOLE_LOG_PATTERN")) {
                    value = property.getAttribute("value");
                }
            }
        }
        assertThat(value).as("CONSOLE_LOG_PATTERN in defaults.xml").isNotNull();
        String outer = "${CONSOLE_LOG_PATTERN:-";
        assertThat(value).startsWith(outer).endsWith("}");
        String pattern = value.substring(outer.length(), value.length() - 1);
        Pattern innermost = Pattern.compile("\\$\\{([^${}]*)\\}");
        for (Matcher found = innermost.matcher(pattern); found.find(); found = innermost.matcher(pattern)) {
            String reference = found.group(1);
            int separator = reference.indexOf(":-");
            String name = separator < 0 ? reference : reference.substring(0, separator);
            String fallback = separator < 0 ? "" : reference.substring(separator + 2);
            String resolved = name.equals("PID") ? ScrubbingEncoder.PID_PLACE : fallback;
            pattern = pattern.substring(0, found.start()) + resolved + pattern.substring(found.end());
        }
        assertThat(pattern).as("every property resolved").doesNotContain("${");
        return pattern;
    }

    // ---- Statuses ----

    /** No status of the context holds a value in its text, and none has a throwable attached. */
    static void assertNoValueInStatuses(LoggerContext context) {
        List<Status> statuses = context.getStatusManager().getCopyOfStatusList();
        assertThat(statuses).allSatisfy(status -> {
            assertThat(status.getThrowable())
                    .as("a throwable attached to a status")
                    .isNull();
            MarkerAssertions.lacks(status.getMessage(), SyntheticMarkers.ENCODER_VALUES);
        });
    }

    /** A marker whose {@code toString()} throws an exception holding the values (correction 2). */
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
            throw new IllegalStateException(SyntheticMarkers.compose("marker ", SyntheticMarkers.ENCODER_VALUES)
                    .boundaryText());
        }
    }

    // ---- Plan M2.6u (Amendment 25), T5: the scrubber's new characters through the encoder ----

    /** The bytes the encoder writes for one ERROR line with {@code message}, decoded in the same charset. */
    private static String written(String pattern, java.nio.charset.Charset charset, String message) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (RedactionHarness harness = new RedactionHarness(context -> sinkIn(context, bytes, pattern, charset))) {
            LoggingEvent event = new LoggingEvent(
                    "fqcn", harness.context.getLogger("gy.test.LookAlike"), Level.ERROR, message, null, null);
            event.setThreadName("main");
            event.setMDCPropertyMap(Map.of());
            harness.redacting.doAppend(event);
            return bytes.toString(charset);
        }
    }

    /** {@link #sink} with another charset than UTF-8. */
    private static OutputStreamAppender<ILoggingEvent> sinkIn(
            LoggerContext context, ByteArrayOutputStream bytes, String pattern, java.nio.charset.Charset charset) {
        registerSpringBootsConversionRules(context);
        ScrubbingEncoder encoder = new ScrubbingEncoder(pattern, IdentifierScrubber::scrub);
        encoder.setContext(context);
        encoder.setCharset(charset);
        encoder.start();
        assertThat(encoder.isStarted()).isTrue();
        return appender(context, bytes, encoder);
    }

    /**
     * The protection, in UTF-8, with {@code %m%n}: the whole rendered text holds neither an ASCII hyphen nor {@code %},
     * so only the fast path of M2.6t (D-g) lets the scrubber see it (round 3, finding 4). Exactly the placeholder.
     */
    @Test
    void t5ALookAlikeValueIsThePlaceholderAloneInUtf8() {
        assertThat(written("%m%n", StandardCharsets.UTF_8, PATIENT_LOOK_ALIKE))
                .isEqualTo(IdentifierScrubber.PATIENT_CODE + CoreConstants.LINE_SEPARATOR);
        assertThat(written("%m%n", StandardCharsets.UTF_8, ACCESSION_LOOK_ALIKE))
                .isEqualTo(IdentifierScrubber.ACCESSION_NUMBER + CoreConstants.LINE_SEPARATOR);
    }

    /**
     * Amendment 25's stated limit (F7) can no longer arise (plan M2.6v): the encoder writes UTF-8 and refuses a charset
     * that cannot hold the look-alike characters. Given windows-1252 or US-ASCII, the two charsets in which the limit
     * was pinned ({@code NPHRL?261208??0012}, and in US-ASCII {@code P?7F?3K9Q} as well), it does not start and writes
     * the fixed line alone, for both values; the encoder as configured (no charset given) replaces both.
     */
    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"windows-1252", "US-ASCII"})
    void t5TheCharsetLimitCannotArise(String charsetName) {
        java.nio.charset.Charset charset = java.nio.charset.Charset.forName(charsetName);
        for (String value : List.of(ACCESSION_LOOK_ALIKE, PATIENT_LOOK_ALIKE)) {
            assertThat(encodedByARefusedEncoder(charset, value))
                    .isEqualTo("ERROR " + ScrubbingEncoder.WITHHELD + CoreConstants.LINE_SEPARATOR);
        }
        assertThat(encodedDirectly(ACCESSION_LOOK_ALIKE))
                .isEqualTo(IdentifierScrubber.ACCESSION_NUMBER + CoreConstants.LINE_SEPARATOR);
        assertThat(encodedDirectly(PATIENT_LOOK_ALIKE))
                .isEqualTo(IdentifierScrubber.PATIENT_CODE + CoreConstants.LINE_SEPARATOR);
    }

    /** A line with nothing to replace, non-ASCII characters included, is exactly what logback's own encoder writes. */
    @Test
    void aLineWithNothingToReplaceIsLogbacksBytes() {
        String message = "an en dash \u2013 and a non-breaking hyphen \u2011 in plain text";
        assertThat(written("%m%n", StandardCharsets.UTF_8, message))
                .isEqualTo(new String(
                        (message + CoreConstants.LINE_SEPARATOR).getBytes(StandardCharsets.UTF_8),
                        StandardCharsets.UTF_8));
    }

    // ---- Codex's code review of unit M2-U6, round 1: the encoding can create what the mask must see ----

    /**
     * A lone surrogate: not a character. UTF-8 writes it as {@code ?} (0x3F), which is a colour sequence's parameter
     * byte, so ESC {@code [} + a lone surrogate + {@code m} becomes the complete sequence ESC {@code [?m} only once
     * encoded. This is the one way left, since M2.6v, in which the encoding makes a character the text did not hold:
     * Codex's cases of round 1 (Shift_JIS turning U+00A5 into a backslash) need another charset, which the encoder now
     * refuses ({@link #everyCharsetInWhichTheEncodingCreatesAShapeCharacterIsRefused}). The cases below keep what those
     * guarded: the line is masked AFTER it is encoded, so the code is replaced; masked before, it was printed.
     */
    private static final String LONE_SURROGATE = String.valueOf((char) 0xD800);

    private static final String COMPLETED_BY_ENCODING = "P-\u001B[" + LONE_SURROGATE + "m" + PATIENT.substring(2);

    /** The same, with a second code overlapping it: the first match runs into the second, and nothing of either stays. */
    private static final String OVERLAPPING_BY_ENCODING = "P-\u001B[" + LONE_SURROGATE + "m12345" + PATIENT;

    /** The placeholder, then the colour-setting sequence ESC {@code [?m} that stood inside the span (D-f). */
    private static final String MASKED_WITH_ITS_SEQUENCE =
            IdentifierScrubber.PATIENT_CODE + "\u001B[?m" + CoreConstants.LINE_SEPARATOR;

    @Test
    void aSequenceCompletedByTheEncodingIsMaskedThroughTheEncoder() {
        assertThat(encodedDirectly(COMPLETED_BY_ENCODING)).isEqualTo(MASKED_WITH_ITS_SEQUENCE);
        assertThat(encodedDirectly(OVERLAPPING_BY_ENCODING)).isEqualTo(MASKED_WITH_ITS_SEQUENCE);
    }

    /** Codex's form: the pattern holds the ESC and the lone surrogate, the argument the rest of the code. */
    @Test
    void aSequenceCompletedByTheEncodingIsMaskedThroughTheAppender() {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (RedactionHarness harness =
                new RedactionHarness(context -> sinkIn(context, bytes, "%m%n", StandardCharsets.UTF_8))) {
            harness.logger.error("P-\u001B[" + LONE_SURROGATE + "m{}", PATIENT.substring(2));
            harness.logger.error(OVERLAPPING_BY_ENCODING);
        }
        assertThat(bytes.toString(StandardCharsets.UTF_8))
                .isEqualTo(MASKED_WITH_ITS_SEQUENCE + MASKED_WITH_ITS_SEQUENCE);
    }

    /**
     * Why the encoder refuses every charset but UTF-8 (plan M2.6v; Codex's round 1 on unit M2-U6). The JDK's charsets
     * in which every ASCII character survives the round trip (encode, then decode) are scanned for every other
     * character of the Basic Multilingual Plane that the round trip turns into an ASCII character a shape or a colour
     * sequence needs (ESC, {@code [}, a digit, {@code -}, {@code %}, or a final byte {@code @} to {@code ~}, letters
     * included). On 18 Dec 2026 that found 248 cases in 15 charsets: U+00A5 and U+203E in the Japanese charsets, the won
     * sign in x-IBM949C, and the full-width forms in three EBCDIC charsets. The cases found are printed, one line per
     * charset.
     * <ul>
     *   <li>Each such charset is refused: an encoder given it does not start, and every line built so that the character
     *       completes a patient code once encoded is written as the fixed line alone, nothing of the code in it.
     *   <li>Every other charset than UTF-8 is refused too, whether or not the scan found a case in it.
     *   <li>In UTF-8, every character of the plane that is not a surrogate comes back as itself, so the one charset
     *       written creates no such case; the lone surrogate is the cases above.
     * </ul>
     */
    @Test
    void everyCharsetInWhichTheEncodingCreatesAShapeCharacterIsRefused() {
        String withheld = "ERROR " + ScrubbingEncoder.WITHHELD + CoreConstants.LINE_SEPARATOR;
        List<String> found = new ArrayList<>();
        List<String> written = new ArrayList<>();
        List<String> started = new ArrayList<>();
        for (java.nio.charset.Charset charset :
                java.nio.charset.Charset.availableCharsets().values()) {
            if (charset.equals(StandardCharsets.UTF_8)) {
                continue;
            }
            if (startsWith(charset)) {
                started.add(charset.name());
            }
            if (!charset.canEncode() || !keepsAscii(charset)) {
                continue;
            }
            java.nio.charset.CharsetEncoder encoder = charset.newEncoder();
            List<String> mappings = new ArrayList<>();
            for (int c = 0x80; c <= 0xFFFF; c++) {
                if (Character.isSurrogate((char) c) || !encoder.canEncode((char) c)) {
                    continue;
                }
                String character = String.valueOf((char) c);
                String back = new String(character.getBytes(charset), charset);
                if (back.length() != 1 || !significant(back.charAt(0))) {
                    continue;
                }
                mappings.add(String.format("U+%04X->%s", c, describe(back.charAt(0))));
                if (!encodedByARefusedEncoder(charset, completedBy(character, back.charAt(0)))
                        .equals(withheld)) {
                    written.add(charset.name() + String.format(" U+%04X", c));
                }
            }
            if (!mappings.isEmpty()) {
                found.add(charset.name() + ": " + String.join(" ", mappings));
            }
        }
        found.forEach(line -> System.out.println("charset mapping: " + line));
        assertThat(found)
                .as("Shift_JIS's U+00A5 is among the cases found")
                .anyMatch(line -> line.startsWith("Shift_JIS:"));
        assertThat(written)
                .as("lines written by an encoder given such a charset")
                .isEmpty();
        assertThat(started)
                .as("encoders that started with another charset than UTF-8")
                .isEmpty();

        List<String> changedByUtf8 = new ArrayList<>();
        for (int c = 0; c <= 0xFFFF; c++) {
            String character = String.valueOf((char) c);
            if (!Character.isSurrogate((char) c)
                    && !new String(character.getBytes(StandardCharsets.UTF_8), StandardCharsets.UTF_8)
                            .equals(character)) {
                changedByUtf8.add(String.format("U+%04X", c));
            }
        }
        assertThat(changedByUtf8)
                .as("characters UTF-8 does not give back as themselves")
                .isEmpty();
    }

    /** Whether an encoder given {@code charset} starts. */
    private static boolean startsWith(java.nio.charset.Charset charset) {
        LoggerContext context = new LoggerContext();
        try {
            ScrubbingEncoder encoder = new ScrubbingEncoder("%m%n", IdentifierScrubber::scrub);
            encoder.setContext(context);
            encoder.setCharset(charset);
            encoder.start();
            return encoder.isStarted();
        } finally {
            context.stop();
        }
    }

    /** Whether every character from U+0000 to U+007F comes back as itself after encoding and decoding. */
    private static boolean keepsAscii(java.nio.charset.Charset charset) {
        try {
            for (char c = 0; c < 0x80; c++) {
                String character = String.valueOf(c);
                if (!new String(character.getBytes(charset), charset).equals(character)) {
                    return false;
                }
            }
            return true;
        } catch (RuntimeException unsupported) {
            return false;
        }
    }

    private static boolean significant(char c) {
        return c == 0x1B || c == '-' || c == '%' || (c >= '0' && c <= '9') || (c >= 0x40 && c <= 0x7E);
    }

    private static String describe(char c) {
        return c == 0x1B ? "ESC" : String.valueOf(c);
    }

    /**
     * A text in which {@code character}, once encoded and decoded as {@code becomes}, completes the patient code: as a
     * sequence's final byte, its ESC, its {@code [}, a digit of the code, its hyphen or the {@code %} of {@code %2D}.
     */
    private static String completedBy(String character, char becomes) {
        String rest = PATIENT.substring(2);
        if (becomes == 0x1B) {
            return "P-" + character + "[0m" + rest;
        }
        if (becomes == '[') {
            return "P-\u001B" + character + "0m" + rest;
        }
        if (becomes == '-') {
            return "P" + character + rest;
        }
        if (becomes == '%') {
            return "P" + character + "2D" + rest;
        }
        if (becomes >= '0' && becomes <= '9') {
            return "P-" + character + rest.substring(1);
        }
        return "P-\u001B[0" + character + rest; // a final byte, letters included
    }

    /** One ERROR line with {@code message}, encoded by a started encoder as configured (no charset given), alone. */
    private static String encodedDirectly(String message) {
        LoggerContext context = new LoggerContext();
        try {
            ScrubbingEncoder encoder = new ScrubbingEncoder("%m%n", IdentifierScrubber::scrub);
            encoder.setContext(context);
            encoder.start();
            assertThat(encoder.isStarted()).isTrue();
            return new String(encoder.encode(errorEvent(context, message)), StandardCharsets.UTF_8);
        } finally {
            context.stop();
        }
    }

    /**
     * One ERROR line with {@code message}, encoded by an encoder given {@code charset}, which must have refused it: not
     * started, {@link ScrubbingEncoder#CHARSET_REFUSED} recorded. Read as UTF-8, the one charset the encoder writes.
     */
    private static String encodedByARefusedEncoder(java.nio.charset.Charset charset, String message) {
        LoggerContext context = new LoggerContext();
        try {
            ScrubbingEncoder encoder = new ScrubbingEncoder("%m%n", IdentifierScrubber::scrub);
            encoder.setContext(context);
            encoder.setCharset(charset);
            encoder.start();
            assertThat(encoder.isStarted()).as(charset.name()).isFalse();
            assertThat(context.getStatusManager().getCopyOfStatusList())
                    .anySatisfy(status -> assertThat(status.getMessage()).isEqualTo(ScrubbingEncoder.CHARSET_REFUSED));
            return new String(encoder.encode(errorEvent(context, message)), StandardCharsets.UTF_8);
        } finally {
            context.stop();
        }
    }

    private static LoggingEvent errorEvent(LoggerContext context, String message) {
        return new LoggingEvent("fqcn", context.getLogger("gy.test.Encoding"), Level.ERROR, message, null, null);
    }

    /**
     * The fixed console pattern, in UTF-8: the text after the pattern's {@code " : "} is exactly the placeholder. It
     * keeps the real pattern covered; it does not tell the fast path apart (the date and {@code ---} hold hyphens).
     */
    @Test
    void t5ALookAlikeValueIsThePlaceholderWithTheFixedConsolePattern() {
        for (String value : List.of(PATIENT_LOOK_ALIKE, ACCESSION_LOOK_ALIKE)) {
            String line =
                    COLOUR.matcher(written(null, StandardCharsets.UTF_8, value)).replaceAll("");
            String message = line.substring(line.lastIndexOf(" : ") + 3);
            assertThat(message)
                    .isEqualTo((value.equals(PATIENT_LOOK_ALIKE)
                                    ? IdentifierScrubber.PATIENT_CODE
                                    : IdentifierScrubber.ACCESSION_NUMBER)
                            + CoreConstants.LINE_SEPARATOR);
        }
    }
}
