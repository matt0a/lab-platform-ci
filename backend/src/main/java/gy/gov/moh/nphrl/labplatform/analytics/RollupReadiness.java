package gy.gov.moh.nphrl.labplatform.analytics;

import java.time.Duration;

/**
 * Whether the daily rollups are complete (plan S2.4a). Until the initial build at startup has finished, and while a
 * full rebuild runs (after seeding, or {@code --labplatform.rollups.rebuild=full}), they are not: the readiness health
 * group reports {@code rollups: OUT_OF_SERVICE}, and every endpoint that reads rollups (the metric endpoints of step
 * S2.5) calls {@link #requireReady()} first, which answers 503 "Statistics are being prepared" with
 * {@code Retry-After}.
 *
 * <p>The nightly rebuild of the last 90 days and single-key recomputes do not affect readiness: each key is replaced
 * atomically, so readers never see a half-built key.
 */
public interface RollupReadiness {

    /** Suggested client wait while the rollups are being built. */
    Duration RETRY_AFTER = Duration.ofSeconds(10);

    /** True once the rollups are complete. */
    boolean isReady();

    /**
     * @throws StatisticsPreparingException (503, {@code Retry-After}) while the rollups are being built
     */
    default void requireReady() {
        if (!isReady()) {
            throw new StatisticsPreparingException(RETRY_AFTER);
        }
    }
}
