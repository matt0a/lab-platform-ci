package gy.gov.moh.nphrl.labplatform.shared.logging;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.CallerData;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.IThrowableProxy;
import ch.qos.logback.classic.spi.LoggerContextVO;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.slf4j.Marker;
import org.slf4j.event.KeyValuePair;
import org.slf4j.helpers.MessageFormatter;

/**
 * The copy of a log event that {@link RedactingAppender} hands on (plan M2.6a, Amendment 13, measure 1). It presents
 * itself as an event that is already formatted:
 *
 * <ul>
 *   <li>{@link #getMessage()} and {@link #getFormattedMessage()} are the safe text: the original pattern formatted by
 *       {@link MessageFormatter#arrayFormat(String, Object[])} with the {@link SafeText} strings of the arguments only,
 *       so SLF4J's formatter never sees an argument object and its error reporter cannot be reached; then the table of
 *       known lines, {@link LogTextRules}, is applied to that text, keyed on the ORIGINAL logger name (plan M2.6c). The
 *       identifier scrubber follows at the encoder. The fallback event's fixed text passes no rule;
 *   <li>{@link #getArgumentArray()} is null;
 *   <li>the throwable proxy is a {@link RedactedThrowableProxy};
 *   <li>key-value pairs carry {@link SafeText} values; the MDC map is a copy;
 *   <li>the thread's name and the logger's name are the original's passed through {@link IdentifierScrubber} (plan
 *       M2.6b, Amendment 13, correction 3): Spring Boot's console pattern cuts exactly these two fields to a maximum
 *       width ({@code %15.15t}, {@code %-40.40logger{39}}) before the encoder sees the line, and a cut identifier loses
 *       its shape. A name without an identifier is handed on unchanged.
 * </ul>
 *
 * <p>Level, time stamps, sequence number, markers, caller data and the logger context's view are the original's: an
 * identifier in one of those is the business of the encoder (plan M2.6b), which sees the whole rendered line and scrubs
 * it again. Anything that makes a decision on the copy's logger name (a filter on an attached appender) sees the
 * scrubbed name, which for a logger named after a class is the same name; the library level floor and
 * {@link RedactingAppender}'s own drop test the ORIGINAL name, before the copy is made. All of it except the caller
 * data is read when the copy is made, on the logging thread. Nothing here
 * ever calls the original's {@code getFormattedMessage()}, {@code getArgumentArray()} beyond reading the array, or
 * {@code prepareForDeferredProcessing()}.
 *
 * <p><b>Caller data: the owner-thread rule (correction 2).</b> Caller data is the one field read lazily, because working
 * it out is costly (logback's own events do the same), and only the ORIGINATING logging thread, the one that made the
 * copy, may read it from the original: there {@link #getCallerData()} and {@link #hasCallerData()} ask the original
 * while the copy is being handed on and cache the answer. On any other thread, at any time, they return the cached
 * data, or an empty array if none was cached, and never touch the original. An asynchronous appender that prepares the
 * event on the logging thread ({@code includeCallerData} on) caches the data before it queues the event; one that does
 * not gets an empty array on its worker, before the release as well as after it, as with logback's own events.
 *
 * <p><b>The release, what it promises and its limit (correction 2).</b> When the hand-on returns,
 * {@link RedactingAppender} calls {@link #release()} in a {@code finally} on the same logging thread: it caches the
 * caller data if the original had worked it out, and drops the copy's references to the original event and to the
 * thread. The original is read and released by one thread only and other threads read only the cached array (a
 * volatile field), so no lock is needed. After the release, the copy, its proxies and everything they hold through
 * fields of our own classes reach neither the original event, nor its argument array or any object in it, nor the
 * original throwable proxy or the throwable. The promise is about the references this copying mechanism owns: the copy
 * still shares, by design, the original's metadata objects, which are the markers (the same objects), the logger
 * context's view and the level. A marker of a custom class that itself holds an argument or a throwable in a field
 * keeps that object reachable through the copy; the application uses no marker.
 */
public final class RedactedEvent implements ILoggingEvent {

    /** The text of the fallback event, handed on when a copy cannot be made. */
    public static final String REDACTION_FAILED = "[log event withheld: redaction failed]";

    /** The thread's or logger's name of the fallback event when its name cannot be scrubbed. */
    static final String NAME_WITHHELD = "[name withheld]";

    private final String threadName;
    private final Level level;
    private final String message;
    private final String loggerName;
    private final LoggerContextVO loggerContextVO;
    private final IThrowableProxy throwableProxy;
    private volatile ILoggingEvent callerDataSource;
    private volatile Thread owner;
    private volatile StackTraceElement[] cachedCallerData;
    private final List<Marker> markers;
    private final Map<String, String> mdc;
    private final long timeStamp;
    private final int nanoseconds;
    private final Instant instant;
    private final long sequenceNumber;
    private final List<KeyValuePair> keyValuePairs;

    private RedactedEvent(
            String threadName,
            Level level,
            String message,
            String loggerName,
            LoggerContextVO loggerContextVO,
            IThrowableProxy throwableProxy,
            ILoggingEvent callerDataSource,
            List<Marker> markers,
            Map<String, String> mdc,
            long timeStamp,
            int nanoseconds,
            Instant instant,
            long sequenceNumber,
            List<KeyValuePair> keyValuePairs) {
        this.threadName = threadName;
        this.level = level;
        this.message = message;
        this.loggerName = loggerName;
        this.loggerContextVO = loggerContextVO;
        this.throwableProxy = throwableProxy;
        this.callerDataSource = callerDataSource;
        this.owner = callerDataSource == null ? null : Thread.currentThread();
        this.markers = markers;
        this.mdc = mdc;
        this.timeStamp = timeStamp;
        this.nanoseconds = nanoseconds;
        this.instant = instant;
        this.sequenceNumber = sequenceNumber;
        this.keyValuePairs = keyValuePairs;
    }

    /**
     * The redacted copy of {@code original}, built eagerly. May throw if the original does; the appender catches. The
     * message is the safe text with {@link LogTextRules} applied (plan M2.6c), keyed on the ORIGINAL logger name, read
     * once here before the copy's name is scrubbed.
     */
    public static RedactedEvent of(ILoggingEvent original) {
        String loggerName = original.getLoggerName();
        Safe safe = safe(original.getMessage(), original.getArgumentArray(), original.getKeyValuePairs());
        return new RedactedEvent(
                IdentifierScrubber.scrub(original.getThreadName()), // correction 3: the pattern may cut this field
                original.getLevel(),
                LogTextRules.apply(loggerName, safe.message()),
                IdentifierScrubber.scrub(loggerName), // correction 3: the pattern may cut this field
                original.getLoggerContextVO(),
                RedactedThrowableProxy.of(original.getThrowableProxy()),
                original,
                copyOf(original.getMarkerList()),
                copyOf(original.getMDCPropertyMap()),
                original.getTimeStamp(),
                original.getNanoseconds(),
                original.getInstant(),
                original.getSequenceNumber(),
                safe.pairs());
    }

    /**
     * The event handed on when a copy cannot be made: the logger's name, the level and {@value #REDACTION_FAILED},
     * nothing of the original. The thread name is the current thread's (the logging thread's), the time is now, and
     * the context view is the appender's own context's ({@code contextVO}, which may be null). Both names are scrubbed
     * as in {@link #of} (correction 3); if scrubbing fails, a fixed name stands in. Never throws for a scrubbing failure.
     */
    static RedactedEvent fallback(String loggerName, Level level, LoggerContextVO contextVO) {
        Instant now = Instant.now();
        return new RedactedEvent(
                scrubbedName(Thread.currentThread().getName()),
                level,
                REDACTION_FAILED,
                scrubbedName(loggerName),
                contextVO,
                null,
                null,
                null,
                Map.of(),
                now.toEpochMilli(),
                now.getNano(),
                now,
                0L,
                null);
    }

    /** {@code name} through {@link IdentifierScrubber}; {@value #NAME_WITHHELD} if that fails (fallback event only). */
    private static String scrubbedName(String name) {
        try {
            return IdentifierScrubber.scrub(name);
        } catch (Throwable failure) {
            return NAME_WITHHELD;
        }
    }

    /** The safe message and key-value pairs of one event. */
    record Safe(String message, List<KeyValuePair> pairs) {}

    /** Two noncharacters that no message pattern holds, around each argument's number (see {@link #joined}). */
    private static final char OPEN = '\uFDD0';

    private static final char CLOSE = '\uFDD1';

    /** The pattern formatted with the safe texts of the arguments; the pattern itself when there are none. */
    static String safeMessage(String pattern, Object[] arguments) {
        return safe(pattern, arguments, null).message();
    }

    /**
     * The safe message and key-value pairs of an event, by the group rule (code review of M2-U2a, round 2, finding 1):
     * what is printed of an event's arguments and key-value values is either all of them, each whole, or none of them.
     *
     * <p>Each argument and each pair's value is rendered by {@link SafeText}. ALL of them are replaced, and the
     * message pattern's own text is kept, when
     *
     * <ul>
     *   <li>any one of them is withheld whole ({@value SafeText#TOO_LONG}, {@value SafeText#RENDERING_FAILED}, or
     *       {@value SafeText#TO_STRING_FAILED} for the argument itself): its data is not printed, and a neighbour printed
     *       beside the token could be the rest of a value that the withheld one began or ended (pattern {@code "{}{}"},
     *       an over-long argument ending in {@code NPHRL-}, then {@code 261208-0012}). That argument keeps its own
     *       token; every other one becomes {@value SafeText#WITH_A_WITHHELD_ONE};
     *   <li>an argument printed by its type only (its identity, a throwable's class name, a {@code char[]}'s length)
     *       is JOINED to another argument in the message: nothing but letters, digits, hyphens or percent signs between
     *       them in the pattern, or a terminal escape (see {@link #joined}). The type rule hides that argument's data,
     *       so its neighbour could likewise be the rest of a value. Every argument becomes
     *       {@value SafeText#WITH_A_WITHHELD_ONE}. An argument printed by its type with fixed text of the pattern
     *       around it (a space, a colon, a bracket) is printed as it is, as are arguments and pairs beside it.
     * </ul>
     *
     * The pattern is the caller's constant text, not data, and is kept; a caller that writes data into the pattern
     * itself is outside this rule (Amendment 13, "Messages our own code writes"). A message without arguments has no
     * budget and is printed whole, so the encoder sees it whole.
     */
    static Safe safe(String pattern, Object[] arguments, List<KeyValuePair> pairs) {
        int count = arguments == null ? 0 : arguments.length;
        SafeText.Rendered[] rendered = new SafeText.Rendered[count];
        for (int i = 0; i < count; i++) {
            rendered[i] = SafeText.render(arguments[i]);
        }
        List<KeyValuePair> present = null;
        List<SafeText.Rendered> values = null;
        if (pairs != null) {
            present = new ArrayList<>();
            values = new ArrayList<>();
            for (KeyValuePair pair : pairs) {
                if (pair != null) {
                    present.add(pair);
                    values.add(SafeText.render(pair.value));
                }
            }
        }
        return grouped(pattern, rendered, present, values);
    }

    /**
     * The group rule of {@link #safe} over texts already rendered: {@code pairs} and {@code values} side by side (both
     * null for an event without key-value pairs). Package-private for the tests, which give it every kind of token.
     */
    static Safe grouped(
            String pattern, SafeText.Rendered[] arguments, List<KeyValuePair> pairs, List<SafeText.Rendered> values) {
        boolean withheld = false;
        boolean hidden = false;
        for (SafeText.Rendered argument : arguments) {
            withheld |= argument.withheld();
            hidden |= argument.hidden();
        }
        if (values != null) {
            for (SafeText.Rendered value : values) {
                withheld |= value.withheld();
            }
        }
        boolean group = withheld || (hidden && joined(pattern, arguments));
        Object[] texts = new Object[arguments.length];
        for (int i = 0; i < arguments.length; i++) {
            texts[i] = shown(arguments[i], group);
        }
        List<KeyValuePair> safePairs = null;
        if (pairs != null) {
            List<KeyValuePair> safe = new ArrayList<>(pairs.size());
            for (int i = 0; i < pairs.size(); i++) {
                safe.add(new KeyValuePair(pairs.get(i).key, shown(values.get(i), group)));
            }
            safePairs = Collections.unmodifiableList(safe);
        }
        String message = arguments.length == 0
                ? pattern
                : MessageFormatter.arrayFormat(pattern, texts).getMessage();
        return new Safe(message, safePairs);
    }

    /** The text printed for one rendered argument or value: its own, or, in a withheld group, a token. */
    private static String shown(SafeText.Rendered rendered, boolean group) {
        return group && !rendered.withheld() ? SafeText.WITH_A_WITHHELD_ONE : rendered.text();
    }

    /**
     * Whether an argument printed by its type only stands JOINED to another argument in the formatted message: with
     * nothing between them in the pattern but characters a value's shape can hold (letters, digits, {@code -},
     * {@code %}), or with a terminal escape between them (a colour sequence is transparent to the scrubber). Found
     * with SLF4J's own formatter, so its escapes ({@code \\{}}) count as it counts them: each argument is formatted
     * as its number between two noncharacters, and the text between consecutive ones is read. If that text cannot be
     * read (the pattern itself holds one of the two characters), the answer is yes.
     */
    static boolean joined(String pattern, SafeText.Rendered[] rendered) {
        if (pattern == null) {
            return false;
        }
        if (pattern.indexOf(OPEN) >= 0 || pattern.indexOf(CLOSE) >= 0) {
            return true;
        }
        Object[] places = new Object[rendered.length];
        for (int i = 0; i < rendered.length; i++) {
            places[i] = OPEN + Integer.toString(i) + CLOSE;
        }
        String formatted = MessageFormatter.arrayFormat(pattern, places).getMessage();
        int previous = -1;
        int previousEnd = -1;
        int at = formatted.indexOf(OPEN);
        while (at >= 0) {
            int end = formatted.indexOf(CLOSE, at);
            if (end < 0) {
                return true;
            }
            int index = Integer.parseInt(formatted.substring(at + 1, end));
            if (previous >= 0
                    && (rendered[previous].hidden() || rendered[index].hidden())
                    && joinable(formatted.substring(previousEnd + 1, at))) {
                return true;
            }
            previous = index;
            previousEnd = end;
            at = formatted.indexOf(OPEN, end);
        }
        return false;
    }

    /**
     * The pattern text between two arguments through which a value's shape could run (see {@link IdentifierScrubber}):
     * shape characters (letters, digits, {@code -}, {@code %}), every dash punctuation (Pd) and the minus sign U+2212
     * (which the scrubber takes in a hyphen's place), every format character (Cf, which it takes between any two
     * characters of a value), and whole terminal colour sequences, which it sees through (plan M2.6s, Amendment 25);
     * at its start, the END of a colour sequence whose ESC is in the left argument's hidden data; at its end, the START
     * of one that the right argument's hidden data would complete.
     *
     * <p><b>A lone surrogate is joinable too</b> (F5). A supplementary character is two {@code char}s, and its halves
     * can stand in two strings: the end of a hidden argument, the pattern text, the start of a visible one. Assembled,
     * they can form a format character or a dash inside a value ({@code P-}, U+E0001, {@code 7F3K9Q}). So a lone half
     * in the pattern text counts as a character that can stand inside a shape, whatever the other half turns out to be.
     * Format characters need no withholding of their own in {@link SafeText}: whole, one cannot span two arguments,
     * and its halves are this case.
     */
    static final Pattern JOINABLE = Pattern.compile("(?:\\[?[\\x30-\\x3F]*[\\x20-\\x2F]*[\\x40-\\x7E])?"
            + "(?:[A-Za-z0-9%\\-\\p{Pd}\\x{2212}\\p{Cf}\\p{Cs}]|" + IdentifierScrubber.COLOUR_SEQUENCE + ")*"
            + "(?:\\x1B(?:\\[[\\x30-\\x3F]*[\\x20-\\x2F]*)?)?");

    /** Whether a value's shape could run through {@code between}, the pattern's text between two arguments. */
    private static boolean joinable(String between) {
        return JOINABLE.matcher(between).matches();
    }

    private static List<Marker> copyOf(List<Marker> markers) {
        return markers == null ? null : Collections.unmodifiableList(new ArrayList<>(markers));
    }

    private static Map<String, String> copyOf(Map<String, String> mdc) {
        return mdc == null ? Map.of() : Collections.unmodifiableMap(new HashMap<>(mdc));
    }

    @Override
    public String getThreadName() {
        return threadName;
    }

    @Override
    public Level getLevel() {
        return level;
    }

    /** The safe text, already formatted. */
    @Override
    public String getMessage() {
        return message;
    }

    /** Always null: the arguments were turned into text when the copy was made. */
    @Override
    public Object[] getArgumentArray() {
        return null;
    }

    /** The safe text, the same as {@link #getMessage()}. */
    @Override
    public String getFormattedMessage() {
        return message;
    }

    @Override
    public String getLoggerName() {
        return loggerName;
    }

    @Override
    public LoggerContextVO getLoggerContextVO() {
        return loggerContextVO;
    }

    @Override
    public IThrowableProxy getThrowableProxy() {
        return throwableProxy;
    }

    /**
     * Caches the caller data if the original had worked it out, and drops the references to the original event and to
     * the owner thread (correction 2). Called by {@link RedactingAppender} in a {@code finally} when the hand-on has
     * returned, on the logging thread that made the copy; never throws.
     */
    void release() {
        ILoggingEvent source = callerDataSource;
        try {
            if (source != null
                    && cachedCallerData == null
                    && owner == Thread.currentThread()
                    && source.hasCallerData()) {
                cachedCallerData = source.getCallerData();
            }
        } catch (RuntimeException failure) {
            // Nothing cached: the caller data is empty from now on.
        } finally {
            callerDataSource = null;
            owner = null;
        }
    }

    /** The original, if this thread is the owner and the copy is not yet released; otherwise null. */
    private ILoggingEvent sourceForThisThread() {
        ILoggingEvent source = callerDataSource;
        return source != null && owner == Thread.currentThread() ? source : null;
    }

    /**
     * The original's caller data. On the owner thread before the release: asked of the original and cached. On any
     * other thread, and after the release: the cached data, or an empty array; the original is never touched.
     */
    @Override
    public StackTraceElement[] getCallerData() {
        StackTraceElement[] cached = cachedCallerData;
        if (cached != null) {
            return cached;
        }
        ILoggingEvent source = sourceForThisThread();
        if (source == null) {
            return CallerData.EMPTY_CALLER_DATA_ARRAY;
        }
        try {
            StackTraceElement[] callerData = source.getCallerData();
            if (callerData == null) {
                return CallerData.EMPTY_CALLER_DATA_ARRAY;
            }
            cachedCallerData = callerData;
            return callerData;
        } catch (RuntimeException failure) {
            return CallerData.EMPTY_CALLER_DATA_ARRAY;
        }
    }

    /** True if caller data is cached, or, on the owner thread before the release, if the original has worked it out. */
    @Override
    public boolean hasCallerData() {
        if (cachedCallerData != null) {
            return true;
        }
        ILoggingEvent source = sourceForThisThread();
        if (source == null) {
            return false;
        }
        try {
            return source.hasCallerData();
        } catch (RuntimeException failure) {
            return false;
        }
    }

    @Override
    public List<Marker> getMarkerList() {
        return markers;
    }

    @Override
    public Map<String, String> getMDCPropertyMap() {
        return mdc;
    }

    /** The same copy as {@link #getMDCPropertyMap()}. */
    @Override
    @Deprecated
    public Map<String, String> getMdc() {
        return mdc;
    }

    @Override
    public long getTimeStamp() {
        return timeStamp;
    }

    @Override
    public int getNanoseconds() {
        return nanoseconds;
    }

    @Override
    public Instant getInstant() {
        return instant;
    }

    @Override
    public long getSequenceNumber() {
        return sequenceNumber;
    }

    @Override
    public List<KeyValuePair> getKeyValuePairs() {
        return keyValuePairs;
    }

    /** Does nothing: the copy is complete when made, and the original is never asked to prepare itself. */
    @Override
    public void prepareForDeferredProcessing() {
        // Deliberately empty and not delegated: the original's would format its message with SLF4J.
    }

    @Override
    public String toString() {
        return "[" + level + "] " + message;
    }
}
