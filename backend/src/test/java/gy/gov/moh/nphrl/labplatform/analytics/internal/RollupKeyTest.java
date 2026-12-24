package gy.gov.moh.nphrl.labplatform.analytics.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Guyana-day bucketing, the advisory lock name (plan §2.2) and the rebuild setting. */
class RollupKeyTest {

    private static final UUID DEPARTMENT = UUID.fromString("01900000-0000-7000-8000-000000000102");
    private static final UUID TEST = UUID.fromString("01900000-0000-7000-8000-00000000abcd");

    @Test
    void aGuyanaDayRunsFromFourOClockUtcToFourOClockUtc() {
        RollupKey key = new RollupKey(DEPARTMENT, TEST, LocalDate.parse("2026-03-10"));

        assertThat(key.start()).isEqualTo(Instant.parse("2026-03-10T04:00:00Z"));
        assertThat(key.end()).isEqualTo(Instant.parse("2026-03-11T04:00:00Z"));
    }

    @Test
    void aResultIsBucketedOnTheGuyanaDayItWasReceived() {
        assertThat(RollupKey.of(DEPARTMENT, TEST, Instant.parse("2026-03-10T03:59:59Z"))
                        .day())
                .isEqualTo(LocalDate.parse("2026-03-09"));
        assertThat(RollupKey.of(DEPARTMENT, TEST, Instant.parse("2026-03-10T04:00:00Z"))
                        .day())
                .isEqualTo(LocalDate.parse("2026-03-10"));
    }

    @Test
    void theLockNameIsThePlansKeyText() {
        assertThat(new RollupKey(DEPARTMENT, TEST, LocalDate.parse("2026-03-09")).lockName())
                .isEqualTo(
                        "rollup:01900000-0000-7000-8000-000000000102:01900000-0000-7000-8000-00000000abcd:2026-03-09");
    }

    @Test
    void theRebuildSettingAcceptsOnlyFull() {
        assertThat(new RollupProperties(null, null).fullRebuild()).isFalse();
        assertThat(new RollupProperties("  ", null).fullRebuild()).isFalse();
        assertThat(new RollupProperties("full", null).fullRebuild()).isTrue();
        assertThatThrownBy(() -> new RollupProperties("everything", null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage(RollupProperties.INVALID_REBUILD);
    }

    @Test
    void aLockWaitIsAlwaysBounded() {
        assertThat(new RollupProperties(null, null).lockTimeout()).isEqualTo(Duration.ofSeconds(30));
        assertThat(new RollupProperties(null, Duration.ofMillis(1)).lockTimeout())
                .isEqualTo(Duration.ofMillis(1));
        assertThat(new RollupProperties(null, Duration.ofHours(24)).lockTimeout())
                .isEqualTo(Duration.ofHours(24));

        // PostgreSQL reads a lock_timeout of 0 as "wait for ever".
        for (Duration invalid : List.of(
                Duration.ZERO, Duration.ofMillis(-1), Duration.ofHours(24).plusMillis(1))) {
            assertThatThrownBy(() -> new RollupProperties(null, invalid))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage(RollupProperties.INVALID_LOCK_TIMEOUT);
        }
    }
}
