package gy.gov.moh.nphrl.labplatform.results;

import gy.gov.moh.nphrl.labplatform.shared.AuditedEvent;
import gy.gov.moh.nphrl.labplatform.shared.EventCodes;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * A result was entered (plan §2.2: {@code results} publishes it; the audit log records it in the same transaction,
 * stage 2 rollups recompute the key {@code (departmentId, testDefinitionId, Guyana day of receivedAt)}). Carries no
 * patient identifier and no result value: no patient code, no accession number.
 *
 * @param eventId UUIDv7 of this event (audit deduplication)
 * @param formSchemaVersion the form version the result was entered on
 * @param flags abnormal flag names, e.g. {@code HIGH}; empty when none
 * @param receivedAt when the sample was received (the rollup day)
 * @param actorId the user who entered it
 * @param occurredAt when it was entered (and, in the MVP, released)
 */
public record ResultRecorded(
        UUID eventId,
        UUID resultId,
        UUID departmentId,
        UUID testDefinitionId,
        UUID sampleId,
        int formSchemaVersion,
        List<String> flags,
        Instant receivedAt,
        UUID actorId,
        Instant occurredAt)
        implements AuditedEvent {

    public ResultRecorded {
        Objects.requireNonNull(eventId, "eventId");
        Objects.requireNonNull(resultId, "resultId");
        Objects.requireNonNull(departmentId, "departmentId");
        Objects.requireNonNull(testDefinitionId, "testDefinitionId");
        Objects.requireNonNull(sampleId, "sampleId");
        flags = EventCodes.requireCodes(List.copyOf(flags), "flags");
        Objects.requireNonNull(receivedAt, "receivedAt");
        Objects.requireNonNull(actorId, "actorId");
        Objects.requireNonNull(occurredAt, "occurredAt");
    }
}
