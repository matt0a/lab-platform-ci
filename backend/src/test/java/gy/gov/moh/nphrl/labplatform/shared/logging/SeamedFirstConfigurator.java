package gy.gov.moh.nphrl.labplatform.shared.logging;

import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.Configurator;
import ch.qos.logback.classic.spi.ConfiguratorRank;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.ConsoleAppender;
import ch.qos.logback.core.spi.ContextAwareBase;
import gy.gov.moh.nphrl.labplatform.shared.logging.FirstLoggingConfigurator.Components;
import gy.gov.moh.nphrl.labplatform.shared.logging.FirstLoggingConfigurator.Seam;
import java.util.concurrent.atomic.AtomicLong;

/**
 * A test configurator for the child JVMs of {@code FirstConfigurationLifecycleIT} (main-application plan, Amendment
 * 22, step M2.6n): it builds the process's first configuration with the product's own construction
 * ({@link FirstLoggingConfigurator}) and a seam of the test's. It is named ONLY in a service file that
 * {@code FirstConfigurationLifecycleIT} writes into a temporary folder and adds to one child's class path, never on the
 * test class path or in the jar ({@code ConfiguratorProvidersTest} and {@code FirstConfigurationPackagedIT} stay as
 * they are). At rank 60 logback runs it before the product's provider (rank 50), and it stops the chain as the product's
 * does, so the first configuration is still built at the process's first SLF4J use, by logback's own
 * auto-configuration.
 *
 * <p>What this route does not show: that the product's own provider is picked up from its service file; steps M2.6l
 * and M2.6m show that.
 *
 * <p>The mode is the system property {@value #MODE} (a plain setting on the child's command line):
 *
 * <ul>
 *   <li>{@value #COUNTING}: REDACTING and CONSOLE are {@link CountingRedactingAppender} and
 *       {@link CountingConsoleAppender}, which count every call of {@code doAppend}, whatever their started state, and
 *       hand it on; the components are kept in {@link #last()} for the probe;
 *   <li>{@value #FAILING}: the construction fails as {@code FirstLoggingConfiguratorTest}'s failure form (i) does
 *       ({@link FirstLoggingConfiguratorTest.FailingSeam}): a status holding a registry marker recorded first, a
 *       component started, then an exception.
 * </ul>
 */
@ConfiguratorRank(60)
public final class SeamedFirstConfigurator extends ContextAwareBase implements Configurator {

    static final String MODE = "labplatform.test.first.mode";

    static final String COUNTING = "counting";

    static final String FAILING = "failing";

    private static volatile Components last;

    /** For logback's {@code ServiceLoader}. */
    public SeamedFirstConfigurator() {}

    /** The components of the construction this configurator ran, or null. */
    static Components last() {
        return last;
    }

    @Override
    public ExecutionStatus configure(LoggerContext context) {
        String mode = System.getProperty(MODE, "");
        Seam seam = switch (mode) {
            case COUNTING -> new CountingSeam();
            case FAILING -> new FirstLoggingConfiguratorTest.FailingSeam(FirstLoggingConfiguratorTest.Failure.THROWS);
            default -> throw new IllegalStateException("the system property " + MODE + " is not a known mode");
        };
        FirstLoggingConfigurator configurator = new FirstLoggingConfigurator(seam);
        configurator.setContext(context);
        return configurator.configure(context);
    }

    /** The counting seam: hands over the two counting appenders and keeps the components. */
    private static final class CountingSeam implements Seam {

        @Override
        public RedactingAppender redactingAppender() {
            return new CountingRedactingAppender();
        }

        @Override
        public ConsoleAppender<ILoggingEvent> consoleAppender() {
            return new CountingConsoleAppender();
        }

        @Override
        public void built(Components components) {
            last = components;
        }
    }

    /** REDACTING, counting every call of {@code doAppend} before handing it on. It overrides nothing else. */
    public static final class CountingRedactingAppender extends RedactingAppender {

        /** The calls of {@code doAppend}, whatever the started state. */
        public final AtomicLong calls = new AtomicLong();

        @Override
        public void doAppend(ILoggingEvent event) {
            calls.incrementAndGet();
            super.doAppend(event);
        }
    }

    /** CONSOLE, counting every call of {@code doAppend} before handing it on. It overrides nothing else. */
    public static final class CountingConsoleAppender extends ConsoleAppender<ILoggingEvent> {

        /** The calls of {@code doAppend}, whatever the started state. */
        public final AtomicLong calls = new AtomicLong();

        @Override
        public void doAppend(ILoggingEvent event) {
            calls.incrementAndGet();
            super.doAppend(event);
        }
    }
}
