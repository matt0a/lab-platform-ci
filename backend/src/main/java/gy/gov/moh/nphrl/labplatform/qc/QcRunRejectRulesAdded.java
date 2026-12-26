package gy.gov.moh.nphrl.labplatform.qc;

import gy.gov.moh.nphrl.labplatform.shared.EventCodes;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * A QC run gained reject rules it did not have (plan S2.3b). Published only for the rules that are new to the run, so
 * a second rule found later is a second event, and an evaluation that finds nothing new publishes nothing. Stage 3
 * alerts dedupe on {@code (rule, runId)}. Carries ids and rule codes only.
 *
 * @param eventId UUIDv7 of this event (audit deduplication)
 * @param runId the QC run
 * @param newRuleCodes the reject rules new to the run, e.g. {@code 1-3s}; never empty
 * @param origin whether a newly entered reading or stored history led to this finding
 */
public record QcRunRejectRulesAdded(
        UUID eventId, UUID departmentId, UUID runId, List<String> newRuleCodes, QcEventOrigin origin) {

    public QcRunRejectRulesAdded {
        Objects.requireNonNull(eventId, "eventId");
        Objects.requireNonNull(departmentId, "departmentId");
        Objects.requireNonNull(runId, "runId");
        Objects.requireNonNull(origin, "origin");
        newRuleCodes = EventCodes.requireCodes(List.copyOf(newRuleCodes), "newRuleCodes");
        if (newRuleCodes.isEmpty()) {
            throw new IllegalArgumentException("newRuleCodes must not be empty");
        }
    }
}
