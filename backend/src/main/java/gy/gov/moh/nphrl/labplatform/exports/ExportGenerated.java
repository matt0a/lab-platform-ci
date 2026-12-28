package gy.gov.moh.nphrl.labplatform.exports;

import gy.gov.moh.nphrl.labplatform.shared.AuditedEvent;
import gy.gov.moh.nphrl.labplatform.shared.EventCodes;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Objects;
import java.util.UUID;

/**
 * An export file was generated completely and is about to be handed to the caller (plan S3.1). Published inside the
 * export's transaction after the last row was written, so the audit log ({@code EXPORT_CREATED}) commits with it; a
 * refused export (400, 403, 404, 422, 503) or a generation failure publishes nothing. Describes the export only: department,
 * format, period, row count and, for a Microbiology culture export (plan S3b.12), its facility filter; never any
 * content, patient code or accession number.
 *
 * @param eventId UUIDv7 of this event (audit deduplication); also identifies the export in the audit log
 * @param departmentId the exported department
 * @param format {@code csv}, {@code xlsx} or {@code pdf} (the PDF summary, plan S3.10)
 * @param preset the preset period ({@code 7d} ... {@code 90d}, {@code quarter}, {@code year}), or null for a custom
 *     range
 * @param firstDay first Guyana calendar day of the period, inclusive
 * @param lastDay last Guyana calendar day of the period, inclusive
 * @param rowCount number of data rows in the file; for a PDF summary, the results or cultures its figures cover; the
 *     file holds no rows
 * @param actorId the user who exported
 * @param occurredAt when the file was generated
 * @param cultureExport true for Microbiology's files: the culture layout (plan S3b.12) and its PDF summary (plan
 *     S3.10); false for the S3.1 results layout and a results department's PDF summary
 * @param facilityCode the facility a culture export is filtered to, or null for all facilities; always null unless
 *     {@code cultureExport} (a facility code is not a patient identifier)
 */
public record ExportGenerated(
        UUID eventId,
        UUID departmentId,
        String format,
        String preset,
        LocalDate firstDay,
        LocalDate lastDay,
        long rowCount,
        UUID actorId,
        Instant occurredAt,
        boolean cultureExport,
        String facilityCode)
        implements AuditedEvent {

    public ExportGenerated {
        Objects.requireNonNull(eventId, "eventId");
        Objects.requireNonNull(departmentId, "departmentId");
        EventCodes.requireCode(format, "format");
        EventCodes.requireCodeOrNull(preset, "preset");
        EventCodes.requireCodeOrNull(facilityCode, "facilityCode");
        Objects.requireNonNull(firstDay, "firstDay");
        Objects.requireNonNull(lastDay, "lastDay");
        Objects.requireNonNull(actorId, "actorId");
        Objects.requireNonNull(occurredAt, "occurredAt");
        if (rowCount < 0) {
            throw new IllegalArgumentException("rowCount must not be negative");
        }
        if (facilityCode != null && !cultureExport) {
            throw new IllegalArgumentException("only a culture export has a facility");
        }
    }
}
