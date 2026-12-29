package gy.gov.moh.nphrl.labplatform.imports.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

/**
 * The count of one person's uploads in the last hour (main-application plan 5c, step S5.10r, Erratum 6's E176; register
 * item 166), on a test source of nanoseconds. The source starts just below its overflow, as {@link System#nanoTime()}
 * may, so a comparison that is not by difference would fail. The people are random ids.
 */
class UploadCountsTest {

    private static final int MOST = 2;

    private final AtomicLong now =
            new AtomicLong(Long.MAX_VALUE - Duration.ofMinutes(30).toNanos());
    private final UploadCounts counts = new UploadCounts(MOST, now::get);
    private final UUID a = UUID.randomUUID();
    private final UUID b = UUID.randomUUID();

    @Test
    void aPersonAtTheLimitIsRefused() {
        assertThat(counts.tryCount(a)).isTrue();
        assertThat(counts.tryCount(a)).isTrue();

        assertThat(counts.tryCount(a)).as("a third upload in the hour").isFalse();
    }

    @Test
    void anotherPersonIsCountedApart() {
        assertThat(counts.tryCount(a)).isTrue();
        assertThat(counts.tryCount(a)).isTrue();

        assertThat(counts.tryCount(b)).as("another person's first upload").isTrue();
        assertThat(counts.tryCount(b)).isTrue();
        assertThat(counts.tryCount(b)).isFalse();
    }

    /** Exactly an hour after an upload it is still counted; one nanosecond later it is not. A refusal is not counted. */
    @Test
    void anHourAfterTheFirstUploadThePersonIsCountedAgain() {
        assertThat(counts.tryCount(a)).isTrue();
        pass(Duration.ofMinutes(20));
        assertThat(counts.tryCount(a)).isTrue();
        pass(Duration.ofMinutes(40));
        assertThat(counts.tryCount(a))
                .as("exactly an hour after the first upload")
                .isFalse();
        pass(Duration.ofNanos(1));

        assertThat(counts.tryCount(a)).as("one nanosecond later").isTrue();
        assertThat(counts.tryCount(a))
                .as("the second upload, 40 minutes old, and the new one are still counted")
                .isFalse();
        pass(Duration.ofMinutes(20));
        assertThat(counts.tryCount(a))
                .as("an hour after the second upload: the refusals did not extend the wait")
                .isTrue();
    }

    /** The read-only question (review round 1 of unit S5-U4g): it follows the limit and the hour, and counts nothing. */
    @Test
    void askingWhetherAPersonIsAtTheLimitCountsNothing() {
        assertThat(counts.atLimit(a)).as("no upload yet").isFalse();
        assertThat(counts.people()).as("and none held by the question").isEmpty();
        assertThat(counts.tryCount(a)).isTrue();
        assertThat(counts.atLimit(a)).as("one of two").isFalse();
        assertThat(counts.atLimit(a)).as("asked again: still one of two").isFalse();
        assertThat(counts.tryCount(a)).isTrue();
        assertThat(counts.atLimit(a)).as("two of two").isTrue();
        assertThat(counts.atLimit(b)).as("another person").isFalse();
        pass(WINDOW_AND_A_NANOSECOND);
        assertThat(counts.atLimit(a)).as("after the hour").isFalse();
    }

    /** Every person's old times go at the next call by anyone, not only the caller's. */
    @Test
    void anUploadByOnePersonDropsEveryOtherPersonsOldTimes() {
        assertThat(counts.tryCount(a)).isTrue();
        pass(WINDOW_AND_A_NANOSECOND);

        assertThat(counts.tryCount(b)).isTrue();

        assertThat(counts.people()).as("the people held").containsExactly(b);
    }

    @Test
    void forgetAllEmptiesTheCounts() {
        assertThat(counts.tryCount(a)).isTrue();
        assertThat(counts.tryCount(a)).isTrue();
        assertThat(counts.tryCount(a)).isFalse();

        counts.forgetAll();

        assertThat(counts.people()).isEmpty();
        assertThat(counts.tryCount(a)).isTrue();
    }

    /**
     * The check and the addition are one step (review round 1 of unit S5-U4g, code 3): many threads of one person,
     * released together, are counted exactly as often as the limit allows. At the endpoint the one slot per person hides
     * this race, so it is asked here.
     */
    @Test
    void manyThreadsOfOnePersonAreCountedExactlyUpToTheLimit() throws Exception {
        int threads = 8;
        int limit = 5;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            for (int race = 0; race < 1_000; race++) {
                UploadCounts raced = new UploadCounts(limit, Deadline.SYSTEM);
                CountDownLatch start = new CountDownLatch(1);
                List<Future<Boolean>> asked = new ArrayList<>();
                for (int thread = 0; thread < threads; thread++) {
                    asked.add(pool.submit(() -> {
                        start.await();
                        return raced.tryCount(a);
                    }));
                }
                start.countDown();
                int admitted = 0;
                for (Future<Boolean> one : asked) {
                    admitted += one.get(30, TimeUnit.SECONDS) ? 1 : 0;
                }

                assertThat(admitted)
                        .as("uploads counted for one person at once")
                        .isEqualTo(limit);
                assertThat(raced.tryCount(a))
                        .as("and none lost: the next is refused")
                        .isFalse();
            }
        } finally {
            pool.shutdownNow();
        }
    }

    private static final Duration WINDOW_AND_A_NANOSECOND = UploadCounts.WINDOW.plusNanos(1);

    private void pass(Duration time) {
        now.addAndGet(time.toNanos());
    }
}
