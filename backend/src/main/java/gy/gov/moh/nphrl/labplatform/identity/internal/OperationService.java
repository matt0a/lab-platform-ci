package gy.gov.moh.nphrl.labplatform.identity.internal;

import gy.gov.moh.nphrl.labplatform.identity.AccessContext;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.DepartmentDirectory;
import gy.gov.moh.nphrl.labplatform.identity.DepartmentDirectory.Department;
import gy.gov.moh.nphrl.labplatform.identity.OperationKind;
import gy.gov.moh.nphrl.labplatform.shared.Problems;
import gy.gov.moh.nphrl.labplatform.shared.UuidV7;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.ErrorResponseException;

/**
 * Server-issued operation keys (plan step S1.13b): issue, read, list, heartbeat, abandon and acknowledge, and the later
 * saves of a cancelled save.
 *
 * <p><b>Access rule</b> for every operation (get, list, heartbeat, abandon, acknowledge, later saves): it must be the
 * caller's own, and the caller must hold the kind's create permission ({@code SAMPLE_REGISTER}, {@code RESULT_ENTER},
 * {@code QC_ENTER} or {@code QC_CORRECTIVE_ACTION}) in the operation's department <em>now</em>. Otherwise it is
 * unknown: get, heartbeat, abandon, acknowledge and the later saves answer the same fixed 404 as for a key that does
 * not exist, and the list leaves it out. Nothing about it is changed.
 *
 * <p><b>Issuing</b> needs the kind's create permission in the department (403 otherwise, the same for a department
 * that does not exist) and is serialised per user, department and kind; it is refused (409) while an earlier
 * operation of that triple is ISSUED, or resolved but not acknowledged.
 *
 * <p><b>Locks:</b> abandon and acknowledge lock the operation row first ({@link OperationStore#lockOwn}), the same
 * first lock a create takes, so they wait for a create in flight on the key and then see its outcome.
 *
 * <p><b>The lease</b> (main-application plan M1.5a, D158): issuing a key starts its lease ({@link #LEASE}) in the same
 * transaction; the window that holds the save renews it with {@link #heartbeat} while it is trying the save. An
 * operation is shown {@code active} while it is ISSUED and its lease has not lapsed, on the database's clock. The
 * heartbeat looks the operation up without a lock (as {@link #get}) and locks only the lease row, so it lands while a
 * create holds the operation row.
 *
 * <p><b>After a cancelled save</b> (main-application plan M1.6a, D166): {@link #laterSaves} lists what the caller saved
 * since a cancelled save was started, and {@link #listRecentlyAbandoned} the caller's cancelled saves of one kind from
 * the last {@link #RECENT_ABANDON_WINDOW}, so a form can ask before a save that may repeat one already made. Both are
 * read-only, show only the caller's own operations and read with JPQL, so the department filter applies.
 */
@Service
class OperationService {

    /** How long a lease lasts after the issue or the latest heartbeat (the frontend heartbeats every 5 s). */
    static final Duration LEASE = Duration.ofSeconds(20);

    /**
     * How long after its abandon an operation is listed as recently abandoned (main-application plan M1.6a, D166),
     * measured from {@code resolved_at} on the server's clock.
     */
    static final Duration RECENT_ABANDON_WINDOW = Duration.ofMinutes(30);

    /** At most this many recently abandoned operations are listed (oldest first). */
    static final int RECENT_ABANDONED_LISTED = 20;

    /** At most this many later saves are shown; one more is read to tell whether there are more. */
    static final int LATER_SAVES_SHOWN = 5;

    static final String NOT_FOUND = "No save with this key is available to you.";
    static final String NOT_PERMITTED = "Not permitted in this department.";
    static final String DEPARTMENT_NOT_FOUND = "Department not found.";
    static final String UNRESOLVED_TITLE = "Previous save not finished";
    static final String UNRESOLVED_DETAIL = "Finish or check the previous save first.";
    static final String STILL_OPEN_TITLE = "Save not finished";
    static final String STILL_OPEN_DETAIL =
            "This save has no outcome yet. Retry it with the same key, or cancel it, before acknowledging it.";
    static final String NOT_CANCELLED_TITLE = "Save not cancelled";
    static final String NOT_CANCELLED_DETAIL = "Only a save that was cancelled has later saves to show.";

    private final OperationStore store;
    private final OperationRecordRepository operations;
    private final IdempotencyRecordRepository records;
    private final DepartmentDirectory directory;
    private final Clock clock = Clock.systemUTC();

    OperationService(
            OperationStore store,
            OperationRecordRepository operations,
            IdempotencyRecordRepository records,
            DepartmentDirectory directory) {
        this.store = store;
        this.operations = operations;
        this.records = records;
        this.directory = directory;
    }

    /**
     * A new key for the caller's next save of {@code kind} in {@code departmentCode}.
     *
     * @throws AccessDeniedException 403 without the kind's create permission there (or for an unknown department)
     * @throws ErrorResponseException 409 while an earlier operation of the same department and kind is unresolved
     */
    @Transactional
    public OperationView issue(OperationKind kind, String departmentCode) {
        AccessContext access = AccessContextHolder.require();
        UUID userId = access.userId().orElseThrow(() -> new AccessDeniedException(NOT_PERMITTED));
        Department department = directory.findAll().stream()
                .filter(candidate -> candidate.code().equals(departmentCode))
                .filter(candidate -> access.hasPermission(candidate.id(), kind.permission()))
                .findFirst()
                .orElseThrow(() -> new AccessDeniedException(NOT_PERMITTED));
        store.lockIssuing(userId, department.id(), kind);
        if (operations.existsUnresolved(userId, department.id(), kind)) {
            throw Problems.conflict(UNRESOLVED_TITLE, UNRESOLVED_DETAIL);
        }
        OperationRecord operation =
                operations.saveAndFlush(new OperationRecord(UuidV7.next(), userId, department.id(), kind, now()));
        store.startLease(userId, department.id(), operation.getId(), LEASE);
        return view(operation, department.code(), access);
    }

    /** The caller's operation {@code key}, if it is available to them (404 otherwise). */
    @Transactional(readOnly = true)
    public OperationView get(String key) {
        AccessContext access = AccessContextHolder.require();
        OperationRecord operation = findAvailable(key, access);
        return view(operation, departmentCode(operation.getDepartmentId()), access);
    }

    /**
     * The heartbeat of the window that holds the save of {@code key}: renews its lease to {@link #LEASE} from now
     * (never shortening it) while the operation is ISSUED; a resolved operation is left as it is. The same lookup and
     * access rule as {@link #get} (404 otherwise, nothing changed). Takes no lock on the operation row.
     */
    @Transactional
    public void heartbeat(String key) {
        AccessContext access = AccessContextHolder.require();
        OperationRecord operation = findAvailable(key, access);
        // COMPLETED and ABANDONED are final, so a resolved operation needs no lease statement. For an ISSUED one the
        // renewal checks the status again, after locking the lease row, in a statement of its own.
        if (operation.getStatus() == OperationRecord.Status.ISSUED) {
            store.renewLease(operation.getUserId(), operation.getDepartmentId(), operation.getId(), LEASE);
        }
    }

    /**
     * The caller's operation {@code key}, read without a lock, if it is theirs and available to them.
     *
     * @throws ErrorResponseException the fixed 404 otherwise
     */
    private OperationRecord findAvailable(String key, AccessContext access) {
        UUID userId = access.userId().orElseThrow(OperationService::notFound);
        return parseKey(key)
                .flatMap(operations::findById)
                .filter(found -> found.getUserId().equals(userId))
                .filter(found -> available(found.getDepartmentId(), found.getKind(), access))
                .orElseThrow(OperationService::notFound);
    }

    /**
     * The caller's unresolved operations in {@code departmentCode} (ISSUED, or resolved and not acknowledged), oldest
     * first, without an age cutoff; those of a kind the caller may no longer create there are left out.
     *
     * @throws ErrorResponseException 404 for a department the caller cannot see (the same as for an unknown one)
     * @throws AccessDeniedException 403 for a restricted department withheld from the caller's all-departments grant
     *     (S3b.1)
     */
    @Transactional(readOnly = true)
    public List<OperationView> listUnresolved(String departmentCode) {
        AccessContext access = AccessContextHolder.require();
        UUID userId = access.userId().orElseThrow(() -> Problems.notFound(DEPARTMENT_NOT_FOUND));
        Department department = listedDepartment(departmentCode, access);
        return operations.findUnresolved(userId, department.id()).stream()
                .filter(operation -> available(operation.getDepartmentId(), operation.getKind(), access))
                .map(operation -> view(operation, department.code(), access))
                .toList();
    }

    /**
     * The caller's recently abandoned operations of {@code kind} in {@code departmentCode} (main-application plan
     * M1.6a, D166): ABANDONED, acknowledged or not, with {@code resolved_at} within {@link #RECENT_ABANDON_WINDOW} of
     * the server's clock, oldest first, at most {@link #RECENT_ABANDONED_LISTED}. The list is per kind, so abandoned
     * operations of another kind cannot push these out of it.
     *
     * @throws ErrorResponseException 404 for a department the caller cannot see, and the same 404 for a kind the caller
     *     may not create there now
     * @throws AccessDeniedException 403 for a restricted department withheld from the caller's all-departments grant
     */
    @Transactional(readOnly = true)
    public List<OperationView> listRecentlyAbandoned(String departmentCode, OperationKind kind) {
        AccessContext access = AccessContextHolder.require();
        UUID userId = access.userId().orElseThrow(() -> Problems.notFound(DEPARTMENT_NOT_FOUND));
        Department department = listedDepartment(departmentCode, access);
        if (!available(department.id(), kind, access)) {
            // The answer of today's list for a department the caller cannot use (the same body).
            throw Problems.notFound(DEPARTMENT_NOT_FOUND);
        }
        Instant since = now().minus(RECENT_ABANDON_WINDOW);
        return operations.findRecentlyAbandoned(userId, department.id(), kind, since, RECENT_ABANDONED_LISTED).stream()
                .map(operation -> view(operation, department.code(), access))
                .toList();
    }

    /**
     * What the caller has saved since the cancelled save {@code key} was started (main-application plan M1.6a, D166):
     * read-only. The operation must be available to the caller ({@code findAvailable}, the fixed 404 otherwise) and
     * ABANDONED, acknowledged or not (409 otherwise, nothing changed). The later saves are the COMPLETED operations of
     * the operation's own user, department and kind, never taken from the request, issued at or after it, oldest
     * first: at most {@link #LATER_SAVES_SHOWN}, with {@code more} when there is another. Each is its
     * {@code resolved_at} and its record, which is given only with the kind's read permission in the department.
     */
    @Transactional(readOnly = true)
    public LaterSaves laterSaves(String key) {
        AccessContext access = AccessContextHolder.require();
        OperationRecord operation = findAvailable(key, access);
        if (operation.getStatus() != OperationRecord.Status.ABANDONED) {
            throw Problems.conflict(NOT_CANCELLED_TITLE, NOT_CANCELLED_DETAIL);
        }
        List<OperationRecord> later = operations.findLaterCompleted(operation, LATER_SAVES_SHOWN + 1);
        boolean readable = access.hasPermission(
                operation.getDepartmentId(), operation.getKind().readPermission());
        List<LaterSave> saves = later.stream()
                .limit(LATER_SAVES_SHOWN)
                .map(save -> new LaterSave(save.getResolvedAt(), readable ? resource(save) : null))
                .toList();
        return new LaterSaves(saves, later.size() > LATER_SAVES_SHOWN);
    }

    /**
     * The department of a list request, if the caller can see it.
     *
     * @throws ErrorResponseException 404 for a department the caller cannot see (the same as for an unknown one)
     * @throws AccessDeniedException 403 for a restricted department withheld from the caller's all-departments grant
     */
    private Department listedDepartment(String departmentCode, AccessContext access) {
        Department department = directory.findAll().stream()
                .filter(candidate -> candidate.code().equals(departmentCode))
                .filter(candidate -> access.knowsDepartment(candidate.id()))
                .findFirst()
                .orElseThrow(() -> Problems.notFound(DEPARTMENT_NOT_FOUND));
        if (!access.canSeeDepartment(department.id())) {
            // A restricted department withheld from the caller's all-departments grant (S3b.1).
            throw new AccessDeniedException(NOT_PERMITTED);
        }
        return department;
    }

    /**
     * Cancels the caller's operation {@code key} if no create committed under it: ISSUED becomes ABANDONED (final);
     * COMPLETED and ABANDONED stay as they are. Waits for a create in flight on the key. Idempotent.
     *
     * <p>With {@code ifInactive} (main-application plan M1.5b, D158), an ISSUED operation whose lease is still active
     * (the window holding it is still trying it) is left as it is and answered ISSUED and active. The decision is taken
     * in this one transaction: first the operation row is locked ({@link OperationStore#lockOwn}, so a create in
     * progress is waited for), then, for an ISSUED operation, its lease row ({@link OperationStore#lockLease}, so a
     * heartbeat cannot interleave), and only then, in a statement of its own, the lease is compared with the database
     * clock ({@link OperationStore#leaseActive}). Both locks are kept until the transaction ends: a heartbeat that
     * arrives meanwhile waits for the lease row and then renews only if the operation is still ISSUED.
     */
    @Transactional
    public OperationView abandon(String key, boolean ifInactive) {
        AccessContext access = AccessContextHolder.require();
        OperationRecord operation = lockedAvailable(key, access);
        String departmentCode = departmentCode(operation.getDepartmentId());
        if (ifInactive && operation.getStatus() == OperationRecord.Status.ISSUED) {
            UUID userId = operation.getUserId();
            UUID departmentId = operation.getDepartmentId();
            // No lease row (an operation issued before V35) counts as lapsed: abandoned as before.
            if (store.lockLease(userId, departmentId, operation.getId())
                    && store.leaseActive(userId, departmentId, operation.getId())) {
                return view(operation, departmentCode, access, true);
            }
        }
        operation.abandon(now());
        return view(operations.saveAndFlush(operation), departmentCode, access);
    }

    /**
     * Records that the caller has seen the outcome of operation {@code key}, so a new key of its department and kind
     * can be issued. Only for a COMPLETED or ABANDONED operation (409 while ISSUED). Idempotent.
     */
    @Transactional
    public OperationView acknowledge(String key) {
        AccessContext access = AccessContextHolder.require();
        OperationRecord operation = lockedAvailable(key, access);
        if (operation.getStatus() == OperationRecord.Status.ISSUED) {
            throw Problems.conflict(STILL_OPEN_TITLE, STILL_OPEN_DETAIL);
        }
        operation.acknowledge(now());
        return view(operations.saveAndFlush(operation), departmentCode(operation.getDepartmentId()), access);
    }

    /**
     * Locks the caller's operation row (the first lock, as in a create) and loads it, if available to the caller.
     *
     * @throws ErrorResponseException the fixed 404 otherwise
     */
    private OperationRecord lockedAvailable(String key, AccessContext access) {
        UUID userId = access.userId().orElseThrow(OperationService::notFound);
        UUID id = parseKey(key).orElseThrow(OperationService::notFound);
        OperationStore.Locked locked = store.lockOwn(userId, id)
                .filter(found -> available(found.departmentId(), found.kind(), access))
                .orElseThrow(OperationService::notFound);
        // Visible: the create permission there implies the department is visible to the filter.
        return operations
                .findById(locked.id())
                .orElseThrow(() -> new IllegalStateException("A locked operation is not visible in its department."));
    }

    /** The operations access rule: the kind's create permission in the department, now. */
    static boolean available(UUID departmentId, OperationKind kind, AccessContext access) {
        return access.hasPermission(departmentId, kind.permission());
    }

    private OperationView view(OperationRecord operation, String departmentCode, AccessContext access) {
        // Active: ISSUED and its lease not lapsed (the database's clock); a resolved operation is never active.
        boolean active = operation.getStatus() == OperationRecord.Status.ISSUED
                && store.leaseActive(operation.getUserId(), operation.getDepartmentId(), operation.getId());
        return view(operation, departmentCode, access, active);
    }

    /** The view with {@code active} as already decided (the conditional abandon's own comparison). */
    private OperationView view(OperationRecord operation, String departmentCode, AccessContext access, boolean active) {
        Integer statusCode = null;
        OperationView.Resource resource = null;
        if (operation.getStatus() == OperationRecord.Status.COMPLETED) {
            statusCode = records.findById(operation.getIdempotencyRecordId())
                    .map(IdempotencyRecord::getStatusCode)
                    .orElseThrow(() -> new IllegalStateException("A completed operation without its stored response."));
            // The link is given only if the caller may open the record: RESULT_READ for a sample or result,
            // QC_READ for a QC run.
            if (access.hasPermission(
                    operation.getDepartmentId(), operation.getKind().readPermission())) {
                resource = resource(operation);
            }
        }
        return new OperationView(
                operation.getId(),
                operation.getKind().code(),
                departmentCode,
                operation.getStatus().name(),
                active,
                operation.getIssuedAt(),
                operation.getResolvedAt(),
                operation.getAcknowledgedAt(),
                statusCode,
                resource);
    }

    /** The record a COMPLETED operation created; the caller checks the read permission first. */
    private static OperationView.Resource resource(OperationRecord operation) {
        return new OperationView.Resource(
                operation.getKind().code(),
                operation.getResourceId(),
                operation.getKind().resourcePath(operation.getResourceId()));
    }

    private String departmentCode(UUID departmentId) {
        return directory.findAll().stream()
                .filter(department -> department.id().equals(departmentId))
                .map(Department::code)
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("An operation of an unknown department."));
    }

    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }

    static ErrorResponseException notFound() {
        return Problems.notFound(NOT_FOUND);
    }

    static Optional<UUID> parseKey(String key) {
        if (key == null || key.length() != 36) {
            return Optional.empty();
        }
        try {
            return Optional.of(UUID.fromString(key));
        } catch (IllegalArgumentException notAUuid) {
            return Optional.empty();
        }
    }
}
