package gy.gov.moh.nphrl.labplatform.imports.internal;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import org.springframework.stereotype.Component;

/**
 * The upload slots of this instance (main-application plan 5c (c)'s limits table; step S5.10i, Erratum 4's E103; one
 * slot per person, step S5.10q, Erratum 6's E175): at most {@code labplatform.imports.uploads-at-once} uploads are
 * received, parsed or written at once, so the import's memory is bounded by the body and row limits and this number
 * ((c) "Memory", E92 New (4)), and one person holds at most one of them, so nobody keeps every slot by uploads side by
 * side. A slot is taken after the checks before reading, the {@code Content-Length} checks last among them ((o) upload
 * steps 1 and 2, E13), and after the question whether the person has reached the hourly limit ({@link UploadCounts}),
 * which stands between those checks and the slot. It is never waited for (one more upload is answered 429
 * {@code import-busy}), and is given back in a {@code finally} whatever ends the request: success, a refusal, a
 * timed-out, cut-off or reset read, an exception in parsing or writing.
 *
 * <p>A person's hold and the permit are taken together and given back together, under one lock: no slot is taken without
 * its holder recorded, and nobody who sees the permit free can still find the person holding it (whose next upload would
 * then get a false 429). Per instance, in memory: the holders' user ids only, never logged.
 */
@Component
class UploadSlots {

    private final Semaphore slots;

    /** The people who hold a slot now; guarded by {@code this}, as every change of {@link #slots} is. */
    private final Set<UUID> holders = new HashSet<>();

    UploadSlots(ImportsProperties properties) {
        this.slots = new Semaphore(properties.uploadsAtOnce());
    }

    /**
     * Takes a slot for {@code person} if they hold none and one is free, at once; false otherwise.
     *
     * @param person the access context's user, never anything the request sends
     */
    synchronized boolean tryTake(UUID person) {
        if (holders.contains(person) || !slots.tryAcquire()) {
            return false;
        }
        holders.add(person);
        return true;
    }

    /** Gives back the slot {@code person} took by {@link #tryTake}: exactly once per slot taken, in a {@code finally}. */
    synchronized void giveBack(UUID person) {
        holders.remove(person);
        slots.release();
    }

    /** The free slots now: a package-private seam that S5.10i's cases read before and after each ending. */
    synchronized int free() {
        return slots.availablePermits();
    }

    /** Whether {@code person} holds a slot now: asked by the upload before the hourly limit, and by S5.10q's cases. */
    synchronized boolean holds(UUID person) {
        return holders.contains(person);
    }
}
