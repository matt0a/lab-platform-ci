package gy.gov.moh.nphrl.labplatform.seed.internal;

/**
 * A per-test QC lock was not granted to the seed within {@code labplatform.qc.lock-timeout} (plan S2.3b review). The
 * seed transaction is aborted and rolls back completely. The message is fixed and there is no cause, so it can carry
 * no identifier.
 */
final class SeedLockTimeoutException extends IllegalStateException {

    static final String MESSAGE = "Timed out waiting for a QC test lock: another QC task held it for too long."
            + " The synthetic seed was rolled back; try again.";

    SeedLockTimeoutException() {
        super(MESSAGE);
    }
}
