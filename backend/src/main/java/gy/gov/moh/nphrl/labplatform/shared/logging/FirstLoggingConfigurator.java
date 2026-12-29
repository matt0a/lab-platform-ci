package gy.gov.moh.nphrl.labplatform.shared.logging;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.filter.ThresholdFilter;
import ch.qos.logback.classic.spi.ConfiguratorRank;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.ConsoleAppender;
import ch.qos.logback.core.CoreConstants;
import ch.qos.logback.core.Layout;
import ch.qos.logback.core.pattern.DynamicConverter;
import ch.qos.logback.core.spi.ContextAwareBase;
import ch.qos.logback.core.spi.LifeCycle;
import ch.qos.logback.core.status.ErrorStatus;
import ch.qos.logback.core.status.Status;
import ch.qos.logback.core.status.StatusListener;
import ch.qos.logback.core.status.StatusManager;
import ch.qos.logback.core.util.ContextUtil;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;
import java.util.logging.ConsoleHandler;
import java.util.logging.Handler;
import java.util.logging.LogManager;
import org.slf4j.bridge.SLF4JBridgeHandler;
import org.springframework.boot.logging.logback.ColorConverter;
import org.springframework.boot.logging.logback.EnclosedInSquareBracketsConverter;
import org.springframework.boot.logging.logback.ExtendedWhitespaceThrowableProxyConverter;

/**
 * The application's own first logging configuration (main-application plan, Amendment 22, change (a), step M2.6h):
 * logback runs it at the first SLF4J use, before Spring Boot has set up logging, instead of its basic console, which
 * would print every exception message of a chain. It installs the strict chain of Amendment 13:
 * {@link LibraryLevelFloor} as the only turbo filter, root at INFO with {@link RedactingAppender} "REDACTING" as its
 * only appender, and behind it a {@link ConsoleAppender} "CONSOLE" with a {@link ThresholdFilter} at TRACE and a
 * {@link ScrubbingEncoder} with the fixed pattern, writing UTF-8 (it is given no charset; plan M2.6v). Neither the
 * floor nor the appender is ever asked for the developer's lift. Spring Boot's own configuration
 * ({@code logback-spring.xml}) replaces all of it when it loads: its
 * reset stops the floor and the appenders through their attachment and the encoder, its layout and the threshold filter
 * through their registration with the context's life-cycle manager (change (c)). Like every Joran configuration, it
 * adds logback's groovy runtime package to the context's framework packages, which a reset keeps.
 *
 * <p><b>The construction counts as successful only if</b> it threw nothing and recorded no status at WARN or above (a
 * conversion word without a supplier, for example, leaves a started encoder that prints {@code %PARSER_ERROR} and only
 * records an ERROR). The statuses are seen by a listener held for the construction only; statuses recorded before
 * {@link #configure} (logback's version check) are not the construction's.
 *
 * <p><b>On failure (change (b))</b>, never throwing: every component built is detached and stopped by explicit calls,
 * each in its own guarded block; the conversion words are taken out of the context again; the status list is CLEARED,
 * so that no earlier status can carry an exception into Spring Boot's refusal; and one ERROR of fixed words is added
 * ({@value #FAILED}, the step's fixed name and the failure's class name). That ERROR makes Spring Boot refuse the start
 * when it loads its own configuration. Until then no line is printed: no appender exists.
 *
 * <p><b>A context it must not configure is refused</b> (a correction of step M2.6h, from the second reading of the
 * unit, finding 4): a context other than the one it was given, or one that already holds an appender on root or a
 * {@link LibraryLevelFloor}. It then builds nothing, changes nothing in that context but one ERROR of fixed words
 * ({@value #FAILED}, "{@code checking the logger context}" and the fixed reason), and installs no bridge. Neither
 * case occurs when logback's auto-configuration runs it (a new instance, a fresh context, once). A refused context
 * keeps its configuration as it was and gains that ERROR, which nobody prints at the time; the next logging
 * initialisation Spring Boot makes on that context finds it and refuses its start (fail-safe, by intent), as it does
 * for the ERROR of a construction that fails ({@code FirstConfigurationLifecycleIT}).
 *
 * <p>Every ERROR goes to the status list of the context it was given ({@link #configure}'s argument), never to another.
 *
 * <p>Whatever happens it returns {@link ExecutionStatus#DO_NOT_INVOKE_NEXT_IF_ANY}, so logback's basic configuration
 * never runs (nor does Spring Boot's {@code RootLogLevelConfigurator}; root is at INFO already).
 *
 * <p>No field holds a component: they live in a {@link Components} object local to {@link #configure}, so the
 * failure's ERROR, whose origin is this configurator, references none of them.
 *
 * <p><b>{@code java.util.logging} (change (h), step M2.6i).</b> Before it builds anything, {@link #installJulBridge}
 * puts {@link SLF4JBridgeHandler} on JUL's root under Spring Boot's own condition: JUL's root has no handler, or a
 * single {@link ConsoleHandler}, which it removes; with any other handler it installs nothing, as Spring Boot would not.
 * The bridge stays whatever the construction does: on a failure (change (b)) a later JUL record reaches logback, finds
 * no appender and is lost, not printed raw. Spring Boot then finds the bridge and skips its own install (the three
 * behaviours of its {@code LogbackLoggingSystem} named in {@code LoggedLibrariesVersionTest}).
 *
 * <p><b>JUL's root is global to the JVM.</b> {@link #configure} installs the bridge there whatever context it is given.
 * In the application only logback's auto-configuration of the default context calls it, once; in the tests every
 * {@code configure} on a fresh context of their own does, which is why {@code FirstLoggingConfiguratorTest} saves JUL's
 * root before each case and puts it back afterwards.
 *
 * <p>Named in {@code META-INF/services/ch.qos.logback.classic.spi.Configurator}; logback finds it through the class
 * loader that loaded logback itself (Amendment 22, fact 1 and change (g)). Rank 50 ({@code CUSTOM_TOP_PRIORITY}), so it
 * runs before Spring Boot's configurator (no rank: 20).
 */
@ConfiguratorRank(ConfiguratorRank.CUSTOM_TOP_PRIORITY)
public final class FirstLoggingConfigurator extends ContextAwareBase
        implements ch.qos.logback.classic.spi.Configurator {

    /** The start of the one ERROR a failed construction leaves; the rest is the step's fixed name and a class name. */
    static final String FAILED = "The first logging configuration could not be built";

    /** The appender names, as in {@code logback-spring.xml}. */
    static final String REDACTING = "REDACTING";

    static final String CONSOLE = "CONSOLE";

    /** The steps of the construction, by fixed name: the only text of a failure besides a class name. */
    enum Step {
        CONTEXT("checking the logger context"),
        CONVERSION_WORDS("registering the conversion words"),
        FRAMEWORK_PACKAGES("adding logback's framework packages"),
        FLOOR("starting the library level floor"),
        ENCODER("starting the encoder"),
        THRESHOLD("starting the threshold filter"),
        CONSOLE_APPENDER("starting the console appender"),
        ATTACHING_CONSOLE("attaching the console appender"),
        REDACTING_APPENDER("starting the redacting appender"),
        ROOT("attaching the redacting appender to root"),
        STATUSES("a warning or error status while building");

        private final String text;

        Step(String text) {
            this.text = text;
        }

        String text() {
            return text;
        }
    }

    /**
     * The components of one construction. Local to {@link #configure}: the configurator itself keeps none of them.
     * Package-private for the tests of this package, which receive it through {@link Seam#built}. REDACTING and
     * CONSOLE come from the seam's factory ({@link Seam#redactingAppender}, {@link Seam#consoleAppender}; step M2.6n);
     * with {@link Seam#NONE}, the one logback's own configurator uses, they are exactly a new {@link RedactingAppender}
     * and a new {@link ConsoleAppender}. Whatever the seam hands over is set up by the same calls in the same order
     * as those: context, name, encoder and filter, attachment, then start.
     */
    static final class Components {
        final LibraryLevelFloor floor = new LibraryLevelFloor();
        final RedactingAppender redacting;
        final ConsoleAppender<ILoggingEvent> console;
        final ThresholdFilter threshold = new ThresholdFilter();
        final ScrubbingEncoder encoder = new ScrubbingEncoder();
        private Layout<ILoggingEvent> layout;
        private Step step = Step.CONVERSION_WORDS;

        Components(Seam seam) {
            this.redacting = Objects.requireNonNull(seam.redactingAppender(), "the seam's redacting appender");
            this.console = Objects.requireNonNull(seam.consoleAppender(), "the seam's console appender");
        }

        /** The encoder's layout, once the encoder has started (null before). */
        Layout<ILoggingEvent> layout() {
            return layout;
        }
    }

    /**
     * The tests' seam: the factory of REDACTING and CONSOLE (step M2.6n: a test may hand over subclasses of its own,
     * for example to count calls), the conversion words to register, a look at the components as soon as they exist,
     * and a hook before each step (a test may record a status, start a component or throw there). The configurator
     * logback creates uses {@link #NONE}.
     */
    interface Seam {
        Seam NONE = new Seam() {};

        /** REDACTING, not yet set up: by default exactly a new {@link RedactingAppender}. */
        default RedactingAppender redactingAppender() {
            return new RedactingAppender();
        }

        /** CONSOLE, not yet set up: by default exactly a new {@link ConsoleAppender}. */
        default ConsoleAppender<ILoggingEvent> consoleAppender() {
            return new ConsoleAppender<>();
        }

        default Map<String, Supplier<DynamicConverter<ILoggingEvent>>> conversionWords(
                Map<String, Supplier<DynamicConverter<ILoggingEvent>>> words) {
            return words;
        }

        default void built(Components components) {}

        default void before(Step step, Components components, LoggerContext context) {}
    }

    private final Seam seam;

    /** The configurator logback creates through {@code ServiceLoader}. */
    public FirstLoggingConfigurator() {
        this(Seam.NONE);
    }

    /** For the tests of this package. */
    FirstLoggingConfigurator(Seam seam) {
        this.seam = Objects.requireNonNull(seam, "seam");
    }

    /**
     * Spring Boot's three conversion words that {@link ScrubbingEncoder#CONSOLE_PATTERN} uses, as its
     * {@code defaults.xml} registers them (lines 8, 10 and 12), by supplier, as Joran does (Amendment 22, fact 15).
     */
    static Map<String, Supplier<DynamicConverter<ILoggingEvent>>> conversionWords() {
        Map<String, Supplier<DynamicConverter<ILoggingEvent>>> words = new LinkedHashMap<>();
        words.put("clr", ColorConverter::new);
        words.put("esb", EnclosedInSquareBracketsConverter::new);
        words.put("wEx", ExtendedWhitespaceThrowableProxyConverter::new);
        return words;
    }

    /**
     * Installs {@link SLF4JBridgeHandler} on JUL's root under Spring Boot 4.1.2's own condition
     * ({@code LogbackLoggingSystem.configureJdkLoggingBridgeHandler}, lines 130 to 141, with
     * {@code isJulUsingASingleConsoleHandlerAtMost}, lines 151 to 155, and {@code removeDefaultRootHandler}, lines 167
     * to 177): JUL's root has no handler, or exactly one {@link ConsoleHandler} (a subclass included, as Spring Boot's
     * {@code instanceof}), which is removed first. With any other handler, an {@link SLF4JBridgeHandler} included,
     * nothing is changed. Like Spring Boot's, it never throws: whatever fails is ignored, and in the worst case JUL's
     * root is left without a handler, so records are lost, not printed raw.
     *
     * @return whether the bridge was installed
     */
    static boolean installJulBridge() {
        try {
            java.util.logging.Logger root = LogManager.getLogManager().getLogger("");
            Handler[] handlers = root.getHandlers();
            if (handlers.length > 1 || (handlers.length == 1 && !(handlers[0] instanceof ConsoleHandler))) {
                return false;
            }
            if (handlers.length == 1) {
                root.removeHandler(handlers[0]);
            }
            SLF4JBridgeHandler.install();
            return true;
        } catch (Throwable ignored) {
            // As Spring Boot's: no bridge is installed, and nothing is printed.
            return false;
        }
    }

    /** The two fixed reasons a context is refused for. */
    static final String OTHER_CONTEXT = "a logger context other than its own";

    static final String ALREADY_CONFIGURED = "a logger context that already has a logging configuration";

    @Override
    public ExecutionStatus configure(LoggerContext context) {
        if (getContext() == null) {
            setContext(context);
        }
        String refusal = refusal(context);
        if (refusal != null) {
            context.getStatusManager()
                    .add(new ErrorStatus(
                            FAILED + " (" + Step.CONTEXT.text() + ": " + refusal + "); the context is left as it was.",
                            this));
            return ExecutionStatus.DO_NOT_INVOKE_NEXT_IF_ANY;
        }
        // Change (h): first, and kept whatever the construction does (change (b)).
        installJulBridge();
        Object previousWords = context.getObject(CoreConstants.PATTERN_RULE_REGISTRY_FOR_SUPPLIERS);
        Components components = null;
        Step step = Step.CONVERSION_WORDS;
        Throwable failure = null;
        WarningOrError watcher = new WarningOrError();
        StatusManager statuses = context.getStatusManager();
        boolean watching = false;
        try {
            watching = statuses.add(watcher);
            components = new Components(seam);
            seam.built(components);
            build(context, components);
        } catch (Throwable e) {
            failure = e;
            step = components == null ? Step.CONVERSION_WORDS : components.step;
        } finally {
            if (watching) {
                statuses.remove(watcher);
            }
        }
        if (failure == null && watcher.seen) {
            step = Step.STATUSES;
        }
        if (failure != null || watcher.seen) {
            undo(context, components, previousWords);
            statuses.clear();
            statuses.add(new ErrorStatus(
                    FAILED + " (" + step.text()
                            + (failure == null ? "" : ", " + failure.getClass().getName())
                            + "); no log line is written until Spring Boot's logging configuration, which then refuses"
                            + " the start.",
                    this));
        }
        return ExecutionStatus.DO_NOT_INVOKE_NEXT_IF_ANY;
    }

    /**
     * Why {@code context} must not be configured, or null: it is not this configurator's own context, or root already
     * holds an appender, or the turbo filter list already holds a floor.
     */
    private String refusal(LoggerContext context) {
        if (getContext() != context) {
            return OTHER_CONTEXT;
        }
        boolean rootHasAppender = context.getLogger(Logger.ROOT_LOGGER_NAME)
                .iteratorForAppenders()
                .hasNext();
        boolean hasFloor = context.getTurboFilterList().stream().anyMatch(LibraryLevelFloor.class::isInstance);
        return rootHasAppender || hasFloor ? ALREADY_CONFIGURED : null;
    }

    private void build(LoggerContext context, Components components) {
        components.step = Step.CONVERSION_WORDS;
        seam.before(Step.CONVERSION_WORDS, components, context);
        Map<String, Supplier<DynamicConverter<ILoggingEvent>>> words = new LinkedHashMap<>();
        if (context.getObject(CoreConstants.PATTERN_RULE_REGISTRY_FOR_SUPPLIERS) instanceof Map<?, ?> existing) {
            existing.forEach((word, supplier) -> putUnchecked(words, word, supplier));
        }
        words.putAll(seam.conversionWords(conversionWords()));
        context.putObject(CoreConstants.PATTERN_RULE_REGISTRY_FOR_SUPPLIERS, words);

        // What Joran adds in every configuration (logback-classic 1.5.38, ConfigurationModelHandler, lines 99 and 100;
        // logback-core ContextUtil, lines 48 to 56), Spring Boot's included, so that the two constructions describe the
        // same context (step M2.6k). Not undone on failure: Spring Boot's configuration adds the same entry next, and
        // the method adds it only once. It only keeps groovy runtime frames out of caller data, which no pattern
        // prints.
        components.step = Step.FRAMEWORK_PACKAGES;
        seam.before(Step.FRAMEWORK_PACKAGES, components, context);
        new ContextUtil(context).addGroovyPackages(context.getFrameworkPackages());

        components.step = Step.FLOOR;
        seam.before(Step.FLOOR, components, context);
        components.floor.setContext(context);
        components.floor.start();
        context.addTurboFilter(components.floor);

        components.step = Step.ENCODER;
        seam.before(Step.ENCODER, components, context);
        components.encoder.setContext(context);
        // No charset is given: the encoder writes UTF-8 and refuses any other (plan M2.6v, Amendment 26).
        context.register(components.encoder);
        components.encoder.start();
        components.layout = components.encoder.getLayout();
        if (components.layout != null) {
            context.register(components.layout);
        }

        components.step = Step.THRESHOLD;
        seam.before(Step.THRESHOLD, components, context);
        components.threshold.setContext(context);
        components.threshold.setLevel(Level.TRACE.levelStr);
        context.register(components.threshold);
        components.threshold.start();

        components.step = Step.CONSOLE_APPENDER;
        seam.before(Step.CONSOLE_APPENDER, components, context);
        components.console.setContext(context);
        components.console.setName(CONSOLE);
        components.console.setEncoder(components.encoder);
        components.console.addFilter(components.threshold);
        components.console.start();

        components.step = Step.ATTACHING_CONSOLE;
        seam.before(Step.ATTACHING_CONSOLE, components, context);
        components.redacting.setContext(context);
        components.redacting.setName(REDACTING);
        components.redacting.addAppender(components.console);

        components.step = Step.REDACTING_APPENDER;
        seam.before(Step.REDACTING_APPENDER, components, context);
        components.redacting.start();

        components.step = Step.ROOT;
        seam.before(Step.ROOT, components, context);
        Logger root = context.getLogger(Logger.ROOT_LOGGER_NAME);
        root.setLevel(Level.INFO);
        root.addAppender(components.redacting);
    }

    /** Takes every component of a failed construction off the context and stops it; each step guarded on its own. */
    private static void undo(LoggerContext context, Components components, Object previousWords) {
        Logger root = context.getLogger(Logger.ROOT_LOGGER_NAME);
        if (components != null) {
            Components built = components;
            guarded(() -> context.getTurboFilterList().remove(built.floor));
            guarded(() -> root.detachAppender(built.redacting));
            guarded(() -> built.redacting.detachAppender(built.console));
            guarded(() -> stop(built.floor));
            guarded(() -> stop(built.redacting));
            guarded(() -> stop(built.console));
            guarded(() -> stop(built.encoder));
            guarded(() -> stop(built.layout));
            guarded(() -> stop(built.threshold));
        }
        guarded(() -> {
            if (previousWords == null) {
                context.removeObject(CoreConstants.PATTERN_RULE_REGISTRY_FOR_SUPPLIERS);
            } else {
                context.putObject(CoreConstants.PATTERN_RULE_REGISTRY_FOR_SUPPLIERS, previousWords);
            }
        });
    }

    private static void stop(LifeCycle component) {
        if (component != null && component.isStarted()) {
            component.stop();
        }
    }

    private static void guarded(Runnable action) {
        try {
            action.run();
        } catch (Throwable ignored) {
            // Nothing is printed and nothing is thrown: the one ERROR of fixed words says that the construction failed.
        }
    }

    @SuppressWarnings("unchecked")
    private static void putUnchecked(
            Map<String, Supplier<DynamicConverter<ILoggingEvent>>> words, Object word, Object supplier) {
        if (word instanceof String name && supplier instanceof Supplier<?> given) {
            words.put(name, (Supplier<DynamicConverter<ILoggingEvent>>) given);
        }
    }

    /** Sees whether the construction records a status at WARN or above. Not a field: one per construction. */
    private static final class WarningOrError implements StatusListener {
        private volatile boolean seen;

        @Override
        public void addStatusEvent(Status status) {
            if (status != null && status.getLevel() >= Status.WARN) {
                seen = true;
            }
        }
    }
}
