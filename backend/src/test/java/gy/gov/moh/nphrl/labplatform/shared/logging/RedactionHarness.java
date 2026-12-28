package gy.gov.moh.nphrl.labplatform.shared.logging;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.util.LogbackMDCAdapter;
import ch.qos.logback.core.Appender;
import ch.qos.logback.core.read.ListAppender;
import java.sql.SQLException;
import java.util.function.Function;

/**
 * A logback context of its own for the redaction tests: one logger whose events go to a {@link RedactingAppender}
 * (with the given appender behind it) and, side by side, to a list of the ORIGINAL events, so a test can compare.
 * Nothing global is touched. All values are synthetic.
 */
@MarkerBoundary
final class RedactionHarness implements AutoCloseable {

    static final String PATIENT_CODE = "P-7F3K9Q";
    static final String ACCESSION = "NPHRL-260101-0042";
    // The free text and the values with it (patient code, accession number, free text) are the registry's
    // SyntheticMarkers.LEAK_NOTE and SyntheticMarkers.LEAK_VALUES (Amendment 14, correction 2).

    /** The patient code, the accession number and the free text, as the tests' messages quote them. */
    static String leakValues() {
        return SyntheticMarkers.LEAK_VALUES.boundaryText();
    }

    final LoggerContext context = new LoggerContext();
    final Logger logger;
    final RedactingAppender redacting = new RedactingAppender();
    final ListAppender<ILoggingEvent> originals = new ListAppender<>();

    RedactionHarness(Appender<ILoggingEvent> behind) {
        this(context -> {
            behind.setContext(context);
            behind.start();
            return behind;
        });
    }

    /** {@code behind} builds and starts the appender behind the redacting one, in this harness's context. */
    RedactionHarness(Function<LoggerContext, Appender<ILoggingEvent>> behindFactory) {
        context.setName("redaction-test");
        context.setMDCAdapter(new LogbackMDCAdapter());
        Appender<ILoggingEvent> behind = behindFactory.apply(context);
        redacting.setContext(context);
        redacting.setName("REDACTING");
        redacting.addAppender(behind);
        redacting.start();
        originals.setContext(context);
        originals.setName("ORIGINALS");
        originals.start();
        logger = context.getLogger("gy.test.redaction");
        logger.setLevel(Level.TRACE);
        logger.setAdditive(false);
        logger.addAppender(redacting);
        logger.addAppender(originals);
    }

    ILoggingEvent lastOriginal() {
        return originals.list.getLast();
    }

    @Override
    public void close() {
        context.getMDCAdapter().clear();
        context.stop();
    }

    /** An exception whose message holds the values. */
    static IllegalStateException leaky(String what) {
        return new IllegalStateException(what + " " + leakValues());
    }

    /** An exception whose toString() holds the values (logback's overriding message). */
    static final class Talkative extends RuntimeException {
        private static final long serialVersionUID = 1L;

        Talkative() {
            super("plain");
        }

        @Override
        public String toString() {
            return "talkative " + leakValues();
        }
    }

    static SQLException sql(String state) {
        return new SQLException("duplicate key " + leakValues(), state);
    }
}
