package gy.gov.moh.nphrl.labplatform.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.ErrorResponseException;

/** The global cap on concurrent password checks. */
class PasswordCheckGateTest {

    @Test
    void neverRunsMoreChecksAtOnceThanAllowed() throws Exception {
        PasswordCheckGate gate = new PasswordCheckGate(2, Duration.ofSeconds(10));
        AtomicInteger running = new AtomicInteger();
        AtomicInteger maxRunning = new AtomicInteger();
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Boolean>> results = new ArrayList<>();

        try (ExecutorService pool = Executors.newFixedThreadPool(16)) {
            for (int i = 0; i < 16; i++) {
                results.add(pool.submit(() -> {
                    start.await();
                    return gate.check(() -> {
                        maxRunning.accumulateAndGet(running.incrementAndGet(), Math::max);
                        sleep(20);
                        running.decrementAndGet();
                        return true;
                    });
                }));
            }
            start.countDown();
            for (Future<Boolean> result : results) {
                assertThat(result.get(30, TimeUnit.SECONDS)).isTrue();
            }
        }
        assertThat(maxRunning.get()).isBetween(1, 2);
    }

    @Test
    void answersBusyWhenNoPermitFreesUpInTime() throws Exception {
        PasswordCheckGate gate = new PasswordCheckGate(1, Duration.ofMillis(100));
        CountDownLatch holding = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);

        try (ExecutorService pool = Executors.newSingleThreadExecutor()) {
            Future<Boolean> holder = pool.submit(() -> gate.check(() -> {
                holding.countDown();
                await(release);
                return true;
            }));
            holding.await();

            ErrorResponseException busy =
                    catchThrowableOfType(ErrorResponseException.class, () -> gate.check(() -> true));

            assertThat(busy.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
            assertThat(busy.getHeaders().getFirst("Retry-After")).isEqualTo("1");
            release.countDown();
            assertThat(holder.get(5, TimeUnit.SECONDS)).isTrue();
        }
        assertThat(gate.check(() -> true)).as("permit released after use").isTrue();
    }

    @Test
    void releasesThePermitWhenTheCheckThrows() {
        PasswordCheckGate gate = new PasswordCheckGate(1, Duration.ofMillis(100));

        catchThrowableOfType(
                IllegalStateException.class,
                () -> gate.check(() -> {
                    throw new IllegalStateException("boom");
                }));

        assertThat(gate.check(() -> false)).isFalse();
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
