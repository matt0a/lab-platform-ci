package gy.gov.moh.nphrl.labplatform.shared.logging;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.encoder.PatternLayoutEncoder;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.CoreConstants;
import ch.qos.logback.core.Layout;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.UnaryOperator;

/**
 * The encoder of every sink (plan M2.6b, Amendment 13, measure 2): the pattern layout renders the whole line, the bytes
 * are decoded with the encoder's charset, {@link IdentifierScrubber} runs over the text, and the text is encoded again.
 * A line without an identifier is written as the layout rendered it, byte for byte.
 *
 * <p><b>Why the line is masked after it is encoded</b> (Amendment 25, F7; Codex's code review of unit M2-U6, round 1).
 * What is masked is what is written. Encoding can turn a character into another: in Shift_JIS U+00A5 becomes a
 * backslash, which completes a colour sequence, so a line masked before encoding could print an identifier that the
 * mask did not see.
 *
 * <p><b>The charset is UTF-8, always</b> (plan M2.6v, Amendment 26). The encoder is created with UTF-8
 * ({@link #CONSOLE_CHARSET}) and writes nothing else, whatever the console's charset, {@code logging.charset.console},
 * {@code file.encoding} or {@code stdout.encoding} say: neither logging configuration gives it a charset. UTF-8 holds
 * every character, so decoding the encoded line gives back exactly the text the layout wrote, and the one pass of the
 * scrubber sees every look-alike character as it is: the console-charset limit of Amendment 25 is closed. One way
 * remains in which the encoding writes a character the text did not hold: an unpaired surrogate is not a character,
 * and UTF-8 writes it as {@code ?}, which can complete a colour sequence (ESC {@code [} + a lone surrogate + {@code m}
 * is written as ESC {@code [?m}). That is harmless only because the line is masked after it is encoded, on what is
 * written (see above; {@code ScrubbingEncoderTest}'s two cases of a sequence completed by the encoding). A lone
 * surrogate is no look-alike before or after, as an underscore in a hyphen's place is not. What a console that
 * is not set to UTF-8 then SHOWS is the console's matter: the bytes are right and the masking is complete, but a
 * non-ASCII character may show as two or three wrong ones there. Another charset given to the encoder is refused like a
 * pattern: given before {@link #start()}, the encoder records {@value #CHARSET_REFUSED}, which names no charset, and does
 * not start, so Spring Boot stops its start on that logback error; given after it, the encoder keeps UTF-8 and records
 * {@value #CHARSET_IGNORED}.
 *
 * <p><b>The contract (correction 3).</b> There is ONE scrubber, {@link IdentifierScrubber}, applied in two places: to the
 * thread's name and the logger's name before the layout sees them (in {@link RedactedEvent}, for the ordinary copy and
 * for the fallback event), and to every rendered line here, for ordinary events and for {@link RedactingAppender}'s
 * fallback event alike. Whatever is rendered is scrubbed; the two names are scrubbed earlier as well, because the
 * pattern cuts them to a maximum width before this encoder sees the line.
 *
 * <p><b>The pattern is fixed (correction 3).</b> It is {@link #CONSOLE_PATTERN}: Spring Boot 4.1.2's default console
 * pattern with every default written out and no {@code ${...}} at all, where {@code <pid>} is replaced in
 * {@link #start()} by the decimal digits of {@code ProcessHandle.current().pid()}, never by a property's text (digits
 * cannot be pattern syntax). A configurable pattern could cut or rewrite a field before the scrubber sees the line
 * ({@code %.15m}, {@code %replace}, a date format with quoted text), and so could a property substituted into it, so
 * nothing configures it: Spring Boot's {@code logging.pattern.console}, {@code logging.pattern.dateformat},
 * {@code logging.pattern.level}, {@code logging.pattern.correlation} and {@code logging.exception-conversion-word} have
 * no effect on a line written here. The only properties still read are the application's name and group, by Spring
 * Boot's {@code %esb} converter at render time, as values printed whole and scrubbed with the line. An encoder that is
 * GIVEN a pattern or a layout ({@code <pattern>} or {@code <layout>} in a configuration document, {@link #setPattern},
 * {@link #setLayout}) records the error
 * {@value #PATTERN_REFUSED}, which does not quote the pattern, and does not start; Spring Boot stops its start on a
 * logback configuration error. Changing the constant is a reviewed change. The conversion rules it uses ({@code clr},
 * {@code esb}, {@code wEx}) come from Spring Boot's {@code defaults.xml}, which the configuration includes.
 *
 * <p><b>Nothing leaves {@link #encode}.</b> If the scrubber throws, or the LAYOUT throws while it renders (for example a
 * marker whose {@code toString()} throws; Amendment 13, correction 2), the encoder writes a line with the level and
 * {@value #WITHHELD}, and nothing of the rendered text. The reason is outside our classes: logback's appender base
 * classes catch what an encoder throws and record it as a status WITH the exception, and Spring Boot's status listener
 * prints such a status to standard error, the exception's message included. The failure is recorded here by its class
 * name only, a few times, with no throwable attached. This closes that one route; a failure of the sink itself (the
 * stream) is recorded by logback after the encoder has returned and is not covered. An encoder that has not started
 * writes the same fixed line.
 *
 * <p><b>No header and no footer.</b> {@link #headerBytes()} and {@link #footerBytes()} return nothing, whatever is
 * configured ({@code outputPatternAsHeader} included), because they do not pass {@link #encode}.
 *
 * <p>Plain class with no Spring dependency: logback creates it from {@code logback-spring.xml} before any application
 * context exists.
 */
public final class ScrubbingEncoder extends PatternLayoutEncoder {

    /** The text of the line written when the layout or the scrubber fails. */
    public static final String WITHHELD = "[log line withheld: scrubbing failed]";

    /** Where the process id goes in {@link #CONSOLE_PATTERN}. */
    public static final String PID_PLACE = "<pid>";

    /**
     * The console pattern: Spring Boot 4.1.2's {@code CONSOLE_LOG_PATTERN} from {@code defaults.xml} with every default
     * taken ({@code LOG_DATEFORMAT_PATTERN}, {@code LOG_LEVEL_PATTERN}, {@code LOG_CORRELATION_PATTERN} empty,
     * {@code LOG_EXCEPTION_CONVERSION_WORD}) and {@code ${PID:-}} replaced by {@code <pid>}. It cuts exactly two
     * fields to a maximum width, the thread's name and the logger's name, which {@link RedactedEvent} scrubs first.
     */
    public static final String CONSOLE_PATTERN = "%clr(%d{yyyy-MM-dd'T'HH:mm:ss.SSSXXX}){faint} %clr(%5p){} %clr("
            + PID_PLACE
            + "){magenta} %clr(--- %esb(){APPLICATION_NAME}%esb{APPLICATION_GROUP}[%15.15t] ){faint}"
            + "%clr(%-40.40logger{39}){cyan} %clr(:){faint} %m%n%wEx";

    /** The error recorded when the encoder is given a pattern or a layout; it does not quote either. */
    public static final String PATTERN_REFUSED = "ScrubbingEncoder: a pattern or layout was configured; the console"
            + " pattern is fixed and the encoder does not start.";

    /** The error recorded when a pattern or a layout is given to an encoder that has started; it is ignored. */
    public static final String PATTERN_IGNORED = "ScrubbingEncoder: a pattern or layout was configured after start;"
            + " it is ignored and the encoder keeps its pattern.";

    /** The one charset the encoder writes (plan M2.6v): it holds every character. */
    public static final Charset CONSOLE_CHARSET = StandardCharsets.UTF_8;

    /** The error recorded when the encoder is given another charset than UTF-8; it does not name the charset. */
    public static final String CHARSET_REFUSED = "ScrubbingEncoder: a charset other than UTF-8 was configured; the"
            + " console writes UTF-8 and the encoder does not start.";

    /** The error recorded when another charset is given to an encoder that has started; it is ignored. */
    public static final String CHARSET_IGNORED = "ScrubbingEncoder: a charset other than UTF-8 was configured after"
            + " start; it is ignored and the encoder keeps UTF-8.";

    private static final int REPORTED_FAILURES = 4;

    private static final byte[] NOTHING = new byte[0];

    private final String testPattern;
    private final UnaryOperator<String> scrubber;
    private final AtomicInteger failures = new AtomicInteger();
    private volatile boolean patternGiven;
    private volatile boolean charsetGiven;

    /** The encoder logback creates: the fixed console pattern, scrubbing with {@link IdentifierScrubber#scrub}. */
    public ScrubbingEncoder() {
        this(null, IdentifierScrubber::scrub);
    }

    /** For the tests of this package, which need other fields printed; Joran cannot reach it. */
    ScrubbingEncoder(String testPattern) {
        this(testPattern, IdentifierScrubber::scrub);
    }

    /** For the tests of this package: another pattern (null for the fixed one) and another scrubber. */
    ScrubbingEncoder(String testPattern, UnaryOperator<String> scrubber) {
        this.testPattern = testPattern;
        this.scrubber = Objects.requireNonNull(scrubber, "scrubber");
        super.setCharset(CONSOLE_CHARSET);
    }

    /** {@link #CONSOLE_PATTERN} with the decimal digits of this process's id in place of {@code <pid>}. */
    public static String consolePattern() {
        return CONSOLE_PATTERN.replace(
                PID_PLACE, Long.toString(ProcessHandle.current().pid()));
    }

    /**
     * Refused: the pattern is fixed. The given pattern is neither kept nor quoted, and is never rendered with. Before
     * {@link #start()}: remembered, and {@code start()} then records {@value #PATTERN_REFUSED} and does not start (now or
     * on any later call). After start (privacy review N3): the encoder keeps running with its pattern and keeps
     * scrubbing, so no line is lost, and {@value #PATTERN_IGNORED} is recorded; a later stop and start is refused.
     */
    @Override
    public void setPattern(String pattern) {
        refuseConfiguration();
    }

    /**
     * Refused like a pattern (privacy review N3): a layout given in a configuration document would render with its own
     * pattern. logback's base class throws here, which Joran records with the exception; this records the fixed text
     * instead, and the encoder does not start.
     */
    @Override
    public void setLayout(Layout<ILoggingEvent> layout) {
        refuseConfiguration();
    }

    /**
     * UTF-8 is accepted; any other charset (null included) is refused like a pattern, and neither kept nor quoted. Before
     * {@link #start()}: remembered, and {@code start()} then records {@value #CHARSET_REFUSED} and does not start (now or
     * on any later call). After start: the encoder keeps UTF-8 and records {@value #CHARSET_IGNORED}; a later stop and
     * start is refused.
     */
    @Override
    public void setCharset(Charset charset) {
        if (CONSOLE_CHARSET.equals(charset)) {
            return; // the encoder writes UTF-8 already
        }
        charsetGiven = true;
        if (isStarted()) {
            addError(CHARSET_IGNORED);
        }
    }

    private void refuseConfiguration() {
        patternGiven = true;
        if (isStarted()) {
            addError(PATTERN_IGNORED);
        }
    }

    /** Sets the fixed pattern (or the test's) and starts; does not start if a pattern or another charset was given. */
    @Override
    public void start() {
        if (patternGiven) {
            addError(PATTERN_REFUSED);
            return;
        }
        if (charsetGiven) {
            addError(CHARSET_REFUSED);
            return;
        }
        super.setPattern(testPattern != null ? testPattern : consolePattern());
        super.start();
    }

    /** The rendered line with every identifier replaced; the fixed line if rendering or scrubbing fails. Never throws. */
    @Override
    public byte[] encode(ILoggingEvent event) {
        if (!isStarted()) {
            return withheldLine(event);
        }
        try {
            byte[] rendered = super.encode(event);
            Charset charset = charset();
            String text = new String(rendered, charset);
            String scrubbed = scrubber.apply(text);
            if (scrubbed == text) {
                return rendered; // nothing replaced: exactly the layout's bytes
            }
            return scrubbed.getBytes(charset);
        } catch (Throwable failure) {
            report(failure);
            return withheldLine(event);
        }
    }

    /** Nothing, whatever is configured: a header does not pass {@link #encode}. */
    @Override
    public byte[] headerBytes() {
        return NOTHING;
    }

    /** Nothing, whatever is configured: a footer does not pass {@link #encode}. */
    @Override
    public byte[] footerBytes() {
        return NOTHING;
    }

    /** The charset the layout's text is encoded with: UTF-8, always (plan M2.6v). */
    private static Charset charset() {
        return CONSOLE_CHARSET;
    }

    /** The level and {@value #WITHHELD}, and nothing else of the event. */
    private byte[] withheldLine(ILoggingEvent event) {
        String line = levelOf(event) + " " + WITHHELD + CoreConstants.LINE_SEPARATOR;
        try {
            return line.getBytes(charset());
        } catch (Throwable failure) {
            return line.getBytes(StandardCharsets.US_ASCII);
        }
    }

    private static String levelOf(ILoggingEvent event) {
        try {
            Level level = event.getLevel();
            return level == null ? Level.ERROR.toString() : level.toString();
        } catch (Throwable failure) {
            return Level.ERROR.toString();
        }
    }

    /** Reports a failure by its class name only, a few times, to logback's status list; never its message. */
    private void report(Throwable failure) {
        try {
            if (failures.incrementAndGet() <= REPORTED_FAILURES) {
                addError("A log line was withheld: rendering or scrubbing failed ("
                        + failure.getClass().getName() + ").");
            }
        } catch (Throwable ignored) {
            // Never throws.
        }
    }
}
