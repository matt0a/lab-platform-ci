package gy.gov.moh.nphrl.labplatform.identity.internal;

import java.time.Instant;

/**
 * One session as the check reads it on its own connection (main-application plan M3.10a): what {@code stillValid}
 * decides on. The binding is masked in {@code toString()} (section 5a (c): never in a log).
 *
 * @param endedAt null while the session is live
 * @param userActive the user's {@code enabled} flag (from M3.14 a column generated from {@code status})
 */
record SessionCheckRow(
        String binding, Instant idleDeadline, Instant absoluteDeadline, Instant endedAt, boolean userActive) {

    @Override
    public String toString() {
        return "SessionCheckRow[binding=******, idleDeadline=" + idleDeadline + ", absoluteDeadline=" + absoluteDeadline
                + ", endedAt=" + endedAt + ", userActive=" + userActive + "]";
    }
}
