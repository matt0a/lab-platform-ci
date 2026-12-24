package gy.gov.moh.nphrl.labplatform.qc.internal;

import gy.gov.moh.nphrl.labplatform.config.QcConfigDirectory;
import gy.gov.moh.nphrl.labplatform.config.QcConfigDirectory.LimitQc;
import gy.gov.moh.nphrl.labplatform.config.ResultForms;
import gy.gov.moh.nphrl.labplatform.config.ResultForms.ResultForm;
import gy.gov.moh.nphrl.labplatform.config.ResultForms.TestLabel;
import gy.gov.moh.nphrl.labplatform.identity.AccessContext;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.DepartmentDirectory;
import gy.gov.moh.nphrl.labplatform.identity.DepartmentDirectory.Department;
import gy.gov.moh.nphrl.labplatform.identity.IdempotentCreates;
import gy.gov.moh.nphrl.labplatform.identity.OperationKind;
import gy.gov.moh.nphrl.labplatform.identity.Permission;
import gy.gov.moh.nphrl.labplatform.qc.QcPreparingException;
import gy.gov.moh.nphrl.labplatform.qc.QcReadiness;
import gy.gov.moh.nphrl.labplatform.qc.internal.QcEvaluationService.NewReading;
import gy.gov.moh.nphrl.labplatform.qc.internal.QcEvaluationService.NewRun;
import gy.gov.moh.nphrl.labplatform.shared.KeysetCursor;
import gy.gov.moh.nphrl.labplatform.shared.Problems;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.ScrollPosition;
import org.springframework.data.domain.Sort;
import org.springframework.data.domain.Window;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.ErrorResponseException;
import tools.jackson.databind.JsonNode;

/**
 * QC runs and readings through the API (plan S2.6a): entering a run, adding a missing level, and the QC lookups.
 *
 * <p><b>Entry</b> ({@code QC_ENTER}) is an idempotent create (S1.8b, S1.13b) with a key of kind {@code qc_run}. One
 * transaction does everything, in the lock order of {@link IdempotentCreates} and then the per-test QC lock: the
 * operation row, the idempotency claim, then {@link QcEvaluationService}, which takes the per-test lock, writes the run
 * and readings and evaluates the test's complete history. The response (the run as evaluated) is stored with the key,
 * so a retry gets it back without a second run, reading or audit row. If the evaluation meets a stale version (a
 * writer that bypassed the QC lock), the whole transaction is rolled back and run once more; a second stale version is
 * 409 (S2.3a: the single retry belongs at the owner of the transaction).
 *
 * <p>Checks, nothing written before the last: the department (403 without {@code QC_ENTER} there, the same for one
 * that does not exist), the test by code among the department's tests (404; a retired test, S2.15, is 409 "This test
 * is no longer offered.", also when adding a level to one of its stored runs), each lot by id among the lots of
 * departments where the caller holds {@code QC_READ} or {@code QC_ENTER} (404 for an unknown lot and for any other
 * lot, the same answer), the run's time (400 if in the future), then, under the lock, each lot of the run's test and
 * department, in use on the run's date, one per level or kit control, and the value of the right kind (400 with field
 * errors), and only then a numeric value within the test's plausible range (S2.16: the minimum and maximum of the
 * current form's value field, both included; 400 on {@code readings[i].value} or {@code value}, with a message naming
 * the test, the range and the unit, nothing written and no review opened). Adding a level to a run of a department
 * where the caller holds neither {@code QC_READ} nor {@code QC_ENTER} is 404, the same as for an unknown run, and to a
 * readable run without {@code QC_ENTER} 403.
 *
 * <p><b>Reads</b> ({@code QC_READ}) follow the QC readiness contract (plan S2.5): after the department check (404 for a
 * department the caller cannot see and for a run without {@code QC_READ} in its department, the same as an unknown
 * one; 403 for a department the caller sees without {@code QC_READ}), they answer 503 with
 * {@code Retry-After} unless every stored reading has been evaluated, so an unevaluated run is never shown as a pass.
 * Each read is one read-only REPEATABLE READ transaction, so a response's runs and readings come from one snapshot: a
 * reading committed while a response is assembled never appears next to its run's older verdict.
 *
 * <p><b>Lock waits</b> of an entry are all bounded by {@code labplatform.qc.lock-timeout} (transaction-local, set before
 * the operation row is locked); a wait that hits it is 503 "QC data is busy" with nothing written.
 */
@Service
class QcEntryService {

    private static final Logger log = LoggerFactory.getLogger(QcEntryService.class);

    static final String NOT_PERMITTED = "Not permitted in this department.";
    static final String DEPARTMENT_NOT_FOUND = "Department not found.";
    static final String TEST_NOT_FOUND = "Test not found in this department.";
    static final String LOT_NOT_FOUND = "QC lot not found.";
    static final String VALUE_KIND = "must be a number or a coded reading such as POS";

    /** A run may be entered at most this far ahead of the server clock (clock drift between devices). */
    static final Duration FUTURE_TOLERANCE = Duration.ofMinutes(5);

    private static final Instant EARLIEST_RUN = Instant.parse("2000-01-01T00:00:00Z");

    /** The runs list's order: run time, then id (the tie-break), newest first. */
    private static final Sort NEWEST_FIRST = Sort.by(Sort.Direction.DESC, "runAt", "id");

    private final DepartmentDirectory directory;
    private final ResultForms forms;
    private final QcConfigDirectory qcConfig;
    private final QcEvaluationService evaluation;
    private final QcLotRepository lots;
    private final QcRunRepository runs;
    private final QcMeasurementRepository measurements;
    private final IdempotentCreates idempotentCreates;
    private final QcReadiness readiness;
    private final QcEntryTransactions transactions;
    private final QcSnapshotGuard snapshot;
    private final Clock clock = Clock.systemUTC();

    /**
     * Test seam (no-op in the application): runs after a response's runs were loaded and before their readings are,
     * so tests can commit a write between the two queries and prove each response is one consistent snapshot.
     */
    private volatile Runnable afterRunsLoaded = () -> {};

    /** Test seam (no-op in the application): runs in a QC read after its first query, just before the readiness check. */
    private volatile Runnable beforeReadinessCheck = () -> {};

    QcEntryService(
            DepartmentDirectory directory,
            ResultForms forms,
            QcConfigDirectory qcConfig,
            QcEvaluationService evaluation,
            QcLotRepository lots,
            QcRunRepository runs,
            QcMeasurementRepository measurements,
            IdempotentCreates idempotentCreates,
            QcReadiness readiness,
            QcEntryTransactions transactions,
            QcSnapshotGuard snapshot) {
        this.snapshot = snapshot;
        this.directory = directory;
        this.forms = forms;
        this.qcConfig = qcConfig;
        this.evaluation = evaluation;
        this.lots = lots;
        this.runs = runs;
        this.measurements = measurements;
        this.idempotentCreates = idempotentCreates;
        this.readiness = readiness;
        this.transactions = transactions;
    }

    // ---- entry ----

    /** Enters a run with its readings at most once per key; see the class description. */
    public IdempotentCreates.Created<QcRunResponse> createRun(
            IdempotentCreates.Request idempotency, CreateQcRunRequest request) {
        Objects.requireNonNull(request, "request");
        AtomicReference<String> unchecked = new AtomicReference<>();
        IdempotentCreates.Created<QcRunResponse> created = inOwnTransactionRetryingOnce(() -> {
            unchecked.set(null); // only the attempt that commits counts
            return idempotentCreates.create(
                    idempotency,
                    OperationKind.QC_RUN,
                    () -> enteringDepartment(request.department()).id(),
                    () -> createRunOnce(request, unchecked),
                    QcRunResponse.class,
                    QcRunResponse::id);
        });
        warnIfUnchecked(unchecked.get());
        return created;
    }

    /**
     * Adds a missing level (or kit control) to a run at most once per key; see the class description.
     *
     * @param runId the run, as parsed from the path
     */
    public IdempotentCreates.Created<QcRunResponse> addReading(
            IdempotentCreates.Request idempotency, UUID runId, QcReadingRequest request) {
        Objects.requireNonNull(runId, "runId");
        Objects.requireNonNull(request, "request");
        AtomicReference<String> unchecked = new AtomicReference<>();
        IdempotentCreates.Created<QcRunResponse> created = inOwnTransactionRetryingOnce(() -> {
            unchecked.set(null); // only the attempt that commits counts
            return idempotentCreates.create(
                    idempotency,
                    OperationKind.QC_RUN,
                    () -> enteringRun(runId).departmentId(),
                    () -> addReadingOnce(runId, request, unchecked),
                    QcRunResponse.class,
                    QcRunResponse::id);
        });
        warnIfUnchecked(unchecked.get());
        return created;
    }

    private QcRunResponse createRunOnce(CreateQcRunRequest request, AtomicReference<String> unchecked) {
        Department department = enteringDepartment(request.department());
        UUID testId = activeTestOf(department.id(), request.testCode());
        checkRunAt(request.runAt());
        List<NewReading> readings = new ArrayList<>();
        for (int i = 0; i < request.readings().size(); i++) {
            readings.add(newReading(request.readings().get(i), request.runAt(), "readings[" + i + "].value"));
        }
        Optional<QcPlausibleRange> range = plausibleRange(department.id(), request.testCode());
        QcWriteResult written = evaluation.createRun(
                new NewRun(department.id(), testId, request.runAt(), readings, range.orElse(null)));
        unchecked.set(uncheckedTestCode(range, readings, request.testCode()));
        return response(written.runId(), department.code());
    }

    private QcRunResponse addReadingOnce(UUID runId, QcReadingRequest request, AtomicReference<String> unchecked) {
        QcRunKey key = enteringRun(runId);
        Map<UUID, TestLabel> tests = forms.labels(key.departmentId()).tests();
        if (isRetired(tests, key.testDefinitionId())) {
            throw Problems.retiredTest();
        }
        Instant runAt =
                runs.findRunAtById(runId).orElseThrow(() -> Problems.notFound(QcEvaluationService.RUN_NOT_FOUND));
        NewReading reading = newReading(request, runAt, "value");
        String testCode = testCodeOf(tests, key.testDefinitionId());
        Optional<QcPlausibleRange> range = plausibleRange(key.departmentId(), testCode);
        evaluation.addReading(runId, reading, range.orElse(null));
        unchecked.set(uncheckedTestCode(range, List.of(reading), testCode));
        return response(runId, departmentCode(key.departmentId()));
    }

    /**
     * The test code when this attempt saves numeric readings for a test without a plausible range (no configured form,
     * or a current form without both bounds; the loader refuses the latter for every configured QC test); else null.
     */
    private static String uncheckedTestCode(
            Optional<QcPlausibleRange> range, List<NewReading> readings, String testCode) {
        return range.isEmpty() && readings.stream().anyMatch(reading -> reading.valueNumeric() != null)
                ? testCode
                : null;
    }

    /**
     * No silent skip (S2.16 review): after the save has committed, one warning line naming the test code when its
     * numeric readings were not range-checked. Written once per save, also when the single retry ran, and never for a
     * replay (nothing new saved) or a refused save. No value, run or reading id, nothing about a patient.
     */
    private static void warnIfUnchecked(String testCode) {
        if (testCode != null) {
            log.warn(
                    "QC readings of test {} were saved without a plausible range check: it has no configured range.",
                    testCode);
        }
    }

    /**
     * The plausible range of the test's current (latest active) form version (S2.16), the version the QC entry form
     * reads too. For a qualitative test with limit controls (S3.13 U4a, D107) it is the range of its value field as the
     * QC configuration gives it ({@link LimitQc}, e.g. 0.000 to 4.000 OD); empty for any other qualitative test and a
     * test without a configured form. The evaluation service checks it under the per-test lock, after the lot checks.
     */
    private Optional<QcPlausibleRange> plausibleRange(UUID departmentId, String testCode) {
        Optional<ResultForm> form = forms.currentForm(departmentId, testCode);
        if (form.isEmpty()) {
            return Optional.empty();
        }
        if (form.get().numeric()) {
            return QcPlausibleRange.of(form.get());
        }
        String testName = form.get().testName();
        return qcConfig.find(departmentId, testCode).flatMap(test -> switch (test) {
            case LimitQc limit -> Optional.of(QcPlausibleRange.of(limit, testName));
            case QcConfigDirectory.NumericQc numeric -> Optional.<QcPlausibleRange>empty();
            case QcConfigDirectory.KitQc kit -> Optional.<QcPlausibleRange>empty();
        });
    }

    /**
     * The reading as the evaluation service takes it, measured at the run's time. The caller must hold {@code QC_READ}
     * or {@code QC_ENTER} in the lot's department (404 otherwise, the same answer and body as for an unknown lot: a lot
     * of a department the caller can only see, as a Viewer does, is never told apart from one that does not exist;
     * adversarial review of unit M3-U2; a QC writer there may use its lots, so it may be told they exist), checked
     * with a scalar query that loads no lot entity before the per-test lock; whether it belongs to the run's test and
     * is in use on the run's date is checked under the lock (Codex review of S2.6a).
     */
    private NewReading newReading(QcReadingRequest reading, Instant runAt, String valueField) {
        AccessContext access = AccessContextHolder.require();
        if (lots.findDepartmentIdById(reading.lotId())
                .filter(department -> access.hasPermission(department, Permission.QC_READ)
                        || access.hasPermission(department, Permission.QC_ENTER))
                .isEmpty()) {
            throw Problems.notFound(LOT_NOT_FOUND);
        }
        JsonNode value = reading.value();
        if (value.isNumber()) {
            return new NewReading(reading.lotId(), value.decimalValue(), null, runAt);
        }
        if (value.isString()) {
            return new NewReading(reading.lotId(), null, value.stringValue(), runAt);
        }
        throw Problems.invalid(valueField, VALUE_KIND);
    }

    private void checkRunAt(Instant runAt) {
        if (runAt.isAfter(clock.instant().plus(FUTURE_TOLERANCE))) {
            throw Problems.invalid("runAt", "must not be in the future");
        }
        if (runAt.isBefore(EARLIEST_RUN)) {
            throw Problems.invalid("runAt", "must be in 2000 or later");
        }
    }

    /** One attempt per transaction, bounded lock waits, the single stale-version retry ({@link QcEntryTransactions}). */
    private <T> T inOwnTransactionRetryingOnce(Supplier<T> attempt) {
        return transactions.inOwnTransactionRetryingOnce(attempt);
    }

    /**
     * The department named {@code code} if the caller holds {@code QC_ENTER} there.
     *
     * @throws AccessDeniedException (403) for any other department, existing or not
     */
    private Department enteringDepartment(String code) {
        AccessContext access = AccessContextHolder.require();
        return directory.findAll().stream()
                .filter(department -> department.code().equals(code))
                .filter(department -> access.hasPermission(department.id(), Permission.QC_ENTER))
                .findFirst()
                .orElseThrow(() -> new AccessDeniedException(NOT_PERMITTED));
    }

    /**
     * A run the caller may read, with {@code QC_ENTER} in its department. Also the idempotency layer's department
     * lookup ({@link IdempotentCreates#create}), which runs before a key that is not the caller's is refused: so the
     * answer depends only on the run and the caller, never on the key.
     *
     * @throws ErrorResponseException 404 for an unknown run or one of a department where the caller holds neither
     *     {@code QC_READ} nor {@code QC_ENTER} (cannot see it, or sees it as a Viewer does): the same body, before any
     *     write check (adversarial review of unit M3-U2)
     * @throws AccessDeniedException 403 for a readable run without {@code QC_ENTER}
     */
    private QcRunKey enteringRun(UUID runId) {
        AccessContext access = AccessContextHolder.require();
        QcRunKey key = runs.findKeyById(runId)
                .filter(found -> access.hasPermission(found.departmentId(), Permission.QC_READ)
                        || access.hasPermission(found.departmentId(), Permission.QC_ENTER))
                .orElseThrow(() -> Problems.notFound(QcEvaluationService.RUN_NOT_FOUND));
        access.requireDepartment(key.departmentId(), Permission.QC_ENTER);
        return key;
    }

    // ---- reads ----

    /**
     * The department's QC lots, optionally of one test. Without a test, the lots of retired tests (S2.15) are left out:
     * that list serves the QC run form, and a retired test takes no new runs. A retired test named explicitly lists its
     * lots (historical lookups).
     */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public List<QcLotResponse> listLots(String departmentCode, String testCode) {
        Department department = readableDepartment(departmentCode);
        readiness.requireReady();
        Map<UUID, TestLabel> tests = forms.labels(department.id()).tests();
        List<QcLot> found = testCode == null
                ? lots.findByDepartmentId(department.id()).stream()
                        .filter(lot -> !isRetired(tests, lot.getTestDefinitionId()))
                        .toList()
                : lots.findByDepartmentIdAndTestDefinitionIdOrderByValidFrom(
                        department.id(), testOf(department.id(), testCode));
        // S3.13 U4a5: a limit lot's unit and decimals come from its test's QC configuration, looked up once per test.
        Map<String, Optional<QcConfigDirectory.QcTest>> qcByTest = new HashMap<>();
        return found.stream()
                .sorted(Comparator.comparing((QcLot lot) -> testCodeOf(tests, lot.getTestDefinitionId()))
                        .thenComparing(QcEntryService::controlOrder)
                        .thenComparing(QcLot::getValidFrom)
                        .thenComparing(QcLot::getId))
                .map(lot -> {
                    String code = testCodeOf(tests, lot.getTestDefinitionId());
                    return QcLotResponse.of(
                            lot,
                            department.code(),
                            code,
                            qcByTest.computeIfAbsent(code, test -> qcConfig.find(department.id(), test)));
                })
                .toList();
    }

    /**
     * One page of the department's runs, newest first: the first page, or (M1.11) the page after or before a cursor; see
     * {@link QcRunListQuery}. Every page, a cursor page included, passes the department check and both halves of the
     * QC readiness contract before any run is read; a cursor only chooses where the page starts.
     */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public QcRunPageResponse listRuns(QcRunListQuery query) {
        Department department = readableDepartment(query.department());
        beforeReadinessCheck.run();
        readiness.requireReady();
        Specification<QcRun> filter =
                (root, criteria, builder) -> builder.equal(root.get("departmentId"), department.id());
        if (query.test() != null) {
            UUID testId = testOf(department.id(), query.test());
            requireEvaluatedInSnapshot(department.id(), testId);
            filter = filter.and((root, criteria, builder) -> builder.equal(root.get("testDefinitionId"), testId));
        } else {
            // Every test of the department: a status or review filter would otherwise judge unevaluated rows.
            requireEvaluatedInSnapshot(department.id(), null);
        }
        if (query.status() != null) {
            filter = filter.and((root, criteria, builder) -> builder.equal(root.get("status"), query.status()));
        }
        if (query.review() != null) {
            filter = filter.and((root, criteria, builder) -> builder.equal(root.get("reviewState"), query.review()));
        }
        List<QcRun> rows;
        long totalItems;
        String nextCursor;
        String previousCursor;
        if (query.cursor() == null) {
            // The first page (M1.19: there are no page numbers): the newest size runs, nothing before them.
            Page<QcRun> first = runs.findAll(filter, PageRequest.of(0, query.size(), NEWEST_FIRST));
            rows = first.getContent();
            totalItems = first.getTotalElements();
            nextCursor = !rows.isEmpty() && first.hasNext() ? text(afterRun(rows.getLast())) : null;
            previousCursor = null;
        } else {
            Window<QcRun> window = scroll(filter, query.cursor(), query.size());
            rows = window.getContent();
            totalItems = runs.count(filter);
            if (rows.isEmpty()) {
                nextCursor = null;
                previousCursor = null;
            } else if (query.cursor().direction() == KeysetCursor.Direction.AFTER) {
                // Window.hasNext() is "more rows in the reading direction" (Spring Data reads size + 1).
                nextCursor = window.hasNext() ? text(afterRun(rows.getLast())) : null;
                previousCursor = anyBeyond(filter, beforeRun(rows.getFirst()));
            } else {
                previousCursor = window.hasNext() ? text(beforeRun(rows.getFirst())) : null;
                nextCursor = anyBeyond(filter, afterRun(rows.getLast()));
            }
        }
        List<QcRunResponse> items = responses(rows, department.code());
        return new QcRunPageResponse(items, query.size(), totalItems, nextCursor, previousCursor);
    }

    /**
     * Keyset paging (plan M1.11, as M1.10 for results) with Spring Data's scrolling API: at most {@code limit} runs of
     * {@code filter} after or before the cursor's {@code (runAt, id)} in the list's order (run time, then id, newest
     * first), returned in that order. Spring Data adds the keyset predicate ({@code runAt < t or (runAt = t and id <
     * id)} for "after", mirrored for "before"), reads {@code limit + 1} rows to tell whether there are more, and for
     * "before" reads in the reverse order and turns the rows back. The cursor is only a position: {@code filter}
     * (department, test, status, review) and the Hibernate department filter apply as on any page, and the caller has
     * passed the QC readiness checks before this runs, in the same snapshot.
     *
     * <p>The extra bound {@code runAt <= t} ({@code >= t} for "before") changes no row: it is implied by the keyset
     * predicate, which PostgreSQL cannot turn into an index range by itself. With it, the page is one range read of
     * {@code qc_run_department_run_at_id_idx} (V34) starting at the cursor, at any depth.
     */
    private Window<QcRun> scroll(Specification<QcRun> filter, KeysetCursor cursor, int limit) {
        boolean forward = cursor.direction() == KeysetCursor.Direction.AFTER;
        // Newest first: rows after the cursor are at or before its time, rows before it at or after.
        Specification<QcRun> bound = forward
                ? (root, criteria, builder) -> builder.lessThanOrEqualTo(root.get("runAt"), cursor.at())
                : (root, criteria, builder) -> builder.greaterThanOrEqualTo(root.get("runAt"), cursor.at());
        Map<String, Object> keys = Map.of("runAt", cursor.at(), "id", cursor.id());
        ScrollPosition position = forward ? ScrollPosition.forward(keys) : ScrollPosition.backward(keys);
        return runs.findBy(
                filter.and(bound),
                query -> query.sortBy(NEWEST_FIRST).limit(limit).scroll(position));
    }

    /**
     * {@code cursor}'s text if at least one run of {@code filter} lies beyond it in its direction, else null; null also
     * for no cursor (a boundary run outside the cursor's years).
     */
    private String anyBeyond(Specification<QcRun> filter, KeysetCursor cursor) {
        if (cursor == null) {
            return null;
        }
        return scroll(filter, cursor, 1).isEmpty() ? null : cursor.encode();
    }

    /**
     * The position after {@code run}: the next page starts with the run that follows it. Null for a run outside the
     * years a cursor holds (M1-U4 privacy review, note 1: only a run written by SQL can be, since entry refuses times
     * before 2000), so its page is answered without a cursor on that side, never a 500.
     */
    private static KeysetCursor afterRun(QcRun run) {
        return KeysetCursor.holds(run.getRunAt()) ? KeysetCursor.after(run.getRunAt(), run.getId()) : null;
    }

    /** The position before {@code run}: the previous page ends with the run that precedes it; null as above. */
    private static KeysetCursor beforeRun(QcRun run) {
        return KeysetCursor.holds(run.getRunAt()) ? KeysetCursor.before(run.getRunAt(), run.getId()) : null;
    }

    /** The cursor's text; null for no cursor. */
    private static String text(KeysetCursor cursor) {
        return cursor == null ? null : cursor.encode();
    }

    /**
     * One run of one of the caller's departments. A run of a department where the caller may not read QC (a Viewer's)
     * answers the same 404 as an unknown id (privacy review of unit M3-U2, P1); the {@code requireDepartment} behind
     * the filter stays as a second line.
     */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public QcRunResponse getRun(String id) {
        AccessContext access = AccessContextHolder.require();
        QcRun run = parseId(id)
                .flatMap(runs::findById)
                .filter(found -> access.hasPermission(found.getDepartmentId(), Permission.QC_READ))
                .orElseThrow(() -> Problems.notFound(QcEvaluationService.RUN_NOT_FOUND));
        access.requireDepartment(run.getDepartmentId(), Permission.QC_READ);
        beforeReadinessCheck.run();
        readiness.requireReady();
        // The whole test, not only this run: an unevaluated reading of another run can change this run's verdict.
        requireEvaluatedInSnapshot(run.getDepartmentId(), run.getTestDefinitionId());
        return responses(List.of(run), departmentCode(run.getDepartmentId())).getFirst();
    }

    /**
     * The snapshot half of the QC readiness contract ({@link QcSnapshotGuard}).
     *
     * @throws QcPreparingException (503, {@code Retry-After}) if the snapshot holds an unevaluated reading
     */
    private void requireEvaluatedInSnapshot(UUID departmentId, UUID testId) {
        snapshot.requireEvaluated(departmentId, testId);
    }

    /**
     * A department the caller can see, with {@code QC_READ} there.
     *
     * @throws ErrorResponseException 404 for a department that is not visible or does not exist (same body), except a
     *     restricted department withheld from the caller's all-departments grant, which is 403 (S3b.1)
     * @throws AccessDeniedException 403 for a visible department without {@code QC_READ}
     */
    private Department readableDepartment(String code) {
        AccessContext access = AccessContextHolder.require();
        Department department = directory.findAll().stream()
                .filter(candidate -> candidate.code().equals(code))
                .filter(candidate -> access.knowsDepartment(candidate.id()))
                .findFirst()
                .orElseThrow(() -> Problems.notFound(DEPARTMENT_NOT_FOUND));
        access.requireDepartment(department.id(), Permission.QC_READ);
        return department;
    }

    // ---- responses ----

    /** The run as it stands in this transaction (after the evaluation of an entry). */
    private QcRunResponse response(UUID runId, String departmentCode) {
        QcRun run = runs.findById(runId).orElseThrow(() -> new IllegalStateException("A written run is not visible."));
        return responses(List.of(run), departmentCode).getFirst();
    }

    /** Tests only: see {@link #beforeReadinessCheck}; {@code null} restores the no-op. */
    void beforeReadinessCheckForTests(Runnable hook) {
        this.beforeReadinessCheck = hook == null ? () -> {} : hook;
    }

    /** Tests only: see {@link #afterRunsLoaded}; {@code null} restores the no-op. */
    void afterRunsLoadedForTests(Runnable hook) {
        this.afterRunsLoaded = hook == null ? () -> {} : hook;
    }

    private List<QcRunResponse> responses(List<QcRun> page, String departmentCode) {
        afterRunsLoaded.run();
        if (page.isEmpty()) {
            return List.of();
        }
        Map<UUID, List<QcMeasurement>> readingsByRun =
                measurements.findByQcRunIdIn(page.stream().map(QcRun::getId).toList()).stream()
                        .collect(Collectors.groupingBy(QcMeasurement::getQcRunId));
        Collection<UUID> lotIds = readingsByRun.values().stream()
                .flatMap(List::stream)
                .map(QcMeasurement::getQcLotId)
                .collect(Collectors.toSet());
        Map<UUID, QcLot> lotsById = new HashMap<>();
        lots.findAllById(lotIds).forEach(lot -> lotsById.put(lot.getId(), lot));
        Map<UUID, TestLabel> tests =
                forms.labels(page.getFirst().getDepartmentId()).tests();
        return page.stream()
                .map(run -> new QcRunResponse(
                        run.getId(),
                        departmentCode,
                        testCodeOf(tests, run.getTestDefinitionId()),
                        run.getRunAt(),
                        run.getStatus().name(),
                        run.getReviewState().name(),
                        readingsByRun.getOrDefault(run.getId(), List.of()).stream()
                                .map(reading -> reading(reading, lotOf(lotsById, reading)))
                                .sorted(Comparator.comparing(
                                                (QcRunResponse.Reading reading) -> reading.level(),
                                                Comparator.nullsLast(Comparator.naturalOrder()))
                                        .thenComparing(
                                                QcRunResponse.Reading::controlName,
                                                Comparator.nullsLast(Comparator.naturalOrder()))
                                        .thenComparing(QcRunResponse.Reading::id))
                                .toList()))
                .toList();
    }

    private static QcRunResponse.Reading reading(QcMeasurement reading, QcLot lot) {
        return new QcRunResponse.Reading(
                reading.getId(),
                lot.getId(),
                lot.getLotNo(),
                controlType(lot),
                lot.getLevel(),
                lot.getControlName(),
                lot.getExpectedValue(),
                reading.getValueNumeric(),
                reading.getValueText(),
                reading.getMeasuredAt(),
                reading.getZScore(),
                reading.getViolations().stream().map(QcViolation::code).sorted().toList(),
                reading.getEvaluatedAt());
    }

    private static QcLot lotOf(Map<UUID, QcLot> lotsById, QcMeasurement reading) {
        QcLot lot = lotsById.get(reading.getQcLotId());
        if (lot == null) {
            throw new IllegalStateException("A QC reading's lot is not visible.");
        }
        return lot;
    }

    private static String controlType(QcLot lot) {
        return QcLotResponse.controlType(lot.getControlType());
    }

    /** Levels (numeric and limit controls, 1-9) first, by level; then kit controls by name. */
    private static String controlOrder(QcLot lot) {
        return switch (lot.getControlType()) {
            case NUMERIC, LIMIT -> "0:" + lot.getLevel();
            case CATEGORICAL -> "1:" + lot.getControlName();
        };
    }

    // ---- lookups ----

    /** The id of the department's test {@code code} (404 for an unknown test and another department's). */
    private UUID testOf(UUID departmentId, String code) {
        return forms.labels(departmentId).tests().entrySet().stream()
                .filter(entry -> entry.getValue().code().equals(code))
                .map(Map.Entry::getKey)
                .findFirst()
                .orElseThrow(() -> Problems.notFound(TEST_NOT_FOUND));
    }

    /**
     * The id of the department's test {@code code} for new QC data: 404 for an unknown test and another department's,
     * 409 for a retired one (S2.15).
     */
    private UUID activeTestOf(UUID departmentId, String code) {
        Map.Entry<UUID, TestLabel> test = forms.labels(departmentId).tests().entrySet().stream()
                .filter(entry -> entry.getValue().code().equals(code))
                .findFirst()
                .orElseThrow(() -> Problems.notFound(TEST_NOT_FOUND));
        if (test.getValue().retired()) {
            throw Problems.retiredTest();
        }
        return test.getKey();
    }

    private static boolean isRetired(Map<UUID, TestLabel> tests, UUID testId) {
        TestLabel label = tests.get(testId);
        if (label == null) {
            throw new IllegalStateException("A QC record of a test that is not visible.");
        }
        return label.retired();
    }

    private static String testCodeOf(Map<UUID, TestLabel> tests, UUID testId) {
        TestLabel label = tests.get(testId);
        if (label == null) {
            throw new IllegalStateException("A QC record of a test that is not visible.");
        }
        return label.code();
    }

    private String departmentCode(UUID departmentId) {
        return directory.findAll().stream()
                .filter(department -> department.id().equals(departmentId))
                .map(Department::code)
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("A QC record of an unknown department."));
    }

    static Optional<UUID> parseId(String id) {
        if (id == null || id.length() != 36) {
            return Optional.empty();
        }
        try {
            return Optional.of(UUID.fromString(id));
        } catch (IllegalArgumentException notAUuid) {
            return Optional.empty();
        }
    }
}
