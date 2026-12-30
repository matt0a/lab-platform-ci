package gy.gov.moh.nphrl.labplatform.shared.logging;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.joran.JoranConfigurator;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.LoggingEvent;
import ch.qos.logback.core.ConsoleAppender;
import ch.qos.logback.core.CoreConstants;
import ch.qos.logback.core.joran.spi.JoranException;
import ch.qos.logback.core.status.Status;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URISyntaxException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

/**
 * The console writes UTF-8, always (main-application plan, Amendment 26, step M2.6v). {@link ScrubbingEncoder} is created
 * with UTF-8, refuses any other charset like a pattern, and no logging configuration gives it one. Cases V1 to V4 are the
 * plan's; the Joran cases and the configuration-file scan are this step's guards against a charset coming back by
 * either logging configuration. The first configuration's own encoder is checked in
 * {@code FirstLoggingConfiguratorTest.theCharsetIsUtf8AndTheThresholdIsSpringBootsDefault}, and both configurations in a
 * child JVM, under {@code logging.charset.console} and another default charset, in {@code LoggingWiringIT}.
 *
 * <p>The cases use a test pattern ({@code %m%n}) through the package's own constructor, so no conversion rule is needed;
 * the charset does not depend on the pattern. No status, assertion or failure message names a refused charset.
 */
class ScrubbingEncoderCharsetTest {

    /** A small e with an acute accent: one character, two bytes in UTF-8 (C3 A9), one in windows-1252 (E9). */
    private static final String E_ACUTE = "\u00E9";

    // ---- V1 to V4 (the plan's) ----

    /** V1: UTF-8 before and after start, and a line with an accented letter is its UTF-8 bytes. */
    @Test
    void v1ANewEncoderWritesUtf8() {
        assertThat(new ScrubbingEncoder().getCharset())
                .as("the encoder logback creates, before anything is given")
                .isEqualTo(Charset.forName("UTF-8"));
        LoggerContext context = new LoggerContext();
        try {
            ScrubbingEncoder encoder = started(context);
            assertThat(encoder.getCharset()).isEqualTo(Charset.forName("UTF-8"));
            assertThat(Arrays.copyOf(encoder.encode(event(context, E_ACUTE)), 2))
                    .as("the accented letter's bytes")
                    .containsExactly((byte) 0xC3, (byte) 0xA9);
        } finally {
            context.stop();
        }
    }

    /** V2: another charset given before start: the encoder does not start and records the fixed text. */
    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"windows-1252", "US-ASCII", "ISO-8859-1", "UTF-16", "Shift_JIS"})
    void v2AnotherCharsetBeforeStartIsRefused(String charsetName) {
        LoggerContext context = new LoggerContext();
        try {
            ScrubbingEncoder encoder = new ScrubbingEncoder("%m%n");
            encoder.setContext(context);
            encoder.setCharset(Charset.forName(charsetName));
            encoder.start();

            assertThat(encoder.isStarted()).as("started").isFalse();
            assertThat(errorsOf(context, encoder)).containsExactly(ScrubbingEncoder.CHARSET_REFUSED);
            assertThat(context.getStatusManager().getCopyOfStatusList())
                    .as("no status names the charset")
                    .noneSatisfy(status -> assertThat(status.getMessage()).containsIgnoringCase(charsetName));
            assertThat(encoder.getCharset()).as("the charset it keeps").isEqualTo(Charset.forName("UTF-8"));
            encoder.setCharset(StandardCharsets.UTF_8);
            encoder.start();
            assertThat(encoder.isStarted())
                    .as("a later start, UTF-8 given since")
                    .isFalse();
        } finally {
            context.stop();
        }
    }

    /** V3: another charset given after start: the encoder keeps UTF-8, records the fixed text, and refuses a restart. */
    @Test
    void v3AnotherCharsetAfterStartIsIgnored() {
        LoggerContext context = new LoggerContext();
        try {
            ScrubbingEncoder encoder = started(context);
            encoder.setCharset(StandardCharsets.UTF_16);

            assertThat(encoder.isStarted()).isTrue();
            assertThat(encoder.getCharset()).isEqualTo(Charset.forName("UTF-8"));
            assertThat(Arrays.copyOf(encoder.encode(event(context, E_ACUTE)), 2))
                    .as("still UTF-8 bytes")
                    .containsExactly((byte) 0xC3, (byte) 0xA9);
            assertThat(errorsOf(context, encoder)).containsExactly(ScrubbingEncoder.CHARSET_IGNORED);

            encoder.stop();
            encoder.start();
            assertThat(encoder.isStarted())
                    .as("a restart after another charset was given")
                    .isFalse();
        } finally {
            context.stop();
        }
    }

    /** V4: UTF-8 given before start is accepted; nothing is recorded. */
    @Test
    void v4Utf8IsAccepted() {
        LoggerContext context = new LoggerContext();
        try {
            ScrubbingEncoder encoder = new ScrubbingEncoder("%m%n");
            encoder.setContext(context);
            encoder.setCharset(StandardCharsets.UTF_8);
            encoder.start();

            assertThat(encoder.isStarted()).isTrue();
            assertThat(errorsOf(context, encoder)).isEmpty();
            String line = new String(encoder.encode(event(context, E_ACUTE)), StandardCharsets.UTF_8);
            assertThat(line).isEqualTo(E_ACUTE + CoreConstants.LINE_SEPARATOR);
        } finally {
            context.stop();
        }
    }

    // ---- Through a configuration document, as logback-spring.xml would give it ----

    /** A {@code <charset>} element of another charset stops the encoder, as a {@code <pattern>} element does. */
    @Test
    void aCharsetElementOfAnotherCharsetIsRefused() throws JoranException {
        LoggerContext context = new LoggerContext();
        try {
            ConsoleAppender<ILoggingEvent> console = configured(context, "<charset>windows-1252</charset>");
            assertThat(console.getEncoder()).isInstanceOf(ScrubbingEncoder.class);
            assertThat(console.getEncoder().isStarted()).isFalse();
            assertThat(errorsOf(context, console.getEncoder())).containsExactly(ScrubbingEncoder.CHARSET_REFUSED);
        } finally {
            context.stop();
        }
    }

    /** A {@code <charset>UTF-8</charset>} element is accepted; no element at all gives UTF-8 too. */
    @ParameterizedTest(name = "[{0}]")
    @ValueSource(strings = {"<charset>UTF-8</charset>", ""})
    void utf8OrNoCharsetElementStartsTheEncoderInUtf8(String element) throws JoranException {
        LoggerContext context = new LoggerContext();
        try {
            ConsoleAppender<ILoggingEvent> console = configured(context, element);
            assertThat(console.getEncoder().isStarted()).isTrue();
            assertThat(((ScrubbingEncoder) console.getEncoder()).getCharset()).isEqualTo(Charset.forName("UTF-8"));
            assertThat(errorsOf(context, console.getEncoder())).isEmpty();
        } finally {
            context.stop();
        }
    }

    // ---- No logging configuration gives the encoder a charset ----

    /**
     * Every XML file of the main output and of the test output that declares a {@link ScrubbingEncoder}
     * ({@code logback-spring.xml}, the developer's {@code logback-dev-debug.xml}, and any later one) gives it no
     * {@code <charset>} element and no {@code charset} attribute. A file that did would make the encoder refuse to
     * start for any charset but UTF-8; this finds it before any start, by name. The scan must find both of today's files.
     */
    @Test
    void noLoggingConfigurationGivesTheEncoderACharset() throws Exception {
        List<String> declaring = new ArrayList<>();
        List<String> giving = new ArrayList<>();
        for (Path root : List.of(outputOf(ScrubbingEncoder.class), outputOf(ScrubbingEncoderCharsetTest.class))) {
            for (Path file : xmlFiles(root)) {
                if (!Files.readString(file, StandardCharsets.ISO_8859_1)
                        .contains(ScrubbingEncoder.class.getSimpleName())) {
                    continue; // only the files that name the encoder are parsed (another may hold a doctype)
                }
                Document document = parse(file);
                NodeList encoders = document.getElementsByTagName("encoder");
                for (int i = 0; i < encoders.getLength(); i++) {
                    Element encoder = (Element) encoders.item(i);
                    if (!encoder.getAttribute("class").equals(ScrubbingEncoder.class.getName())) {
                        continue;
                    }
                    declaring.add(file.getFileName().toString());
                    if (encoder.getElementsByTagName("charset").getLength() > 0 || encoder.hasAttribute("charset")) {
                        giving.add(file.getFileName().toString());
                    }
                }
            }
        }
        assertThat(declaring)
                .as("the files that declare the encoder")
                .contains("logback-spring.xml", "logback-dev-debug.xml");
        assertThat(giving).as("files that give the encoder a charset").isEmpty();
    }

    // ---- Helpers ----

    private static ScrubbingEncoder started(LoggerContext context) {
        ScrubbingEncoder encoder = new ScrubbingEncoder("%m%n");
        encoder.setContext(context);
        encoder.start();
        assertThat(encoder.isStarted()).isTrue();
        return encoder;
    }

    private static LoggingEvent event(LoggerContext context, String message) {
        LoggingEvent event =
                new LoggingEvent("fqcn", context.getLogger("gy.test.Charset"), Level.INFO, message, null, null);
        event.setThreadName("main");
        return event;
    }

    /** The messages of the errors {@code origin} recorded. */
    private static List<String> errorsOf(LoggerContext context, Object origin) {
        return context.getStatusManager().getCopyOfStatusList().stream()
                .filter(status -> status.getOrigin() == origin && status.getLevel() == Status.ERROR)
                .map(Status::getMessage)
                .toList();
    }

    /** A console appender with a {@link ScrubbingEncoder} given {@code element}, configured by Joran. */
    @SuppressWarnings("unchecked")
    private static ConsoleAppender<ILoggingEvent> configured(LoggerContext context, String element)
            throws JoranException {
        JoranConfigurator configurator = new JoranConfigurator();
        configurator.setContext(context);
        String document = """
                <configuration>
                  <include resource="org/springframework/boot/logging/logback/defaults.xml"/>
                  <appender name="CONSOLE" class="ch.qos.logback.core.ConsoleAppender">
                    <encoder class="gy.gov.moh.nphrl.labplatform.shared.logging.ScrubbingEncoder">ELEMENT</encoder>
                  </appender>
                  <root level="INFO"><appender-ref ref="CONSOLE"/></root>
                </configuration>
                """.replace("ELEMENT", element);
        configurator.doConfigure(new ByteArrayInputStream(document.getBytes(StandardCharsets.UTF_8)));
        ConsoleAppender<ILoggingEvent> console = (ConsoleAppender<ILoggingEvent>)
                context.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME).getAppender("CONSOLE");
        assertThat(console).isNotNull();
        return console;
    }

    private static Path outputOf(Class<?> type) throws URISyntaxException {
        return Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI());
    }

    private static List<Path> xmlFiles(Path root) {
        try (Stream<Path> files = Files.walk(root)) {
            return files.filter(path -> path.toString().endsWith(".xml")).toList();
        } catch (IOException unreadable) {
            throw new UncheckedIOException(unreadable);
        }
    }

    private static Document parse(Path file) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
        try (InputStream in = Files.newInputStream(file)) {
            return factory.newDocumentBuilder().parse(in);
        }
    }
}
