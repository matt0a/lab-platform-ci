package gy.gov.moh.nphrl.labplatform.shared.logging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.AsyncAppender;
import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.encoder.PatternLayoutEncoder;
import ch.qos.logback.classic.filter.ThresholdFilter;
import ch.qos.logback.classic.jul.LevelChangePropagator;
import ch.qos.logback.classic.spi.Configurator.ExecutionStatus;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.LoggerContextListener;
import ch.qos.logback.classic.turbo.MarkerFilter;
import ch.qos.logback.classic.util.LogbackMDCAdapter;
import ch.qos.logback.core.ConsoleAppender;
import ch.qos.logback.core.CoreConstants;
import ch.qos.logback.core.pattern.DynamicConverter;
import ch.qos.logback.core.read.ListAppender;
import ch.qos.logback.core.status.OnConsoleStatusListener;
import ch.qos.logback.core.status.StatusListener;
import gy.gov.moh.nphrl.labplatform.LoggingPins;
import gy.gov.moh.nphrl.labplatform.shared.logging.LoggingWiring.Description;
import java.io.InputStream;
import java.lang.reflect.Constructor;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Consumer;
import java.util.function.Supplier;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.logging.logback.CorrelationIdConverter;
import org.springframework.boot.logging.logback.EnclosedInSquareBracketsConverter;
import org.springframework.boot.logging.logback.WhitespaceThrowableProxyConverter;
import org.springframework.core.env.StandardEnvironment;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

/**
 * {@link LoggingWiring}, the comparison contract of change (e) (main-application plan, Amendment 22, step M2.6j), on
 * contexts built in the test: a fresh first configuration ({@link FirstLoggingConfigurator}), and a "Spring Boot
 * side" made from one by adding exactly what N1 to N5 name. Each described item has a negative case that changes that
 * item alone and must be named in the differences; each normalisation is shown narrow. Step M2.6k compares the real two
 * configurations in a child JVM.
 *
 * <p>{@code configure} installs the {@code java.util.logging} bridge on JUL's global root (step M2.6i), so every case
 * saves JUL's root and puts it back ({@link FirstLoggingConfiguratorTest.JulRoot}). The Spring Boot side's
 * {@link LevelChangePropagator} is added last and never started, so no level set in a case reaches a JUL logger.
 */
class LoggingWiringTest {

    private static final String CONSOLE_PATH = "appender[ROOT/REDACTING/CONSOLE]";
    private static final String INVENTED_LIBRARY = "org.invented.library.Client";

    private FirstLoggingConfiguratorTest.JulRoot julRootBeforeTheCase;

    @BeforeEach
    void saveJulsRoot() {
        julRootBeforeTheCase = FirstLoggingConfiguratorTest.JulRoot.saved();
    }

    @AfterEach
    void restoreJulsRoot() {
        julRootBeforeTheCase.close();
    }

    // ==== Equal, and complete ====

    @Test
    void twoIdenticalConstructionsCompareEqual() {
        assertThat(LoggingWiring.differences(
                        LoggingWiring.describe(firstConfiguration()), LoggingWiring.describe(firstConfiguration())))
                .isEmpty();
    }

    @Test
    void theDescriptionOfAFreshFirstConfigurationHoldsEveryItemOfTheContract() {
        Description description = LoggingWiring.describe(firstConfiguration());

        assertThat(description.items())
                .containsKeys(
                        // the topology
                        "topology.loggersWithAppenders",
                        "topology.asynchronousAppenders",
                        "logger[ROOT].appenders",
                        "appender[ROOT/REDACTING].appenders",
                        // each appender
                        "appender[ROOT/REDACTING].class",
                        "appender[ROOT/REDACTING].name",
                        "appender[ROOT/REDACTING].started",
                        "appender[ROOT/REDACTING].filters",
                        CONSOLE_PATH + ".class",
                        CONSOLE_PATH + ".filters",
                        // the console
                        CONSOLE_PATH + ".target",
                        CONSOLE_PATH + ".withJansi",
                        CONSOLE_PATH + ".immediateFlush",
                        CONSOLE_PATH + ".encoder.charset",
                        // the encoder
                        CONSOLE_PATH + ".encoder.class",
                        CONSOLE_PATH + ".encoder.started",
                        CONSOLE_PATH + ".encoder.pattern",
                        CONSOLE_PATH + ".encoder.layout.started",
                        CONSOLE_PATH + ".encoder.layout.class",
                        // both lift decisions
                        "lift.floor[0]",
                        "lift.redacting[ROOT/REDACTING]",
                        // the turbo filters, the levels, the listeners, the maps
                        "turboFilters",
                        "logger[ROOT].level",
                        "statusListeners",
                        "contextListeners",
                        "properties",
                        "object[" + CoreConstants.EVALUATOR_MAP + "]",
                        LoggingWiring.WORD + "clr]",
                        LoggingWiring.WORD + "esb]",
                        LoggingWiring.WORD + "wEx]",
                        // the context
                        "context.name",
                        "context.started",
                        "context.packagingData",
                        "context.maxCallerDataDepth",
                        "context.frameworkPackages");
        assertThat(description.get("topology.asynchronousAppenders")).isEqualTo("[]");
        assertThat(description.get(CONSOLE_PATH + ".filters"))
                .isEqualTo("[" + ThresholdFilter.class.getName() + " level=TRACE started=true]");
        assertThat(description.get("lift.floor[0]")).isEqualTo("false");
        assertThat(description.get("lift.redacting[ROOT/REDACTING]")).isEqualTo("false");
        assertThat(description.get(LoggingWiring.WORD + "wEx]"))
                .isEqualTo("org.springframework.boot.logging.logback.ExtendedWhitespaceThrowableProxyConverter");
    }

    @Test
    void theSpringBootSideWithExactlyN1ToN5ComparesEqualAfterTheNormalisations() {
        Description first = LoggingWiring.describe(firstConfiguration());
        Description springBoot = LoggingWiring.describe(springBootSide(context -> {}));

        assertThat(LoggingWiring.differences(first, springBoot))
                .as("not vacuous: without the normalisations the sides differ")
                .isNotEmpty();
        assertThat(LoggingWiring.differencesFromSpringBoot(first, springBoot)).isEmpty();
    }

    /**
     * N1's list of Spring Boot's default loggers is the one in Spring Boot's own {@code defaults.xml}, read from the
     * class path, not from {@link LoggingWiring#SPRING_BOOT_DEFAULT_LOGGERS}: the Spring Boot side of these cases is
     * built from that constant, so a logger added to it, or a level changed, would move both sides and no other case
     * here would see it (review of M2.6j, 15 Dec 2026; planted fault J4).
     */
    @Test
    void n1sDefaultLoggersAreThoseOfSpringBootsDefaultsXml() throws Exception {
        Map<String, String> declared = new TreeMap<>();
        try (InputStream xml = LoggingWiringTest.class
                .getClassLoader()
                .getResourceAsStream("org/springframework/boot/logging/logback/defaults.xml")) {
            assertThat(xml).as("Spring Boot's defaults.xml on the class path").isNotNull();
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            NodeList loggers =
                    factory.newDocumentBuilder().parse(xml).getDocumentElement().getElementsByTagName("logger");
            for (int i = 0; i < loggers.getLength(); i++) {
                Element logger = (Element) loggers.item(i);
                declared.put(logger.getAttribute("name"), logger.getAttribute("level"));
            }
        }

        assertThat(declared).as("not vacuous: defaults.xml declares loggers").isNotEmpty();
        assertThat(new TreeMap<>(LoggingWiring.SPRING_BOOT_DEFAULT_LOGGERS)).isEqualTo(declared);
    }

    // ==== One negative case per described item ====

    @Test
    void anExtraAppenderOnAnotherLogger() {
        assertNamed(
                changedFirst(context -> {
                    ListAppender<ILoggingEvent> extra = new ListAppender<>();
                    extra.setName("EXTRA");
                    extra.setContext(context);
                    extra.start();
                    context.getLogger(INVENTED_LIBRARY).addAppender(extra);
                }),
                "topology.loggersWithAppenders");
    }

    @Test
    void anAsyncAppenderAroundConsole() {
        AsyncAppender[] async = new AsyncAppender[1];
        try {
            assertNamed(
                    changedFirst(context -> {
                        RedactingAppender redacting = redacting(context);
                        ConsoleAppender<ILoggingEvent> console = console(context);
                        async[0] = new AsyncAppender();
                        async[0].setName("ASYNC");
                        async[0].setContext(context);
                        async[0].addAppender(console);
                        async[0].start();
                        redacting.detachAppender(console);
                        redacting.addAppender(async[0]);
                    }),
                    "topology.asynchronousAppenders");
        } finally {
            if (async[0] != null) {
                async[0].stop();
            }
        }
    }

    @Test
    void anotherConsoleTarget() {
        assertNamed(changedFirst(context -> console(context).setTarget("System.err")), CONSOLE_PATH + ".target");
    }

    @Test
    void withJansiOn() {
        assertNamed(changedFirst(context -> console(context).setWithJansi(true)), CONSOLE_PATH + ".withJansi");
    }

    @Test
    void immediateFlushOff() {
        assertNamed(
                changedFirst(context -> console(context).setImmediateFlush(false)), CONSOLE_PATH + ".immediateFlush");
    }

    /**
     * The comparison names the encoder's charset. Since M2.6v a {@code ScrubbingEncoder} writes UTF-8 only and keeps it
     * when given another charset, so the difference is made by replacing the console's encoder with a started plain
     * {@link PatternLayoutEncoder} with the same pattern, given UTF-16. The comparison then names the encoder's class as
     * well; the assertion is {@code anySatisfy}, so it stands.
     */
    @Test
    void anotherCharset() {
        assertNamed(
                changedFirst(context -> {
                    PatternLayoutEncoder plain = new PatternLayoutEncoder();
                    plain.setContext(context);
                    plain.setPattern(ScrubbingEncoder.consolePattern());
                    plain.setCharset(StandardCharsets.UTF_16);
                    plain.start();
                    console(context).setEncoder(plain);
                }),
                CONSOLE_PATH + ".encoder.charset");
    }

    @Test
    void anotherFilterLevel() {
        assertNamed(
                changedFirst(context -> ((ThresholdFilter)
                                console(context).getCopyOfAttachedFiltersList().getFirst())
                        .setLevel("WARN")),
                CONSOLE_PATH + ".filters");
    }

    @Test
    void anEncoderPatternChanged() {
        assertNamed(
                changedFirst(context -> {
                    ScrubbingEncoder other = new ScrubbingEncoder("%m%n");
                    other.setContext(context);
                    other.start();
                    console(context).setEncoder(other);
                }),
                CONSOLE_PATH + ".encoder.pattern");
    }

    @Test
    void aConversionWordMappedToAnotherClass() {
        assertNamed(
                changedFirst(context -> registry(context).put("clr", EnclosedInSquareBracketsConverter::new)),
                LoggingWiring.WORD + "clr]");
    }

    @Test
    void aUsedConversionWordMissing() {
        assertNamed(changedFirst(context -> registry(context).remove("esb")), LoggingWiring.WORD + "esb]");
    }

    @Test
    void theTurboFiltersReordered() {
        Description first =
                describeFirstWith(context -> context.getTurboFilterList().add(new MarkerFilter()));
        Description reordered =
                describeFirstWith(context -> context.getTurboFilterList().add(0, new MarkerFilter()));

        assertNamed(LoggingWiring.differences(first, reordered), "turboFilters");
    }

    @Test
    void theFloorLifted() {
        assertNamed(
                changedFirst(context -> {
                    LibraryLevelFloor lifted = new LibraryLevelFloor();
                    lifted.setLifted(true);
                    lifted.setContext(context);
                    lifted.start();
                    context.getTurboFilterList().set(0, lifted);
                }),
                "lift.floor[0]");
    }

    @Test
    void redactingLiftedWhileTheFloorIsNot() {
        List<String> differences = changedFirst(context -> {
            RedactingAppender old = redacting(context);
            ConsoleAppender<ILoggingEvent> console = console(context);
            RedactingAppender lifted = new RedactingAppender();
            lifted.setName(FirstLoggingConfigurator.REDACTING);
            lifted.setLifted(true);
            lifted.setContext(context);
            old.detachAppender(console);
            lifted.addAppender(console);
            lifted.start();
            root(context).detachAppender(old);
            root(context).addAppender(lifted);
        });

        assertNamed(differences, "lift.redacting[ROOT/REDACTING]");
        assertThat(differences).noneMatch(difference -> difference.startsWith("lift.floor"));
    }

    @Test
    void aLoggerLevelOutsideN1() {
        assertNamed(
                fromSpringBoot(context -> context.getLogger(INVENTED_LIBRARY).setLevel(Level.DEBUG)),
                "logger[" + INVENTED_LIBRARY + "].level");
    }

    @Test
    void anExtraStatusListener() {
        assertNamed(
                fromSpringBoot(context -> context.getStatusManager().add(new OnConsoleStatusListener())),
                "statusListeners");
    }

    @Test
    void anExtraContextListener() {
        assertNamed(fromSpringBoot(context -> context.addListener(new QuietListener())), "contextListeners");
    }

    @Test
    void anUnexpectedProperty() {
        assertNamed(
                fromSpringBoot(context -> context.putProperty("invented.property", "x")),
                "property[invented.property]");
    }

    @Test
    void anUnexpectedObjectMapKey() {
        assertNamed(
                changedFirst(context -> context.putObject("org.invented.FirstKey", new Object())),
                "object[org.invented.FirstKey]");
    }

    /** Second reading, finding 7: a logger's additivity switched off is named. */
    @Test
    void aLoggersAdditivityOff() {
        assertNamed(
                changedFirst(context -> context.getLogger(INVENTED_LIBRARY).setAdditive(false)),
                "logger[" + INVENTED_LIBRARY + "].additive");
    }

    @Test
    void packagingDataOn() {
        assertNamed(changedFirst(context -> context.setPackagingDataEnabled(true)), "context.packagingData");
    }

    // ==== Each normalisation is narrow ====

    @Test
    void n1APinAtAnotherLevelFails() {
        assertNamed(
                fromSpringBoot(context ->
                        context.getLogger(LoggingPins.PINNED.getFirst()).setLevel(Level.DEBUG)),
                "N1 logger[" + LoggingPins.PINNED.getFirst() + "].level");
    }

    @Test
    void n2AbsentFails() {
        assertNamed(
                fromSpringBoot(context -> context.getStatusManager()
                        .getCopyOfStatusListenerList()
                        .forEach(context.getStatusManager()::remove)),
                "N2 statusListeners holds 0");
    }

    /**
     * Logback refuses a second status listener of the same {@code OnConsoleStatusListener} class
     * ({@code BasicStatusManager.add}, lines 113 to 122), so two are put into the description, which is what the rule
     * reads.
     */
    @Test
    void n2WithTwoSystemStatusListenersFails() {
        Description first = LoggingWiring.describe(firstConfiguration());
        Description springBoot = LoggingWiring.describe(springBootSide(context -> {}));
        TreeMap<String, String> doubled = new TreeMap<>(springBoot.items());
        String one = LoggingWiring.SYSTEM_STATUS_LISTENER + " started=false";
        assertThat(doubled.get("statusListeners")).isEqualTo("[" + one + "]");
        doubled.put("statusListeners", "[" + one + ", " + one + "]");

        assertNamed(
                LoggingWiring.differencesFromSpringBoot(first, new Description(doubled)), "N2 statusListeners holds 2");
    }

    @Test
    void n3WithASecondContextListenerOfItsClassFails() {
        assertNamed(
                fromSpringBoot(context -> context.addListener(new LevelChangePropagator())),
                "N3 contextListeners holds 2");
    }

    @Test
    void n4WithWexOnTheFirstConfigurationsSideFails() {
        Description first =
                describeFirstWith(context -> registry(context).put("wex", WhitespaceThrowableProxyConverter::new));
        Description springBoot = LoggingWiring.describe(springBootSide(context -> {}));

        assertNamed(LoggingWiring.differencesFromSpringBoot(first, springBoot), LoggingWiring.WORD + "wex]");
    }

    @Test
    void n5WithAKeyNotOnItsListFails() {
        assertNamed(
                fromSpringBoot(context -> context.putObject("org.invented.SpringKey", new Object())),
                "object[org.invented.SpringKey]");
    }

    // ==== The object map ====

    @Test
    void anObjectMapThatCannotBeReadFailsTheDescription() {
        LoggerContext context = firstConfiguration();

        assertThatThrownBy(() -> LoggingWiring.describe(context, "noSuchField"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageStartingWith("The object map of the logger context could not be read");
    }

    // ==== Helpers ====

    /** A context listener of a class of its own, doing nothing. */
    static final class QuietListener implements LoggerContextListener {
        @Override
        public boolean isResetResistant() {
            return false;
        }

        @Override
        public void onStart(LoggerContext context) {}

        @Override
        public void onReset(LoggerContext context) {}

        @Override
        public void onStop(LoggerContext context) {}

        @Override
        public void onLevelChange(Logger logger, Level level) {}
    }

    private static void assertNamed(List<String> differences, String item) {
        assertThat(differences)
                .as("the differences")
                .anySatisfy(difference -> assertThat(difference).startsWith(item));
    }

    private static LoggerContext firstConfiguration() {
        LoggerContext context = new LoggerContext();
        context.setName("logging-wiring-test");
        context.setMDCAdapter(new LogbackMDCAdapter());
        FirstLoggingConfigurator configurator = new FirstLoggingConfigurator();
        configurator.setContext(context);
        assertThat(configurator.configure(context)).isEqualTo(ExecutionStatus.DO_NOT_INVOKE_NEXT_IF_ANY);
        return context;
    }

    private static Description describeFirstWith(Consumer<LoggerContext> change) {
        LoggerContext context = firstConfiguration();
        change.accept(context);
        return LoggingWiring.describe(context);
    }

    /** The differences of a first configuration and another one changed by {@code change}, with no normalisation. */
    private static List<String> changedFirst(Consumer<LoggerContext> change) {
        return LoggingWiring.differences(LoggingWiring.describe(firstConfiguration()), describeFirstWith(change));
    }

    /** The normalised differences of a first configuration and a Spring Boot side changed by {@code change}. */
    private static List<String> fromSpringBoot(Consumer<LoggerContext> change) {
        return LoggingWiring.differencesFromSpringBoot(
                LoggingWiring.describe(firstConfiguration()), LoggingWiring.describe(springBootSide(change)));
    }

    /**
     * A first configuration with exactly what N1 to N5 name added, as Spring Boot's side holds it, then {@code change},
     * then N3's {@link LevelChangePropagator} (last, never started: a level set before it reaches no JUL logger).
     */
    private static LoggerContext springBootSide(Consumer<LoggerContext> change) {
        LoggerContext context = firstConfiguration();
        // N1
        LoggingPins.PINNED.forEach(name -> context.getLogger(name).setLevel(Level.INFO));
        LoggingWiring.SPRING_BOOT_DEFAULT_LOGGERS.forEach(
                (name, level) -> context.getLogger(name).setLevel(Level.toLevel(level)));
        // N2
        assertThat(context.getStatusManager().add(systemStatusListener())).isTrue();
        // N4
        registry(context).put("correlationId", CorrelationIdConverter::new);
        registry(context).put("wex", WhitespaceThrowableProxyConverter::new);
        // N5
        context.putObject("org.springframework.core.env.Environment", new StandardEnvironment());
        context.putObject("org.springframework.boot.logging.LoggingSystem", new Object());
        context.putObject(CoreConstants.SAFE_JORAN_CONFIGURATION, new Object());
        change.accept(context);
        // N3
        context.addListener(new LevelChangePropagator());
        return context;
    }

    /** Spring Boot's {@code SystemStatusListener}: package-private, with a private constructor, so made by reflection. */
    private static StatusListener systemStatusListener() {
        try {
            Class<?> type = Class.forName(LoggingWiring.SYSTEM_STATUS_LISTENER);
            Constructor<?> constructor = type.getDeclaredConstructor(boolean.class);
            constructor.setAccessible(true);
            return (StatusListener) constructor.newInstance(false);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Supplier<DynamicConverter<ILoggingEvent>>> registry(LoggerContext context) {
        Object registry = context.getObject(CoreConstants.PATTERN_RULE_REGISTRY_FOR_SUPPLIERS);
        assertThat(registry).as("the conversion registry").isInstanceOf(LinkedHashMap.class);
        return (Map<String, Supplier<DynamicConverter<ILoggingEvent>>>) registry;
    }

    private static Logger root(LoggerContext context) {
        return context.getLogger(Logger.ROOT_LOGGER_NAME);
    }

    private static RedactingAppender redacting(LoggerContext context) {
        return (RedactingAppender) root(context).getAppender(FirstLoggingConfigurator.REDACTING);
    }

    @SuppressWarnings("unchecked")
    private static ConsoleAppender<ILoggingEvent> console(LoggerContext context) {
        return (ConsoleAppender<ILoggingEvent>) redacting(context).getAppender(FirstLoggingConfigurator.CONSOLE);
    }

    private static ScrubbingEncoder encoder(LoggerContext context) {
        return (ScrubbingEncoder) console(context).getEncoder();
    }
}
