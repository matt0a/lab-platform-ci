package gy.gov.moh.nphrl.labplatform.seed.internal;

/**
 * A day's accession counter row was not granted to the seed within {@code labplatform.entry.lock-timeout} (plan S2.14,
 * Codex review round 1): a sample registration held it for too long. The seed transaction is aborted and rolls back
 * completely (its rows and every counter it had raised). The message is fixed and there is no cause, so it carries no
 * day, accession number or other identifier.
 */
final class SeedCounterLockTimeoutException extends IllegalStateException {

    static final String MESSAGE = "Timed out waiting for an accession counter: a sample registration held it for too"
            + " long. The synthetic seed was rolled back; try again.";

    SeedCounterLockTimeoutException() {
        super(MESSAGE);
    }
}
