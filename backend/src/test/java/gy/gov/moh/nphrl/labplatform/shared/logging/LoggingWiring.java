package gy.gov.moh.nphrl.labplatform.shared.logging;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.filter.ThresholdFilter;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.LoggerContextListener;
import ch.qos.logback.classic.turbo.TurboFilter;
import ch.qos.logback.core.Appender;
import ch.qos.logback.core.AsyncAppenderBase;
import ch.qos.logback.core.ConsoleAppender;
import ch.qos.logback.core.ContextBase;
import ch.qos.logback.core.CoreConstants;
import ch.qos.logback.core.OutputStreamAppender;
import ch.qos.logback.core.encoder.Encoder;
import ch.qos.logback.core.encoder.LayoutWrappingEncoder;
import ch.qos.logback.core.filter.Filter;
import ch.qos.logback.core.pattern.PatternLayoutEncoderBase;
import ch.qos.logback.core.spi.AppenderAttachable;
import ch.qos.logback.core.spi.LifeCycle;
import ch.qos.logback.core.status.StatusListener;
import gy.gov.moh.nphrl.labplatform.LoggingPins;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.function.Supplier;

/**
 * The comparison contract of the two logging configurations (main-application plan, Amendment 22, change (e), step
 * M2.6j): {@link #describe} turns a logger context into a {@link Description}, and {@link #differences} and
 * {@link #differencesFromSpringBoot} compare two. {@code logback-spring.xml} cannot call Java code, so the first
 * configuration ({@link FirstLoggingConfigurator}) is a second construction of the same chain, and this is how the two
 * are held to be the same. Step M2.6k compares them in a child JVM; {@code java.util.logging}'s global state is not a
 * property of a logger context and is not described here.
 *
 * <p><b>What a description holds</b>, each as one or more named items (a key and its text):
 *
 * <ul>
 *   <li>the topology: every logger that has an appender, with its appenders by name; every appender reached from them,
 *       by its path (the logger, then the names down the attachments), with its attached appenders; and the paths of
 *       any asynchronous appender ({@link AsyncAppenderBase}), which must be none on either side to compare equal;
 *   <li>for each appender: class, name, started state and its filters (class, level, started; a
 *       {@link ThresholdFilter}'s level read from its field, which has no getter);
 *   <li>for a console appender: target, {@code withJansi}, immediate flush and the encoder's charset (UTF-8 on both
 *       sides since M2.6v);
 *   <li>for an encoder: class, started state, pattern and its layout's started state;
 *   <li>both lift decisions: each {@link LibraryLevelFloor}'s and each {@link RedactingAppender}'s {@code isLifted()};
 *   <li>the turbo filter chain: classes in order;
 *   <li>every logger that has a level of its own, with that level (root included);
 *   <li>the status listener list in full (class and started state) and the context listener list in full (class and
 *       whether it resists a reset);
 *   <li>the context's property map in full (keys and values);
 *   <li>the context's object map in full: each key and its value's class, except the conversion registry, which is
 *       described as each word and the class of the converter its supplier returns. The object map has no public
 *       accessor ({@code ContextBase}, lines 46 and 149 to 157), so the field {@value #OBJECT_MAP_FIELD} is read by
 *       reflection (a reading named in {@code LoggedLibrariesVersionTest}'s instructions); if it cannot be read, the
 *       description FAILS, never silently empty;
 *   <li>the context's name, started state, packaging data, caller-data depth and framework packages.
 * </ul>
 *
 * <p><b>Also described</b> (second reading of the unit, finding 7): every logger whose additivity is off
 * ({@code logger[…].additive}), and the class of an encoder's layout ({@code ….layout.class}).
 *
 * <p><b>Not described:</b> the life-cycle manager's set (package-private; step M2.6h asserts its effect, step M2.6n
 * reads it). Nor the collaborators the components are built with: {@link ScrubbingEncoder}'s scrubber, and
 * {@link LibraryLevelFloor}'s and {@link RedactingAppender}'s marker lookup and route. A first configuration built with
 * a different one of these would compare equal; what they do is shown by {@code FirstLoggingConfiguratorTest}'s
 * behaviour cases (an identifier replaced, a message withheld, a library DEBUG line refused), not by this
 * comparison.
 *
 * <p><b>The normalisations</b>, applied by {@link #differencesFromSpringBoot} to Spring Boot's side only, each narrow,
 * each required present on that side (a missing one is a difference, and so is one present more often than it may be):
 * {@link Normalisation#N1} to {@link Normalisation#N5}, each with its reason in its own Javadoc. Any other difference
 * fails.
 */
public final class LoggingWiring {

    /** The field of {@code ContextBase} that holds the object map (logback-core 1.5.38, line 46). */
    static final String OBJECT_MAP_FIELD = "objectMap";

    /**
     * The field of {@link ThresholdFilter} that holds its level (logback-classic 1.5.38, line 36; no getter). Named in
     * {@code LoggedLibrariesVersionTest}'s rereading instructions since step M2.6k.
     */
    static final String THRESHOLD_LEVEL_FIELD = "level";

    /** The prefix of every conversion-word item. */
    static final String WORD = "conversionWord[";

    /** Spring Boot's {@code SystemStatusListener} (package-private in Spring Boot, so named). */
    static final String SYSTEM_STATUS_LISTENER = "org.springframework.boot.logging.logback.SystemStatusListener";

    /** Logback's {@code LevelChangePropagator}, which Spring Boot adds when the JUL bridge is installed. */
    static final String LEVEL_CHANGE_PROPAGATOR = "ch.qos.logback.classic.jul.LevelChangePropagator";

    /**
     * {@code defaults.xml}'s eight loggers (Spring Boot 4.1.2, lines 23 to 30), with their levels. They only raise
     * thresholds of libraries the application mostly does not have.
     */
    static final Map<String, String> SPRING_BOOT_DEFAULT_LOGGERS = Map.of(
            "org.apache.catalina.startup.DigesterFactory", "ERROR",
            "org.apache.catalina.util.LifecycleBase", "ERROR",
            "org.apache.coyote.http11.Http11NioProtocol", "WARN",
            "org.apache.sshd.common.util.SecurityUtils", "WARN",
            "org.apache.tomcat.util.net.NioSelectorPool", "WARN",
            "org.eclipse.jetty.util.component.AbstractLifeCycle", "ERROR",
            "org.hibernate.validator.internal.util.Version", "WARN",
            "org.springframework.boot.actuate.endpoint.jmx", "WARN");

    /**
     * {@code defaults.xml}'s two conversion words that the pattern does not use (lines 9 and 11), with the converter
     * class each maps to.
     */
    static final Map<String, String> SPRING_BOOT_UNUSED_WORDS = Map.of(
            "correlationId", "org.springframework.boot.logging.logback.CorrelationIdConverter",
            "wex", "org.springframework.boot.logging.logback.WhitespaceThrowableProxyConverter");

    /**
     * The object-map keys that only Spring Boot's side holds, each with the line that puts it: the {@code Environment}
     * ({@code LogbackLoggingSystem}, line 350), the {@code LoggingSystem} (line 458) and Joran's
     * {@code SAFE_JORAN_CONFIGURATION} ({@code GenericXMLConfigurator}, line 267). Step M2.6k adds here every further key
     * observed on Spring Boot's side in a process, with the line that puts it; a key that no line explains is reported,
     * not added. Joran's {@code CONFIGURATION_WATCH_LIST} is not expected among them: Joran puts it only for
     * {@code <configuration scan="true">} ({@code ConfigurationModelHandler}, logback-classic 1.5.38, lines 89 to 91),
     * and {@code logback-spring.xml} has no {@code scan} attribute.
     */
    static final List<String> SPRING_BOOT_OBJECT_KEYS = List.of(
            "org.springframework.core.env.Environment",
            "org.springframework.boot.logging.LoggingSystem",
            CoreConstants.SAFE_JORAN_CONFIGURATION);

    /** The five normalisations of change (e), applied to Spring Boot's side only. */
    public enum Normalisation {
        /**
         * N1. The levels of {@code logback-spring.xml}'s pins ({@link LoggingPins#PINNED}, each at INFO) and of
         * {@code defaults.xml}'s eight loggers ({@link #SPRING_BOOT_DEFAULT_LOGGERS}, each at its level). Below the floor
         * they add nothing, and the eight only raise thresholds.
         */
        N1,
        /**
         * N2. Exactly one status listener of class {@value LoggingWiring#SYSTEM_STATUS_LISTENER}
         * ({@code loadConfiguration}, line 256).
         */
        N2,
        /**
         * N3. Exactly one context listener of class {@value LoggingWiring#LEVEL_CHANGE_PROPAGATOR}, because the bridge
         * is installed ({@code stopAndReset}, lines 303 to 304).
         */
        N3,
        /**
         * N4. The conversion words {@code correlationId} and {@code wex} ({@link #SPRING_BOOT_UNUSED_WORDS}); the
         * pattern uses neither. The three words the pattern uses must map to the same classes on both sides.
         */
        N4,
        /** N5. The object-map keys of {@link #SPRING_BOOT_OBJECT_KEYS}. */
        N5
    }

    /** A context's description: named items, sorted by name. */
    public record Description(SortedMap<String, String> items) {
        public Description {
            items = new TreeMap<>(items);
        }

        String get(String item) {
            return items.get(item);
        }
    }

    private LoggingWiring() {}

    /** Describes {@code context} (fails if its object map cannot be read). */
    public static Description describe(LoggerContext context) {
        return describe(context, OBJECT_MAP_FIELD);
    }

    /** For the tests of this package: the object map read from the field named {@code objectMapField}. */
    static Description describe(LoggerContext context, String objectMapField) {
        Objects.requireNonNull(context, "context");
        SortedMap<String, String> items = new TreeMap<>();

        items.put("context.name", String.valueOf(context.getName()));
        items.put("context.started", String.valueOf(context.isStarted()));
        items.put("context.packagingData", String.valueOf(context.isPackagingDataEnabled()));
        items.put("context.maxCallerDataDepth", String.valueOf(context.getMaxCallerDataDepth()));
        items.put("context.frameworkPackages", String.valueOf(context.getFrameworkPackages()));

        List<String> withAppenders = new ArrayList<>();
        List<String> asynchronous = new ArrayList<>();
        for (Logger logger : context.getLoggerList()) {
            if (logger.getLevel() != null) {
                items.put("logger[" + logger.getName() + "].level", logger.getLevel().levelStr);
            }
            if (!logger.isAdditive()) {
                items.put("logger[" + logger.getName() + "].additive", "false");
            }
            List<String> names = appenderNames(logger.iteratorForAppenders());
            if (!names.isEmpty()) {
                withAppenders.add(logger.getName());
                items.put("logger[" + logger.getName() + "].appenders", String.valueOf(names));
                logger.iteratorForAppenders()
                        .forEachRemaining(
                                appender -> describeAppender(logger.getName(), appender, items, asynchronous));
            }
        }
        items.put("topology.loggersWithAppenders", String.valueOf(withAppenders));
        items.put("topology.asynchronousAppenders", String.valueOf(asynchronous));

        List<String> turbo = new ArrayList<>();
        int index = 0;
        for (TurboFilter filter : context.getTurboFilterList()) {
            turbo.add(filter.getClass().getName());
            if (filter instanceof LibraryLevelFloor floor) {
                items.put("lift.floor[" + index + "]", String.valueOf(floor.isLifted()));
            }
            index++;
        }
        items.put("turboFilters", String.valueOf(turbo));

        List<String> statusListeners = new ArrayList<>();
        for (StatusListener listener : context.getStatusManager().getCopyOfStatusListenerList()) {
            statusListeners.add(listener.getClass().getName() + " started="
                    + (listener instanceof LifeCycle life ? String.valueOf(life.isStarted()) : "n/a"));
        }
        items.put("statusListeners", String.valueOf(statusListeners));

        List<String> contextListeners = new ArrayList<>();
        for (LoggerContextListener listener : context.getCopyOfListenerList()) {
            contextListeners.add(listener.getClass().getName() + " resetResistant=" + listener.isResetResistant());
        }
        items.put("contextListeners", String.valueOf(contextListeners));

        Map<String, String> properties = context.getCopyOfPropertyMap();
        items.put("properties", String.valueOf(new TreeMap<>(properties).keySet()));
        properties.forEach((key, value) -> items.put("property[" + key + "]", String.valueOf(value)));

        for (Map.Entry<String, Object> entry :
                objectMap(context, objectMapField).entrySet()) {
            if (entry.getKey().equals(CoreConstants.PATTERN_RULE_REGISTRY_FOR_SUPPLIERS)
                    && entry.getValue() instanceof Map<?, ?> registry) {
                registry.forEach((word, supplier) -> items.put(WORD + word + "]", converterClass(supplier)));
            } else {
                items.put(
                        "object[" + entry.getKey() + "]",
                        entry.getValue() == null
                                ? "null"
                                : entry.getValue().getClass().getName());
            }
        }
        return new Description(items);
    }

    /** The differences of two descriptions, with no normalisation: an item missing on one side, or different. */
    public static List<String> differences(Description first, Description second) {
        List<String> found = new ArrayList<>();
        TreeMap<String, String> all = new TreeMap<>(first.items());
        second.items().forEach(all::putIfAbsent);
        for (String item : all.keySet()) {
            String a = first.items().get(item);
            String b = second.items().get(item);
            if (!Objects.equals(a, b)) {
                found.add(item + ": first configuration " + (a == null ? "(absent)" : a) + ", other "
                        + (b == null ? "(absent)" : b));
            }
        }
        return found;
    }

    /**
     * The differences of the first configuration's description and Spring Boot's, after N1 to N5 are applied to Spring
     * Boot's side. A normalisation that does not find exactly what it names is itself a difference, named by it.
     */
    public static List<String> differencesFromSpringBoot(Description first, Description springBoot) {
        List<String> found = new ArrayList<>();
        SortedMap<String, String> normalised = new TreeMap<>(springBoot.items());

        // N1: the pins at INFO and defaults.xml's eight at their levels.
        for (String pinned : LoggingPins.PINNED) {
            remove(normalised, "logger[" + pinned + "].level", "INFO", Normalisation.N1, found);
        }
        SPRING_BOOT_DEFAULT_LOGGERS.forEach(
                (logger, level) -> remove(normalised, "logger[" + logger + "].level", level, Normalisation.N1, found));

        // N2 and N3: exactly one entry of the named class taken out of the list.
        removeOneEntry(normalised, "statusListeners", SYSTEM_STATUS_LISTENER, Normalisation.N2, found);
        removeOneEntry(normalised, "contextListeners", LEVEL_CHANGE_PROPAGATOR, Normalisation.N3, found);

        // N4: the two words the pattern does not use.
        SPRING_BOOT_UNUSED_WORDS.forEach(
                (word, converter) -> remove(normalised, WORD + word + "]", converter, Normalisation.N4, found));

        // N5: the object keys only Spring Boot's side holds (any class).
        for (String key : SPRING_BOOT_OBJECT_KEYS) {
            remove(normalised, "object[" + key + "]", null, Normalisation.N5, found);
        }

        found.addAll(differences(first, new Description(normalised)));
        return found;
    }

    /** Removes {@code item} if its value is {@code expected} (any value when null); otherwise reports it. */
    private static void remove(
            SortedMap<String, String> items,
            String item,
            String expected,
            Normalisation normalisation,
            List<String> found) {
        String value = items.get(item);
        if (value == null) {
            found.add(normalisation + " not present on Spring Boot's side: " + item);
        } else if (expected != null && !expected.equals(value)) {
            found.add(normalisation + " " + item + " is " + value + ", not " + expected);
        } else {
            items.remove(item);
        }
    }

    /** Takes exactly one entry of class {@code className} out of the list item {@code item}; otherwise reports it. */
    private static void removeOneEntry(
            SortedMap<String, String> items,
            String item,
            String className,
            Normalisation normalisation,
            List<String> found) {
        List<String> entries = entries(items.get(item));
        List<String> matching = entries.stream()
                .filter(entry -> entry.startsWith(className + " "))
                .toList();
        if (matching.size() != 1) {
            found.add(
                    normalisation + " " + item + " holds " + matching.size() + " of " + className + ", not exactly 1");
            return;
        }
        List<String> rest = new ArrayList<>(entries);
        rest.remove(matching.getFirst());
        items.put(item, String.valueOf(rest));
    }

    /** The entries of a list item written by {@link String#valueOf(Object)} ({@code [a, b]}); entries hold no comma. */
    private static List<String> entries(String list) {
        if (list == null || list.equals("[]")) {
            return List.of();
        }
        return List.of(list.substring(1, list.length() - 1).split(", "));
    }

    private static void describeAppender(
            String parent, Appender<ILoggingEvent> appender, SortedMap<String, String> items, List<String> async) {
        String path = parent + "/" + appender.getName();
        String key = "appender[" + path + "]";
        items.put(key + ".class", appender.getClass().getName());
        items.put(key + ".name", String.valueOf(appender.getName()));
        items.put(key + ".started", String.valueOf(appender.isStarted()));
        List<String> filters = new ArrayList<>();
        for (Filter<ILoggingEvent> filter : appender.getCopyOfAttachedFiltersList()) {
            filters.add(
                    filter.getClass().getName() + " level=" + filterLevel(filter) + " started=" + filter.isStarted());
        }
        items.put(key + ".filters", String.valueOf(filters));
        if (appender instanceof AsyncAppenderBase<?>) {
            async.add(path);
        }
        if (appender instanceof RedactingAppender redacting) {
            items.put("lift.redacting[" + path + "]", String.valueOf(redacting.isLifted()));
        }
        if (appender instanceof ConsoleAppender<ILoggingEvent> console) {
            items.put(key + ".target", String.valueOf(console.getTarget()));
            items.put(key + ".withJansi", String.valueOf(console.isWithJansi()));
        }
        if (appender instanceof OutputStreamAppender<ILoggingEvent> stream) {
            items.put(key + ".immediateFlush", String.valueOf(stream.isImmediateFlush()));
            describeEncoder(key + ".encoder", stream.getEncoder(), items);
        }
        if (appender instanceof AppenderAttachable<?> attachable) {
            @SuppressWarnings("unchecked")
            AppenderAttachable<ILoggingEvent> children = (AppenderAttachable<ILoggingEvent>) attachable;
            items.put(key + ".appenders", String.valueOf(appenderNames(children.iteratorForAppenders())));
            children.iteratorForAppenders().forEachRemaining(child -> describeAppender(path, child, items, async));
        }
    }

    private static void describeEncoder(String key, Encoder<ILoggingEvent> encoder, SortedMap<String, String> items) {
        if (encoder == null) {
            items.put(key, "none");
            return;
        }
        items.put(key + ".class", encoder.getClass().getName());
        items.put(key + ".started", String.valueOf(encoder.isStarted()));
        if (encoder instanceof PatternLayoutEncoderBase<ILoggingEvent> pattern) {
            items.put(key + ".pattern", String.valueOf(pattern.getPattern()));
        }
        if (encoder instanceof LayoutWrappingEncoder<ILoggingEvent> wrapping) {
            items.put(key + ".charset", String.valueOf(wrapping.getCharset()));
            items.put(
                    key + ".layout.class",
                    wrapping.getLayout() == null
                            ? "no layout"
                            : wrapping.getLayout().getClass().getName());
            items.put(
                    key + ".layout.started",
                    wrapping.getLayout() == null
                            ? "no layout"
                            : String.valueOf(wrapping.getLayout().isStarted()));
        }
    }

    /** A threshold filter's level, read from its field; another filter has none. Fails if the field cannot be read. */
    private static String filterLevel(Filter<ILoggingEvent> filter) {
        if (!(filter instanceof ThresholdFilter)) {
            return "n/a";
        }
        try {
            Field field = ThresholdFilter.class.getDeclaredField(THRESHOLD_LEVEL_FIELD);
            field.setAccessible(true);
            return String.valueOf(field.get(filter));
        } catch (ReflectiveOperationException | RuntimeException e) {
            throw new IllegalStateException(
                    "The level of a ThresholdFilter could not be read ("
                            + e.getClass().getName() + ")",
                    e);
        }
    }

    /** The context's object map, read from its field: fails, never empty by default, when it cannot be read. */
    @SuppressWarnings("unchecked")
    private static Map<String, Object> objectMap(LoggerContext context, String fieldName) {
        try {
            Field field = ContextBase.class.getDeclaredField(fieldName);
            field.setAccessible(true);
            Object value = field.get(context);
            if (!(value instanceof Map<?, ?>)) {
                throw new IllegalStateException("The field " + fieldName + " of the logger context is not a map");
            }
            return new TreeMap<>((Map<String, Object>) value);
        } catch (ReflectiveOperationException | RuntimeException e) {
            throw new IllegalStateException(
                    "The object map of the logger context could not be read ("
                            + e.getClass().getName() + ")",
                    e);
        }
    }

    private static List<String> appenderNames(Iterator<Appender<ILoggingEvent>> appenders) {
        List<String> names = new ArrayList<>();
        appenders.forEachRemaining(appender -> names.add(String.valueOf(appender.getName())));
        return names;
    }

    private static String converterClass(Object supplier) {
        if (!(supplier instanceof Supplier<?> made)) {
            return "not a supplier: "
                    + (supplier == null ? "null" : supplier.getClass().getName());
        }
        Object converter = made.get();
        return converter == null ? "null" : converter.getClass().getName();
    }
}
