package gy.gov.moh.nphrl.labplatform.accessioning;

import gy.gov.moh.nphrl.labplatform.shared.AuditedEvent;
import gy.gov.moh.nphrl.labplatform.shared.EventCodes;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * A sample was registered (plan §2.2: {@code accessioning} publishes it). Published inside the registering
 * transaction; the audit log records it in the same transaction. Carries no patient identifier: no patient code
 * and no accession number.
 *
 * @param eventId UUIDv7 of this event (audit deduplication)
 * @param sampleId the new sample
 * @param departmentId the registering department
 * @param patientId the coded patient (created or reused)
 * @param patientCreated true if the registration created the coded patient
 * @param priority {@code ROUTINE} or {@code URGENT}
 * @param receivedAt when the laboratory received the sample
 * @param actorId the user who registered it
 * @param occurredAt when it was registered
 */
public record SampleRegistered(
        UUID eventId,
        UUID sampleId,
        UUID departmentId,
        UUID patientId,
        boolean patientCreated,
        String priority,
        Instant receivedAt,
        UUID actorId,
        Instant occurredAt)
        implements AuditedEvent {

    public SampleRegistered {
        Objects.requireNonNull(eventId, "eventId");
        Objects.requireNonNull(sampleId, "sampleId");
        Objects.requireNonNull(departmentId, "departmentId");
        Objects.requireNonNull(patientId, "patientId");
        EventCodes.requireCode(priority, "priority");
        Objects.requireNonNull(receivedAt, "receivedAt");
        Objects.requireNonNull(actorId, "actorId");
        Objects.requireNonNull(occurredAt, "occurredAt");
    }
}
