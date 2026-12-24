package gy.gov.moh.nphrl.labplatform.identity.internal;

import gy.gov.moh.nphrl.labplatform.identity.AccessContext;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.IdempotentCreates;
import gy.gov.moh.nphrl.labplatform.identity.OperationKind;
import gy.gov.moh.nphrl.labplatform.identity.Permission;
import gy.gov.moh.nphrl.labplatform.shared.Problems;
import gy.gov.moh.nphrl.labplatform.shared.UuidV7;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@link IdempotentCreates}: see the interface for the contract, including the lock order (operation row, then the
 * idempotency claim, then the per-day accession lock).
 */
@Service
class IdempotentCreatesService implements IdempotentCreates {

    static final String NOT_FOUND = "No saved request with this key is available to you.";

    /** Status of a new record. */
    static final int CREATED = 201;

    static final String NOT_ISSUED =
            "is not a key issued to you: ask for one with POST /api/v1/operations before each new save";
    static final String WRONG_KIND = "was issued for another kind of save";
    static final String WRONG_DEPARTMENT = "was issued for another department";
    static final String CANCELLED_TITLE = "Save cancelled";
    // Client copy: SAVE_CANCELLED_PROBLEM in frontend saveFlow.ts; pinned by OperationsIT, OperationLeaseIT.
    static final String CANCELLED_DETAIL =
            "This save was cancelled from another window, so nothing was saved. Check it was not entered again there, then save it.";

    static final String KEY_REUSED_TITLE = "Idempotency key already used";
    static final String KEY_REUSED_DETAIL = "This Idempotency-Key was already used for a different request. Send a new"
            + " key with each new form submission.";

    private final IdempotencyStore store;
    private final IdempotencyRecordRepository records;
    private final OperationStore operationStore;
    private final OperationRecordRepository operations;
    private final JsonMapper writer;
    private final JsonMapper reader;
    private final Clock clock = Clock.systemUTC();

    IdempotentCreatesService(
            IdempotencyStore store,
            IdempotencyRecordRepository records,
            OperationStore operationStore,
            OperationRecordRepository operations,
            JsonMapper jsonMapper) {
        this.store = store;
        this.records = records;
        this.operationStore = operationStore;
        this.operations = operations;
        // The same mapper as the HTTP responses, so a replay serialises exactly like the original response.
        this.writer = jsonMapper;
        this.reader = jsonMapper
                .rebuild()
                .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
                .build();
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public <T> Created<T> create(
            Request request,
            OperationKind kind,
            Supplier<UUID> department,
            Supplier<T> create,
            Class<T> responseType,
            Function<T, UUID> resourceId) {
        AccessContext access = AccessContextHolder.require();
        UUID userId = access.userId().orElseThrow(() -> new AccessDeniedException("Not permitted."));

        // Lock 1 of 3: the operation row. Every create, abandon and acknowledgement of this key queues here.
        var locked = operationStore.lockOwn(userId, request.key());
        if (locked.isEmpty()) {
            // Not a key of the caller: first the endpoint's own refusal, as without a key (a 403 for a department the
            // caller cannot create in, or the record lookup's 404 for a record it may not read or write: the same
            // answer for an issued and an unissued key); then 404 for someone else's key, 400 for a key never issued.
            department.get();
            throw operationStore.issuedToSomeoneElse(userId, request.key())
                    ? Problems.notFound(NOT_FOUND)
                    : Problems.invalid(HEADER, NOT_ISSUED);
        }
        OperationStore.Locked operation = locked.get();
        if (!OperationService.available(operation.departmentId(), operation.kind(), access)) {
            throw Problems.notFound(NOT_FOUND);
        }
        if (operation.status() == OperationRecord.Status.ABANDONED) {
            throw Problems.conflict(CANCELLED_TITLE, CANCELLED_DETAIL);
        }
        if (operation.status() == OperationRecord.Status.COMPLETED) {
            return replay(
                    store.find(userId, request.key())
                            .orElseThrow(
                                    () -> new IllegalStateException("A completed operation without its response.")),
                    request,
                    kind.permission(),
                    access,
                    responseType);
        }
        if (operation.kind() != kind) {
            throw Problems.invalid(HEADER, WRONG_KIND);
        }
        var earlier = store.find(userId, request.key());
        if (earlier.isPresent()) {
            // Defensive: an issued operation has no committed record (the two commit together).
            return replay(earlier.get(), request, kind.permission(), access, responseType);
        }
        UUID departmentId = department.get();
        if (!departmentId.equals(operation.departmentId())) {
            throw Problems.invalid(HEADER, WRONG_DEPARTMENT);
        }
        UUID recordId = UuidV7.next();
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        // Lock 2 of 3: the idempotency claim (lock 3, the per-day accession lock, is taken inside create).
        if (!store.claim(recordId, departmentId, userId, request.key(), request.fingerprint(), now)) {
            // Cannot happen while the operation row is locked; kept from S1.8b as the safe answer.
            return replay(
                    store.find(userId, request.key())
                            .orElseThrow(() -> new IllegalStateException("A claimed key without its record.")),
                    request,
                    kind.permission(),
                    access,
                    responseType);
        }

        T response = create.get();

        Instant completedAt = clock.instant().truncatedTo(ChronoUnit.MICROS);
        IdempotencyRecord record = records.findById(recordId)
                .orElseThrow(() -> new IllegalStateException("The claimed key is not visible in its department."));
        record.complete(CREATED, writer.valueToTree(response), completedAt);
        records.saveAndFlush(record);
        OperationRecord completed = operations
                .findById(operation.id())
                .orElseThrow(() -> new IllegalStateException("A locked operation is not visible in its department."));
        completed.complete(recordId, Objects.requireNonNull(resourceId.apply(response), "resourceId"), completedAt);
        operations.saveAndFlush(completed);
        return new Created<>(CREATED, response);
    }

    private <T> Created<T> replay(
            IdempotencyStore.Stored stored,
            Request request,
            Permission permission,
            AccessContext access,
            Class<T> responseType) {
        if (!access.hasPermission(stored.departmentId(), permission)) {
            throw Problems.notFound(NOT_FOUND);
        }
        if (!stored.fingerprint().equals(request.fingerprint())) {
            throw Problems.conflict(KEY_REUSED_TITLE, KEY_REUSED_DETAIL);
        }
        if (!IdempotencyRecord.COMPLETED.equals(stored.state())
                || stored.responseBody() == null
                || stored.statusCode() == null) {
            throw new IllegalStateException("A committed idempotency record must be completed.");
        }
        try {
            return new Created<>(
                    stored.statusCode(), reader.treeToValue(reader.readTree(stored.responseBody()), responseType));
        } catch (JacksonException unreadable) {
            // Not the message: it could quote the stored response.
            throw new IllegalStateException("A stored response could not be read back.");
        }
    }
}
