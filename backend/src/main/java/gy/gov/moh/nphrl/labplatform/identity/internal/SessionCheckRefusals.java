package gy.gov.moh.nphrl.labplatform.identity.internal;

import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Makes a refused session check visible (main-application plan M3.11a; unit M3-U4's privacy review, round 1 duty "make
 * refused checks visible" and confirm note 2): when the check of a guarded commit could not read the session (the
 * check pool gave no connection or no answer, or the read failed) or failed itself, every guarded write is refused,
 * and without a line nobody could tell why. One fixed WARN line naming only the exception's class, never its message,
 * the session id, a value or the SQL; at most one line a minute, carrying how many refusals were not written since the
 * last line, so a pool that refuses every write cannot flood the log.
 */
final class SessionCheckRefusals {

    static final String LINE = "A session check could not be completed, so guarded writes are refused (cause type {};"
            + " {} more refusal(s) since the last line)";

    /** At most one line in this many nanoseconds. */
    static final long INTERVAL_NANOS = 60_000_000_000L;

    private static final Logger log = LoggerFactory.getLogger(SessionCheckRefusals.class);

    private static final Limiter LIMITER = new Limiter(System::nanoTime);

    private SessionCheckRefusals() {}

    /** Records one refused check whose cause was {@code cause} (its class name only reaches the log). */
    static void failed(Class<?> cause) {
        long suppressed = LIMITER.admit();
        if (suppressed >= 0) {
            log.warn(LINE, cause.getName(), suppressed);
        }
    }

    /**
     * For tests only: forgets the last line, so a test that expects one sees it whatever another test of the same JVM
     * refused in the last minute.
     */
    static void resetForTest() {
        LIMITER.reset();
    }

    /** The rate limit, separate so a test can drive its clock. */
    static final class Limiter {

        private final LongSupplier nanos;
        private final AtomicLong lastLine = new AtomicLong(Long.MIN_VALUE);
        private final AtomicLong notWritten = new AtomicLong();

        Limiter(LongSupplier nanos) {
            this.nanos = nanos;
        }

        /**
         * @return the number of refusals not written since the last line, when this one may be written; -1 when it is
         *     counted instead
         */
        long admit() {
            long now = nanos.getAsLong();
            long last = lastLine.get();
            if ((last == Long.MIN_VALUE || now - last >= INTERVAL_NANOS) && lastLine.compareAndSet(last, now)) {
                return notWritten.getAndSet(0);
            }
            notWritten.incrementAndGet();
            return -1;
        }

        void reset() {
            lastLine.set(Long.MIN_VALUE);
            notWritten.set(0);
        }
    }
}
