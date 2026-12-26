package gy.gov.moh.nphrl.labplatform.imports;

import gy.gov.moh.nphrl.labplatform.shared.AuditedEvent;
import gy.gov.moh.nphrl.labplatform.shared.EventCodes;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * An upload was recorded as a load (main-application plan 5c (j); steps S5.10h and S5.10a): staged, staged with
 * nothing to load, or refused. Published by {@code imports.internal.ImportService} inside the upload's one phase-3
 * transaction, so its audit row ({@code IMPORT_BATCH_STAGED}, category {@code CHANGE}) commits with the load or not at
 * all. A request refused before it changed anything (400, 403, 404, 409, 411, 413, 415) publishes nothing.
 *
 * <p>Ids, codes and counts only: never a cell, a header, the file's name, its hash, an accession number, a patient
 * code or a value ({@code PublishedEventsArchitectureTest}; the privacy review of unit S5-U3, point 7).
 *
 * @param eventId UUIDv7 of this event (audit deduplication)
 * @param occurredAt when the load was created (its {@code created_at})
 * @param actorId the person who uploaded the file
 * @param batchId the load
 * @param departmentId the load's department
 * @param testCode the profile's test code, from configuration (a code)
 * @param outcome the state the load was created in
 * @param refusalCode the reader's refusal code or {@code SAME_FILE} (a code from a fixed set); null unless
 *     {@link ImportStageOutcome#REFUSED}
 * @param newRows rows classified {@code NEW}; zero for a refused file
 * @param sameRows rows classified {@code SAME}; zero for a refused file
 * @param differentRows rows classified {@code DIFFERENT}; zero for a refused file
 * @param invalidRows rows classified {@code INVALID}; zero for a refused file
 */
public record ImportBatchStaged(
        UUID eventId,
        Instant occurredAt,
        UUID actorId,
        UUID batchId,
        UUID departmentId,
        String testCode,
        ImportStageOutcome outcome,
        String refusalCode,
        int newRows,
        int sameRows,
        int differentRows,
        int invalidRows)
        implements AuditedEvent {

    public ImportBatchStaged {
        Objects.requireNonNull(eventId, "eventId");
        Objects.requireNonNull(occurredAt, "occurredAt");
        Objects.requireNonNull(actorId, "actorId");
        Objects.requireNonNull(batchId, "batchId");
        Objects.requireNonNull(departmentId, "departmentId");
        EventCodes.requireCode(testCode, "testCode");
        Objects.requireNonNull(outcome, "outcome");
        EventCodes.requireCodeOrNull(refusalCode, "refusalCode");
        if ((outcome == ImportStageOutcome.REFUSED) != (refusalCode != null)) {
            throw new IllegalArgumentException("a refusal code comes with REFUSED, and only with it");
        }
        if (newRows < 0 || sameRows < 0 || differentRows < 0 || invalidRows < 0) {
            throw new IllegalArgumentException("a count must not be negative");
        }
        if (outcome == ImportStageOutcome.REFUSED && newRows + sameRows + differentRows + invalidRows != 0) {
            throw new IllegalArgumentException("a refused file has no rows");
        }
        if (outcome == ImportStageOutcome.STAGED && newRows == 0) {
            throw new IllegalArgumentException("a staged load has at least one NEW row");
        }
        if (outcome == ImportStageOutcome.NOTHING_TO_LOAD && newRows != 0) {
            throw new IllegalArgumentException("a load with nothing to load has no NEW row");
        }
    }
}
