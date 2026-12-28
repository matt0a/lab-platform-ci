package gy.gov.moh.nphrl.labplatform.identity.internal;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.Ticker;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.stereotype.Component;

/**
 * Simple in-memory brake on password guessing (plan §2.5): at most {@value #MAX_ATTEMPTS} unsuccessful sign-in
 * attempts per username in a sliding window of {@value #WINDOW_SECONDS} s; further attempts get 429 until the
 * oldest one leaves the window. A successful sign-in clears the username's count.
 *
 * <p><strong>Reserve, then verify.</strong> {@link #tryReserve(String)} prunes old attempts, refuses if the
 * window is full and otherwise records the attempt, all in one atomic step per username, <em>before</em> the
 * password is checked. Parallel requests therefore cannot slip past the limit: of any number of simultaneous
 * attempts at most {@value #MAX_ATTEMPTS} are checked. The reservation counts as a failure unless the sign-in
 * succeeds ({@link #succeeded(String)}) or the password could not be checked at all ({@link #cancel(Reservation)},
 * e.g. the check was refused as busy), so overload never uses up a user's budget.
 *
 * <p><strong>MVP limits</strong> (the production system replaces this with the identity provider's lockout):
 * <ul>
 *   <li>Anyone can lock a <em>known</em> username out for up to {@value #WINDOW_SECONDS} s by sending
 *       {@value #MAX_ATTEMPTS} wrong passwords: acceptable for the local demo machine.
 *   <li>State is per JVM and lost on restart.
 *   <li>Memory is bounded (at most {@value #MAX_TRACKED_USERNAMES} usernames with at most {@value #MAX_ATTEMPTS}
 *       timestamps each, entries expire {@value #WINDOW_SECONDS} s after the last attempt), so an attacker
 *       cycling through many usernames can evict entries; the global cap on concurrent password checks
 *       ({@link PasswordCheckGate}) bounds the CPU this can burn.
 *   <li>Each refused attempt writes one WARN line (without the username), so a sustained attack is visible
 *       but also produces log volume.
 * </ul>
 */
@Component
@ConditionalOnLocalIdentityMode
class LoginAttemptLimiter {

    static final int MAX_ATTEMPTS = 5;
    static final long WINDOW_SECONDS = 60;
    static final long MAX_TRACKED_USERNAMES = 10_000;

    private static final long WINDOW_NANOS = TimeUnit.SECONDS.toNanos(WINDOW_SECONDS);

    private final Ticker ticker;

    /** Attempts (oldest first) per normalised username; mutated only inside the map's atomic compute. */
    private final Cache<String, Deque<Attempt>> attempts;

    LoginAttemptLimiter() {
        this(Ticker.systemTicker());
    }

    /** For tests: {@code ticker} controls the clock. */
    LoginAttemptLimiter(Ticker ticker) {
        this.ticker = ticker;
        this.attempts = Caffeine.newBuilder()
                .expireAfterWrite(Duration.ofSeconds(WINDOW_SECONDS))
                .maximumSize(MAX_TRACKED_USERNAMES)
                .ticker(ticker)
                .build();
    }

    /**
     * Atomically reserves an attempt for {@code username}: drops attempts older than the window, refuses if
     * {@value #MAX_ATTEMPTS} remain, otherwise records this attempt.
     *
     * @return a granted reservation (the attempt now counts until {@link #cancel(Reservation)} or
     *     {@link #succeeded(String)}), or a refused one with the time until the next attempt is allowed (nothing
     *     recorded)
     */
    Reservation tryReserve(String username) {
        long now = ticker.read();
        Attempt attempt = new Attempt(now);
        AtomicReference<Duration> wait = new AtomicReference<>();
        attempts.asMap().compute(username, (key, times) -> {
            Deque<Attempt> window = times == null ? new ArrayDeque<>() : times;
            while (!window.isEmpty() && now - window.peekFirst().at() >= WINDOW_NANOS) {
                window.removeFirst();
            }
            if (window.size() >= MAX_ATTEMPTS) {
                wait.set(Duration.ofNanos(Math.max(0, window.peekFirst().at() + WINDOW_NANOS - now)));
            } else {
                window.addLast(attempt);
            }
            return window;
        });
        return wait.get() == null
                ? new Reservation(username, attempt, null)
                : new Reservation(username, null, wait.get());
    }

    /**
     * Gives back one granted reservation whose password could not be checked (e.g. the check was refused as
     * busy): removes exactly that attempt, by identity, in one atomic step. Other attempts for the same username
     * (concurrent ones and real failures) stay counted. Does nothing for a refused reservation or one that has
     * already left the window.
     */
    void cancel(Reservation reservation) {
        if (!reservation.granted()) {
            return;
        }
        attempts.asMap().computeIfPresent(reservation.username(), (key, window) -> {
            window.removeIf(attempt -> attempt == reservation.attempt());
            return window.isEmpty() ? null : window;
        });
    }

    /** Clears a username's attempts after a successful sign-in. */
    void succeeded(String username) {
        attempts.invalidate(username);
    }

    /** Clears all attempts (tests and fixtures). */
    void clear() {
        attempts.invalidateAll();
    }

    /** One recorded attempt; compared by identity so a cancellation removes only its own entry. */
    static final class Attempt {
        private final long at;

        Attempt(long at) {
            this.at = at;
        }

        long at() {
            return at;
        }
    }

    /**
     * Outcome of {@link #tryReserve(String)}.
     *
     * @param username the normalised username
     * @param attempt the recorded attempt if granted, otherwise null
     * @param retryAfter time until the next attempt is allowed if refused, otherwise null
     */
    record Reservation(String username, Attempt attempt, Duration retryAfter) {

        boolean granted() {
            return attempt != null;
        }

        @Override
        public String toString() {
            return "Reservation[username=******, granted=" + granted() + ", retryAfter=" + retryAfter + "]";
        }
    }
}
