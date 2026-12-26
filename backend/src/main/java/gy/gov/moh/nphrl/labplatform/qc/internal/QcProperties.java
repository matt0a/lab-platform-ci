package gy.gov.moh.nphrl.labplatform.qc.internal;

import gy.gov.moh.nphrl.labplatform.shared.BoundedLockWaits;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Settings of the QC module (plan S2.3b). Invalid values fail startup with a fixed message.
 *
 * @param lockTimeout the longest a single wait for a per-test QC lock may take ({@code labplatform.qc.lock-timeout}).
 *     An evaluation holds the lock for milliseconds, so this is only reached when something is stuck. Between 1
 *     millisecond and 24 hours: a wait is always bounded.
 * @param backfill the startup backfill
 */
@ConfigurationProperties("labplatform.qc")
record QcProperties(
        @DefaultValue(QcProperties.DEFAULT_LOCK_TIMEOUT) Duration lockTimeout,
        @DefaultValue Backfill backfill) {

    /** The default from {@code shared.BoundedLockWaits}, its one place (main-application plan M3.11a, Errata G4). */
    static final String DEFAULT_LOCK_TIMEOUT = BoundedLockWaits.QC_LOCK_TIMEOUT_DEFAULT;

    static final String INVALID_LOCK_TIMEOUT =
            "labplatform.qc.lock-timeout must be between 1 millisecond and 24 hours.";

    static final String INVALID_RETRY =
            "labplatform.qc.backfill retry delays must be positive and max-attempts must be at least 1.";

    private static final Duration LONGEST_LOCK_TIMEOUT = Duration.ofHours(24);

    QcProperties {
        if (lockTimeout == null) {
            lockTimeout = Duration.parse(DEFAULT_LOCK_TIMEOUT);
        }
        if (lockTimeout.toMillis() < 1 || lockTimeout.compareTo(LONGEST_LOCK_TIMEOUT) > 0) {
            throw new IllegalArgumentException(INVALID_LOCK_TIMEOUT);
        }
        if (backfill == null) {
            backfill = new Backfill(true, null, Backfill.DEFAULT_MAX_ATTEMPTS, null);
        }
    }

    /**
     * @param enabled whether the backfill runs; only the {@code ci} profile may switch it off
     * @param retryDelay wait before a pass with failed tests is repeated
     * @param maxAttempts passes tried before the state becomes {@code FAILED}
     * @param exhaustedRetryDelay wait between the further passes after that
     */
    record Backfill(
            @DefaultValue("true") boolean enabled,
            @DefaultValue(Backfill.DEFAULT_RETRY_DELAY) Duration retryDelay,
            @DefaultValue("5") int maxAttempts,

            @DefaultValue(Backfill.DEFAULT_EXHAUSTED_RETRY_DELAY)
            Duration exhaustedRetryDelay) {

        static final String DEFAULT_RETRY_DELAY = "PT30S";
        static final String DEFAULT_EXHAUSTED_RETRY_DELAY = "PT5M";
        static final int DEFAULT_MAX_ATTEMPTS = 5;

        Backfill {
            if (retryDelay == null) {
                retryDelay = Duration.parse(DEFAULT_RETRY_DELAY);
            }
            if (exhaustedRetryDelay == null) {
                exhaustedRetryDelay = Duration.parse(DEFAULT_EXHAUSTED_RETRY_DELAY);
            }
            if (retryDelay.toMillis() < 1 || exhaustedRetryDelay.toMillis() < 1 || maxAttempts < 1) {
                throw new IllegalArgumentException(INVALID_RETRY);
            }
        }
    }
}
