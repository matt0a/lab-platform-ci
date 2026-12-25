package gy.gov.moh.nphrl.labplatform.jobs.internal;

import gy.gov.moh.nphrl.labplatform.jobs.JobsClock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

/**
 * The fixed queue clock of the shared isolation context (main-application plan M2.8): a {@code @Primary}
 * {@link JobsClock} standing at {@link #FIXED}, imported by {@code DepartmentIsolationIT} beside
 * {@code AlertEmailProbe}. {@code DepartmentIsolationIT} resets it to {@link #FIXED} before every test; only a test that
 * means to make a retry due moves it. So a retry (at least 30 seconds later) never becomes due by wall time, and a lease
 * never expires by wall time.
 *
 * <p>Only the queue's clock is fixed. The shared {@link java.time.Clock}, which the figures, the QC and the exports read,
 * is not touched; a context that defines its own {@code Clock} (for example {@code PdfSummaryIT}) keeps it.
 *
 * <p>Public because test classes outside this package use it: {@code DepartmentIsolationIT} imports it and holds it as
 * {@code jobsClock}, through which a subclass such as {@code QueueIsolationIT} moves it, and {@code AlertsSupport} reads
 * {@link #FIXED}. {@code JobsClock} is public for the same reason (plan Amendment 9, correction 2).
 */
@TestConfiguration(proxyBeanMethods = false)
public class JobsTestClock {

    /**
     * The one constant instant: a whole second (the queue truncates to microseconds, so nothing is lost), far after the
     * year-2000 clocks that {@code JobLeaseIT} and {@code JdbcJobQueueIT} build their own queues on, so no row written at
     * this time is ever due for those queues.
     */
    public static final Instant FIXED = Instant.parse("2026-11-16T14:00:00Z");

    @Bean
    @Primary
    public FixedJobsClock fixedJobsClock() {
        return new FixedJobsClock();
    }

    /** A {@link JobsClock} at {@link #FIXED} until a test moves it; {@link #reset()} puts it back. */
    public static final class FixedJobsClock implements JobsClock {

        private volatile Instant now = FIXED;

        @Override
        public Instant now() {
            return now;
        }

        /** Moves the clock forward (or back, with a negative duration) from where it stands. */
        public void advance(Duration duration) {
            Objects.requireNonNull(duration, "duration");
            now = now.plus(duration);
        }

        /** Sets the clock to {@code instant}. */
        public void set(Instant instant) {
            now = Objects.requireNonNull(instant, "instant");
        }

        /** Back to {@link #FIXED}: done before every test of the shared context. */
        public void reset() {
            now = FIXED;
        }
    }
}
