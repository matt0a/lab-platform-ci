package gy.gov.moh.nphrl.labplatform.qc.internal;

import gy.gov.moh.nphrl.labplatform.config.QcConfigDirectory;
import gy.gov.moh.nphrl.labplatform.config.ResultForms;
import gy.gov.moh.nphrl.labplatform.config.ResultForms.TestLabel;
import gy.gov.moh.nphrl.labplatform.identity.AccessContext;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.DepartmentDirectory;
import gy.gov.moh.nphrl.labplatform.identity.DepartmentDirectory.Department;
import gy.gov.moh.nphrl.labplatform.identity.IdempotentCreates;
import gy.gov.moh.nphrl.labplatform.identity.OperationKind;
import gy.gov.moh.nphrl.labplatform.identity.Permission;
import gy.gov.moh.nphrl.labplatform.qc.QcReadiness;
import gy.gov.moh.nphrl.labplatform.shared.Problems;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.ErrorResponseException;

/**
 * Levey-Jennings data and corrective actions through the API (plan S2.6b).
 *
 * <p><b>Recording a corrective action</b> ({@code QC_CORRECTIVE_ACTION}, lab heads) is an idempotent create with a key
 * of kind {@code qc_corrective_action}, in the same transaction shape as S2.6a's QC entry ({@link QcEntryTransactions}:
 * bounded lock waits, the single stale-version retry): the operation row, the idempotency claim, then
 * {@link QcEvaluationService#recordCorrectiveAction}, which takes the per-test QC lock, refuses a run whose review is not
 * OPEN (409, nothing written), writes the action and closes the review, and publishes
 * {@code QcCorrectiveActionRecorded}, audited in the same transaction. A retry with the same key gets the stored
 * response and writes nothing. Checks: a run of a department where the caller
 * holds neither {@code QC_READ} nor {@code QC_CORRECTIVE_ACTION} is 404, the same as an unknown run; a readable one
 * without {@code QC_CORRECTIVE_ACTION} 403 (Data Entry, Director, and Admin under D36).
 *
 * <p><b>Reads</b> ({@code QC_READ}) follow the QC readiness contract (plan S2.5) like S2.6a's: the access check first
 * (404 for a lot or action without {@code QC_READ} in its department, the same as an unknown one), then 503 with
 * {@code Retry-After} unless QC is READY and the read's own snapshot holds no unevaluated reading of the test
 * ({@link QcSnapshotGuard}). Each read is one read-only REPEATABLE READ transaction.
 *
 * <p><b>Levey-Jennings data</b> is per lot: one numeric control level of one test, never pooled with another lot or
 * level (a lot change starts a new chart, joined to it by the lot boundaries). The lines are the lot's lab-set target
 * mean and mean ± 1, 2 and 3 target SD; each reading carries its stored z-score and violations, and its run's derived
 * status, review state and corrective actions. A kit-control lot has no Levey-Jennings chart (400).
 *
 * <p>A <b>limit control lot</b> (S3.13 U4a5, D107: the HIV Ag/Ab ELISA's controls) gets the same data shaped for a kit
 * limit chart: its readings in time order with no z-score, the lot's one kit limit ({@code kitLimit}) instead of the
 * target lines ({@code limits} null), and its boundaries with the limit lot of the same level.
 */
@Service
class QcReviewService {

    static final String LOT_NOT_FOUND = "QC lot not found.";
    static final String ACTION_NOT_FOUND = "Corrective action not found.";
    static final String NOT_NUMERIC = "is a kit control lot; control charts are for numeric and limit control levels";

    private final DepartmentDirectory directory;
    private final ResultForms forms;
    private final QcEvaluationService evaluation;
    private final QcLotRepository lots;
    private final QcRunRepository runs;
    private final QcMeasurementRepository measurements;
    private final QcCorrectiveActionRepository actions;
    private final IdempotentCreates idempotentCreates;
    private final QcReadiness readiness;
    private final QcSnapshotGuard snapshot;
    private final QcEntryTransactions transactions;
    private final QcConfigDirectory qcConfig;

    /** Test seam (no-op in the application): runs in a read after its first query, just before the readiness check. */
    private volatile Runnable beforeReadinessCheck = () -> {};

    QcReviewService(
            DepartmentDirectory directory,
            ResultForms forms,
            QcEvaluationService evaluation,
            QcLotRepository lots,
            QcRunRepository runs,
            QcMeasurementRepository measurements,
            QcCorrectiveActionRepository actions,
            IdempotentCreates idempotentCreates,
            QcReadiness readiness,
            QcSnapshotGuard snapshot,
            QcEntryTransactions transactions,
            QcConfigDirectory qcConfig) {
        this.directory = directory;
        this.forms = forms;
        this.evaluation = evaluation;
        this.lots = lots;
        this.runs = runs;
        this.measurements = measurements;
        this.actions = actions;
        this.idempotentCreates = idempotentCreates;
        this.readiness = readiness;
        this.snapshot = snapshot;
        this.transactions = transactions;
        this.qcConfig = qcConfig;
    }

    // ---- corrective actions ----

    /**
     * Records a corrective action on a run with an open review, at most once per key; see the class description.
     *
     * @param runId the run, as parsed from the path
     */
    public IdempotentCreates.Created<QcCorrectiveActionResponse> recordCorrectiveAction(
            IdempotentCreates.Request idempotency, UUID runId, QcCorrectiveActionRequest request) {
        Objects.requireNonNull(runId, "runId");
        Objects.requireNonNull(request, "request");
        return transactions.inOwnTransactionRetryingOnce(() -> idempotentCreates.create(
                idempotency,
                OperationKind.QC_CORRECTIVE_ACTION,
                () -> correctingRun(runId).departmentId(),
                () -> recordOnce(runId, request),
                QcCorrectiveActionResponse.class,
                QcCorrectiveActionResponse::id));
    }

    private QcCorrectiveActionResponse recordOnce(UUID runId, QcCorrectiveActionRequest request) {
        QcRunKey key = correctingRun(runId);
        QcCorrectiveActionOutcome outcome = evaluation.recordCorrectiveAction(runId, request.action());
        QcCorrectiveAction recorded = actions.findById(outcome.correctiveActionId())
                .orElseThrow(() -> new IllegalStateException("A recorded corrective action is not visible."));
        return QcCorrectiveActionResponse.of(
                recorded,
                departmentCode(key.departmentId()),
                testCodeOf(forms.labels(key.departmentId()).tests(), key.testDefinitionId()));
    }

    /**
     * A run the caller may read, with {@code QC_CORRECTIVE_ACTION} in its department. Also the idempotency layer's
     * department lookup, which runs before a key that is not the caller's is refused: so the answer depends only on
     * the run and the caller, never on the key.
     *
     * @throws ErrorResponseException 404 for an unknown run or one of a department where the caller holds neither
     *     {@code QC_READ} nor {@code QC_CORRECTIVE_ACTION} (cannot see it, or sees it as a Viewer does): the same body,
     *     before any write check (adversarial review of unit M3-U2)
     * @throws AccessDeniedException 403 for a readable run without {@code QC_CORRECTIVE_ACTION}
     */
    private QcRunKey correctingRun(UUID runId) {
        AccessContext access = AccessContextHolder.require();
        QcRunKey key = runs.findKeyById(runId)
                .filter(found -> access.hasPermission(found.departmentId(), Permission.QC_READ)
                        || access.hasPermission(found.departmentId(), Permission.QC_CORRECTIVE_ACTION))
                .orElseThrow(() -> Problems.notFound(QcEvaluationService.RUN_NOT_FOUND));
        access.requireDepartment(key.departmentId(), Permission.QC_CORRECTIVE_ACTION);
        return key;
    }

    /**
     * One corrective action of one of the caller's departments (the record a completed save links to). One of a
     * department where the caller may not read QC (a Viewer's) answers the same 404 as an unknown id (privacy review
     * of unit M3-U2, P1); the {@code requireDepartment} behind the filter stays as a second line.
     */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public QcCorrectiveActionResponse getCorrectiveAction(String id) {
        AccessContext access = AccessContextHolder.require();
        QcCorrectiveAction action = QcEntryService.parseId(id)
                .flatMap(actions::findById)
                .filter(found -> access.hasPermission(found.getDepartmentId(), Permission.QC_READ))
                .orElseThrow(() -> Problems.notFound(ACTION_NOT_FOUND));
        access.requireDepartment(action.getDepartmentId(), Permission.QC_READ);
        beforeReadinessCheck.run();
        readiness.requireReady();
        snapshot.requireEvaluated(action.getDepartmentId(), action.getTestDefinitionId());
        return QcCorrectiveActionResponse.of(
                action,
                departmentCode(action.getDepartmentId()),
                testCodeOf(forms.labels(action.getDepartmentId()).tests(), action.getTestDefinitionId()));
    }

    // ---- Levey-Jennings ----

    /** The chart data of one numeric or limit control lot; see the class description. */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public QcLeveyJenningsResponse leveyJennings(QcLeveyJenningsQuery query) {
        AccessContext access = AccessContextHolder.require();
        // A lot of a department where the caller may not read QC answers the unknown lot's 404 (privacy review of unit
        // M3-U2, P1); the requireDepartment below stays as a second line.
        QcLot lot = lots.findById(query.lot())
                .filter(found -> access.hasPermission(found.getDepartmentId(), Permission.QC_READ))
                .orElseThrow(() -> Problems.notFound(LOT_NOT_FOUND));
        access.requireDepartment(lot.getDepartmentId(), Permission.QC_READ);
        switch (lot.getControlType()) {
            case NUMERIC, LIMIT -> {
                // charted: target lines (numeric) or the kit limit (limit)
            }
            case CATEGORICAL -> throw Problems.invalid("lot", NOT_NUMERIC);
        }
        beforeReadinessCheck.run();
        readiness.requireReady();
        // The whole test, not only this lot: a reading of another level or lot can change this lot's verdicts.
        snapshot.requireEvaluated(lot.getDepartmentId(), lot.getTestDefinitionId());

        String departmentCode = departmentCode(lot.getDepartmentId());
        String testCode = testCodeOf(forms.labels(lot.getDepartmentId()).tests(), lot.getTestDefinitionId());
        List<QcMeasurement> readings =
                measurements.findByQcLotIdAndMeasuredAtGreaterThanEqualAndMeasuredAtLessThanOrderByMeasuredAtAscIdAsc(
                        lot.getId(), query.fromOrEarliest(), query.toOrLatest());
        List<UUID> runIds =
                readings.stream().map(QcMeasurement::getQcRunId).distinct().toList();
        Map<UUID, QcRun> runsById = new HashMap<>();
        runs.findAllById(runIds).forEach(run -> runsById.put(run.getId(), run));
        Map<UUID, List<QcCorrectiveActionResponse>> actionsByRun = runIds.isEmpty()
                ? Map.of()
                : actions.findByQcRunIdInOrderByRecordedAtAscIdAsc(runIds).stream()
                        .collect(Collectors.groupingBy(
                                QcCorrectiveAction::getQcRunId,
                                Collectors.mapping(
                                        action -> QcCorrectiveActionResponse.of(action, departmentCode, testCode),
                                        Collectors.toList())));

        List<QcLeveyJenningsResponse.Point> points = new ArrayList<>(readings.size());
        for (QcMeasurement reading : readings) {
            QcRun run = runsById.get(reading.getQcRunId());
            if (run == null) {
                throw new IllegalStateException("A QC reading's run is not visible.");
            }
            List<QcCorrectiveActionResponse> runActions = actionsByRun.getOrDefault(run.getId(), List.of());
            points.add(new QcLeveyJenningsResponse.Point(
                    reading.getId(),
                    run.getId(),
                    reading.getMeasuredAt(),
                    reading.getValueNumeric(),
                    reading.getZScore(),
                    reading.getViolations().stream()
                            .map(QcViolation::code)
                            .sorted()
                            .toList(),
                    run.getStatus().name(),
                    run.getReviewState().name(),
                    run.getReviewState() == QcReviewState.OPEN && !runActions.isEmpty(),
                    runActions));
        }
        return new QcLeveyJenningsResponse(
                departmentCode,
                testCode,
                QcLotResponse.of(lot, departmentCode, testCode, qcConfig.find(lot.getDepartmentId(), testCode)),
                query.from(),
                query.to(),
                limits(lot),
                kitLimit(lot),
                boundaries(lot),
                points);
    }

    /** A numeric lot's target lines; null for a limit lot. */
    private static QcLeveyJenningsResponse.Limits limits(QcLot lot) {
        return switch (lot.getControlType()) {
            case NUMERIC -> QcLeveyJenningsResponse.Limits.of(lot.getTargetMean(), lot.getTargetSd());
            case LIMIT -> null;
            case CATEGORICAL -> throw new IllegalStateException("A kit control lot has no chart.");
        };
    }

    /** A limit lot's kit limit; null for a numeric lot. */
    private static QcLeveyJenningsResponse.KitLimit kitLimit(QcLot lot) {
        return switch (lot.getControlType()) {
            case NUMERIC -> null;
            case LIMIT ->
                new QcLeveyJenningsResponse.KitLimit(ApiLimitSide.of(lot.getLimitSide()), lot.getLimitValue());
            case CATEGORICAL -> throw new IllegalStateException("A kit control lot has no chart.");
        };
    }

    /**
     * Where the lot starts and (if it has ended) stops being used, each with the lot of the same level on the other
     * side: the latest lot of that level starting before this one, and the earliest starting after it. The lot on the
     * other side is of the same control type (numeric or limit, S3.13 U4a5).
     */
    private List<QcLeveyJenningsResponse.Boundary> boundaries(QcLot lot) {
        List<QcLot> sameLevel = lots
                .findByDepartmentIdAndTestDefinitionIdOrderByValidFrom(lot.getDepartmentId(), lot.getTestDefinitionId())
                .stream()
                .filter(other -> sameKindOfLevel(lot, other)
                        && Objects.equals(other.getLevel(), lot.getLevel())
                        && !other.getId().equals(lot.getId()))
                .toList();
        Optional<QcLot> previous = sameLevel.stream()
                .filter(other -> other.getValidFrom().isBefore(lot.getValidFrom()))
                .max(Comparator.comparing(QcLot::getValidFrom).thenComparing(QcLot::getId));
        Optional<QcLot> next = sameLevel.stream()
                .filter(other -> other.getValidFrom().isAfter(lot.getValidFrom()))
                .min(Comparator.comparing(QcLot::getValidFrom).thenComparing(QcLot::getId));
        List<QcLeveyJenningsResponse.Boundary> boundaries = new ArrayList<>(2);
        boundaries.add(boundary(lot.getValidFrom(), "STARTED", previous));
        if (lot.getValidTo() != null) {
            boundaries.add(boundary(lot.getValidTo(), "ENDED", next));
        }
        return boundaries;
    }

    /** True if {@code other} is a control level of the same type as the charted numeric or limit {@code lot}. */
    private static boolean sameKindOfLevel(QcLot lot, QcLot other) {
        return switch (lot.getControlType()) {
            case NUMERIC, LIMIT -> other.getControlType().equals(lot.getControlType());
            case CATEGORICAL -> throw new IllegalStateException("A kit control lot has no chart.");
        };
    }

    private static QcLeveyJenningsResponse.Boundary boundary(java.time.Instant at, String kind, Optional<QcLot> other) {
        return new QcLeveyJenningsResponse.Boundary(
                at,
                kind,
                other.map(QcLot::getId).orElse(null),
                other.map(QcLot::getLotNo).orElse(null));
    }

    // ---- helpers ----

    /** Tests only: see {@link #beforeReadinessCheck}; {@code null} restores the no-op. */
    void beforeReadinessCheckForTests(Runnable hook) {
        this.beforeReadinessCheck = hook == null ? () -> {} : hook;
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
}
