package gy.gov.moh.nphrl.labplatform.qc.internal;

import java.time.Instant;
import java.util.UUID;

/**
 * A lot's period of use as stored now (Codex review of S2.6a): read as plain values, never from a lot entity the
 * persistence context may hold from before the per-test lock, because {@code valid_to} is the one column of a lot
 * that changes (when the lot is retired).
 *
 * @param validTo exclusive end; null while the lot is still in use
 */
record QcLotPeriod(UUID lotId, Instant validFrom, Instant validTo) {

    /** {@code valid_from <= at < valid_to}. */
    boolean inUseAt(Instant at) {
        return !at.isBefore(validFrom) && (validTo == null || at.isBefore(validTo));
    }
}
