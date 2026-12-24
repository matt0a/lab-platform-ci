package gy.gov.moh.nphrl.labplatform.qc.internal;

import gy.gov.moh.nphrl.labplatform.identity.DepartmentFilter;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import org.hibernate.annotations.Filter;

/**
 * The checkpoint of the QC backfill for one test (table {@code qc_backfill_progress}, V15, plan S2.3b): the test's
 * complete QC history was evaluated at {@link #getCompletedAt()}. Written in the transaction of that evaluation;
 * department-owned, so the department filter scopes it and the write guard covers it. Since S2.6b (Codex review round
 * 3, V21) it also records the post-evaluation version its unit completed, raised by a later unit when a hook of a
 * higher version is installed; nothing else about it changes.
 */
@Entity
@Table(name = "qc_backfill_progress")
@Filter(name = DepartmentFilter.NAME)
public class QcBackfillProgress {

    @Id
    @Column(name = "test_definition_id", nullable = false, updatable = false)
    private UUID testDefinitionId;

    @Column(name = "department_id", nullable = false, updatable = false)
    private UUID departmentId;

    @Column(name = "completed_at", nullable = false, updatable = false)
    private Instant completedAt;

    @Column(name = "post_evaluation_version", nullable = false)
    private int postEvaluationVersion;

    protected QcBackfillProgress() {
        // for JPA
    }

    QcBackfillProgress(QcTestKey test, Instant completedAt, int postEvaluationVersion) {
        this.testDefinitionId = test.testDefinitionId();
        this.departmentId = test.departmentId();
        this.completedAt = QcTimestamps.atDatabasePrecision(Objects.requireNonNull(completedAt, "completedAt"));
        if (postEvaluationVersion < 0) {
            throw new IllegalArgumentException("postEvaluationVersion must not be negative");
        }
        this.postEvaluationVersion = postEvaluationVersion;
    }

    public int getPostEvaluationVersion() {
        return postEvaluationVersion;
    }

    /** A later backfill unit completed the post-evaluation phase at a higher version. */
    void recordPostEvaluationVersion(int version) {
        if (version < postEvaluationVersion) {
            throw new IllegalArgumentException("the post-evaluation version never goes down");
        }
        this.postEvaluationVersion = version;
    }

    public UUID getTestDefinitionId() {
        return testDefinitionId;
    }

    public UUID getDepartmentId() {
        return departmentId;
    }

    public Instant getCompletedAt() {
        return completedAt;
    }

    QcTestKey testKey() {
        return new QcTestKey(departmentId, testDefinitionId);
    }
}
