package gy.gov.moh.nphrl.labplatform.qc;

import java.time.Duration;

/**
 * Whether stored QC readings can be trusted (plan S2.3b). A seeded run starts as ACCEPTED, so before the backfill has
 * evaluated it, it looks like a pass. Until the state is {@link QcPreparationState#READY} the readiness health group
 * reports {@code qcBackfill: OUT_OF_SERVICE}, and every endpoint that reads QC evaluations (S2.6a, S2.6b) calls
 * {@link #requireReady()} first, which answers 503 "QC results are being prepared" with {@code Retry-After}.
 */
public interface QcReadiness {

    /** Suggested client wait while the readings are being evaluated. */
    Duration RETRY_AFTER = Duration.ofSeconds(10);

    /** The current preparation state. */
    QcPreparationState state();

    /** True once every stored reading has been evaluated. */
    default boolean isReady() {
        return state() == QcPreparationState.READY;
    }

    /**
     * @throws QcPreparingException (503, {@code Retry-After}) unless every stored reading has been evaluated
     */
    default void requireReady() {
        if (!isReady()) {
            throw new QcPreparingException(RETRY_AFTER);
        }
    }
}
