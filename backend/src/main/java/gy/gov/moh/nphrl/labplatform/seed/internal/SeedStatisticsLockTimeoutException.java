package gy.gov.moh.nphrl.labplatform.seed.internal;

/**
 * A demo-data table was not granted to the seed's {@code ANALYZE} within {@link SeedJdbc#ANALYZE_LOCK_WAIT}: another
 * session was vacuuming, analysing or altering it for too long. The seed transaction is aborted and rolls back
 * completely. The message is fixed and there is no cause, so it carries no table name or identifier.
 */
final class SeedStatisticsLockTimeoutException extends IllegalStateException {

    static final String MESSAGE = "Timed out waiting to refresh table statistics: another session was vacuuming,"
            + " analysing or altering a demo-data table for too long. The synthetic seed was rolled back; try again.";

    SeedStatisticsLockTimeoutException() {
        super(MESSAGE);
    }
}
