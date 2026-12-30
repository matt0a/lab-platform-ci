package gy.gov.moh.nphrl.labplatform.exports.internal;

import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.stereotype.Component;

/**
 * Caps the exports being generated at the same time (privacy review S3.1; security review): at most
 * {@code labplatform.exports.max-concurrent} in all (default 2) and one per user. Generation is what the cap protects
 * (the database snapshot, the rows streamed and the file built in memory), so a slot is held from before anything is
 * read until the file is complete, and given back before the response is written: a client that reads slowly holds no
 * slot, and its buffer is bounded by {@code labplatform.exports.max-rows}. A request over either cap is refused at once,
 * never queued: 503 "Another export is being prepared. Try again in a moment." with {@code Retry-After}, before
 * anything is read or written.
 */
@Component
class ExportSlots {

    private final Semaphore slots;
    private final Set<UUID> users = ConcurrentHashMap.newKeySet();

    ExportSlots(ExportProperties properties) {
        this.slots = new Semaphore(properties.maxConcurrent());
    }

    /**
     * A slot for {@code userId}, held until the permit is closed (when the file is complete, or on any failure).
     *
     * @throws org.springframework.web.ErrorResponseException 503 with {@code Retry-After} when the user is already
     *     generating an export or every slot is taken
     */
    Permit acquire(UUID userId) {
        Objects.requireNonNull(userId, "userId");
        if (!users.add(userId)) {
            throw ExportProblems.busy();
        }
        if (!slots.tryAcquire()) {
            users.remove(userId);
            throw ExportProblems.busy();
        }
        return new Permit(userId);
    }

    /** Free slots now (for tests and diagnostics). */
    int available() {
        return slots.availablePermits();
    }

    /** Users generating an export now (for tests and diagnostics). */
    int activeUsers() {
        return users.size();
    }

    /** One held slot; closing it more than once releases it once. */
    final class Permit implements AutoCloseable {

        private final UUID userId;
        private final AtomicBoolean released = new AtomicBoolean();

        private Permit(UUID userId) {
            this.userId = userId;
        }

        @Override
        public void close() {
            if (released.compareAndSet(false, true)) {
                users.remove(userId);
                slots.release();
            }
        }
    }
}
