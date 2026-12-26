package gy.gov.moh.nphrl.labplatform.imports.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

/**
 * The upload's deadlines on a monotonic source (code review of unit S5-U4d, round 1, finding 1). Every case drives a
 * test source of its own: a deadline moves only when that source moves, so it cannot be moved by the wall clock or by
 * the real {@link System#nanoTime()} (each case waits for nothing, so a deadline that read any other clock would answer
 * from a time hundreds of seconds away from the driven one and turn the case red). The edges are those of the earlier
 * {@code Instant.isAfter} checks.
 */
class DeadlineTest {

    /** A driven source, started far from the real {@code nanoTime}, so a deadline that read the real one is wrong. */
    private final AtomicLong now = new AtomicLong(Long.MIN_VALUE / 2);

    @Test
    void exactlyAtTheDeadlineHasNotPassedItAndOneNanosecondLaterHas() {
        Deadline deadline = Deadline.after(now.get(), Duration.ofSeconds(8), now::get);

        now.addAndGet(Duration.ofSeconds(8).toNanos() - 1);
        assertThat(deadline.passed()).as("one nanosecond before").isFalse();
        now.incrementAndGet();
        assertThat(deadline.passed()).as("exactly at the deadline").isFalse();
        now.incrementAndGet();
        assertThat(deadline.passed()).as("one nanosecond after").isTrue();
    }

    @Test
    void theTimeLeftFollowsTheSourceAndGoesNegativeOnceItHasPassed() {
        Deadline deadline = Deadline.after(now.get(), Duration.ofSeconds(10), now::get);

        now.addAndGet(Duration.ofMillis(8_001).toNanos());
        assertThat(deadline.left()).isEqualTo(Duration.ofMillis(1_999));
        assertThat(deadline.left().compareTo(ImportService.LEAST_LEFT_AT_THE_START))
                .as("1.999 s left is under the 2 s phase 3 needs")
                .isNegative();
        now.addAndGet(Duration.ofSeconds(3).toNanos());
        assertThat(deadline.left()).isNegative();
    }

    /** {@code D - write-allowance}: the same source, the same edges. */
    @Test
    void anEarlierDeadlineIsReadAgainstTheSameSource() {
        Deadline deadline = Deadline.after(now.get(), Duration.ofSeconds(10), now::get);
        Deadline parseBy = deadline.minus(Duration.ofSeconds(3));

        now.addAndGet(Duration.ofSeconds(7).toNanos());
        assertThat(parseBy.passed()).isFalse();
        assertThat(deadline.passed()).isFalse();
        now.incrementAndGet();
        assertThat(parseBy.passed()).isTrue();
        assertThat(deadline.passed()).isFalse();
    }

    /** {@code nanoTime} may wrap: compared by difference, a deadline across the wrap still holds. */
    @Test
    void aDeadlineAcrossTheSourcesWrapStillHolds() {
        now.set(Long.MAX_VALUE - Duration.ofSeconds(1).toNanos());
        Deadline deadline = Deadline.after(now.get(), Duration.ofSeconds(5), now::get);

        now.addAndGet(Duration.ofSeconds(3).toNanos());
        assertThat(now.get()).as("the source has wrapped").isNegative();
        assertThat(deadline.passed()).isFalse();
        now.addAndGet(Duration.ofSeconds(3).toNanos());
        assertThat(deadline.passed()).isTrue();
    }
}
