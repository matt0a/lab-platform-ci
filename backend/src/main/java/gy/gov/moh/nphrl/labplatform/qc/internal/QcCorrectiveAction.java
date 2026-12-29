package gy.gov.moh.nphrl.labplatform.qc.internal;

import gy.gov.moh.nphrl.labplatform.identity.DepartmentFilter;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import org.hibernate.annotations.Filter;
import org.hibernate.annotations.Immutable;
import org.hibernate.annotations.UuidGenerator;

/**
 * What was done about a rejected QC run (table {@code qc_corrective_action}, V20, plan S2.6b). Recording one closes the
 * run's OPEN review in the same transaction ({@link QcEvaluationService#recordCorrectiveAction}); a run reopened by a
 * later reject rule keeps its earlier actions. Department-owned (department filter, write guard); written once and
 * never changed.
 */
@Entity
@Table(name = "qc_corrective_action")
@Filter(name = DepartmentFilter.NAME)
@Immutable
public class QcCorrectiveAction {

    /** Most characters of an action (the database counts code points; Java's UTF-16 length is never smaller). */
    public static final int MAX_LENGTH = 1000;

    @Id
    @GeneratedValue
    @UuidGenerator(style = UuidGenerator.Style.VERSION_7)
    private UUID id;

    @Column(name = "department_id", nullable = false, updatable = false)
    private UUID departmentId;

    @Column(name = "test_definition_id", nullable = false, updatable = false)
    private UUID testDefinitionId;

    @Column(name = "qc_run_id", nullable = false, updatable = false)
    private UUID qcRunId;

    @Column(nullable = false, updatable = false)
    private String action;

    @Column(name = "recorded_by", nullable = false, updatable = false)
    private UUID recordedBy;

    @Column(name = "recorded_at", nullable = false, updatable = false)
    private Instant recordedAt;

    /** Every MVP row is synthetic (plan §2.3); the main app will set this from the data source. */
    @Column(name = "is_synthetic", nullable = false, updatable = false)
    private boolean synthetic = true;

    protected QcCorrectiveAction() {
        // for JPA
    }

    /**
     * An action on {@code run}, copying its department and test.
     *
     * @param action the text as checked by the caller (not blank, at most {@link #MAX_LENGTH} characters)
     */
    public QcCorrectiveAction(QcRun run, String action, UUID recordedBy, Instant recordedAt) {
        Objects.requireNonNull(run, "run");
        this.departmentId = run.getDepartmentId();
        this.testDefinitionId = run.getTestDefinitionId();
        this.qcRunId = Objects.requireNonNull(run.getId(), "run must be saved first");
        this.action = Objects.requireNonNull(action, "action");
        this.recordedBy = Objects.requireNonNull(recordedBy, "recordedBy");
        this.recordedAt = QcTimestamps.atDatabasePrecision(Objects.requireNonNull(recordedAt, "recordedAt"));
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

    public UUID getQcRunId() {
        return qcRunId;
    }

    public String getAction() {
        return action;
    }

    public UUID getRecordedBy() {
        return recordedBy;
    }

    public Instant getRecordedAt() {
        return recordedAt;
    }

    public boolean isSynthetic() {
        return synthetic;
    }

    /** Leaves out the text. */
    @Override
    public String toString() {
        return "QcCorrectiveAction[id=" + id + ", run=" + qcRunId + "]";
    }
}
