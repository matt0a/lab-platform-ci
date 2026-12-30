package gy.gov.moh.nphrl.labplatform;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.IThrowableProxy;
import ch.qos.logback.core.Appender;
import ch.qos.logback.core.AppenderBase;
import gy.gov.moh.nphrl.labplatform.shared.logging.FloorProbe;
import gy.gov.moh.nphrl.labplatform.shared.logging.MarkerAssertions;
import gy.gov.moh.nphrl.labplatform.shared.logging.RedactedThrowableProxy;
import gy.gov.moh.nphrl.labplatform.shared.logging.RedactingAppender;
import gy.gov.moh.nphrl.labplatform.shared.logging.SyntheticMarkers;
import gy.gov.moh.nphrl.labplatform.shared.logging.SyntheticMarkers.Group;
import gy.gov.moh.nphrl.labplatform.shared.logging.SyntheticMarkers.Marker;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.slf4j.LoggerFactory;
import org.slf4j.bridge.SLF4JBridgeHandler;
import org.springframework.boot.test.system.CapturedOutput;

/**
 * The window of plan M2.6d (Amendment 13 with its correction 6, step M2.6d1; review unit M2-U2b): what the process wrote
 * between two points, so that each case reads only its own lines. Two records of the same span:
 *
 * <ul>
 *   <li><b>The text</b>: the complete standard output and standard error, from {@link CapturedOutput} (Spring Boot's
 *       output capture, which sees what logback's console appender writes and anything printed straight to the
 *       streams). The values are searched for here, in the bytes the process really wrote.
 *   <li><b>The events</b>: a recorder attached, for the span only, INSIDE the application's {@code REDACTING} appender,
 *       beside its {@code CONSOLE}: it receives exactly the redacted events the console receives, with their full
 *       logger names and levels (the console pattern abbreviates and cuts logger names, so a reporter is identified
 *       here). It keeps strings only and is never printed.
 * </ul>
 *
 * A window logs one line at INFO through an application logger when it opens and one when it is read; both must be in
 * the text and among the events, so a window that captured nothing fails instead of passing an absence vacuously.
 *
 * <p><b>The floor in every window (rule (v) of correction 6).</b> When it opens, a window calls
 * {@link FloorProbe#emit} with {@link SyntheticMarkers#FLOOR_PROBE}: a DEBUG event through SLF4J and a FINE record
 * through {@code java.util.logging}, both on invented library loggers. When it is read, it asserts first that both were
 * counted in it, then that neither is in its text or among its events, with their fixed wording. The control sections
 * of {@code UnprotectedControlIT} show both present. So the window's "no library line below INFO" rests on two events
 * that certainly exist, not on silence.
 *
 * <p><b>Values.</b> Absences of the values go through {@link MarkerAssertions#lacks} with the registry constant the
 * control uses for its presence ({@link SyntheticMarkers#REPORTER_VALUES}), never through a text of the test's own.
 * In a protected window the scrubber replaces the identifier-shaped parts wherever they stand, so their absence proves
 * nothing by itself: the plain part is the witness. A copy of it that was cut, or split over two lines, would pass the
 * whole-marker check, so {@link Closed#holdsNoValue} also asserts that no run of {@value #PLAIN_FRAGMENT} consecutive
 * characters of a plain part is in the text or in the events' messages ({@link MarkerAssertions#lacksFragments}).
 * Why {@value #PLAIN_FRAGMENT}: the plain parts checked here ({@code REPORTER_NOTE} and {@code FLOOR_PROBE}) have no
 * run of letters longer than eight, so every run of nine crosses a hyphen, and none of those runs is in any file of
 * the source tree outside the registry, apart from the recorder's own appender name (never written: the recorder is
 * attached in code, and nothing logs its name) and the reporters' fake token secret (a secret setting, never logged).
 * And the longer plain part has 18 characters, so a copy split in two keeps nine on one side wherever it is split.
 * Not caught: a copy cut to eight characters or fewer, split into pieces of eight or fewer, or encoded (hex, Base64):
 * the marker's text may only be used in the shapes the marker guard allows, and an encoding is not one of them.
 *
 * <p><b>Closing.</b> A window is {@link AutoCloseable}: open it in a try-with-resources statement and {@link #read()} it
 * inside, so the recorder is detached even when the action under test throws something unexpected. As a second net,
 * {@link #detachAll()} (called from each test class's {@code @AfterEach}) detaches any window left open.
 *
 * <p><b>Failure messages.</b> No assertion here prints the window's whole text or its whole list of events: each
 * computes the offending lines or events first and asserts on that short list, or on a boolean with a description;
 * the marker helpers name the marker and count lines.
 *
 * <p><b>What the two checks of "no library line below INFO" can and cannot see.</b>
 *
 * <ul>
 *   <li>The recorder sits AFTER the redacting appender's own drop of library events below INFO (and after the level
 *       floor, which refuses them before an event exists). So its event check fails only if both the floor and that drop
 *       let such an event through; a fault in one of them alone is not seen by the recorder.
 *   <li>The text check reads the console's lines by the fixed pattern. It misses a line whose logger field the pattern
 *       cut from the left (a name longer than the column after abbreviation), and any line that carries colour codes
 *       (tests run without colour, so none is expected). The harness event's own absence is checked by its marker and
 *       its fixed wording, whatever its logger field became.
 * </ul>
 */
public final class ReporterWindow implements AutoCloseable {

    /** The application's package: loggers under it are the application's, every other is a library's. */
    public static final String APPLICATION_PACKAGE = "gy.gov.moh.nphrl.labplatform";

    /**
     * The loggers each reporter context starts with at TRACE (plan M2.6d), by properties at the start, never raised
     * afterwards: Hibernate keeps {@code isTraceEnabled()} in static fields from its first use. The properties are
     * repeated in each test class's annotation (an annotation cannot take an array constant); {@link #open} checks
     * them.
     */
    public static final List<String> TRACE_LOGGERS = List.of(
            org.slf4j.Logger.ROOT_LOGGER_NAME,
            "org.springframework",
            "org.hibernate",
            "com.zaxxer.hikari",
            "org.postgresql",
            "org.apache");

    /**
     * A logger field at the start of a console line's logger column that is a library's, whole or abbreviated by the
     * pattern's {@code %logger{39}}: {@code org.}, {@code o.}, {@code com.}, {@code c.} and the like. The application's
     * names start with {@code gy.} or {@code g.}.
     */
    private static final Pattern LIBRARY_LOGGER_FIELD =
            Pattern.compile("^(?:o|org|c|com|i|io|j|jakarta|java|javax|n|net|t|tools|ch|s|sun)\\.");

    /**
     * A console line of the fixed pattern: time, level, process id, {@code ---}, then the rest. With colour off only:
     * with ANSI colour on, the level is wrapped in colour sequences and no line matches ({@code ScrubbingEncoderTest}
     * pins both). Public for {@code HealthUnknownSegmentIT}'s ERROR lines.
     */
    public static final Pattern CONSOLE_LINE = Pattern.compile("^\\S+\\s+(TRACE|DEBUG|INFO|WARN|ERROR) \\d+ --- (.*)$");

    /** The length of the runs of a plain part that no protected window may hold (see the class comment). */
    public static final int PLAIN_FRAGMENT = 9;

    /** What the redacting appender puts in place of every throwable's message, at the start of its fixed text. */
    public static final String MESSAGE_WITHHELD_PREFIX = "[message withheld";

    /**
     * The redacting appender's proxy texts, exactly (code review of M2-U2b, second reader): its constant
     * {@link RedactedThrowableProxy#MESSAGE_WITHHELD}, the same with a five-character SQL state
     * ({@code RedactedThrowableProxy.messageOf}, which builds it from the state and has no constant for it), and the text
     * of a proxy at a bound, {@link RedactedThrowableProxy#BEYOND_BOUND}. Anything after the fixed text fails.
     */
    private static final Pattern MESSAGE_WITHHELD_FORMS =
            Pattern.compile(Pattern.quote(RedactedThrowableProxy.MESSAGE_WITHHELD)
                    + "|" + Pattern.quote("[message withheld; SQLSTATE ") + "[0-9A-Z]{5}\\]"
                    + "|" + Pattern.quote(RedactedThrowableProxy.BEYOND_BOUND));

    /**
     * The logger column of a console line's rest (after {@code ---}): the text after the last {@code "] "} before the
     * message's separator {@code " : "}, stripped.
     */
    static String loggerField(String rest) {
        int separator = rest.indexOf(" : ");
        int close = rest.lastIndexOf("] ", separator < 0 ? rest.length() : separator);
        String field = close < 0 ? rest : rest.substring(close + 2, separator < 0 ? rest.length() : separator);
        return field.strip();
    }

    /** The windows not closed yet, for {@link #detachAll()}. */
    private static final Set<ReporterWindow> OPEN = ConcurrentHashMap.newKeySet();

    /**
     * One event as the console received it: full logger name, level, safe text, and for each throwable of its chain
     * (causes and suppressed included) its class name and the message the redacting appender's proxy gives it.
     */
    public record Event(
            String logger,
            Level level,
            String message,
            List<String> throwableClassNames,
            List<String> throwableMessages) {

        boolean isFromLibrary() {
            return !logger.equals(APPLICATION_PACKAGE) && !logger.startsWith(APPLICATION_PACKAGE + ".");
        }

        /**
         * The event carries a throwable, and the message of every throwable of its chain is exactly one of the
         * redacting appender's fixed texts ({@link #MESSAGE_WITHHELD_FORMS}): nothing before or after it.
         */
        public boolean messagesWithheld() {
            return !throwableMessages.isEmpty()
                    && throwableMessages.stream()
                            .allMatch(text -> text != null
                                    && MESSAGE_WITHHELD_FORMS.matcher(text).matches());
        }

        String summary() {
            return level + " " + logger + ": " + message;
        }

        /** For a failure message: the throwables' messages are never printed, only whether they were withheld. */
        @Override
        public String toString() {
            return summary() + " " + throwableClassNames + " messages withheld: " + messagesWithheld();
        }
    }

    private final CapturedOutput output;
    private final String name;
    private final int start;
    private final RedactingAppender redacting;
    private final Recorder recorder;
    private final long slf4jProbesAtOpen;
    private final long julProbesAtOpen;
    private boolean detached;

    private ReporterWindow(
            CapturedOutput output,
            String name,
            int start,
            RedactingAppender redacting,
            Recorder recorder,
            long slf4jProbesAtOpen,
            long julProbesAtOpen) {
        this.output = output;
        this.name = name;
        this.start = start;
        this.redacting = redacting;
        this.recorder = recorder;
        this.slf4jProbesAtOpen = slf4jProbesAtOpen;
        this.julProbesAtOpen = julProbesAtOpen;
    }

    /**
     * Opens a window named {@code name} (plain words, no identifier shape), then writes the harness event of rule (v)
     * into it. Use it in try-with-resources.
     */
    public static ReporterWindow open(CapturedOutput output, String name) {
        assertTraceFromTheStart();
        // The harness record of rule (v) goes through java.util.logging: without the bridge it would reach no appender
        // and its absence would prove nothing (code review of M2-U2b, second reader).
        assertThat(SLF4JBridgeHandler.isInstalled())
                .as("window %s: the java.util.logging bridge is installed", name)
                .isTrue();
        LoggerContext context = loggerContext();
        RedactingAppender redacting = redactingAppender(context);
        Recorder recorder = new Recorder();
        recorder.setContext(context);
        recorder.setName("reporter-window-recorder");
        recorder.start();
        redacting.addAppender(recorder);
        int start = output.getAll().length();
        ReporterWindow window = new ReporterWindow(
                output, name, start, redacting, recorder, FloorProbe.slf4jEmitted(), FloorProbe.julEmitted());
        OPEN.add(window);
        LoggerFactory.getLogger(ReporterWindow.class).info("Reporter window opened: {}", name);
        FloorProbe.emit(SyntheticMarkers.FLOOR_PROBE);
        return window;
    }

    /**
     * Ends the window: detaches the recorder, checks that the window captured something and that the harness event was
     * written in it and refused, and returns what the span holds.
     */
    public Closed read() {
        LoggerFactory.getLogger(ReporterWindow.class).info("Reporter window closed: {}", name);
        close();
        String text = output.getAll().substring(start);
        List<Event> events = List.copyOf(recorder.events);
        // Not vacuous: the capture and the recorder both saw the window's own two lines.
        for (String mark : List.of("Reporter window opened: " + name, "Reporter window closed: " + name)) {
            assertThat(text.contains(mark))
                    .as("window %s: the text holds \"%s\"", name, mark)
                    .isTrue();
            assertThat(events.stream().anyMatch(event -> event.message().equals(mark)))
                    .as("window %s: the recorder holds \"%s\"", name, mark)
                    .isTrue();
        }
        Closed closed = new Closed(name, text, events);
        // The text check of holdsNoLibraryLineBelowInfo reads console lines of the fixed pattern: the window's own
        // opening line must have that form, with the level and an application logger field read from it as that check
        // reads them, or the check would pass by matching nothing (code review of M2-U2b, second reader).
        List<String> opened = closed.linesWith("Reporter window opened: " + name);
        assertThat(opened).as("window %s: its opening line, once", name).hasSize(1);
        Matcher line = CONSOLE_LINE.matcher(opened.getFirst());
        assertThat(line.matches())
                .as("window %s: its opening line has the console's fixed form (%s)", name, CONSOLE_LINE.pattern())
                .isTrue();
        assertThat(line.group(1))
                .as("window %s: the level read from its opening line", name)
                .isEqualTo("INFO");
        String field = loggerField(line.group(2));
        assertThat(field.endsWith("ReporterWindow")
                        && !LIBRARY_LOGGER_FIELD.matcher(field).find())
                .as("window %s: the logger field read from its opening line, \"%s\", is the application's", name, field)
                .isTrue();
        // Rule (v): first, both harness events were counted in this window ...
        assertThat(FloorProbe.slf4jEmitted() - slf4jProbesAtOpen)
                .as("window %s: the harness event through SLF4J, counted", name)
                .isOne();
        assertThat(FloorProbe.julEmitted() - julProbesAtOpen)
                .as("window %s: the harness record through java.util.logging, counted as published", name)
                .isOne();
        // ... then neither is in the output: by marker, by fixed wording, and among the events by logger.
        closed.holdsNoValue(SyntheticMarkers.FLOOR_PROBE)
                .hasNoText(FloorProbe.SLF4J_WORDING)
                .hasNoText(FloorProbe.JUL_WORDING)
                .hasNoLineFromAnyLoggerUnder(FloorProbe.SLF4J_LOGGER)
                .hasNoLineFromAnyLoggerUnder(FloorProbe.JUL_LOGGER);
        return closed;
    }

    /** Detaches the recorder; does nothing the second time. */
    @Override
    public void close() {
        if (!detached) {
            detached = true;
            OPEN.remove(this);
            redacting.detachAppender(recorder);
            recorder.stop();
        }
    }

    /** The second net: detaches every window still open (from a test class's {@code @AfterEach}). */
    public static void detachAll() {
        for (ReporterWindow window : List.copyOf(OPEN)) {
            window.close();
        }
    }

    /** What a closed window holds, and the assertions every kind of case makes on it. */
    public record Closed(String name, String text, List<Event> events) {

        /**
         * No line of the text, and no recorded event's text, holds {@code values} or any of its parts
         * ({@link MarkerAssertions#lacks}), nor any run of {@value #PLAIN_FRAGMENT} characters of a plain part
         * ({@link MarkerAssertions#lacksFragments}). Both are non-empty: {@link #read()} found the window's own two
         * lines in each.
         */
        public Closed holdsNoValue(Marker values) {
            // The events' texts and their throwables' messages as the proxies give them (code review of M2-U2b).
            String messages = events.stream()
                    .flatMap(event -> java.util.stream.Stream.concat(
                            java.util.stream.Stream.of(event.message()), event.throwableMessages().stream()))
                    .collect(Collectors.joining("\n"));
            MarkerAssertions.lacks(text, values);
            MarkerAssertions.lacks(messages, values);
            // A cut or split copy of a plain part (see the class comment, "Values").
            for (Marker part : values.parts()) {
                if (part.group() == Group.PLAIN || part.group() == Group.COMMAND_LINE) {
                    MarkerAssertions.lacksFragments(text, part, PLAIN_FRAGMENT);
                    MarkerAssertions.lacksFragments(messages, part, PLAIN_FRAGMENT);
                }
            }
            return this;
        }

        /** No line below INFO from a logger outside the application: among the events, and in the text. */
        public Closed holdsNoLibraryLineBelowInfo() {
            assertThat(eventsWhere(
                            event -> event.isFromLibrary() && !event.level().isGreaterOrEqual(Level.INFO)))
                    .as("window %s: library events below INFO", name)
                    .isEmpty();
            List<String> libraryLinesBelowInfo = text.lines()
                    .filter(line -> {
                        var matcher = CONSOLE_LINE.matcher(line);
                        if (!matcher.matches()) {
                            return false;
                        }
                        String level = matcher.group(1);
                        if (!level.equals("TRACE") && !level.equals("DEBUG")) {
                            return false;
                        }
                        return LIBRARY_LOGGER_FIELD
                                .matcher(loggerField(matcher.group(2)))
                                .find();
                    })
                    .collect(Collectors.toList());
            assertThat(libraryLinesBelowInfo)
                    .as("window %s: console lines below INFO from a library", name)
                    .isEmpty();
            return this;
        }

        /**
         * The reporter's own line (kind E): an event from exactly {@code logger} at {@code level} whose text holds
         * {@code fixedText}, and the fixed text in the written output.
         */
        public List<Event> hasReporterLine(String logger, Level level, String fixedText) {
            return hasReporterLine(event -> event.logger().equals(logger), logger, level, fixedText);
        }

        /** As {@link #hasReporterLine(String, Level, String)}, for a logger whose name starts with {@code prefix}. */
        public List<Event> hasReporterLineFromLoggerStartingWith(String prefix, Level level, String fixedText) {
            return hasReporterLine(event -> event.logger().startsWith(prefix), prefix + "...", level, fixedText);
        }

        private List<Event> hasReporterLine(Predicate<Event> fromLogger, String what, Level level, String fixedText) {
            List<Event> matching = events.stream()
                    .filter(fromLogger)
                    .filter(event -> event.level().equals(level))
                    .filter(event -> event.message().contains(fixedText))
                    .toList();
            if (matching.isEmpty()) {
                // Only that logger's own events, never the whole list.
                List<String> ofThatLogger = eventsWhere(fromLogger);
                assertThat(matching)
                        .as(
                                "window %s: the reporter's line (%s, %s, \"%s\"); the %d events of that logger: %s",
                                name, what, level, fixedText, ofThatLogger.size(), ofThatLogger)
                        .isNotEmpty();
            }
            hasText(fixedText);
            return matching;
        }

        /** The written output holds {@code part} (asserted without printing the output). */
        public Closed hasText(String part) {
            assertThat(text.contains(part))
                    .as("window %s: the written output holds \"%s\"", name, part)
                    .isTrue();
            return this;
        }

        /**
         * The named reporter's line is ABSENT (kind S): no event of exactly {@code logger} whose text holds
         * {@code fixedText}, and no written line with the fixed text.
         */
        public Closed hasNoLine(String logger, String fixedText) {
            assertThat(eventsWhere(event ->
                            event.logger().equals(logger) && event.message().contains(fixedText)))
                    .as("window %s: events of %s with \"%s\"", name, logger, fixedText)
                    .isEmpty();
            return hasNoText(fixedText);
        }

        /** No event at all from {@code logger} or a logger below it (its name followed by a dot). */
        public Closed hasNoLineFromAnyLoggerUnder(String logger) {
            assertThat(eventsWhere(event ->
                            event.logger().equals(logger) || event.logger().startsWith(logger + ".")))
                    .as("window %s: events of %s or below it", name, logger)
                    .isEmpty();
            return this;
        }

        /** No written line holds {@code fixedText}. */
        public Closed hasNoText(String fixedText) {
            assertThat(linesWith(fixedText))
                    .as("window %s: lines with \"%s\"", name, fixedText)
                    .isEmpty();
            return this;
        }

        /** The written lines that hold {@code part}. */
        public List<String> linesWith(String part) {
            return text.lines().filter(line -> line.contains(part)).collect(Collectors.toList());
        }

        /** The summaries of the events that match: the short list a failure prints. */
        private List<String> eventsWhere(Predicate<Event> predicate) {
            return events.stream().filter(predicate).map(Event::summary).toList();
        }
    }

    /**
     * Every logger of {@link #TRACE_LOGGERS} has the level TRACE set on it: the context started with the levels the
     * plan requires (and no later re-initialisation dropped them).
     */
    public static void assertTraceFromTheStart() {
        LoggerContext context = loggerContext();
        for (String logger : TRACE_LOGGERS) {
            assertThat(context.getLogger(logger).getLevel())
                    .as("the level set on %s at the start", logger)
                    .isEqualTo(Level.TRACE);
        }
    }

    /**
     * Puts the levels of {@link #TRACE_LOGGERS} back (the root at INFO, as {@code logback-spring.xml} has it, the others
     * unset), for the test classes that run after a reporter context in the same JVM and reuse a context without
     * initialising logging again.
     */
    public static void restoreLevels() {
        LoggerContext context = loggerContext();
        for (String logger : TRACE_LOGGERS) {
            context.getLogger(logger).setLevel(logger.equals(org.slf4j.Logger.ROOT_LOGGER_NAME) ? Level.INFO : null);
        }
    }

    private static LoggerContext loggerContext() {
        return (LoggerContext) LoggerFactory.getILoggerFactory();
    }

    private static RedactingAppender redactingAppender(LoggerContext context) {
        Appender<ILoggingEvent> appender =
                context.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME).getAppender("REDACTING");
        assertThat(appender)
                .as("the root logger's REDACTING appender (logback-spring.xml)")
                .isInstanceOf(RedactingAppender.class);
        return (RedactingAppender) appender;
    }

    /**
     * Keeps what the console was handed: names, level, safe text, and each throwable's class name and the message its
     * redacted proxy gives (the appender's fixed text, never the original). Strings only.
     */
    private static final class Recorder extends AppenderBase<ILoggingEvent> {

        private final List<Event> events = new CopyOnWriteArrayList<>();

        @Override
        protected void append(ILoggingEvent event) {
            List<String> classNames = new ArrayList<>();
            List<String> messages = new ArrayList<>();
            collect(event.getThrowableProxy(), classNames, messages, 0);
            events.add(new Event(
                    String.valueOf(event.getLoggerName()),
                    event.getLevel(),
                    String.valueOf(event.getFormattedMessage()),
                    List.copyOf(classNames),
                    List.copyOf(messages)));
        }

        private static void collect(IThrowableProxy proxy, List<String> classNames, List<String> messages, int depth) {
            if (proxy == null || depth > 64) {
                return;
            }
            classNames.add(proxy.getClassName());
            messages.add(String.valueOf(proxy.getMessage()));
            collect(proxy.getCause(), classNames, messages, depth + 1);
            IThrowableProxy[] suppressed = proxy.getSuppressed();
            if (suppressed != null) {
                for (IThrowableProxy each : suppressed) {
                    collect(each, classNames, messages, depth + 1);
                }
            }
        }
    }
}
