package gy.gov.moh.nphrl.labplatform.qc.internal;

import gy.gov.moh.nphrl.labplatform.identity.AccessContext;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.ExecutionScope;
import gy.gov.moh.nphrl.labplatform.identity.Permission;
import gy.gov.moh.nphrl.labplatform.qc.QcCorrectiveActionRecorded;
import gy.gov.moh.nphrl.labplatform.qc.QcEventOrigin;
import gy.gov.moh.nphrl.labplatform.qc.QcMeasurementRecorded;
import gy.gov.moh.nphrl.labplatform.qc.QcPostEvaluationHook;
import gy.gov.moh.nphrl.labplatform.qc.QcRunRejectRulesAdded;
import gy.gov.moh.nphrl.labplatform.qc.QcRunRejectionCleared;
import gy.gov.moh.nphrl.labplatform.qc.QcRunReopened;
import gy.gov.moh.nphrl.labplatform.qc.QcSyntheticCorrectiveActions;
import gy.gov.moh.nphrl.labplatform.qc.internal.evaluation.InvalidQcStreamException;
import gy.gov.moh.nphrl.labplatform.qc.internal.evaluation.QcEvaluator;
import gy.gov.moh.nphrl.labplatform.qc.internal.evaluation.QcLotTargets;
import gy.gov.moh.nphrl.labplatform.qc.internal.evaluation.QcReading;
import gy.gov.moh.nphrl.labplatform.qc.internal.evaluation.QcStreamEvaluation;
import gy.gov.moh.nphrl.labplatform.qc.internal.evaluation.ReadingEvaluation;
import gy.gov.moh.nphrl.labplatform.qc.internal.evaluation.RunEvaluation;
import gy.gov.moh.nphrl.labplatform.shared.Constraints;
import gy.gov.moh.nphrl.labplatform.shared.Problems;
import gy.gov.moh.nphrl.labplatform.shared.Problems.FieldError;
import gy.gov.moh.nphrl.labplatform.shared.UuidV7;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.ErrorResponseException;

/**
 * Serialised QC evaluation and the run review life cycle (plan S2.3a, D29). The service API that S2.3b (backfill,
 * events) and S2.6a/S2.6b (QC endpoints, corrective actions) build on; it has no endpoint of its own.
 *
 * <p><b>Serialisation.</b> Every write transaction here first checks the caller's department permission and then
 * takes the per-test QC lock ({@link QcTestLock}: {@code hashtextextended('qc:' || department_id || ':' ||
 * test_definition_id, 0)}) before it reads anything it will write. Only then does it load the <em>complete</em> QC
 * history of that department and test (all lots, all levels, no window), run {@link QcEvaluator#evaluateStream} over
 * it, record the evaluation of every reading whose evaluation changed ({@link QcMeasurement#recordEvaluation},
 * optimistic locking) and apply the derived status of every run, sibling levels included
 * ({@link QcRun#applyEvaluation}). Rows whose values did not change are not written. Readings of one test are
 * therefore evaluated one transaction at a time, in order, whatever order they arrive in.
 *
 * <p><b>Review life cycle</b> ({@link QcReviewState}): REJECTED with review NONE opens it; a new reject rule on a
 * CLOSED run reopens it; a run that stops being rejected while OPEN goes back to NONE, while CLOSED stays CLOSED.
 * {@link #recordCorrectiveAction} records a corrective action and moves OPEN to CLOSED under the same lock (409
 * otherwise), so closure and evaluation never interleave: whichever takes the lock first is applied first.
 *
 * <p><b>Scopes.</b> The caller's access scope (user or department task; system scope for infrastructure such as the
 * S2.3b backfill) decides everything: reads go through the department filter, writes through the write guard, and
 * every method checks its permission in the department first. A run of a department where the scope holds neither
 * {@code QC_READ} nor the method's write permission is 404 like an unknown one; a readable run without the write
 * permission, and a department named directly without it ({@link #createRun}, {@link #reevaluate}), is 403.
 * Recording readings needs a signed-in user (the reading's {@code entered_by}).
 *
 * <p><b>Stale versions.</b> Under the lock no other QC writer can interleave, so a stale {@code @Version} means a
 * writer that bypassed the lock. Called outside a transaction, each method runs in its own transaction and retries
 * the whole transaction once on a stale version; a second stale version is 409. Called inside the caller's
 * transaction (S2.6a's idempotent creates, S2.6b's corrective action), the method joins it and a stale version is
 * 409 at once ({@link QcStaleVersionException}): the caller's transaction is lost, so the retry belongs at the caller's
 * own transaction boundary (S2.6a's {@code QcEntryService} retries its whole transaction once on that type).
 *
 * <p><b>Events</b> (plan S2.3b). Published inside the write transaction, after its rows are flushed, each with a new
 * UUIDv7 id: the audit log records them synchronously, so a rolled-back attempt leaves nothing behind. Until the first
 * transactional consumer exists (Stage 3 alerts) the audit log is their durable record; from then on the event
 * publication registry tracks them for that consumer. Run findings carry their origin: {@code ENTRY} after a new
 * reading, {@code BACKFILL} for stored readings ({@link #backfill}, {@link #reevaluate}). {@link QcMeasurementRecorded} for every new reading,
 * {@link QcRunRejectRulesAdded} when a run gains reject rules it did not have, {@link QcRunReopened} when a new rule
 * reopens a closed review, {@link QcRunRejectionCleared} when a run's derived status leaves REJECTED (whatever its
 * review state; plan S2.6a) and {@link QcCorrectiveActionRecorded} when a review closes. An evaluation that changes
 * nothing publishes nothing, and an idempotent replay never reaches this service.
 *
 * <p><b>Entry checks</b> (plan S2.6a), under the lock: each lot must be a control lot of the run's department and test,
 * in use on the run's date, and at most one reading of each control level or kit control per run (also the unique
 * {@code (qc_run_id, qc_lot_id)} constraint of V19). Only once those pass, a numeric reading outside the plausible
 * range its caller passes (S2.16: the current form's minimum and maximum) is refused, so every earlier 400 is unchanged.
 *
 * <p><b>Backfill</b> (plan S2.3b). {@link #backfill} is one unit of the startup backfill: one test's complete history,
 * evaluated with its {@code qc_backfill_progress} checkpoint in one transaction under the per-test lock. Between the
 * two, every {@link QcPostEvaluationHook} runs in the same transaction (S2.6b review, round 2: the synthetic seed's
 * corrective actions), so its writes commit or roll back with the evaluation and the checkpoint.
 */
@Service
public class QcEvaluationService implements QcSyntheticCorrectiveActions {

    private static final Logger log = LoggerFactory.getLogger(QcEvaluationService.class);

    /** Calendar days of QC runs (the synthetic seed counts its days in Guyana time). */
    private static final ZoneId GUYANA = ZoneId.of("America/Guyana");

    static final String NOT_PERMITTED = "Not permitted in this department.";
    static final String RUN_NOT_FOUND = "QC run not found.";
    static final String STALE_TITLE = "QC data changed";
    static final String STALE_DETAIL =
            "This test's QC data was changed by someone else at the same time. Reload and try again.";
    static final String NOT_OPEN_TITLE = "Review not open";
    static final String NOT_OPEN_DETAIL = "Only a rejected run with an open review can be closed.";
    static final String LOT_NOT_IN_USE = "is not in use on the run's date";
    static final String CONTROL_REPEATED = "repeats a control level that this run already has";
    static final String MISCONFIGURED_TITLE = "QC lot misconfigured";
    static final String MISCONFIGURED_DETAIL =
            "A control lot of this test is misconfigured, so its QC readings cannot be evaluated. Nothing was saved.";

    private final QcTestLock lock;
    private final QcLotRepository lots;
    private final QcRunRepository runs;
    private final QcMeasurementRepository measurements;
    private final QcBackfillProgressRepository backfillProgress;
    private final QcCorrectiveActionRepository correctiveActions;
    private final QcSnapshotGuard snapshot;
    private final QcPostEvaluationPhase postEvaluation;
    private final ApplicationEventPublisher events;
    private final TransactionTemplate transactions;
    private final Clock clock = Clock.systemUTC();

    /**
     * @param postEvaluation the hooks run inside every backfill unit (S2.6b review); none outside dev tooling
     */
    QcEvaluationService(
            QcTestLock lock,
            QcLotRepository lots,
            QcRunRepository runs,
            QcMeasurementRepository measurements,
            QcBackfillProgressRepository backfillProgress,
            QcCorrectiveActionRepository correctiveActions,
            QcSnapshotGuard snapshot,
            QcPostEvaluationPhase postEvaluation,
            ApplicationEventPublisher events,
            PlatformTransactionManager transactionManager) {
        this.snapshot = snapshot;
        this.postEvaluation = postEvaluation;
        this.lock = lock;
        this.lots = lots;
        this.runs = runs;
        this.measurements = measurements;
        this.backfillProgress = backfillProgress;
        this.correctiveActions = correctiveActions;
        this.events = events;
        this.transactions = new TransactionTemplate(transactionManager);
    }

    /**
     * One control reading to record.
     *
     * @param valueNumeric the value of a numeric control level (null for a kit control)
     * @param valueText the coded reading of a kit control, e.g. {@code POS} (null for a numeric control)
     */
    public record NewReading(UUID lotId, BigDecimal valueNumeric, String valueText, Instant measuredAt) {

        public static NewReading numeric(UUID lotId, BigDecimal value, Instant measuredAt) {
            return new NewReading(lotId, value, null, measuredAt);
        }

        public static NewReading categorical(UUID lotId, String value, Instant measuredAt) {
            return new NewReading(lotId, null, value, measuredAt);
        }
    }

    /**
     * A new run of one department's test with its control readings.
     *
     * @param plausibleRange the test's plausible range (S2.16), checked under the lock after the lot checks; null for a
     *     test without one (a qualitative test, or a numeric test with no configured form)
     */
    public record NewRun(
            UUID departmentId,
            UUID testDefinitionId,
            Instant runAt,
            List<NewReading> readings,
            QcPlausibleRange plausibleRange) {

        /**
         * A run without a plausible range check: for tests of fixture-made tests only (they have no configured form).
         * QC entry ({@code QcEntryService}) always passes the test's range.
         */
        public NewRun(UUID departmentId, UUID testDefinitionId, Instant runAt, List<NewReading> readings) {
            this(departmentId, testDefinitionId, runAt, readings, null);
        }
    }

    /**
     * Creates a run with its readings, then evaluates the test's complete history, in one transaction under the
     * per-test lock. Needs {@code QC_ENTER} in the department and a signed-in user.
     *
     * @throws AccessDeniedException (403) without {@code QC_ENTER} in the department, or outside a user scope
     * @throws ErrorResponseException 400 with field errors ({@code readings}, {@code readings[i].lotId},
     *     {@code readings[i].value}, {@code readings[i].measuredAt}, {@code runAt}) for no readings, a lot that is not
     *     one of the test's control lots (also another department's), a lot not in use on {@code runAt}, a control
     *     level or kit control repeated within the run, or a missing or wrong-kind value; then, only once all of those
     *     pass, a numeric value outside {@link NewRun#plausibleRange()} (S2.16); 409 for a
     *     stale version (after one retry) or a misconfigured lot. Nothing is written in any of these cases.
     */
    public QcWriteResult createRun(NewRun request) {
        Objects.requireNonNull(request, "request");
        return write(() -> createRunOnce(request));
    }

    /**
     * Adds a reading to an existing run (e.g. a level entered later), then evaluates the test's complete history, in
     * one transaction under the per-test lock. Needs {@code QC_ENTER} in the run's department and a signed-in user.
     *
     * <p>Without a plausible range check (S2.16): for tests of fixture-made tests only, which have no configured form.
     * QC entry ({@code QcEntryService}) always calls {@link #addReading(UUID, NewReading, QcPlausibleRange)} with the
     * test's range.
     *
     * @throws ErrorResponseException 404 for an unknown run or a run of a department where the scope holds neither
     *     {@code QC_READ} nor {@code QC_ENTER}; 400 and 409 as for {@link #createRun}
     * @throws AccessDeniedException (403) for a readable run without {@code QC_ENTER} in its department
     */
    public QcWriteResult addReading(UUID runId, NewReading reading) {
        return addReading(runId, reading, null);
    }

    /**
     * As {@link #addReading(UUID, NewReading)}, refusing a numeric value outside {@code plausibleRange} (S2.16) with 400
     * (field {@code value}) under the lock, after the lot checks; null checks no range.
     */
    public QcWriteResult addReading(UUID runId, NewReading reading, QcPlausibleRange plausibleRange) {
        Objects.requireNonNull(runId, "runId");
        Objects.requireNonNull(reading, "reading");
        return write(() -> addReadingOnce(runId, reading, plausibleRange));
    }

    /**
     * Re-evaluates one department and test's complete QC history under the per-test lock and writes what changed
     * (S2.3b's backfill unit). Needs {@code QC_ENTER} in the department; runs in a user, department task or system
     * scope. No reading is entered, so its findings are announced with origin {@code BACKFILL}.
     *
     * @throws AccessDeniedException (403) without {@code QC_ENTER} in the department
     * @throws ErrorResponseException 409 for a stale version (after one retry) or a misconfigured lot; 503 if the
     *     per-test lock is not granted within {@code labplatform.qc.lock-timeout}
     */
    public QcEvaluationOutcome reevaluate(UUID departmentId, UUID testDefinitionId) {
        Objects.requireNonNull(departmentId, "departmentId");
        Objects.requireNonNull(testDefinitionId, "testDefinitionId");
        return write(() -> {
            AccessContextHolder.require().requireDepartment(departmentId, Permission.QC_ENTER);
            lock.lock(departmentId, testDefinitionId);
            return evaluateLocked(departmentId, testDefinitionId, now(), QcEventOrigin.BACKFILL);
        });
    }

    /**
     * One unit of the QC backfill (plan S2.3b): evaluates the test's complete history and records its checkpoint, in
     * one transaction under the per-test lock, so a checkpoint never exists without its evaluation. A test without
     * readings gets no checkpoint. Safe to repeat: an unchanged history writes nothing. Needs {@code QC_ENTER} in the
     * department.
     *
     * @throws AccessDeniedException (403) without {@code QC_ENTER} in the department
     * @throws ErrorResponseException 409 for a stale version (after one retry) or a misconfigured lot
     */
    QcEvaluationOutcome backfill(QcTestKey test) {
        Objects.requireNonNull(test, "test");
        return write(() -> {
            AccessContextHolder.require().requireDepartment(test.departmentId(), Permission.QC_ENTER);
            lock.lock(test.departmentId(), test.testDefinitionId());
            QcEvaluationOutcome outcome =
                    evaluateLocked(test.departmentId(), test.testDefinitionId(), now(), QcEventOrigin.BACKFILL);
            // S2.6b review, rounds 2 and 3: hooks write in this unit, so the evaluation, what they write and the
            // checkpoint with the post-evaluation version commit together, and a hook that throws rolls the unit back
            // for the backfill to retry. Only this unit ever records the version.
            postEvaluation.run(test.departmentId(), test.testDefinitionId(), this);
            if (outcome.readingsEvaluated() > 0) {
                int version = postEvaluation.currentVersion();
                QcBackfillProgress progress =
                        backfillProgress.findById(test.testDefinitionId()).orElse(null);
                if (progress == null) {
                    backfillProgress.saveAndFlush(new QcBackfillProgress(test, now(), version));
                } else if (progress.getPostEvaluationVersion() < version) {
                    progress.recordPostEvaluationVersion(version);
                    backfillProgress.flush();
                }
            }
            return outcome;
        });
    }

    /**
     * Deletes every backfill checkpoint in the caller's transaction, after bulk-written readings replaced the history
     * (plan S2.3b, seed ordering). Takes each test's QC lock first, so an evaluation still running finishes and its
     * checkpoint is deleted here too; later evaluations wait for this transaction and see the new readings.
     *
     * @throws IllegalStateException without an active transaction
     */
    void invalidateBackfillInCurrentTransaction() {
        Set<QcTestKey> tests = new LinkedHashSet<>(backfillProgress.findTestsWithLots());
        backfillProgress.findAll().forEach(progress -> tests.add(progress.testKey()));
        tests.forEach(test -> lock.lock(test.departmentId(), test.testDefinitionId()));
        backfillProgress.deleteAll();
        backfillProgress.flush();
    }

    /**
     * The visible tests with readings and no backfill checkpoint at the current post-evaluation version (none, or one
     * recorded before a hook of a higher version was installed; S2.6b review, round 3).
     *
     * @return in a fixed order
     */
    List<QcTestKey> pendingBackfillTests() {
        int version = postEvaluation.currentVersion();
        return Objects.requireNonNull(transactions.execute(status -> backfillProgress.findPendingTests(version)));
    }

    /**
     * Records a corrective action on a rejected run and closes its open review, in one transaction under the per-test
     * lock (plan S2.3a, S2.6b), and publishes {@link QcCorrectiveActionRecorded} with the action's id. Needs
     * {@code QC_CORRECTIVE_ACTION} in the run's department and a signed-in user (the action's {@code recorded_by}).
     * S2.6b's idempotent create calls this inside its own transaction.
     *
     * @param action what was done: not blank, at most {@link QcCorrectiveAction#MAX_LENGTH} characters, no control
     *     characters other than tab and line breaks
     * @return the action's id and the run's change (review OPEN to CLOSED)
     * @throws ErrorResponseException 404 for an unknown run or a run of a department where the scope holds neither
     *     {@code QC_READ} nor {@code QC_CORRECTIVE_ACTION}; 400 (field
     *     {@code action}) for an invalid text; 409 if the review is not OPEN or for a stale version (after one retry).
     *     Nothing is written in any of these cases.
     * @throws AccessDeniedException (403) for a readable run without {@code QC_CORRECTIVE_ACTION}, or outside a
     *     user scope
     */
    public QcCorrectiveActionOutcome recordCorrectiveAction(UUID runId, String action) {
        Objects.requireNonNull(runId, "runId");
        return write(() -> recordCorrectiveActionOnce(runId, action));
    }

    @Override
    public int recordOnOpenSyntheticRuns(
            UUID departmentId, UUID testDefinitionId, int runDay, UUID recordedBy, String action) {
        Objects.requireNonNull(departmentId, "departmentId");
        Objects.requireNonNull(testDefinitionId, "testDefinitionId");
        Objects.requireNonNull(recordedBy, "recordedBy");
        if (runDay < 0) {
            throw new IllegalArgumentException("runDay must not be negative");
        }
        return write(() -> recordSyntheticOnce(departmentId, testDefinitionId, runDay, recordedBy, action));
    }

    /**
     * The problem with a corrective action's text, or null if it is acceptable: not blank, at most
     * {@link QcCorrectiveAction#MAX_LENGTH} characters, no control characters other than tab and line breaks
     * (PostgreSQL cannot store NUL in text), and none of these, judged by Unicode code point (S2.6b reviews: privacy,
     * then Codex round 2 and the security review, so supplementary characters are not judged as two surrogates):
     * format characters (bidi controls, zero-width characters, the BOM, tag characters such as U+E0001), line and
     * paragraph separators, unpaired surrogates, private-use and unassigned code points. They can hide or reorder text
     * on screen or carry text nobody can read. Fixed messages, never the text. The length limit counts UTF-16 units,
     * which is never fewer than the code points the database counts.
     */
    static String actionTextProblem(String action) {
        if (action == null || action.isBlank()) {
            return "is required";
        }
        if (action.length() > QcCorrectiveAction.MAX_LENGTH) {
            return "must be at most " + QcCorrectiveAction.MAX_LENGTH + " characters";
        }
        if (action.codePoints().anyMatch(QcEvaluationService::refusedCodePoint)) {
            return "must not contain control characters";
        }
        return null;
    }

    /** See {@link #actionTextProblem}; an unpaired surrogate arrives here as its own code point (type SURROGATE). */
    private static boolean refusedCodePoint(int codePoint) {
        if (Character.isISOControl(codePoint)) {
            return codePoint != '\t' && codePoint != '\n' && codePoint != '\r';
        }
        return switch (Character.getType(codePoint)) {
            case Character.FORMAT,
                    Character.LINE_SEPARATOR,
                    Character.PARAGRAPH_SEPARATOR,
                    Character.SURROGATE,
                    Character.PRIVATE_USE,
                    Character.UNASSIGNED -> true;
            default -> false;
        };
    }

    // ---- one attempt each, inside a transaction ----

    private QcWriteResult createRunOnce(NewRun request) {
        UUID departmentId = Objects.requireNonNull(request.departmentId(), "departmentId");
        UUID testId = Objects.requireNonNull(request.testDefinitionId(), "testDefinitionId");
        AccessContext access = AccessContextHolder.require();
        access.requireDepartment(departmentId, Permission.QC_ENTER);
        UUID actor = access.userId().orElseThrow(() -> new AccessDeniedException(NOT_PERMITTED));
        List<FieldError> errors = new ArrayList<>();
        if (request.runAt() == null) {
            errors.add(new FieldError("runAt", "is required"));
        }
        List<NewReading> readings = request.readings() == null ? List.of() : request.readings();
        if (readings.isEmpty()) {
            errors.add(new FieldError("readings", "must contain at least one control reading"));
        }
        if (!errors.isEmpty()) {
            throw Problems.invalid(errors);
        }

        lock.lock(departmentId, testId);
        List<QcLot> readingLots = new ArrayList<>();
        Set<String> controlsInRun = new HashSet<>();
        for (int i = 0; i < readings.size(); i++) {
            String prefix = "readings[" + i + "].";
            QcLot lot = validLot(departmentId, testId, readings.get(i), prefix, errors);
            if (lot != null) {
                checkFitsRun(lot, request.runAt(), controlsInRun, prefix, errors);
            }
            readingLots.add(lot);
        }
        if (!errors.isEmpty()) {
            throw Problems.invalid(errors);
        }
        // S2.16: the plausible range only after every lot check passed, so an existing 400 is never replaced.
        for (int i = 0; i < readings.size(); i++) {
            checkPlausible(
                    request.plausibleRange(), readingLots.get(i), readings.get(i), "readings[" + i + "].", errors);
        }
        if (!errors.isEmpty()) {
            throw Problems.invalid(errors);
        }
        QcRun run = runs.saveAndFlush(new QcRun(departmentId, testId, request.runAt()));
        List<UUID> readingIds = new ArrayList<>();
        for (int i = 0; i < readings.size(); i++) {
            readingIds.add(saveReading(run, readingLots.get(i), readings.get(i), actor, "readings[" + i + "]."));
        }
        flushReadings("readings");
        readingIds.forEach(reading -> publishRecorded(departmentId, testId, run.getId(), reading));
        return new QcWriteResult(
                run.getId(), readingIds, evaluateLocked(departmentId, testId, now(), QcEventOrigin.ENTRY));
    }

    private QcWriteResult addReadingOnce(UUID runId, NewReading reading, QcPlausibleRange plausibleRange) {
        AccessContext access = AccessContextHolder.require();
        // As the entry service's own check: 404 without QC_READ or QC_ENTER there, first (adversarial review).
        QcRunKey key = runs.findKeyById(runId)
                .filter(found -> access.hasPermission(found.departmentId(), Permission.QC_READ)
                        || access.hasPermission(found.departmentId(), Permission.QC_ENTER))
                .orElseThrow(() -> Problems.notFound(RUN_NOT_FOUND));
        access.requireDepartment(key.departmentId(), Permission.QC_ENTER);
        UUID actor = access.userId().orElseThrow(() -> new AccessDeniedException(NOT_PERMITTED));

        lock.lock(key.departmentId(), key.testDefinitionId());
        QcRun run = runs.findById(runId).orElseThrow(() -> Problems.notFound(RUN_NOT_FOUND));
        List<FieldError> errors = new ArrayList<>();
        QcLot lot = validLot(key.departmentId(), key.testDefinitionId(), reading, "", errors);
        if (lot != null) {
            Set<String> controlsInRun = new HashSet<>();
            List<UUID> lotsInRun = measurements.findByQcRunId(runId).stream()
                    .map(QcMeasurement::getQcLotId)
                    .toList();
            lots.findAllById(lotsInRun).forEach(existing -> controlsInRun.add(controlOf(existing)));
            checkFitsRun(lot, run.getRunAt(), controlsInRun, "", errors);
        }
        if (!errors.isEmpty()) {
            throw Problems.invalid(errors);
        }
        checkPlausible(plausibleRange, lot, reading, "", errors);
        if (!errors.isEmpty()) {
            throw Problems.invalid(errors);
        }
        UUID readingId = saveReading(run, lot, reading, actor, "");
        flushReadings("lotId");
        publishRecorded(key.departmentId(), key.testDefinitionId(), runId, readingId);
        return new QcWriteResult(
                runId,
                List.of(readingId),
                evaluateLocked(key.departmentId(), key.testDefinitionId(), now(), QcEventOrigin.ENTRY));
    }

    private QcCorrectiveActionOutcome recordCorrectiveActionOnce(UUID runId, String action) {
        AccessContext access = AccessContextHolder.require();
        // As the review service's own check: 404 without QC_READ or the write there, first (adversarial review).
        QcRunKey key = runs.findKeyById(runId)
                .filter(found -> access.hasPermission(found.departmentId(), Permission.QC_READ)
                        || access.hasPermission(found.departmentId(), Permission.QC_CORRECTIVE_ACTION))
                .orElseThrow(() -> Problems.notFound(RUN_NOT_FOUND));
        access.requireDepartment(key.departmentId(), Permission.QC_CORRECTIVE_ACTION);
        UUID actor = access.userId().orElseThrow(() -> new AccessDeniedException(NOT_PERMITTED));
        String problem = actionTextProblem(action);
        if (problem != null) {
            throw Problems.invalid("action", problem);
        }

        lock.lock(key.departmentId(), key.testDefinitionId());
        // Privacy review of S2.6b: never close a review on a verdict a pending evaluation could still change (503).
        snapshot.requireEvaluated(key.departmentId(), key.testDefinitionId());
        QcRun run = runs.findById(runId).orElseThrow(() -> Problems.notFound(RUN_NOT_FOUND));
        if (run.getReviewState() != QcReviewState.OPEN) {
            throw Problems.conflict(NOT_OPEN_TITLE, NOT_OPEN_DETAIL);
        }
        return closeWithAction(run, action, actor);
    }

    /**
     * Writes the corrective action, closes the run's OPEN review at the same instant and publishes
     * {@link QcCorrectiveActionRecorded}. The caller holds the per-test lock and has checked that the review is OPEN.
     */
    private QcCorrectiveActionOutcome closeWithAction(QcRun run, String action, UUID actor) {
        Instant at = now();
        QcRunStatus status = run.getStatus();
        QcCorrectiveAction recorded = correctiveActions.save(new QcCorrectiveAction(run, action, actor, at));
        QcReviewTransition transition = run.closeReview(at);
        runs.flush();
        events.publishEvent(
                new QcCorrectiveActionRecorded(UuidV7.next(), run.getDepartmentId(), run.getId(), recorded.getId()));
        return new QcCorrectiveActionOutcome(
                recorded.getId(),
                new QcRunChange(
                        run.getId(), status, status, QcReviewState.OPEN, run.getReviewState(), transition, Set.of()));
    }

    /**
     * The synthetic seed's corrective actions (plan S2.6b; {@link QcSyntheticCorrectiveActions}); see there. One
     * attempt, in the caller's transaction or its own.
     */
    private int recordSyntheticOnce(
            UUID departmentId, UUID testDefinitionId, int runDay, UUID recordedBy, String action) {
        AccessContext access = AccessContextHolder.require();
        if (!(access.scope() instanceof ExecutionScope.SystemScope)) {
            throw new AccessDeniedException(NOT_PERMITTED);
        }
        String problem = actionTextProblem(action);
        if (problem != null) {
            throw Problems.invalid("action", problem);
        }
        lock.lock(departmentId, testDefinitionId);
        if (measurements.existsByDepartmentIdAndTestDefinitionIdAndEvaluatedAtIsNull(departmentId, testDefinitionId)) {
            return 0; // not evaluated yet: the pass that evaluates it asks again
        }
        List<QcRun> testRuns = runs.findByDepartmentIdAndTestDefinitionId(departmentId, testDefinitionId);
        if (testRuns.isEmpty()) {
            return 0;
        }
        LocalDate firstDay = testRuns.stream()
                .map(run -> guyanaDay(run.getRunAt()))
                .min(LocalDate::compareTo)
                .orElseThrow();
        // S3.13 U4a4a: a test that does not run every day (the HIV ELISA runs on working days only) may have no run
        // on the target day, so the action goes to the test's next run day on or after it. A test that runs every day
        // (Haem/Chem) always has a run on the target day, so its day is unchanged. No run on or after it: nothing.
        LocalDate target = firstDay.plusDays(runDay);
        Optional<LocalDate> nextRunDay = testRuns.stream()
                .map(run -> guyanaDay(run.getRunAt()))
                .filter(candidate -> !candidate.isBefore(target))
                .min(LocalDate::compareTo);
        if (nextRunDay.isEmpty()) {
            return 0;
        }
        LocalDate day = nextRunDay.get();
        int recorded = 0;
        for (QcRun run : testRuns.stream()
                .filter(candidate -> candidate.isSynthetic()
                        && candidate.getReviewState() == QcReviewState.OPEN
                        && guyanaDay(candidate.getRunAt()).equals(day))
                .sorted(Comparator.comparing(QcRun::getRunAt).thenComparing(QcRun::getId))
                .toList()) {
            // A run reopened after an earlier action is never closed again automatically.
            if (correctiveActions
                    .findByQcRunIdOrderByRecordedAtAscIdAsc(run.getId())
                    .isEmpty()) {
                closeWithAction(run, action, recordedBy);
                recorded++;
            }
        }
        return recorded;
    }

    private static LocalDate guyanaDay(Instant at) {
        return at.atZone(GUYANA).toLocalDate();
    }

    // ---- the evaluation (caller holds the per-test lock) ----

    /**
     * Evaluates the complete history of one department and test and writes what changed. The caller has checked the
     * permission and holds the per-test lock in the current transaction.
     *
     * @param origin {@code ENTRY} after a new reading was recorded, {@code BACKFILL} for stored readings only
     */
    private QcEvaluationOutcome evaluateLocked(UUID departmentId, UUID testId, Instant now, QcEventOrigin origin) {
        Map<UUID, QcLotTargets> targets = new HashMap<>();
        for (QcLot lot : lots.findByDepartmentIdAndTestDefinitionIdOrderByValidFrom(departmentId, testId)) {
            targets.put(lot.getId(), QcLotTargets.of(lot));
        }
        List<QcMeasurement> history = measurements.findByDepartmentIdAndTestDefinitionId(departmentId, testId);
        Map<UUID, QcMeasurement> byId = new HashMap<>();
        Map<UUID, EnumSet<QcViolation>> storedRejectRules = new HashMap<>();
        List<QcReading> readings = new ArrayList<>(history.size());
        for (QcMeasurement measurement : history) {
            QcLotTargets lot = targets.get(measurement.getQcLotId());
            if (lot == null) {
                throw new IllegalStateException("A QC reading's lot is not among its test's lots.");
            }
            readings.add(QcReading.of(measurement, lot));
            byId.put(measurement.getId(), measurement);
            storedRejectRules
                    .computeIfAbsent(measurement.getQcRunId(), run -> EnumSet.noneOf(QcViolation.class))
                    .addAll(rejectRules(measurement.getViolations()));
        }

        QcStreamEvaluation evaluation;
        try {
            evaluation = QcEvaluator.evaluateStream(readings);
        } catch (InvalidQcStreamException misconfigured) {
            // The exception names lots by id only; it is not echoed to the caller.
            log.warn("QC evaluation refused: a control lot is misconfigured");
            throw Problems.conflict(MISCONFIGURED_TITLE, MISCONFIGURED_DETAIL);
        }

        List<UUID> changedReadings = new ArrayList<>();
        for (ReadingEvaluation result : evaluation.readings()) {
            QcMeasurement measurement = byId.get(result.readingId());
            if (!measurement.isEvaluated()
                    || !sameNumber(measurement.getZScore(), result.zScore())
                    || !measurement.getViolations().equals(result.violations())) {
                measurement.recordEvaluation(result.zScore(), result.violations(), now);
                changedReadings.add(measurement.getId());
            }
        }

        Map<UUID, QcRun> runsById = new HashMap<>();
        runs.findByDepartmentIdAndTestDefinitionId(departmentId, testId).forEach(run -> runsById.put(run.getId(), run));
        List<QcRunChange> runChanges = new ArrayList<>();
        for (RunEvaluation result : evaluation.runs()) {
            QcRun run = runsById.get(result.runId());
            if (run == null) {
                throw new IllegalStateException("A QC reading's run is not among its test's runs.");
            }
            Set<QcViolation> added = rejectRules(result.violations());
            added.removeAll(storedRejectRules.getOrDefault(result.runId(), EnumSet.noneOf(QcViolation.class)));
            QcRunStatus previousStatus = run.getStatus();
            QcReviewState previousReview = run.getReviewState();
            QcReviewTransition transition = run.applyEvaluation(result.status(), !added.isEmpty(), now);
            if (previousStatus != result.status() || transition != QcReviewTransition.UNCHANGED || !added.isEmpty()) {
                runChanges.add(new QcRunChange(
                        run.getId(),
                        previousStatus,
                        run.getStatus(),
                        previousReview,
                        run.getReviewState(),
                        transition,
                        added));
            }
        }
        measurements.flush();
        runChanges.forEach(change -> publishRunEvents(departmentId, change, origin));
        return new QcEvaluationOutcome(departmentId, testId, history.size(), changedReadings, runChanges);
    }

    // ---- events (inside the write transaction, after the flush) ----

    private void publishRecorded(UUID departmentId, UUID testId, UUID runId, UUID readingId) {
        events.publishEvent(new QcMeasurementRecorded(UuidV7.next(), departmentId, testId, runId, readingId));
    }

    private void publishRunEvents(UUID departmentId, QcRunChange change, QcEventOrigin origin) {
        if (!change.rejectRulesAdded().isEmpty()) {
            List<String> codes = change.rejectRulesAdded().stream()
                    .sorted()
                    .map(QcViolation::code)
                    .toList();
            events.publishEvent(new QcRunRejectRulesAdded(UuidV7.next(), departmentId, change.runId(), codes, origin));
        }
        if (change.transition() == QcReviewTransition.REOPENED) {
            events.publishEvent(new QcRunReopened(UuidV7.next(), departmentId, change.runId(), origin));
        }
        if (change.previousStatus() == QcRunStatus.REJECTED && change.status() != QcRunStatus.REJECTED) {
            // Plan S2.6a: whatever the review state (OPEN went back to NONE, CLOSED stays CLOSED).
            events.publishEvent(new QcRunRejectionCleared(
                    UuidV7.next(),
                    departmentId,
                    change.runId(),
                    change.previousStatus().name(),
                    change.status().name(),
                    origin));
        }
    }

    // ---- helpers ----

    /** The reading's lot if it is a control lot of this department and test and the value fits it; else errors. */
    private QcLot validLot(UUID departmentId, UUID testId, NewReading reading, String prefix, List<FieldError> errors) {
        if (reading == null) {
            errors.add(new FieldError(
                    prefix.isEmpty() ? "reading" : prefix.substring(0, prefix.length() - 1), "is required"));
            return null;
        }
        if (reading.measuredAt() == null) {
            errors.add(new FieldError(prefix + "measuredAt", "is required"));
        }
        QcLot lot = reading.lotId() == null
                ? null
                : lots.findById(reading.lotId())
                        .filter(found -> found.getDepartmentId().equals(departmentId)
                                && found.getTestDefinitionId().equals(testId))
                        .orElse(null);
        if (lot == null) {
            errors.add(new FieldError(prefix + "lotId", "is not a control lot of this test"));
            return null;
        }
        // A limit control (S3.13 U4a, D107) is read as a number, like a numeric one.
        boolean numeric = switch (lot.getControlType()) {
            case NUMERIC, LIMIT -> true;
            case CATEGORICAL -> false;
        };
        if (numeric && (reading.valueNumeric() == null || reading.valueText() != null)) {
            errors.add(new FieldError(prefix + "value", "must be a number for this control"));
        } else if (!numeric && (reading.valueText() == null || reading.valueNumeric() != null)) {
            errors.add(new FieldError(prefix + "value", "must be a coded reading such as POS for this control"));
        }
        return lot;
    }

    /**
     * Plan S2.16: a numeric control reading must lie within the test's plausible range (both bounds included), and so
     * must a limit control reading (S3.13 U4a, D107: the range of the qualitative form's value field, e.g. 0.000 to
     * 4.000 OD); kit controls and tests without a range are not checked. Field {@code <prefix>value}, with the range's
     * message.
     */
    private static void checkPlausible(
            QcPlausibleRange range, QcLot lot, NewReading reading, String prefix, List<FieldError> errors) {
        boolean ranged = switch (lot.getControlType()) {
            case NUMERIC, LIMIT -> true;
            case CATEGORICAL -> false;
        };
        if (range != null && ranged && reading.valueNumeric() != null && !range.contains(reading.valueNumeric())) {
            errors.add(new FieldError(prefix + "value", range.message()));
        }
    }

    /**
     * Plan S2.6a: the lot must be in use on the run's date ({@code valid_from <= run_at < valid_to}), and a run holds at
     * most one reading of each control level (numeric) or kit control (categorical). {@code controlsInRun} holds the
     * controls already in the run and gains this lot's. The period of use is read as stored now, under the lock
     * ({@link QcLotRepository#findPeriodById}), never from a lot entity loaded earlier in the transaction: a lot
     * retired while this entry waited for the lock is judged retired (Codex review of S2.6a).
     */
    private void checkFitsRun(
            QcLot lot, Instant runAt, Set<String> controlsInRun, String prefix, List<FieldError> errors) {
        if (runAt != null) {
            Instant at = QcTimestamps.atDatabasePrecision(runAt);
            boolean inUse = lots.findPeriodById(lot.getId())
                    .map(period -> period.inUseAt(at))
                    .orElse(false);
            if (!inUse) {
                errors.add(new FieldError(prefix + "lotId", LOT_NOT_IN_USE));
                return;
            }
        }
        if (!controlsInRun.add(controlOf(lot))) {
            errors.add(new FieldError(prefix + "lotId", CONTROL_REPEATED));
        }
    }

    /**
     * The control a lot stands for within a run: its level (numeric and limit) or its kit control name (categorical).
     */
    private static String controlOf(QcLot lot) {
        return switch (lot.getControlType()) {
            case NUMERIC, LIMIT -> "level:" + lot.getLevel();
            case CATEGORICAL -> "control:" + lot.getControlName();
        };
    }

    /**
     * Writes the new readings. Under the per-test lock the checks above already refused a repeated control, so the
     * unique {@code (qc_run_id, qc_lot_id)} constraint (V19) can only be met by a writer that bypassed the lock; it is
     * answered like the check.
     */
    private void flushReadings(String field) {
        try {
            measurements.flush();
        } catch (DataIntegrityViolationException failure) {
            if (Constraints.violated(failure, "qc_measurement_run_lot_key")) {
                throw Problems.invalid(field, CONTROL_REPEATED);
            }
            throw failure;
        }
    }

    private UUID saveReading(QcRun run, QcLot lot, NewReading reading, UUID actor, String prefix) {
        QcMeasurement measurement;
        try {
            measurement = switch (lot.getControlType()) {
                case NUMERIC -> QcMeasurement.numeric(run, lot, reading.valueNumeric(), actor, reading.measuredAt());
                case CATEGORICAL ->
                    QcMeasurement.categorical(run, lot, reading.valueText(), actor, reading.measuredAt());
                case LIMIT -> QcMeasurement.limit(run, lot, reading.valueNumeric(), actor, reading.measuredAt());
            };
        } catch (IllegalArgumentException invalid) {
            throw Problems.invalid(prefix + "value", "must be a coded reading such as POS for this control");
        }
        return measurements.save(measurement).getId();
    }

    /**
     * Runs one attempt in its own transaction and retries it once on a stale version (409 after that); inside the
     * caller's transaction it joins it and a stale version is 409 at once (see the class description).
     */
    private <T> T write(Supplier<T> attempt) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            try {
                return attempt.get();
            } catch (OptimisticLockingFailureException stale) {
                throw staleConflict();
            }
        }
        try {
            return transactions.execute(status -> attempt.get());
        } catch (OptimisticLockingFailureException stale) {
            log.info("QC write met a stale version; retrying it once");
        }
        try {
            return transactions.execute(status -> attempt.get());
        } catch (OptimisticLockingFailureException staleAgain) {
            log.warn("QC write met a stale version again; answered 409");
            throw staleConflict();
        }
    }

    private static ErrorResponseException staleConflict() {
        return new QcStaleVersionException();
    }

    private static EnumSet<QcViolation> rejectRules(Set<QcViolation> violations) {
        EnumSet<QcViolation> reject = EnumSet.noneOf(QcViolation.class);
        reject.addAll(violations);
        reject.remove(QcViolation.RULE_1_2S);
        return reject;
    }

    private static boolean sameNumber(BigDecimal a, BigDecimal b) {
        return a == null ? b == null : b != null && a.compareTo(b) == 0;
    }

    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }
}
