package gy.gov.moh.nphrl.labplatform.imports.internal;

import java.util.concurrent.Semaphore;
import org.springframework.stereotype.Component;

/**
 * The upload slots of this instance (main-application plan 5c (c)'s limits table; step S5.10i, Erratum 4's E103): at
 * most {@code labplatform.imports.uploads-at-once} uploads are received, parsed or written at once, so the import's
 * memory is bounded by the body and row limits and this number ((c) "Memory", E92 New (4)). A slot is taken after the
 * checks before reading, the {@code Content-Length} checks last among them ((o) upload steps 1 and 2, E13), never waited
 * for (one more upload is answered 429 {@code import-busy}), and given back in a {@code finally} whatever ends the
 * request: success, a refusal, a timed-out, cut-off or reset read, an exception in parsing or writing.
 */
@Component
class UploadSlots {

    private final Semaphore slots;

    UploadSlots(ImportsProperties properties) {
        this.slots = new Semaphore(properties.uploadsAtOnce());
    }

    /** Takes a slot if one is free, at once; false when every slot is taken. */
    boolean tryTake() {
        return slots.tryAcquire();
    }

    /** Gives back a slot taken by {@link #tryTake}: exactly once per slot taken, in a {@code finally}. */
    void giveBack() {
        slots.release();
    }

    /** The free slots now: a package-private seam that S5.10i's cases read before and after each ending. */
    int free() {
        return slots.availablePermits();
    }
}
