package gy.gov.moh.nphrl.labplatform.analytics.internal;

/**
 * A rollup lock was not granted within {@code labplatform.rollups.lock-timeout}. The surrounding transaction is aborted:
 * a build counts the key as failed and retries it, and a seed that was invalidating the markers rolls back completely.
 * The message is fixed and there is no cause, so it can carry no identifier.
 */
final class RollupLockTimeoutException extends IllegalStateException {

    static final String MESSAGE = "Timed out waiting for a daily rollup lock: another rollup task held it for too long."
            + " This transaction was rolled back; try again.";

    RollupLockTimeoutException() {
        super(MESSAGE);
    }
}
