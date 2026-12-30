package gy.gov.moh.nphrl.labplatform.email.internal;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import gy.gov.moh.nphrl.labplatform.email.EmailMessage;
import gy.gov.moh.nphrl.labplatform.email.EmailSender;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

/**
 * The default email adapter (plan M2.3): one INFO line per email, in today's form {@code Alert email to <role>:
 * <subject> | <body>} (the prefix {@code AlertLogsIT} parses) followed by {@code  | key <idempotency key>}, and
 * nothing else: no second line, no exception, no marker, no key-value pair and no MDC entry. Synthetic texts only.
 */
class LoggingEmailSenderTest {

    private static final String KEY = "alert-email/01900000-0000-7000-8000-00000000a001";

    private final Logger logger = (Logger) LoggerFactory.getLogger(LoggingEmailSender.class);
    private final ListAppender<ILoggingEvent> appender = new ListAppender<>();
    private Level previousLevel;

    @BeforeEach
    void capture() {
        previousLevel = logger.getLevel();
        logger.setLevel(Level.INFO);
        appender.start();
        logger.addAppender(appender);
    }

    @AfterEach
    void release() {
        logger.detachAppender(appender);
        appender.stop();
        logger.setLevel(previousLevel);
    }

    @Test
    void theAdapterIsThePortsImplementationUnderItsOwnLoggerName() {
        assertThat(new LoggingEmailSender()).isInstanceOf(EmailSender.class);
        assertThat(logger.getName()).isEqualTo("gy.gov.moh.nphrl.labplatform.email.internal.LoggingEmailSender");
    }

    @Test
    void oneEmailIsOneInfoLineWithTheKeyAndNoOtherField() {
        new LoggingEmailSender()
                .send(new EmailMessage(
                        KEY,
                        "QC run rejected: Glucose (1-3s)",
                        "Haematology/Chemistry: the Glucose run (test only) broke the reject rule 1-3s.",
                        "Lab head"));

        List<ILoggingEvent> events = appender.list;
        assertThat(events).singleElement().satisfies(event -> {
            assertThat(event.getLevel()).isEqualTo(Level.INFO);
            assertThat(event.getFormattedMessage())
                    .isEqualTo("Alert email to Lab head: QC run rejected: Glucose (1-3s)"
                            + " | Haematology/Chemistry: the Glucose run (test only) broke the reject rule 1-3s."
                            + " | key " + KEY);
            assertThat(event.getThrowableProxy()).isNull();
            assertThat(event.getMarkerList()).isNullOrEmpty();
            assertThat(event.getKeyValuePairs()).isNullOrEmpty();
            assertThat(event.getMDCPropertyMap()).isEmpty();
        });
    }

    @Test
    void theKeyEndsTheLineSoTheParsedPrefixIsUnchanged() {
        new LoggingEmailSender()
                .send(new EmailMessage(KEY, "CRE detected in a culture: Microbiology", "b", "Director"));

        String line = appender.list.getFirst().getFormattedMessage();
        assertThat(line).startsWith("Alert email to Director: CRE detected in a culture: Microbiology | b");
        assertThat(line).endsWith(" | key " + KEY);
        assertThat(line.split(" \\| key ", -1)).as("the key is written once").hasSize(2);
    }

    @Test
    void eachEmailIsItsOwnLine() {
        LoggingEmailSender sender = new LoggingEmailSender();
        sender.send(new EmailMessage("alert-email/one", "subject", "body", "Lab head"));
        sender.send(new EmailMessage("alert-email/two", "subject", "body", "Director"));

        assertThat(appender.list)
                .extracting(ILoggingEvent::getFormattedMessage)
                .containsExactly(
                        "Alert email to Lab head: subject | body | key alert-email/one",
                        "Alert email to Director: subject | body | key alert-email/two");
    }
}
