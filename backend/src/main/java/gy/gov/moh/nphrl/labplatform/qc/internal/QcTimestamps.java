package gy.gov.moh.nphrl.labplatform.qc.internal;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

/**
 * QC timestamps at the precision PostgreSQL stores ({@code timestamptz}: microseconds). The QC entities apply this
 * to every time they hold, so a managed entity and the same row reloaded always agree. Readings are ordered by
 * {@code (measured_at, id)}: a reading evaluated with finer precision than it is stored with could change places
 * once reloaded, and re-evaluating with no new data would then move rules, run statuses and reviews.
 *
 * <p>Truncated like every other application timestamp (S1.8). Left to itself, the PostgreSQL driver would round.
 */
final class QcTimestamps {

    private QcTimestamps() {}

    static Instant atDatabasePrecision(Instant instant) {
        return instant.truncatedTo(ChronoUnit.MICROS);
    }
}
