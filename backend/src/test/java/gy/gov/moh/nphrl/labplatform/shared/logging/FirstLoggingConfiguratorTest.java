package gy.gov.moh.nphrl.labplatform.shared.logging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import ch.qos.logback.classic.BasicConfigurator;
import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.filter.ThresholdFilter;
import ch.qos.logback.classic.joran.JoranConfigurator;
import ch.qos.logback.classic.spi.Configurator.ExecutionStatus;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.LoggingEvent;
import ch.qos.logback.classic.turbo.TurboFilter;
import ch.qos.logback.classic.util.ContextInitializer;
import ch.qos.logback.classic.util.LogbackMDCAdapter;
import ch.qos.logback.core.Appender;
import ch.qos.logback.core.ConsoleAppender;
import ch.qos.logback.core.CoreConstants;
import ch.qos.logback.core.Layout;
import ch.qos.logback.core.OutputStreamAppender;
import ch.qos.logback.core.encoder.Encoder;
import ch.qos.logback.core.filter.Filter;
import ch.qos.logback.core.pattern.DynamicConverter;
import ch.qos.logback.core.spi.FilterReply;
import ch.qos.logback.core.spi.LifeCycle;
import ch.qos.logback.core.status.InfoStatus;
import ch.qos.logback.core.status.Status;
import gy.gov.moh.nphrl.labplatform.shared.logging.FirstLoggingConfigurator.Components;
import gy.gov.moh.nphrl.labplatform.shared.logging.FirstLoggingConfigurator.Seam;
import gy.gov.moh.nphrl.labplatform.shared.logging.FirstLoggingConfigurator.Step;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import java.util.logging.ConsoleHandler;
import java.util.logging.Handler;
import java.util.logging.LogManager;
import java.util.logging.SimpleFormatter;
import java.util.logging.StreamHandler;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.slf4j.bridge.SLF4JBridgeHandler;

/**
 * {@link FirstLoggingConfigurator} (main-application plan, Amendment 22, steps M2.6h and M2.6i), each case on a fresh
 * {@link LoggerContext} of its own. The one global thing {@code configure} touches is {@code java.util.logging}'s root
 * (the bridge of change (h)): every case saves its handlers and level before it runs and puts them back afterwards
 * ({@link JulRoot}), and the bridge cases also do so in a {@code finally} block of their own. Only JUL's root is
 * asserted here: a JUL record goes to the global SLF4J context, not to a test's context, so a record's route is shown
 * in processes (steps M2.6n and M2.6p). The unit phase runs test classes one at a time in a JVM (the pom sets no parallel
 * execution). The markers come from {@link SyntheticMarkers}; every value is synthetic.
 */
@MarkerBoundary
class FirstLoggingConfiguratorTest {

    /** JUL's root as it was before the case, put back after it (an {@code @AfterEach} runs whatever the case did). */
    private JulRoot julRootBeforeTheCase;

    @BeforeEach
    void saveJulsRoot() {
        julRootBeforeTheCase = JulRoot.saved();
    }

    @AfterEach
    void restoreJulsRoot() {
        julRootBeforeTheCase.close();
    }

    private static final String LIBRARY_LOGGER = "org.invented.library.Client";
    private static final String APPLICATION_LOGGER = "gy.gov.moh.nphrl.labplatform.invented.Probe";
    private static final String FIXED_MESSAGE = "first configuration line";
    private static final Pattern ANSI = Pattern.compile("\u001B\\[[0-9;]*m");

    // ==== The installed chain ====

    @Test
    void configureReturnsDoNotInvokeNextAndInstallsTheStrictChain() {
        Configured configured = Configured.fresh();

        assertThat(configured.result).isEqualTo(ExecutionStatus.DO_NOT_INVOKE_NEXT_IF_ANY);
        assertThat(configured.root().getLevel()).isEqualTo(Level.INFO);
        assertThat(appendersOf(configured.root())).containsExactly(configured.redacting());
        assertThat(configured.redacting().getName()).isEqualTo("REDACTING");
        assertThat(appendersOf(configured.redacting())).containsExactly(configured.console());
        assertThat(configured.console().getName()).isEqualTo("CONSOLE");
        assertThat(configured.console().getTarget()).isEqualTo("System.out");
        assertThat(configured.console().getEncoder()).isExactlyInstanceOf(ScrubbingEncoder.class);
        assertThat(configured.encoder().isStarted()).isTrue();
        assertThat(configured.context.getTurboFilterList())
                .singleElement()
                .isExactlyInstanceOf(LibraryLevelFloor.class);
        // Amendment 22 change (f): the invariant of every logging configuration, on a fresh first configuration.
        TurboFilterChain.assertHolds(configured.context, "after the first configuration");
        assertThat(configured.context.getLoggerList())
                .as("no logger but root has an appender")
                .allSatisfy(logger -> assertThat(logger == configured.root()
                                || !logger.iteratorForAppenders().hasNext())
                        .as(logger.getName())
                        .isTrue());
    }

    // ==== The seam's factory (step M2.6n) ====

    /**
     * By default the seam's factory makes exactly the product's two appenders, the classes themselves and not
     * subclasses, and the configurator logback creates installs exactly those.
     */
    @Test
    void theSeamsDefaultFactoryMakesExactlyTheProductsTwoAppenders() {
        assertThat(Seam.NONE.redactingAppender()).isExactlyInstanceOf(RedactingAppender.class);
        assertThat(Seam.NONE.consoleAppender()).isExactlyInstanceOf(ConsoleAppender.class);

        Configured configured = Configured.fresh();

        assertThat(configured.redacting()).isExactlyInstanceOf(RedactingAppender.class);
        assertThat(configured.console()).isExactlyInstanceOf(ConsoleAppender.class);
    }

    /**
     * What the seam hands over is set up as the product's own: the same chain, names, encoder, filter and started
     * state, and no warning or error recorded. (What the construction cannot check is how a handed-over subclass
     * behaves; the seam is package-private, and the counting subclasses of {@code FirstConfigurationLifecycleIT}
     * override {@code doAppend} only.)
     */
    @Test
    void appendersHandedOverByTheSeamAreSetUpAndWiredAsTheProductsOwn() {
        RedactingAppender redacting = new RedactingAppender() {};
        ConsoleAppender<ILoggingEvent> console = new ConsoleAppender<>() {};
        Seam handingOver = new Seam() {
            @Override
            public RedactingAppender redactingAppender() {
                return redacting;
            }

            @Override
            public ConsoleAppender<ILoggingEvent> consoleAppender() {
                return console;
            }
        };
        LoggerContext context = freshContext();
        FirstLoggingConfigurator configurator = new FirstLoggingConfigurator(handingOver);
        configurator.setContext(context);

        assertThat(configurator.configure(context)).isEqualTo(ExecutionStatus.DO_NOT_INVOKE_NEXT_IF_ANY);

        Logger root = context.getLogger(Logger.ROOT_LOGGER_NAME);
        assertThat(appendersOf(root)).containsExactly(redacting);
        assertThat(redacting.getName()).isEqualTo("REDACTING");
        assertThat(redacting.isStarted()).isTrue();
        assertThat(appendersOf(redacting)).containsExactly(console);
        assertThat(console.getName()).isEqualTo("CONSOLE");
        assertThat(console.isStarted()).isTrue();
        assertThat(console.getEncoder()).isExactlyInstanceOf(ScrubbingEncoder.class);
        assertThat(console.getCopyOfAttachedFiltersList()).singleElement().isExactlyInstanceOf(ThresholdFilter.class);
        assertThat(context.getStatusManager().getCopyOfStatusList())
                .as("statuses at WARN or above")
                .noneMatch(status -> status.getLevel() >= Status.WARN);
    }

    // ==== A context it must not configure (a correction of step M2.6h, second reading, finding 4) ====

    /**
     * A configurator given a context of its own and then asked to configure another one builds nothing there, and its
     * one ERROR goes to the context it was asked to configure, not to its own.
     */
    @Test
    void aContextOtherThanItsOwnIsRefusedAndTheErrorGoesToThatContext() {
        LoggerContext own = freshContext();
        LoggerContext other = freshContext();
        FirstLoggingConfigurator configurator = new FirstLoggingConfigurator();
        configurator.setContext(own);

        assertThat(configurator.configure(other)).isEqualTo(ExecutionStatus.DO_NOT_INVOKE_NEXT_IF_ANY);

        assertThat(appendersOf(other.getLogger(Logger.ROOT_LOGGER_NAME)))
                .as("no chain built")
                .isEmpty();
        assertThat(other.getTurboFilterList()).as("no floor").isEmpty();
        assertThat(other.getStatusManager().getCopyOfStatusList())
                .singleElement()
                .satisfies(status -> {
                    assertThat(status.getLevel()).isEqualTo(Status.ERROR);
                    assertThat(status.getMessage())
                            .startsWith(
                                    "The first logging configuration could not be built (checking the logger context: ")
                            .contains(FirstLoggingConfigurator.OTHER_CONTEXT);
                    assertThat(status.getOrigin()).isSameAs(configurator);
                });
        assertThat(own.getStatusManager().getCopyOfStatusList())
                .as("nothing recorded in the configurator's own context")
                .isEmpty();
    }

    /**
     * A second configuration of a context that already has one is refused: the first chain stays exactly as it was
     * (one floor, first; one REDACTING on root, started), and one ERROR is added.
     */
    @Test
    void aSecondConfigurationOfTheSameContextIsRefusedAndLeavesTheFirstChain() {
        Configured configured = Configured.fresh();
        RedactingAppender firstRedacting = configured.redacting();
        LibraryLevelFloor firstFloor = configured.floor();

        FirstLoggingConfigurator second = new FirstLoggingConfigurator();
        second.setContext(configured.context);
        assertThat(second.configure(configured.context)).isEqualTo(ExecutionStatus.DO_NOT_INVOKE_NEXT_IF_ANY);

        assertThat(appendersOf(configured.root())).containsExactly(firstRedacting);
        assertThat(firstRedacting.isStarted()).isTrue();
        assertThat(configured.context.getTurboFilterList()).containsExactly(firstFloor);
        TurboFilterChain.assertHolds(configured.context, "after a refused second configuration");
        assertThat(configured.context.getStatusManager().getCopyOfStatusList())
                .filteredOn(status -> status.getLevel() == Status.ERROR)
                .singleElement()
                .satisfies(status -> assertThat(status.getMessage())
                        .contains(FirstLoggingConfigurator.ALREADY_CONFIGURED)
                        .endsWith("the context is left as it was."));
    }

    /** A floor alone (no appender on root yet) also marks a context as configured. */
    @Test
    void aContextThatAlreadyHoldsAFloorIsRefused() {
        LoggerContext context = freshContext();
        LibraryLevelFloor floor = new LibraryLevelFloor();
        floor.setContext(context);
        floor.start();
        context.addTurboFilter(floor);
        FirstLoggingConfigurator configurator = new FirstLoggingConfigurator();
        configurator.setContext(context);

        configurator.configure(context);

        assertThat(appendersOf(context.getLogger(Logger.ROOT_LOGGER_NAME))).isEmpty();
        assertThat(context.getTurboFilterList()).containsExactly(floor);
        assertThat(context.getStatusManager().getCopyOfStatusList())
                .filteredOn(status -> status.getLevel() == Status.ERROR)
                .singleElement()
                .satisfies(status ->
                        assertThat(status.getMessage()).contains(FirstLoggingConfigurator.ALREADY_CONFIGURED));
    }

    @Test
    void neitherTheFloorNorTheAppenderIsLiftedAlthoughTheDevelopmentMarkerIsOnTheClassPath() {
        assertThat(DevDebugLift.markerVisible(FirstLoggingConfiguratorTest.class.getClassLoader()))
                .as("the development marker is on the test class path, so a lift asked for would be granted")
                .isTrue();
        Configured configured = Configured.fresh();

        assertThat(configured.floor().isLifted()).isFalse();
        assertThat(configured.redacting().isLifted()).isFalse();
    }

    @Test
    void theRegistryHoldsExactlyTheThreeConversionWordsOfThePattern() {
        Configured configured = Configured.fresh();

        Object registry = configured.context.getObject(CoreConstants.PATTERN_RULE_REGISTRY_FOR_SUPPLIERS);
        assertThat(registry).isInstanceOf(Map.class);
        Map<String, Class<?>> classes = new LinkedHashMap<>();
        ((Map<?, ?>) registry)
                .forEach((word, supplier) -> classes.put(
                        (String) word, ((Supplier<?>) supplier).get().getClass()));
        assertThat(classes)
                .containsOnlyKeys("clr", "esb", "wEx")
                .containsEntry("clr", org.springframework.boot.logging.logback.ColorConverter.class)
                .containsEntry("esb", org.springframework.boot.logging.logback.EnclosedInSquareBracketsConverter.class)
                .containsEntry(
                        "wEx",
                        org.springframework.boot.logging.logback.ExtendedWhitespaceThrowableProxyConverter.class);
    }

    /**
     * Addition to step M2.6h (deviations item 11): Joran adds logback's groovy runtime package to the framework
     * packages in every configuration, Spring Boot's included, and a reset keeps it; the first configuration adds the
     * same, so that step M2.6k's comparison finds no difference there. The expectation is what Joran itself adds to a
     * fresh context, so a logback version that changes the list moves both sides.
     */
    @Test
    void theFrameworkPackagesAreThoseJoranAddsInEveryConfiguration() throws Exception {
        LoggerContext joranContext = freshContext();
        JoranConfigurator joran = new JoranConfigurator();
        joran.setContext(joranContext);
        joran.doConfigure(new ByteArrayInputStream("<configuration/>".getBytes(StandardCharsets.UTF_8)));
        List<String> joranAdds = joranContext.getFrameworkPackages();
        assertThat(joranAdds)
                .as("Joran still adds a framework package; if it stops, this addition is to be taken out")
                .isNotEmpty();

        Configured configured = Configured.fresh();

        assertThat(configured.context.getFrameworkPackages()).containsExactlyElementsOf(joranAdds);
    }

    @Test
    void theConstructionRecordsNoWarningOrErrorAndLeavesNoStatusListener() {
        Configured configured = Configured.fresh();

        assertThat(configured.context.getStatusManager().getCopyOfStatusList())
                .as("statuses at WARN or above")
                .noneMatch(status -> status.getLevel() >= Status.WARN);
        assertThat(configured.context.getStatusManager().getCopyOfStatusListenerList())
                .as("the construction's own listener is removed")
                .isEmpty();
    }

    /**
     * The encoder writes UTF-8 whatever the console's charset (plan M2.6v: the first configuration gives it no charset;
     * before M2.6v this test expected the console's charset, else the JVM's default, as Spring Boot computes it). The
     * threshold is Spring Boot's default.
     */
    @Test
    void theCharsetIsUtf8AndTheThresholdIsSpringBootsDefault() {
        Configured configured = Configured.fresh();

        assertThat(configured.encoder().getCharset())
                .as("the charset, written out")
                .isEqualTo(Charset.forName("UTF-8"));

        ThresholdFilter threshold = configured.threshold();
        assertThat(threshold.isStarted()).isTrue();
        LoggingEvent trace =
                new LoggingEvent(Logger.class.getName(), configured.root(), Level.TRACE, FIXED_MESSAGE, null, null);
        assertThat(threshold.decide(trace))
                .as("TRACE passes a threshold at TRACE")
                .isEqualTo(FilterReply.NEUTRAL);
        ThresholdFilter atDebug = new ThresholdFilter();
        atDebug.setLevel("DEBUG");
        atDebug.start();
        assertThat(atDebug.decide(trace))
                .as("not vacuous: a higher threshold denies it")
                .isEqualTo(FilterReply.DENY);
    }

    /**
     * The shape: date, level, process id, {@code ---}, the bracketed fields (an application name or group, if a
     * system property of an earlier start in this JVM set one, and the thread), the logger and the message.
     */
    @Test
    void anInfoLineIsRenderedInTheConsolePatternsShape() {
        Configured configured = Configured.fresh();
        ByteArrayOutputStream bytes = configured.capture();

        configured.context.getLogger(APPLICATION_LOGGER).info(FIXED_MESSAGE);

        String output =
                ANSI.matcher(bytes.toString(configured.encoder().getCharset())).replaceAll("");
        assertThat(output).doesNotContain("%PARSER_ERROR");
        Pattern shape = Pattern.compile("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}\\.\\d{3}(Z|[+-]\\d{2}:\\d{2}) +INFO "
                + ProcessHandle.current().pid() + " --- \\[.*\\] \\S+ +: " + FIXED_MESSAGE);
        assertThat(output.lines().toList())
                .singleElement()
                .matches(line -> shape.matcher(line).matches(), "shape");
    }

    @Test
    void aResetStopsEveryComponentItBuilt() {
        Configured configured = Configured.fresh();
        // Found before the reset: the reset detaches the appenders, so the look-ups through the root logger fail after
        // it.
        ConsoleAppender<ILoggingEvent> console = configured.console();
        List<LifeCycle> components = List.of(
                configured.floor(),
                configured.redacting(),
                configured.console(),
                configured.encoder(),
                configured.encoder().getLayout(),
                configured.threshold());
        assertThat(components).allMatch(LifeCycle::isStarted);

        configured.context.reset();

        assertThat(components).noneMatch(LifeCycle::isStarted);
        // A known fact of logback (Amendment 22, fact 14), not a requirement: statuses keep their origin.
        assertThat(configured.context.getStatusManager().getCopyOfStatusList())
                .filteredOn(status -> status.getOrigin() == console && status.getLevel() == Status.INFO)
                .hasSize(3);
    }

    // ==== What reaches the console ====

    @Test
    void anExceptionsMessageIsWithheldAnIdentifierIsReplacedAndALibraryDebugLineIsRefused() {
        Configured configured = Configured.fresh();
        ByteArrayOutputStream bytes = configured.capture();

        logTheCases(configured.context);

        String output = bytes.toString(configured.encoder().getCharset());
        MarkerAssertions.lacks(output, SyntheticMarkers.FIRST_CONFIG_THROWABLE);
        assertThat(output.lines()
                        .filter(line -> line.contains(IllegalStateException.class.getName())
                                && line.contains(RedactedThrowableProxy.MESSAGE_WITHHELD)))
                .as("the library's and the application's exception, each by class name")
                .hasSize(2);
        MarkerAssertions.holdsReplaced(output, SyntheticMarkers.FIRST_CONFIG_VALUES);
        MarkerAssertions.lacks(output, SyntheticMarkers.FIRST_CONFIG_LIBRARY_DEBUG);
    }

    @Test
    void controlLogbacksBasicConfigurationPrintsBothMarkersRaw() {
        LoggerContext context = freshContext();
        BasicConfigurator basic = new BasicConfigurator();
        basic.setContext(context);
        basic.configure(context);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        Iterator<Appender<ILoggingEvent>> appenders =
                context.getLogger(Logger.ROOT_LOGGER_NAME).iteratorForAppenders();
        ((OutputStreamAppender<ILoggingEvent>) appenders.next()).setOutputStream(bytes);

        logTheCases(context);

        String output = bytes.toString(StandardCharsets.UTF_8);
        MarkerAssertions.holds(output, SyntheticMarkers.FIRST_CONFIG_THROWABLE);
        MarkerAssertions.holds(output, SyntheticMarkers.FIRST_CONFIG_VALUES);
    }

    /** The same events for the protected case and for its control. */
    private static void logTheCases(LoggerContext context) {
        Logger library = context.getLogger(LIBRARY_LOGGER);
        Logger application = context.getLogger(APPLICATION_LOGGER);
        library.error(
                FIXED_MESSAGE,
                MarkerAssertions.exception(IllegalStateException.class, SyntheticMarkers.FIRST_CONFIG_THROWABLE));
        application.error(
                FIXED_MESSAGE,
                MarkerAssertions.exception(IllegalStateException.class, SyntheticMarkers.FIRST_CONFIG_THROWABLE));
        MarkerAssertions.log(application, org.slf4j.event.Level.INFO, SyntheticMarkers.FIRST_CONFIG_VALUES);
        library.setLevel(Level.DEBUG);
        MarkerAssertions.log(library, org.slf4j.event.Level.DEBUG, SyntheticMarkers.FIRST_CONFIG_LIBRARY_DEBUG);
    }

    // ==== java.util.logging (step M2.6i, change (h)) ====

    /**
     * The bridge's condition, Spring Boot's own: installed, and a single {@link ConsoleHandler} removed, when JUL's
     * root has no handler or exactly one console handler; with any other handler (two console handlers, another kind,
     * or a bridge already there) the root's handlers are left exactly as they were.
     */
    @Nested
    class TheJulBridge {

        @Test
        void withNoHandlerOnJulsRootTheBridgeIsInstalled() {
            try (JulRoot root = JulRoot.saved()) {
                root.set();

                Configured configured = Configured.fresh();

                assertThat(configured.result).isEqualTo(ExecutionStatus.DO_NOT_INVOKE_NEXT_IF_ANY);
                assertThat(root.handlers()).singleElement().isExactlyInstanceOf(SLF4JBridgeHandler.class);
            }
        }

        @Test
        void aSingleConsoleHandlerIsReplacedByTheBridge() {
            try (JulRoot root = JulRoot.saved()) {
                ConsoleHandler console = new ConsoleHandler();
                root.set(console);

                Configured.fresh();

                assertThat(root.handlers())
                        .as("the bridge alone; the console handler removed")
                        .singleElement()
                        .isExactlyInstanceOf(SLF4JBridgeHandler.class)
                        .isNotSameAs(console);
            }
        }

        /** Spring Boot's test is {@code instanceof ConsoleHandler}, so a subclass counts as a console handler too. */
        @Test
        void aSingleConsoleHandlerOfASubclassIsReplacedByTheBridge() {
            try (JulRoot root = JulRoot.saved()) {
                ConsoleHandler subclass = new ConsoleHandler() {};
                root.set(subclass);

                Configured.fresh();

                assertThat(root.handlers())
                        .as("the bridge alone; the subclass's handler removed")
                        .singleElement()
                        .isExactlyInstanceOf(SLF4JBridgeHandler.class)
                        .isNotSameAs(subclass);
            }
        }

        @Test
        void anotherHandlerIsLeftAsItIsAndNoBridgeIsInstalled() {
            try (JulRoot root = JulRoot.saved()) {
                Handler other = new StreamHandler(OutputStream.nullOutputStream(), new SimpleFormatter());
                root.set(other);

                Configured configured = Configured.fresh();

                assertThat(configured.result).isEqualTo(ExecutionStatus.DO_NOT_INVOKE_NEXT_IF_ANY);
                assertThat(root.handlers()).containsExactly(other);
            }
        }

        @Test
        void twoConsoleHandlersAreLeftAsTheyAreAndNoBridgeIsInstalled() {
            try (JulRoot root = JulRoot.saved()) {
                ConsoleHandler first = new ConsoleHandler();
                ConsoleHandler second = new ConsoleHandler();
                root.set(first, second);

                Configured.fresh();

                assertThat(root.handlers()).containsExactly(first, second);
            }
        }

        /** The usual case in a test JVM, and Spring Boot's own when it finds the first configuration's bridge. */
        @Test
        void aBridgeAlreadyThereIsLeftAloneAndNotDoubled() {
            try (JulRoot root = JulRoot.saved()) {
                SLF4JBridgeHandler bridge = new SLF4JBridgeHandler();
                root.set(bridge);

                Configured.fresh();

                assertThat(root.handlers()).containsExactly(bridge);
            }
        }
    }

    // ==== Logback's own auto-configuration ====

    @Test
    void logbacksAutoConfigurationRunsOnlyTheFirstConfiguration() throws Exception {
        LoggerContext context = freshContext();

        new ContextInitializer(context).autoConfig(FirstLoggingConfiguratorTest.class.getClassLoader());

        Logger root = context.getLogger(Logger.ROOT_LOGGER_NAME);
        assertThat(appendersOf(root))
                .as("REDACTING alone: logback's basic configuration would add a second appender")
                .singleElement()
                .extracting(Appender::getName)
                .isEqualTo("REDACTING");
        assertThat(context.getTurboFilterList()).singleElement().isExactlyInstanceOf(LibraryLevelFloor.class);
    }

    // ==== A construction that fails ====

    /** The three failure forms of step M2.6h. */
    enum Failure {
        /** A status with markers recorded, a component started, then an exception (whose message is a marker). */
        THROWS(Step.CONSOLE_APPENDER),
        /** The encoder meets {@code %wEx} with no supplier: an ERROR status and no exception. */
        MISSING_WORD(Step.STATUSES),
        /** REDACTING started before CONSOLE is attached: a WARN status and no exception. */
        WARNING(Step.STATUSES);

        final Step reported;

        Failure(Step reported) {
            this.reported = reported;
        }
    }

    /** The test's seam: keeps the components and makes the construction fail as {@code failure} says. */
    static final class FailingSeam implements Seam {
        private final Failure failure;
        Components components;

        FailingSeam(Failure failure) {
            this.failure = failure;
        }

        @Override
        public Map<String, Supplier<DynamicConverter<ILoggingEvent>>> conversionWords(
                Map<String, Supplier<DynamicConverter<ILoggingEvent>>> words) {
            if (failure == Failure.MISSING_WORD) {
                Map<String, Supplier<DynamicConverter<ILoggingEvent>>> fewer = new LinkedHashMap<>(words);
                fewer.remove("wEx");
                return fewer;
            }
            return words;
        }

        @Override
        public void built(Components components) {
            this.components = components;
        }

        @Override
        public void before(Step step, Components built, LoggerContext context) {
            if (failure == Failure.THROWS && step == Step.CONSOLE_APPENDER) {
                context.getStatusManager()
                        .add(new InfoStatus(
                                SyntheticMarkers.FIRST_CONFIG_STATUS.boundaryText(),
                                this,
                                MarkerAssertions.exception(
                                        IllegalArgumentException.class, SyntheticMarkers.FIRST_CONFIG_STATUS_CAUSE)));
                built.redacting.setContext(context);
                built.redacting.start();
                throw MarkerAssertions.exception(IllegalStateException.class, SyntheticMarkers.FIRST_CONFIG_THROWABLE);
            }
            if (failure == Failure.WARNING && step == Step.ATTACHING_CONSOLE) {
                built.redacting.setContext(context);
                built.redacting.start();
            }
        }
    }

    @Nested
    class AConstructionThatFails {

        @ParameterizedTest
        @EnumSource(Failure.class)
        void leavesNothingInstalledStopsWhatItBuiltAndLeavesOneErrorOfFixedWords(Failure failure) throws Exception {
            LoggerContext context = freshContext();
            FailingSeam seam = new FailingSeam(failure);
            FirstLoggingConfigurator configurator = new FirstLoggingConfigurator(seam);
            configurator.setContext(context);
            ExecutionStatus[] result = new ExecutionStatus[1];

            assertThatCode(() -> result[0] = configurator.configure(context)).doesNotThrowAnyException();

            assertThat(result[0]).isEqualTo(ExecutionStatus.DO_NOT_INVOKE_NEXT_IF_ANY);
            assertThat(context.getLoggerList())
                    .as("no logger holds an appender")
                    .allSatisfy(
                            logger -> assertThat(logger.iteratorForAppenders().hasNext())
                                    .as(logger.getName())
                                    .isFalse());
            assertThat(context.getTurboFilterList()).as("no turbo filter").isEmpty();
            assertThat(context.getObject(CoreConstants.PATTERN_RULE_REGISTRY_FOR_SUPPLIERS))
                    .as("no conversion registry")
                    .isNull();

            Components built = seam.components;
            assertThat(built).isNotNull();
            assertThat(built.layout())
                    .as("the encoder had started in every form")
                    .isNotNull();
            List<LifeCycle> components = List.of(
                    built.floor, built.redacting, built.console, built.encoder, built.layout(), built.threshold);
            assertThat(components).noneMatch(LifeCycle::isStarted);

            List<Status> statuses = context.getStatusManager().getCopyOfStatusList();
            assertThat(statuses).singleElement().satisfies(status -> {
                assertThat(status.getLevel()).isEqualTo(Status.ERROR);
                assertThat(status.getMessage())
                        .startsWith(FirstLoggingConfigurator.FAILED)
                        .contains(failure.reported.text());
                assertThat(status.getOrigin()).as("the ERROR's origin").isSameAs(configurator);
                assertThat(status.getThrowable()).isNull();
            });
            if (failure == Failure.THROWS) {
                assertThat(statuses.getFirst().getMessage()).contains(IllegalStateException.class.getName());
            }
            String said = everythingSaid(statuses);
            MarkerAssertions.lacks(said, SyntheticMarkers.FIRST_CONFIG_STATUS);
            MarkerAssertions.lacks(said, SyntheticMarkers.FIRST_CONFIG_STATUS_CAUSE);
            MarkerAssertions.lacks(said, SyntheticMarkers.FIRST_CONFIG_THROWABLE);
            assertThat(statuses)
                    .as("no status has a built component as its origin")
                    .noneMatch(status -> components.stream().anyMatch(component -> component == status.getOrigin()));
            assertThat(componentFields(configurator))
                    .as("no field of the configurator holds a component")
                    .isEmpty();
        }
    }

    /**
     * Change (b) with change (h): in each failure form the bridge installed first stays on JUL's root, alone, and no
     * console handler comes back, so a later JUL record is lost in logback (no appender), not printed raw by JUL.
     */
    @Nested
    class AConstructionThatFailsKeepsTheBridge {

        @ParameterizedTest
        @EnumSource(Failure.class)
        void julsRootHoldsTheBridgeAloneAndTheContextNothing(Failure failure) {
            try (JulRoot root = JulRoot.saved()) {
                root.set(new ConsoleHandler());
                LoggerContext context = freshContext();
                FirstLoggingConfigurator configurator = new FirstLoggingConfigurator(new FailingSeam(failure));
                configurator.setContext(context);

                assertThat(configurator.configure(context)).isEqualTo(ExecutionStatus.DO_NOT_INVOKE_NEXT_IF_ANY);

                assertThat(root.handlers())
                        .as("JUL's root after the failure")
                        .singleElement()
                        .isExactlyInstanceOf(SLF4JBridgeHandler.class);
                assertThat(context.getLoggerList())
                        .as("no logger holds an appender")
                        .allSatisfy(logger -> assertThat(
                                        logger.iteratorForAppenders().hasNext())
                                .as(logger.getName())
                                .isFalse());
                assertThat(context.getTurboFilterList()).as("no turbo filter").isEmpty();
            }
        }
    }

    /** The configurator's own declared fields whose value is a logback component. */
    private static List<String> componentFields(FirstLoggingConfigurator configurator) throws IllegalAccessException {
        List<String> found = new ArrayList<>();
        for (Field field : FirstLoggingConfigurator.class.getDeclaredFields()) {
            field.setAccessible(true);
            Object value = field.get(Modifier.isStatic(field.getModifiers()) ? null : configurator);
            if (value instanceof LifeCycle
                    || value instanceof Appender<?>
                    || value instanceof Encoder<?>
                    || value instanceof Layout<?>
                    || value instanceof Filter<?>
                    || value instanceof TurboFilter) {
                found.add(field.getName());
            }
        }
        return found;
    }

    /** Every status's message and, printed in full, its throwable. */
    private static String everythingSaid(List<Status> statuses) {
        StringWriter text = new StringWriter();
        PrintWriter out = new PrintWriter(text);
        for (Status status : statuses) {
            out.println(status.getMessage());
            if (status.getThrowable() != null) {
                status.getThrowable().printStackTrace(out);
            }
        }
        out.flush();
        return text.toString();
    }

    // ==== Helpers ====

    private static LoggerContext freshContext() {
        LoggerContext context = new LoggerContext();
        context.setName("first-configuration-test");
        context.setMDCAdapter(new LogbackMDCAdapter());
        return context;
    }

    /**
     * {@code java.util.logging}'s root, global to the JVM, saved when made and put back on {@link #close}: every
     * handler found then is removed, the saved ones are added again in their order, and the saved level is set.
     */
    static final class JulRoot implements AutoCloseable {
        private final java.util.logging.Logger root = LogManager.getLogManager().getLogger("");
        private final List<Handler> saved = List.of(root.getHandlers());
        private final java.util.logging.Level level = root.getLevel();

        static JulRoot saved() {
            return new JulRoot();
        }

        /** JUL's root with exactly {@code handlers}. */
        void set(Handler... handlers) {
            for (Handler handler : root.getHandlers()) {
                root.removeHandler(handler);
            }
            for (Handler handler : handlers) {
                root.addHandler(handler);
            }
        }

        List<Handler> handlers() {
            return List.of(root.getHandlers());
        }

        @Override
        public void close() {
            set(saved.toArray(Handler[]::new));
            root.setLevel(level);
        }
    }

    private static List<Appender<ILoggingEvent>> appendersOf(
            ch.qos.logback.core.spi.AppenderAttachable<ILoggingEvent> owner) {
        List<Appender<ILoggingEvent>> appenders = new ArrayList<>();
        owner.iteratorForAppenders().forEachRemaining(appenders::add);
        return appenders;
    }

    /** A fresh context configured by the configurator logback would create, and its components found in it. */
    private record Configured(LoggerContext context, ExecutionStatus result) {

        static Configured fresh() {
            LoggerContext context = freshContext();
            FirstLoggingConfigurator configurator = new FirstLoggingConfigurator();
            configurator.setContext(context);
            return new Configured(context, configurator.configure(context));
        }

        Logger root() {
            return context.getLogger(Logger.ROOT_LOGGER_NAME);
        }

        RedactingAppender redacting() {
            return (RedactingAppender) root().getAppender(FirstLoggingConfigurator.REDACTING);
        }

        @SuppressWarnings("unchecked")
        ConsoleAppender<ILoggingEvent> console() {
            return (ConsoleAppender<ILoggingEvent>) redacting().getAppender(FirstLoggingConfigurator.CONSOLE);
        }

        ScrubbingEncoder encoder() {
            return (ScrubbingEncoder) console().getEncoder();
        }

        ThresholdFilter threshold() {
            return (ThresholdFilter) console().getCopyOfAttachedFiltersList().getFirst();
        }

        LibraryLevelFloor floor() {
            return (LibraryLevelFloor) context.getTurboFilterList().getFirst();
        }

        /** The console's output, from now on, into bytes instead of standard output. */
        ByteArrayOutputStream capture() {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            console().setOutputStream(bytes);
            return bytes;
        }
    }
}
