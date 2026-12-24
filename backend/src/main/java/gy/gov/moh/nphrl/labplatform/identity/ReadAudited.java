package gy.gov.moh.nphrl.labplatform.identity;

import gy.gov.moh.nphrl.labplatform.shared.AuditedEvent;
import gy.gov.moh.nphrl.labplatform.shared.EventCodes;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * A patient-level read was served, or a lookup was refused (main-application plan, section 5d, parts (a) and (b); step
 * M4.5). Published only by {@link ReadAudit}, in a transaction of its own after the read's transaction has ended; the
 * audit log writes one row for it in that transaction ({@code AuditLog.on(ReadAudited)}), which commits before the
 * answer is written.
 *
 * <p>A flat record of ids, codes, counts, days and flags, so that the published-event rule accepts it as it stands:
 * never the accession number sent to a lookup, a patient code, a value, or the ids of the rows of a list (S4-Q8).
 *
 * <p><b>The per-kind table</b> (the table of part (a)): which components each kind requires and which must be null. The
 * constructor refuses anything else. {@code eventId}, {@code occurredAt}, {@code actorId} and {@code kind} are required
 * for every kind: a read always has the reading user as its actor (it is refused outside a user scope), so this is never
 * a system event.
 *
 * <table>
 *   <caption>Components per kind</caption>
 *   <tr><th>Kind</th><th>Required</th><th>Optional</th><th>Null</th></tr>
 *   <tr><td>{@code SAMPLE_VIEWED}, {@code RESULT_VIEWED}</td><td>{@code departmentId}, {@code entityId},
 *       {@code count} = 1</td><td>none</td><td>{@code found}, {@code testCode}, {@code resultStatus},
 *       {@code firstDay}, {@code lastDay}, {@code page}</td></tr>
 *   <tr><td>{@code SAMPLE_LOOKED_UP}</td><td>{@code found}; {@code departmentId} and {@code entityId} exactly when
 *       found</td><td>none</td><td>{@code count}, {@code testCode}, {@code resultStatus}, {@code firstDay},
 *       {@code lastDay}, {@code page}; {@code departmentId} and {@code entityId} when not found</td></tr>
 *   <tr><td>{@code RESULTS_LISTED}</td><td>{@code departmentId}, {@code count} &ge; 0, {@code page}</td>
 *       <td>{@code testCode}, {@code resultStatus}, {@code firstDay}, {@code lastDay}</td><td>{@code entityId},
 *       {@code found}</td></tr>
 * </table>
 *
 * @param eventId UUIDv7 of this event (audit deduplication)
 * @param occurredAt when the read was audited
 * @param actorId the signed-in user who read
 * @param kind what kind of read
 * @param departmentId the department of the record read, or of the listed page; null for a lookup not found
 * @param entityId the sample or result read; null for a list and for a lookup not found
 * @param count the number of records served
 * @param found whether a lookup found and answered a sample
 * @param testCode a list's test filter: a test's configured code, from the request's validated filter
 * @param resultStatus a list's status filter: {@code ENTERED} or {@code VERIFIED}
 * @param firstDay a list's first Guyana day: the day of its {@code from}
 * @param lastDay a list's last Guyana day: the day of the instant just before its exclusive {@code to}
 * @param page which page of a list
 */
public record ReadAudited(
        UUID eventId,
        Instant occurredAt,
        UUID actorId,
        ReadKind kind,
        UUID departmentId,
        UUID entityId,
        Integer count,
        Boolean found,
        String testCode,
        String resultStatus,
        LocalDate firstDay,
        LocalDate lastDay,
        ReadPage page)
        implements AuditedEvent {

    /** The two result statuses a list may be filtered by. */
    public static final Set<String> RESULT_STATUSES = Set.of("ENTERED", "VERIFIED");

    public ReadAudited {
        Objects.requireNonNull(eventId, "eventId");
        Objects.requireNonNull(occurredAt, "occurredAt");
        Objects.requireNonNull(actorId, "actorId");
        Objects.requireNonNull(kind, "kind");
        EventCodes.requireCodeOrNull(testCode, "testCode");
        EventCodes.requireCodeOrNull(resultStatus, "resultStatus");
        if (resultStatus != null && !RESULT_STATUSES.contains(resultStatus)) {
            throw new IllegalArgumentException("resultStatus must be ENTERED or VERIFIED");
        }
        switch (kind) {
            case SAMPLE_VIEWED, RESULT_VIEWED -> {
                required(departmentId, "departmentId", kind);
                required(entityId, "entityId", kind);
                required(count, "count", kind);
                if (count != 1) {
                    throw new IllegalArgumentException("count must be 1 for " + kind);
                }
                absent(found, "found", kind);
                absentListParts(testCode, resultStatus, firstDay, lastDay, page, kind);
            }
            case SAMPLE_LOOKED_UP -> {
                required(found, "found", kind);
                if (found) {
                    required(departmentId, "departmentId", kind);
                    required(entityId, "entityId", kind);
                } else {
                    absent(departmentId, "departmentId", kind);
                    absent(entityId, "entityId", kind);
                }
                absent(count, "count", kind);
                absentListParts(testCode, resultStatus, firstDay, lastDay, page, kind);
            }
            case RESULTS_LISTED -> {
                required(departmentId, "departmentId", kind);
                required(count, "count", kind);
                if (count < 0) {
                    throw new IllegalArgumentException("count must not be negative");
                }
                required(page, "page", kind);
                absent(entityId, "entityId", kind);
                absent(found, "found", kind);
            }
        }
    }

    private static void required(Object value, String component, ReadKind kind) {
        if (value == null) {
            throw new IllegalArgumentException(component + " is required for " + kind);
        }
    }

    private static void absent(Object value, String component, ReadKind kind) {
        if (value != null) {
            throw new IllegalArgumentException(component + " must be null for " + kind);
        }
    }

    private static void absentListParts(
            String testCode, String resultStatus, LocalDate firstDay, LocalDate lastDay, ReadPage page, ReadKind kind) {
        absent(testCode, "testCode", kind);
        absent(resultStatus, "resultStatus", kind);
        absent(firstDay, "firstDay", kind);
        absent(lastDay, "lastDay", kind);
        absent(page, "page", kind);
    }
}
