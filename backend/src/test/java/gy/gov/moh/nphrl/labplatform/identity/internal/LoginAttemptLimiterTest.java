package gy.gov.moh.nphrl.labplatform.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.identity.internal.LoginAttemptLimiter.Reservation;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;

/**
 * The login brake (plan §2.5): at most 5 unsuccessful attempts per username in a sliding 60 s window, reserved
 * atomically before the password check, so parallel attempts cannot exceed the limit. A reservation whose
 * password could not be checked is cancelled: exactly that attempt is removed, nothing else.
 */
class LoginAttemptLimiterTest {

    private final AtomicLong nanos = new AtomicLong(1_000_000_000L);
    private final LoginAttemptLimiter limiter = new LoginAttemptLimiter(nanos::get);

    @Test
    void fiveAttemptsAreReservedTheSixthIsRefused() {
        for (int i = 1; i <= 5; i++) {
            assertThat(limiter.tryReserve("haemchem.entry").granted())
                    .as("attempt %d", i)
                    .isTrue();
        }

        Reservation sixth = limiter.tryReserve("haemchem.entry");
        assertThat(sixth.granted()).isFalse();
        assertThat(sixth.retryAfter()).isEqualTo(Duration.ofSeconds(60));
    }

    @Test
    void refusedAttemptsAreNotCounted() {
        reserve("haemchem.entry", 5);
        for (int i = 0; i < 10; i++) {
            limiter.tryReserve("haemchem.entry");
        }
        advance(60);

        assertGranted("haemchem.entry");
    }

    @Test
    void otherUsernamesAreNotAffected() {
        reserve("haemchem.entry", 5);

        assertGranted("serology.entry");
    }

    @Test
    void theWindowSlides() {
        reserve("haemchem.entry", 1); // t = 0
        advance(20);
        reserve("haemchem.entry", 4); // t = 20 s
        assertRefusedFor("haemchem.entry", Duration.ofSeconds(40));

        advance(40); // t = 60 s: the first attempt leaves the window
        assertGranted("haemchem.entry"); // 5 in the window again
        assertRefusedFor("haemchem.entry", Duration.ofSeconds(20));
    }

    @Test
    void blockLiftsAfterAMinute() {
        reserve("haemchem.entry", 5);
        advance(59);
        assertRefusedFor("haemchem.entry", Duration.ofSeconds(1));

        advance(1);
        assertGranted("haemchem.entry");
    }

    @Test
    void successClearsTheCount() {
        reserve("haemchem.entry", 4);
        limiter.succeeded("haemchem.entry");

        reserve("haemchem.entry", 5);
        assertThat(limiter.tryReserve("haemchem.entry").granted()).isFalse();
    }

    @RepeatedTest(5)
    void parallelAttemptsCannotExceedTheLimit() throws Exception {
        int threads = 20;
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Reservation>> results = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(threads)) {
            for (int i = 0; i < threads; i++) {
                results.add(pool.submit(() -> {
                    start.await();
                    return limiter.tryReserve("haemchem.entry");
                }));
            }
            start.countDown();
            int granted = 0;
            for (Future<Reservation> result : results) {
                if (result.get(10, TimeUnit.SECONDS).granted()) {
                    granted++;
                }
            }
            assertThat(granted).isEqualTo(LoginAttemptLimiter.MAX_ATTEMPTS);
        }
    }

    // ---- cancellation (password could not be checked) ----

    @Test
    void cancellingGivesBackExactlyOneAttempt() {
        reserve("haemchem.entry", 4);
        Reservation fifth = limiter.tryReserve("haemchem.entry");
        assertThat(limiter.tryReserve("haemchem.entry").granted()).isFalse();

        limiter.cancel(fifth);

        assertGranted("haemchem.entry");
        assertThat(limiter.tryReserve("haemchem.entry").granted()).isFalse();
    }

    @Test
    void cancellingTwiceOrARefusedReservationChangesNothing() {
        Reservation first = limiter.tryReserve("haemchem.entry");
        limiter.cancel(first);
        limiter.cancel(first);
        reserve("haemchem.entry", 5);
        Reservation refused = limiter.tryReserve("haemchem.entry");

        limiter.cancel(refused);

        assertThat(limiter.tryReserve("haemchem.entry").granted()).isFalse();
    }

    @Test
    void cancellingRemovesTheAttemptItselfNotAnOlderOne() {
        Reservation old = limiter.tryReserve("haemchem.entry"); // t = 0, a real failure
        advance(30);
        Reservation recent = limiter.tryReserve("haemchem.entry"); // t = 30 s, could not be checked
        limiter.cancel(recent);
        reserve("haemchem.entry", 4); // window: old + 4 = full

        assertRefusedFor("haemchem.entry", Duration.ofSeconds(30)); // oldest is still the t = 0 attempt
        advance(30); // the t = 0 attempt leaves the window
        assertGranted("haemchem.entry");
        assertThat(old.granted()).isTrue();
    }

    /**
     * Two real failures (t = 0) stay counted while three threads repeatedly reserve and cancel (t = 10 s) at the
     * same time: no thread is ever refused (3 slots stay free for 3 threads), and once the t = 0 failures expire
     * all 5 slots are free again, so no cancellation removed anything but its own attempt.
     */
    @RepeatedTest(5)
    void concurrentCancellationsRemoveOnlyTheirOwnReservations() throws Exception {
        reserve("haemchem.entry", 2);
        advance(10);
        int threads = 3;
        int rounds = 300;
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Integer>> refusals = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(threads)) {
            for (int t = 0; t < threads; t++) {
                refusals.add(pool.submit(() -> {
                    start.await();
                    int refused = 0;
                    for (int round = 0; round < rounds; round++) {
                        Reservation mine = limiter.tryReserve("haemchem.entry");
                        if (mine.granted()) {
                            limiter.cancel(mine);
                        } else {
                            refused++;
                        }
                    }
                    return refused;
                }));
            }
            start.countDown();
            for (Future<Integer> refused : refusals) {
                assertThat(refused.get(30, TimeUnit.SECONDS))
                        .as("3 threads never need more than the 3 free slots")
                        .isZero();
            }
        }

        // At t = 60 s the two real failures expire. Had any cancellation removed a real failure or another
        // thread's reservation instead of its own, a t = 10 s attempt would still be counted: fewer than 5 free.
        advance(50);
        reserve("haemchem.entry", 5);
        assertThat(limiter.tryReserve("haemchem.entry").granted()).isFalse();
    }

    private void reserve(String username, int times) {
        for (int i = 0; i < times; i++) {
            assertGranted(username);
        }
    }

    private void assertGranted(String username) {
        assertThat(limiter.tryReserve(username).granted()).isTrue();
    }

    private void assertRefusedFor(String username, Duration wait) {
        Reservation reservation = limiter.tryReserve(username);
        assertThat(reservation.granted()).isFalse();
        assertThat(reservation.retryAfter()).isEqualTo(wait);
    }

    private void advance(long seconds) {
        nanos.addAndGet(TimeUnit.SECONDS.toNanos(seconds));
    }
}
