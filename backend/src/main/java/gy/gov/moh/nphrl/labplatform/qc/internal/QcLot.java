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
import java.util.UUID;
import java.util.regex.Pattern;
import org.hibernate.annotations.Filter;
import org.hibernate.annotations.UuidGenerator;

/**
 * A lot of control material for one test (table {@code qc_lot}, V5, V31): a {@link ControlType#NUMERIC} control
 * level with target mean and SD, a {@link ControlType#CATEGORICAL} kit control with an expected reading, or a
 * {@link ControlType#LIMIT} control level with a name and one fixed, one-sided kit limit (D107). Department-owned:
 * the department filter scopes it by {@link #getDepartmentId()}. The test belongs to the config module and is
 * referenced by id.
 */
@Entity
@Table(name = "qc_lot")
@Filter(name = DepartmentFilter.NAME)
@EntityListeners(InstallationProvenanceListener.class)
public class QcLot implements InstallationStamped {

    private static final Pattern CODE = Pattern.compile("[A-Z][A-Z0-9_]{0,31}");

    @Id
    @GeneratedValue
    @UuidGenerator(style = UuidGenerator.Style.VERSION_7)
    private UUID id;

    @Column(name = "department_id", nullable = false, updatable = false)
    private UUID departmentId;

    @Column(name = "test_definition_id", nullable = false, updatable = false)
    private UUID testDefinitionId;

    @Enumerated(EnumType.STRING)
    @Column(name = "control_type", nullable = false, updatable = false)
    private ControlType controlType;

    @Column(updatable = false)
    private Short level;

    @Column(name = "control_name", updatable = false)
    private String controlName;

    @Column(name = "lot_no", nullable = false, updatable = false)
    private String lotNo;

    @Column(name = "target_mean", updatable = false)
    private BigDecimal targetMean;

    @Column(name = "target_sd", updatable = false)
    private BigDecimal targetSd;

    @Column(name = "expected_value", updatable = false)
    private String expectedValue;

    @Enumerated(EnumType.STRING)
    @Column(name = "limit_side", updatable = false)
    private LimitSide limitSide;

    @Column(name = "limit_value", updatable = false)
    private BigDecimal limitValue;

    @Column(name = "valid_from", nullable = false, updatable = false)
    private Instant validFrom;

    @Column(name = "valid_to")
    private Instant validTo;

    /** Whether the row is real or synthetic: null until it is stamped, at insert, with what the installation states. */
    @Column(name = "is_synthetic", nullable = false, updatable = false)
    private Provenance provenance;

    @Version
    private long version;

    protected QcLot() {
        // for JPA
    }

    private QcLot(UUID departmentId, UUID testDefinitionId, ControlType controlType, String lotNo, Instant validFrom) {
        this.departmentId = Objects.requireNonNull(departmentId, "departmentId");
        this.testDefinitionId = Objects.requireNonNull(testDefinitionId, "testDefinitionId");
        this.controlType = controlType;
        if (lotNo == null || lotNo.isBlank()) {
            throw new IllegalArgumentException("lotNo must not be blank");
        }
        this.lotNo = lotNo;
        this.validFrom = Objects.requireNonNull(validFrom, "validFrom");
    }

    /** A numeric control level, e.g. glucose level 2, target 15.0 mmol/L, SD 0.4. */
    public static QcLot numeric(
            UUID departmentId,
            UUID testDefinitionId,
            int level,
            String lotNo,
            BigDecimal targetMean,
            BigDecimal targetSd,
            Instant validFrom) {
        if (level < 1 || level > 9) {
            throw new IllegalArgumentException("level must be between 1 and 9");
        }
        Objects.requireNonNull(targetMean, "targetMean");
        Objects.requireNonNull(targetSd, "targetSd");
        if (targetSd.signum() <= 0) {
            throw new IllegalArgumentException("targetSd must be > 0");
        }
        QcLot lot = new QcLot(departmentId, testDefinitionId, ControlType.NUMERIC, lotNo, validFrom);
        lot.level = (short) level;
        lot.targetMean = targetMean;
        lot.targetSd = targetSd;
        return lot;
    }

    /** A categorical kit control, e.g. "Positive control" expected to read {@code POS}. */
    public static QcLot categorical(
            UUID departmentId,
            UUID testDefinitionId,
            String controlName,
            String lotNo,
            String expectedValue,
            Instant validFrom) {
        if (controlName == null || controlName.isBlank()) {
            throw new IllegalArgumentException("controlName must not be blank");
        }
        if (expectedValue == null || !CODE.matcher(expectedValue).matches()) {
            throw new IllegalArgumentException("expectedValue must be an upper-case code such as POS");
        }
        QcLot lot = new QcLot(departmentId, testDefinitionId, ControlType.CATEGORICAL, lotNo, validFrom);
        lot.controlName = controlName;
        lot.expectedValue = expectedValue;
        return lot;
    }

    /**
     * A limit control level with one fixed kit limit, e.g. HIV Ag/Ab ELISA level 4 "Antigen positive control", which
     * must read above 0.900 OD (D107). No target mean, SD or expected reading.
     */
    public static QcLot limit(
            UUID departmentId,
            UUID testDefinitionId,
            int level,
            String controlName,
            String lotNo,
            LimitSide side,
            BigDecimal value,
            Instant validFrom) {
        if (level < 1 || level > 9) {
            throw new IllegalArgumentException("level must be between 1 and 9");
        }
        if (controlName == null || controlName.isBlank()) {
            throw new IllegalArgumentException("controlName must not be blank");
        }
        Objects.requireNonNull(side, "side");
        Objects.requireNonNull(value, "value");
        QcLot lot = new QcLot(departmentId, testDefinitionId, ControlType.LIMIT, lotNo, validFrom);
        lot.level = (short) level;
        lot.controlName = controlName;
        lot.limitSide = side;
        lot.limitValue = value;
        return lot;
    }

    /** Ends the lot's period of use (exclusive); must be after {@code validFrom}. */
    public void retire(Instant at) {
        Objects.requireNonNull(at, "at");
        if (!at.isAfter(validFrom)) {
            throw new IllegalArgumentException("validTo must be after validFrom");
        }
        this.validTo = at;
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

    /** Control level of a numeric or limit lot; null for categorical. */
    public Integer getLevel() {
        return level == null ? null : level.intValue();
    }

    /** Name of a categorical or limit control; null for numeric. */
    public String getControlName() {
        return controlName;
    }

    public String getLotNo() {
        return lotNo;
    }

    public BigDecimal getTargetMean() {
        return targetMean;
    }

    public BigDecimal getTargetSd() {
        return targetSd;
    }

    public String getExpectedValue() {
        return expectedValue;
    }

    /** Side of a limit lot's kit limit; null for numeric and categorical. */
    public LimitSide getLimitSide() {
        return limitSide;
    }

    /** A limit lot's kit limit, compared exactly; null for numeric and categorical. */
    public BigDecimal getLimitValue() {
        return limitValue;
    }

    public Instant getValidFrom() {
        return validFrom;
    }

    public Instant getValidTo() {
        return validTo;
    }

    /**
     * For readers: whether the QC lot is synthetic.
     *
     * @throws IllegalStateException before the QC lot is saved, while nothing is stated yet
     */
    public boolean isSynthetic() {
        return provenance().synthetic();
    }

    /**
     * For copies: a record made from this QC lot takes the same value.
     *
     * @throws IllegalStateException before the QC lot is saved, while nothing is stated yet
     */
    public Provenance provenance() {
        if (provenance == null) {
            throw new IllegalStateException("The QC lot's synthetic flag is not stated yet.");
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
            throw new IllegalStateException("The QC lot's synthetic flag is already stated.");
        }
        this.provenance = stated;
    }

    public long getVersion() {
        return version;
    }
}
