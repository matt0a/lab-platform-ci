package gy.gov.moh.nphrl.labplatform.alerts.internal;

import gy.gov.moh.nphrl.labplatform.identity.DepartmentFilter;
import gy.gov.moh.nphrl.labplatform.shared.InstallationProvenanceListener;
import gy.gov.moh.nphrl.labplatform.shared.InstallationStamped;
import gy.gov.moh.nphrl.labplatform.shared.Provenance;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityListeners;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.Objects;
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
@EntityListeners(InstallationProvenanceListener.class)
public class AlertEvent implements InstallationStamped {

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

    /** Whether the row is real or synthetic. Alerts are inserted by {@code AlertJdbc} alone, with their subject's flag. */
    @Column(name = "is_synthetic", nullable = false, updatable = false)
    private Provenance provenance;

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

    /**
     * For readers: whether the alert is synthetic.
     *
     * @throws IllegalStateException before the alert is saved, while nothing is stated yet
     */
    public boolean isSynthetic() {
        return provenance().synthetic();
    }

    /**
     * For copies: a record made from this alert takes the same value.
     *
     * @throws IllegalStateException before the alert is saved, while nothing is stated yet
     */
    public Provenance provenance() {
        if (provenance == null) {
            throw new IllegalStateException("The alert's synthetic flag is not stated yet.");
        }
        return provenance;
    }

    @Override
    public boolean provenanceStated() {
        return provenance != null;
    }

    @Override
    public void stampProvenance(Provenance stated) {
        Objects.requireNonNull(stated, "stated");
        if (provenance != null) {
            throw new IllegalStateException("The alert's synthetic flag is already stated.");
        }
        this.provenance = stated;
    }

    @Override
    public String toString() {
        return "AlertEvent[id=" + id + ", subject=" + subjectType + ", rule=" + ruleCode + "]";
    }
}
