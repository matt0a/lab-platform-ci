package gy.gov.moh.nphrl.labplatform.qc.internal;

import gy.gov.moh.nphrl.labplatform.identity.DepartmentFilter;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import org.hibernate.annotations.Filter;
import org.hibernate.annotations.UuidGenerator;

/**
 * One analytical run of a test (table {@code qc_run}, V5, V11, V12): its derived QC verdict ({@link QcRunStatus})
 * and its review life cycle ({@link QcReviewState}). Department-owned: the department filter scopes it by
 * {@link #getDepartmentId()}. Status and review change only through {@link #applyEvaluation} and
 * {@link #closeReview}, which the QC evaluation service calls under the per-test QC lock.
 */
@Entity
@Table(name = "qc_run")
@Filter(name = DepartmentFilter.NAME)
public class QcRun {

    @Id
    @GeneratedValue
    @UuidGenerator(style = UuidGenerator.Style.VERSION_7)
    private UUID id;

    @Column(name = "department_id", nullable = false, updatable = false)
    private UUID departmentId;

    @Column(name = "test_definition_id", nullable = false, updatable = false)
    private UUID testDefinitionId;

    @Column(name = "run_at", nullable = false, updatable = false)
    private Instant runAt;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private QcRunStatus status;

    /** Every MVP row is synthetic (plan §2.3); the main app will set this from the data source. */
    @Column(name = "is_synthetic", nullable = false, updatable = false)
    private boolean synthetic = true;

    @Enumerated(EnumType.STRING)
    @Column(name = "review_state", nullable = false)
    private QcReviewState reviewState = QcReviewState.NONE;

    @Column(name = "review_changed_at")
    private Instant reviewChangedAt;

    @Version
    private long version;

    protected QcRun() {
        // for JPA
    }

    /** A new run, {@link QcRunStatus#ACCEPTED} with review NONE until a reading breaks a rule. */
    public QcRun(UUID departmentId, UUID testDefinitionId, Instant runAt) {
        this.departmentId = Objects.requireNonNull(departmentId, "departmentId");
        this.testDefinitionId = Objects.requireNonNull(testDefinitionId, "testDefinitionId");
        this.runAt = QcTimestamps.atDatabasePrecision(Objects.requireNonNull(runAt, "runAt"));
        this.status = QcRunStatus.ACCEPTED;
    }

    /**
     * Records the run's derived status from a QC evaluation and moves its review accordingly (plan S2.3a):
     *
     * <ul>
     *   <li>REJECTED while review is NONE: OPEN ({@link QcReviewTransition#OPENED});
     *   <li>REJECTED while CLOSED, with a reject rule the run did not have before: OPEN again
     *       ({@link QcReviewTransition#REOPENED}); without one it stays CLOSED;
     *   <li>no longer REJECTED while OPEN: NONE ({@link QcReviewTransition#CLEARED});
     *   <li>no longer REJECTED while CLOSED: stays CLOSED (the history is kept).
     * </ul>
     *
     * Nothing changes (and Hibernate writes nothing) when the status is the same and no transition applies.
     *
     * @param derived the status the evaluation derived for the run's readings
     * @param rejectRulesAdded whether the evaluation found a reject rule that the run's stored readings did not carry
     * @param at when the evaluation was made; becomes {@link #getReviewChangedAt()} if the review moves
     * @return the review transition
     */
    public QcReviewTransition applyEvaluation(QcRunStatus derived, boolean rejectRulesAdded, Instant at) {
        Objects.requireNonNull(derived, "derived");
        Objects.requireNonNull(at, "at");
        this.status = derived;
        QcReviewTransition transition;
        if (derived == QcRunStatus.REJECTED) {
            transition = switch (reviewState) {
                case NONE -> QcReviewTransition.OPENED;
                case CLOSED -> rejectRulesAdded ? QcReviewTransition.REOPENED : QcReviewTransition.UNCHANGED;
                case OPEN -> QcReviewTransition.UNCHANGED;
            };
        } else {
            transition = reviewState == QcReviewState.OPEN ? QcReviewTransition.CLEARED : QcReviewTransition.UNCHANGED;
        }
        switch (transition) {
            case OPENED, REOPENED -> moveReview(QcReviewState.OPEN, at);
            case CLEARED -> moveReview(QcReviewState.NONE, at);
            default -> {
                // no review change
            }
        }
        return transition;
    }

    /**
     * Closes an OPEN review (a corrective action was taken).
     *
     * @throws IllegalStateException if the review is not OPEN; nothing changes
     */
    public QcReviewTransition closeReview(Instant at) {
        Objects.requireNonNull(at, "at");
        if (reviewState != QcReviewState.OPEN) {
            throw new IllegalStateException("only an open review can be closed");
        }
        moveReview(QcReviewState.CLOSED, at);
        return QcReviewTransition.CLOSED;
    }

    private void moveReview(QcReviewState newState, Instant at) {
        this.reviewState = newState;
        this.reviewChangedAt = QcTimestamps.atDatabasePrecision(at);
    }

    public UUID getId() {
        return id;
    }

    public UUID getDepartmentId() {
        return departmentId;
    }

    public UUID getTestDefinitionId() {
        return testDefinitionId;
    }

    public Instant getRunAt() {
        return runAt;
    }

    public QcRunStatus getStatus() {
        return status;
    }

    public boolean isSynthetic() {
        return synthetic;
    }

    public QcReviewState getReviewState() {
        return reviewState;
    }

    /** When the review state last changed; null while it never has. */
    public Instant getReviewChangedAt() {
        return reviewChangedAt;
    }

    public long getVersion() {
        return version;
    }
}
