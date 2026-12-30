package gy.gov.moh.nphrl.labplatform.shared;

import java.security.SecureRandom;
import java.time.Clock;
import java.util.UUID;

/**
 * UUIDv7 (RFC 9562 §5.7) for ids generated in Java outside JPA's {@code @UuidGenerator}: event ids and rows inserted
 * with SQL. 48 bits of Unix milliseconds, then version 7, 74 random bits and the RFC variant, so ids sort by
 * creation time (to the millisecond).
 */
public final class UuidV7 {

    private static final SecureRandom RANDOM = new SecureRandom();

    private UuidV7() {}

    /** A new UUIDv7 for the current time. */
    public static UUID next() {
        return at(Clock.systemUTC().millis());
    }

    /** A new UUIDv7 for {@code epochMillis} (tests). */
    static UUID at(long epochMillis) {
        long randomA = RANDOM.nextLong();
        long randomB = RANDOM.nextLong();
        long most = (epochMillis & 0xFFFF_FFFF_FFFFL) << 16 | 0x7000L | (randomA & 0x0FFFL);
        long least = (randomB & 0x3FFF_FFFF_FFFF_FFFFL) | 0x8000_0000_0000_0000L;
        return new UUID(most, least);
    }
}
