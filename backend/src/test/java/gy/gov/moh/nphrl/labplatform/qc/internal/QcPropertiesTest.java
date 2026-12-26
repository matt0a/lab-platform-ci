package gy.gov.moh.nphrl.labplatform.qc.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** The QC settings are validated when the application starts (Codex review of S2.3b, round 1). */
class QcPropertiesTest {

    private static final QcProperties.Backfill BACKFILL =
            new QcProperties.Backfill(true, Duration.ofSeconds(1), 1, Duration.ofSeconds(1));

    @Test
    void theDefaultsAreBounded() {
        QcProperties defaults = new QcProperties(null, null);

        assertThat(defaults.lockTimeout()).isEqualTo(Duration.ofSeconds(30));
        assertThat(defaults.backfill().enabled()).isTrue();
        assertThat(defaults.backfill().retryDelay()).isEqualTo(Duration.ofSeconds(30));
        assertThat(defaults.backfill().maxAttempts()).isEqualTo(5);
        assertThat(defaults.backfill().exhaustedRetryDelay()).isEqualTo(Duration.ofMinutes(5));
    }

    @ParameterizedTest
    @ValueSource(strings = {"PT0S", "-PT1S", "PT0.0001S", "PT24H0.001S", "P2D"})
    void aLockTimeoutOutsideTheLimitsIsRefused(String value) {
        assertThatThrownBy(() -> new QcProperties(Duration.parse(value), BACKFILL))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage(QcProperties.INVALID_LOCK_TIMEOUT);
    }

    @ParameterizedTest
    @ValueSource(strings = {"PT0.001S", "PT30S", "PT24H"})
    void aLockTimeoutWithinTheLimitsIsAccepted(String value) {
        assertThat(new QcProperties(Duration.parse(value), BACKFILL).lockTimeout())
                .isEqualTo(Duration.parse(value));
    }

    @Test
    void invalidRetrySettingsAreRefused() {
        Duration second = Duration.ofSeconds(1);

        assertThatThrownBy(() -> new QcProperties.Backfill(true, Duration.ZERO, 1, second))
                .hasMessage(QcProperties.INVALID_RETRY);
        assertThatThrownBy(() -> new QcProperties.Backfill(true, second, 1, Duration.ZERO))
                .hasMessage(QcProperties.INVALID_RETRY);
        assertThatThrownBy(() -> new QcProperties.Backfill(true, second, 0, second))
                .hasMessage(QcProperties.INVALID_RETRY);
    }
}
