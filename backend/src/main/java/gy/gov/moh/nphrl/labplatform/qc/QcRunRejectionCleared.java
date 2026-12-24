package gy.gov.moh.nphrl.labplatform.qc;

import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * A QC run stopped being rejected (plan S2.6a, deferred from the S2.3b privacy review): its derived status was
 * {@code REJECTED} and an evaluation derived {@code WARNING} or {@code ACCEPTED}, because a later-entered or
 * re-evaluated reading changed the pattern. Published whatever the run's review state; the review life cycle itself is
 * unchanged (an OPEN review returns to NONE, a CLOSED one stays CLOSED). Audited like the other QC events so the
 * clearing of a rejection is never silent. Stage 3 alerts never notify on it. Carries ids and status codes only.
 *
 * @param eventId UUIDv7 of this event (audit deduplication)
 * @param runId the QC run
 * @param previousStatus always {@code REJECTED}
 * @param newStatus {@code WARNING} or {@code ACCEPTED}
 * @param origin whether a newly entered reading or stored history led to this change
 */
public record QcRunRejectionCleared(
        UUID eventId, UUID departmentId, UUID runId, String previousStatus, String newStatus, QcEventOrigin origin) {

    /** The only status a run can be cleared from. */
    public static final String REJECTED = "REJECTED";

    /** The statuses a cleared run can have. */
    public static final Set<String> CLEARED_STATUSES = Set.of("WARNING", "ACCEPTED");

    public QcRunRejectionCleared {
        Objects.requireNonNull(eventId, "eventId");
        Objects.requireNonNull(departmentId, "departmentId");
        Objects.requireNonNull(runId, "runId");
        Objects.requireNonNull(origin, "origin");
        if (!REJECTED.equals(previousStatus)) {
            throw new IllegalArgumentException("previousStatus must be REJECTED");
        }
        if (newStatus == null || !CLEARED_STATUSES.contains(newStatus)) {
            throw new IllegalArgumentException("newStatus must be WARNING or ACCEPTED");
        }
    }
}
