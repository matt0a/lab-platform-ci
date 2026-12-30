package gy.gov.moh.nphrl.labplatform.seed.internal;

import java.time.Instant;
import java.util.UUID;
import java.util.random.RandomGenerator;

/**
 * Deterministic UUIDv7 ids for seeded rows (RFC 9562): the 48-bit Unix millisecond field is the row's own time (e.g.
 * {@code measured_at}), the 74 random bits come from a seeded stream. The same seed and anchor therefore give the
 * same ids, and ids sort like the rows' times.
 */
final class SeedIds {

    private final RandomGenerator random;

    SeedIds(RandomGenerator random) {
        this.random = random;
    }

    UUID next(Instant time) {
        long millis = time.toEpochMilli();
        if (millis < 0 || millis >= (1L << 48)) {
            throw new IllegalArgumentException("time outside the UUIDv7 range");
        }
        long randA = random.nextLong() & 0xfffL;
        long randB = random.nextLong() & 0x3fffffffffffffffL;
        long most = (millis << 16) | (0x7L << 12) | randA;
        long least = (0x2L << 62) | randB;
        return new UUID(most, least);
    }
}
