package gy.gov.moh.nphrl.labplatform.alerts.internal;

import gy.gov.moh.nphrl.labplatform.email.EmailMessage;
import gy.gov.moh.nphrl.labplatform.email.EmailSender;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

/**
 * Test-only {@link EmailSender} for the shared isolation context (plan S3.3): it records every email the alerts
 * listener hands over and passes it on to the real logging sender, unless a test arms a failure for some emails, which
 * are then refused with an exception instead (the sender failure case). Does nothing different unless armed.
 *
 * <p>From plan M2.3 the port and the logging adapter live in the {@code email} module; the adapter is internal there,
 * so it is injected through the port by its bean name ({@code loggingEmailSender}), never by its type.
 */
@TestConfiguration(proxyBeanMethods = false)
public class AlertEmailProbe {

    /** The bean name of {@code email.internal.LoggingEmailSender}. */
    static final String LOGGING_SENDER = "loggingEmailSender";

    @Bean
    @Primary
    RecordingEmailSender recordingEmailSender(@Qualifier(LOGGING_SENDER) EmailSender real) {
        return new RecordingEmailSender(real);
    }

    /** Records every attempt; fails the ones matching the armed predicate. */
    public static class RecordingEmailSender implements EmailSender {

        private static final Predicate<EmailMessage> NEVER = email -> false;

        private final EmailSender real;
        private final List<EmailMessage> attempted = new CopyOnWriteArrayList<>();
        private final List<EmailMessage> sent = new CopyOnWriteArrayList<>();
        private final AtomicReference<Predicate<EmailMessage>> failWhen = new AtomicReference<>(NEVER);

        RecordingEmailSender(EmailSender real) {
            this.real = real;
        }

        @Override
        public void send(EmailMessage email) {
            attempted.add(email);
            if (failWhen.get().test(email)) {
                throw new IllegalStateException("injected email failure (test only)");
            }
            real.send(email);
            sent.add(email);
        }

        /** Emails matching {@code predicate} fail from now on. */
        public void failWhen(Predicate<EmailMessage> predicate) {
            failWhen.set(predicate);
        }

        /** No email fails any more. */
        public void reset() {
            failWhen.set(NEVER);
        }

        /** Every email handed over, sent or failed. */
        public List<EmailMessage> attempted() {
            return List.copyOf(attempted);
        }

        /** Every email the real sender logged. */
        public List<EmailMessage> sent() {
            return List.copyOf(sent);
        }
    }
}
