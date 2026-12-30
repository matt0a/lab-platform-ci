package gy.gov.moh.nphrl.labplatform.qc.internal;

import gy.gov.moh.nphrl.labplatform.identity.DepartmentFilter;
import gy.gov.moh.nphrl.labplatform.shared.InstallationProvenanceListener;
import gy.gov.moh.nphrl.labplatform.shared.InstallationStamped;
import gy.gov.moh.nphrl.labplatform.shared.Provenance;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityListeners;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.hibernate.annotations.Filter;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.annotations.UuidGenerator;
import org.hibernate.type.SqlTypes;

/**
 * One control reading in a QC run (table {@code qc_measurement}, V5). Department-owned: the department filter
 * scopes it by {@link #getDepartmentId()}. The run and lot are referenced by id; the factories copy
 * department, test and control type from them and refuse a run and lot of different tests, and the composite FKs
 * enforce the same in the database.
 *
 * <p>Two parts with different rules:
 *
 * <ul>
 *   <li>The <b>raw reading</b> (department, test, control type, run, lot, value, measured at, entered by) is written
 *       once: every such column is {@code updatable = false}, so Hibernate never includes it in an UPDATE. A wrong
 *       reading is followed by a new run, never edited.
 *   <li>The <b>evaluation</b> (z-score, violations, evaluated at) is derived by the QC engine, possibly later than
 *       the reading (seeded readings are evaluated at startup), and may be recorded again. It changes only through
 *       {@link #recordEvaluation}, under optimistic locking ({@link Version}).
 * </ul>
 */
@Entity
@Table(name = "qc_measurement")
@Filter(name = DepartmentFilter.NAME)
@EntityListeners(InstallationProvenanceListener.class)
public class QcMeasurement implements InstallationStamped {

    private static final Pattern CODE = Pattern.compile("[A-Z][A-Z0-9_]{0,31}");

    @Id
    @GeneratedValue
    @UuidGenerator(style = UuidGenerator.Style.VERSION_7)
    private UUID id;

    // ---- raw reading: never updated ----

    @Column(name = "department_id", nullable = false, updatable = false)
    private UUID departmentId;

    @Column(name = "test_definition_id", nullable = false, updatable = false)
    private UUID testDefinitionId;

    @Enumerated(EnumType.STRING)
    @Column(name = "control_type", nullable = false, updatable = false)
    private ControlType controlType;

    @Column(name = "qc_run_id", nullable = false, updatable = false)
    private UUID qcRunId;

    @Column(name = "qc_lot_id", nullable = false, updatable = false)
    private UUID qcLotId;

    @Column(name = "value_numeric", updatable = false)
    private BigDecimal valueNumeric;

    @Column(name = "value_text", updatable = false)
    private String valueText;

    @Column(name = "measured_at", nullable = false, updatable = false)
    private Instant measuredAt;

    @Column(name = "entered_by", nullable = false, updatable = false)
    private UUID enteredBy;

    /** Whether the row is real or synthetic: null until it is stamped, at insert, with what the installation states. */
    @Column(name = "is_synthetic", nullable = false, updatable = false)
    private Provenance provenance;

    // ---- evaluation: changed only by recordEvaluation ----

    @Column(name = "z_score")
    private BigDecimal zScore;

    /** Violation codes ({@code text[]}); exposed as a set of {@link QcViolation}. */
    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(nullable = false)
    private String[] violations = new String[0];

    @Column(name = "evaluated_at")
    private Instant evaluatedAt;

    @Version
    private long version;

    protected QcMeasurement() {
        // for JPA
    }

    private QcMeasurement(QcRun run, QcLot lot, ControlType expectedType, UUID enteredBy, Instant at) {
        Objects.requireNonNull(run, "run");
        Objects.requireNonNull(lot, "lot");
        if (lot.getControlType() != expectedType) {
            throw new IllegalArgumentException("lot is " + lot.getControlType() + ", reading is " + expectedType);
        }
        if (!Objects.equals(run.getDepartmentId(), lot.getDepartmentId())
                || !Objects.equals(run.getTestDefinitionId(), lot.getTestDefinitionId())) {
            throw new IllegalArgumentException("run and lot belong to different tests");
        }
        this.departmentId = run.getDepartmentId();
        this.testDefinitionId = run.getTestDefinitionId();
        this.controlType = expectedType;
        this.qcRunId = Objects.requireNonNull(run.getId(), "run must be saved first");
        this.qcLotId = Objects.requireNonNull(lot.getId(), "lot must be saved first");
        this.enteredBy = Objects.requireNonNull(enteredBy, "enteredBy");
        this.measuredAt = QcTimestamps.atDatabasePrecision(Objects.requireNonNull(at, "measuredAt"));
    }

    /** An unevaluated numeric control reading (no z-score or violations until {@link #recordEvaluation}). */
    public static QcMeasurement numeric(QcRun run, QcLot lot, BigDecimal value, UUID enteredBy, Instant measuredAt) {
        QcMeasurement measurement = new QcMeasurement(run, lot, ControlType.NUMERIC, enteredBy, measuredAt);
        measurement.valueNumeric = Objects.requireNonNull(value, "value");
        return measurement;
    }

    /** An unevaluated categorical kit-control reading, e.g. {@code POS}. */
    public static QcMeasurement categorical(QcRun run, QcLot lot, String value, UUID enteredBy, Instant measuredAt) {
        if (value == null || !CODE.matcher(value).matches()) {
            throw new IllegalArgumentException("a categorical reading must be an upper-case code such as POS");
        }
        QcMeasurement measurement = new QcMeasurement(run, lot, ControlType.CATEGORICAL, enteredBy, measuredAt);
        measurement.valueText = value;
        return measurement;
    }

    /**
     * An unevaluated limit-control reading, e.g. an ELISA control's optical density (V31, D107). It never gets a
     * z-score; the evaluation compares it with its lot's kit limit.
     */
    public static QcMeasurement limit(QcRun run, QcLot lot, BigDecimal value, UUID enteredBy, Instant measuredAt) {
        QcMeasurement measurement = new QcMeasurement(run, lot, ControlType.LIMIT, enteredBy, measuredAt);
        measurement.valueNumeric = Objects.requireNonNull(value, "value");
        return measurement;
    }

    /**
     * Records (or replaces) the QC engine's evaluation of this reading. Numeric readings need a z-score and may
     * only carry Westgard codes; categorical readings have no z-score and may only carry
     * {@link QcViolation#KIT_CONTROL_MISMATCH}; limit readings have no z-score and may only carry
     * {@link QcViolation#KIT_LIMIT}. The raw reading is untouched.
     *
     * @param zScore {@code (value - target_mean) / target_sd} for numeric readings; null for categorical and limit
     * @param violations every rule this reading broke (empty if none)
     * @param evaluatedAt when the evaluation was made
     */
    public void recordEvaluation(BigDecimal zScore, Set<QcViolation> violations, Instant evaluatedAt) {
        Objects.requireNonNull(violations, "violations");
        Objects.requireNonNull(evaluatedAt, "evaluatedAt");
        String zScoreRefusal = switch (controlType) {
            case NUMERIC -> zScore == null ? "a numeric reading's evaluation needs a z-score" : null;
            case CATEGORICAL -> zScore != null ? "a categorical reading has no z-score" : null;
            case LIMIT -> zScore != null ? "a limit reading has no z-score" : null;
        };
        if (zScoreRefusal != null) {
            throw new IllegalArgumentException(zScoreRefusal);
        }
        for (QcViolation violation : violations) {
            if (violation.controlType() != controlType) {
                throw new IllegalArgumentException(violation.code() + " does not apply to " + controlType + " QC");
            }
        }
        this.zScore = zScore;
        this.violations = QcViolation.toColumn(violations);
        this.evaluatedAt = QcTimestamps.atDatabasePrecision(evaluatedAt);
    }

    /** Whether the QC engine has evaluated this reading yet. */
    public boolean isEvaluated() {
        return evaluatedAt != null;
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

    public ControlType getControlType() {
        return controlType;
    }

    public UUID getQcRunId() {
        return qcRunId;
    }

    public UUID getQcLotId() {
        return qcLotId;
    }

    public BigDecimal getValueNumeric() {
        return valueNumeric;
    }

    public String getValueText() {
        return valueText;
    }

    public Instant getMeasuredAt() {
        return measuredAt;
    }

    public UUID getEnteredBy() {
        return enteredBy;
    }

    /**
     * For readers: whether the QC reading is synthetic.
     *
     * @throws IllegalStateException before the QC reading is saved, while nothing is stated yet
     */
    public boolean isSynthetic() {
        return provenance().synthetic();
    }

    /**
     * For copies: a record made from this QC reading takes the same value.
     *
     * @throws IllegalStateException before the QC reading is saved, while nothing is stated yet
     */
    public Provenance provenance() {
        if (provenance == null) {
            throw new IllegalStateException("The QC reading's synthetic flag is not stated yet.");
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
            throw new IllegalStateException("The QC reading's synthetic flag is already stated.");
        }
        this.provenance = stated;
    }

    /** z-score of an evaluated numeric reading; null until evaluated and always null for categorical and limit. */
    public BigDecimal getZScore() {
        return zScore;
    }

    /** Rules this reading broke, as of the last evaluation (empty if unevaluated or none). */
    public Set<QcViolation> getViolations() {
        return QcViolation.fromColumn(violations);
    }

    /** When the reading was last evaluated; null while unevaluated. */
    public Instant getEvaluatedAt() {
        return evaluatedAt;
    }

    public long getVersion() {
        return version;
    }
}
