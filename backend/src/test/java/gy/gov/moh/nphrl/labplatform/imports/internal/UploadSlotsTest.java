package gy.gov.moh.nphrl.labplatform.imports.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/**
 * One upload slot per person (main-application plan 5c, step S5.10q, Erratum 6's E175; register item 166), without a
 * context: a person holds at most one slot, a slot is never taken without its holder, and the hold and the permit are
 * given back together. The people are random ids.
 */
class UploadSlotsTest {

    /** Races of one person's two threads: enough for a check and a take that are two steps to be seen apart. */
    private static final int RACES = 2_000;

    private final UUID person = UUID.randomUUID();
    private final UUID another = UUID.randomUUID();

    @Test
    void aPersonWhoHoldsASlotIsRefusedASecondAndNoPermitIsTaken() {
        UploadSlots slots = slots(2);

        assertThat(slots.tryTake(person)).isTrue();
        assertThat(slots.tryTake(person)).as("the same person again").isFalse();

        assertThat(slots.free()).as("the refusal took no permit").isEqualTo(1);
        assertThat(slots.holds(person)).isTrue();
    }

    @Test
    void anotherPersonTakesTheSecondSlot() {
        UploadSlots slots = slots(2);
        assertThat(slots.tryTake(person)).isTrue();
        assertThat(slots.holds(another)).isFalse();

        assertThat(slots.tryTake(another)).isTrue();

        assertThat(slots.holds(another)).isTrue();
        assertThat(slots.free()).isZero();
    }

    @Test
    void onceGivenBackThePersonMayTakeAgain() {
        UploadSlots slots = slots(2);
        assertThat(slots.tryTake(person)).isTrue();
        assertThat(slots.tryTake(another)).isTrue();

        slots.giveBack(person);

        assertThat(slots.holds(person)).as("the hold went with the permit").isFalse();
        assertThat(slots.holds(another)).as("another person's hold stays").isTrue();
        assertThat(slots.free()).isEqualTo(1);
        assertThat(slots.tryTake(person)).as("the same person, afterwards").isTrue();
        assertThat(slots.holds(person)).isTrue();
    }

    @Test
    void withEverySlotTakenAPersonWhoHoldsNoneIsRefusedAndHoldsNone() {
        UploadSlots slots = slots(1);
        assertThat(slots.tryTake(person)).isTrue();

        assertThat(slots.tryTake(another)).isFalse();

        assertThat(slots.holds(another)).as("a refusal records no hold").isFalse();
        slots.giveBack(person);
        assertThat(slots.tryTake(another)).as("once a slot is free").isTrue();
    }

    @Test
    void twoThreadsOfOnePersonRacingForASlotTakeExactlyOne() throws Exception {
        UploadSlots slots = slots(2);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            for (int race = 0; race < RACES; race++) {
                CountDownLatch start = new CountDownLatch(1);
                List<Future<Boolean>> takes = List.of(
                        pool.submit(() -> {
                            start.await();
                            return slots.tryTake(person);
                        }),
                        pool.submit(() -> {
                            start.await();
                            return slots.tryTake(person);
                        }));
                start.countDown();
                int taken = 0;
                for (Future<Boolean> take : takes) {
                    taken += take.get(30, TimeUnit.SECONDS) ? 1 : 0;
                }

                assertThat(taken).as("slots taken by one person at once").isEqualTo(1);
                assertThat(slots.free()).isEqualTo(1);
                slots.giveBack(person);
                assertThat(slots.holds(person)).isFalse();
                assertThat(slots.free()).as("the permits are whole").isEqualTo(2);
            }
        } finally {
            pool.shutdownNow();
        }
    }

    /** The slots of an instance with {@code uploadsAtOnce} of them and every other setting at its default. */
    private static UploadSlots slots(int uploadsAtOnce) {
        return new UploadSlots(new ImportsProperties(
                "false", null, null, null, uploadsAtOnce, 5_242_880, 10_000, 1_000, 65_536, null, 30));
    }
}
