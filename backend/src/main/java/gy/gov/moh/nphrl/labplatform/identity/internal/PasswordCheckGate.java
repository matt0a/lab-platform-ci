package gy.gov.moh.nphrl.labplatform.identity.internal;

import java.time.Duration;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.springframework.stereotype.Component;

/**
 * Global cap on concurrent password checks: BCrypt deliberately costs CPU (~50-100 ms per check), so without a
 * cap a flood of sign-ins (for example cycling through usernames to dodge {@link LoginAttemptLimiter}) could use
 * every core. At most one check per available processor runs at a time; others wait up to {@link #MAX_WAIT} and
 * then get 503 ({@link LoginProblems#busy()}). Virtual threads make the waiting cheap.
 */
@Component
@ConditionalOnLocalIdentityMode
class PasswordCheckGate {

    static final Duration MAX_WAIT = Duration.ofSeconds(5);

    private final Semaphore permits;
    private final Duration maxWait;

    PasswordCheckGate() {
        this(Math.max(1, Runtime.getRuntime().availableProcessors()), MAX_WAIT);
    }

    /** For tests. */
    PasswordCheckGate(int maxConcurrentChecks, Duration maxWait) {
        this.permits = new Semaphore(maxConcurrentChecks, true);
        this.maxWait = maxWait;
    }

    /**
     * Runs {@code check} once a permit is free.
     *
     * @throws org.springframework.web.ErrorResponseException 503 if no permit became free in time
     */
    boolean check(BooleanSupplier check) {
        boolean acquired;
        try {
            acquired = permits.tryAcquire(maxWait.toNanos(), TimeUnit.NANOSECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw LoginProblems.busy();
        }
        if (!acquired) {
            throw LoginProblems.busy();
        }
        try {
            return check.getAsBoolean();
        } finally {
            permits.release();
        }
    }
}
