package gy.gov.moh.nphrl.labplatform;

import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.shared.logging.MarkerAssertions;
import gy.gov.moh.nphrl.labplatform.shared.logging.MarkerBoundary;
import gy.gov.moh.nphrl.labplatform.shared.logging.SyntheticMarkers;
import java.util.Locale;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * Uncaught exceptions (plan M2.6b): the application started through its real {@code main} (with the test database)
 * installs a default handler, so an exception that leaves a plain thread is logged through the redacting appender and
 * the scrubbing encoder, with its class name and none of its message, instead of being printed whole by the JVM. Not
 * vacuous: with the handler removed for one assertion, the JVM prints a value to standard error. And (plan M2.6c)
 * {@code main} makes a French default locale English before the start. All values are synthetic.
 */
@MarkerBoundary
@ExtendWith(OutputCaptureExtension.class)
class UncaughtExceptionsIT {

    static final String PATIENT = "P-7F3K9Q";
    static final String ACCESSION = "NPHRL-261208-0012";
    // The values with free text the scrubber does not know (only the withheld message keeps it out) are the registry's
    // SyntheticMarkers.UNCAUGHT_VALUES (Amendment 14, correction 2).

    @Test
    void anUncaughtExceptionIsLoggedWithItsClassNameAndWithoutItsMessage(CapturedOutput output) throws Exception {
        Thread.UncaughtExceptionHandler before = Thread.getDefaultUncaughtExceptionHandler();
        // Plan M2.6c (the early privacy read): main makes a non-English default locale English before anything else.
        // A French default is set before the start and the JVM's defaults are restored afterwards.
        Locale savedLocale = Locale.getDefault();
        Locale savedDisplay = Locale.getDefault(Locale.Category.DISPLAY);
        Locale savedFormat = Locale.getDefault(Locale.Category.FORMAT);
        Locale.setDefault(Locale.FRANCE);
        try {
            SpringApplication.Running running = SpringApplication.from(LabPlatformApplication::main)
                    .with(TestcontainersConfiguration.class)
                    .run("--server.port=0", "--labplatform.identity.mode=local");
            assertThat(Locale.getDefault())
                    .as("main made the French default English (useEnglishUnlessAlready)")
                    .isEqualTo(Locale.ENGLISH);
            try (ConfigurableApplicationContext context = running.getApplicationContext()) {
                Thread.UncaughtExceptionHandler installed = Thread.getDefaultUncaughtExceptionHandler();
                assertThat(installed)
                        .as("main installed a default handler of its own")
                        .isNotNull()
                        .isNotSameAs(before);
                int start = output.getAll().length();

                throwOnAPlainThread("uncaught-check");

                String written = output.getAll().substring(start);
                assertThat(written)
                        .contains("Uncaught exception in thread")
                        .contains(IllegalStateException.class.getName())
                        .contains("[message withheld");
                MarkerAssertions.lacks(written, SyntheticMarkers.UNCAUGHT_VALUES);

                // Not vacuous: without the handler (removed for this one assertion, then restored), the JVM prints the
                // throwable whole to standard error.
                Thread.setDefaultUncaughtExceptionHandler(null);
                try {
                    int errStart = output.getErr().length();
                    throwOnAPlainThread("uncaught-control");
                    String controlErr = output.getErr().substring(errStart);
                    assertThat(controlErr).contains(IllegalStateException.class.getName());
                    MarkerAssertions.holds(controlErr, SyntheticMarkers.UNCAUGHT_VALUES);
                } finally {
                    Thread.setDefaultUncaughtExceptionHandler(installed);
                }
            }
        } finally {
            // Tests share one JVM: leave the default handler and the default locale as they were found.
            Thread.setDefaultUncaughtExceptionHandler(before);
            Locale.setDefault(savedLocale);
            Locale.setDefault(Locale.Category.DISPLAY, savedDisplay);
            Locale.setDefault(Locale.Category.FORMAT, savedFormat);
        }
    }

    /** Starts a plain thread (no handler of its own, the default group) that throws, and waits for it to end. */
    private static void throwOnAPlainThread(String name) throws InterruptedException {
        Thread thread = new Thread(
                () -> {
                    throw new IllegalStateException(
                            SyntheticMarkers.compose("uncaught ", SyntheticMarkers.UNCAUGHT_VALUES)
                                    .boundaryText());
                },
                name);
        thread.start();
        thread.join();
    }
}
