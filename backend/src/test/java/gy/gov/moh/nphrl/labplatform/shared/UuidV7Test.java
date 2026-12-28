package gy.gov.moh.nphrl.labplatform.shared;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** RFC 9562 UUIDv7: version 7, RFC variant, millisecond timestamp in the top 48 bits. */
class UuidV7Test {

    @Test
    void hasVersionSevenAndTheRfcVariant() {
        UUID id = UuidV7.next();

        assertThat(id.version()).isEqualTo(7);
        assertThat(id.variant()).isEqualTo(2);
    }

    @Test
    void carriesTheTimestampAndSortsByIt() {
        long millis = 1_763_337_600_000L; // 2025-11-17T00:00:00Z
        UUID earlier = UuidV7.at(millis);
        UUID later = UuidV7.at(millis + 1);

        assertThat(earlier.getMostSignificantBits() >>> 16).isEqualTo(millis);
        assertThat(earlier.toString().compareTo(later.toString())).isNegative();
    }

    @Test
    void isUnique() {
        Set<UUID> ids = new HashSet<>();
        for (int i = 0; i < 10_000; i++) {
            ids.add(UuidV7.next());
        }

        assertThat(ids).hasSize(10_000);
    }
}
