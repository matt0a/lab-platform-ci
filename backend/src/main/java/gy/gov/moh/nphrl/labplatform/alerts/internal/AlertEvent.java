package gy.gov.moh.nphrl.labplatform.alerts.internal;

import gy.gov.moh.nphrl.labplatform.identity.DepartmentFilter;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.Filter;
import org.hibernate.annotations.Immutable;

/**
 * One alert (table {@code alert_event}, V25, plan S3.3): a rule found on a typed subject. Department-owned (department
 * filter, write guard). Read-only here: rows are inserted idempotently by {@link AlertJdbc} and never changed.
 */
@Entity
@Table(name = "alert_event")
@Filter(name = DepartmentFilter.NAME)
@Immutable
public class AlertEvent {

    @Id
    private UUID id;

    @Column(name = "department_id", nullable = false, updatable = false)
    private UUID departmentId;

    @Enumerated(EnumType.STRING)
    @Column(name = "subject_type", nullable = false, updatable = false)
    private AlertSubjectType subjectType;

    @Column(name = "qc_run_id", updatable = false)
    private UUID qcRunId;

    @Column(name = "result_id", updatable = false)
    private UUID resultId;

    @Column(name = "rule_code", nullable = false, updatable = false)
    private String ruleCode;

    @Column(name = "raised_at", nullable = false, updatable = false)
    private Instant raisedAt;

    /** Every MVP row is synthetic (plan §2.3). */
    @Column(name = "is_synthetic", nullable = false, updatable = false)
    private boolean synthetic = true;

    protected AlertEvent() {
        // for JPA
    }

    public UUID getId() {
        return id;
    }

    public UUID getDepartmentId() {
        return departmentId;
    }

    public AlertSubjectType getSubjectType() {
        return subjectType;
    }

    /** The QC run, for {@link AlertSubjectType#QC_RUN}; null otherwise. */
    public UUID getQcRunId() {
        return qcRunId;
    }

    /** The result, for {@link AlertSubjectType#RESULT}; null otherwise. */
    public UUID getResultId() {
        return resultId;
    }

    public String getRuleCode() {
        return ruleCode;
    }

    public Instant getRaisedAt() {
        return raisedAt;
    }

    public boolean isSynthetic() {
        return synthetic;
    }

    @Override
    public String toString() {
        return "AlertEvent[id=" + id + ", subject=" + subjectType + ", rule=" + ruleCode + "]";
    }
}
