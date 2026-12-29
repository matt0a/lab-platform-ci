package gy.gov.moh.nphrl.labplatform.results.internal;

import gy.gov.moh.nphrl.labplatform.identity.DepartmentFilter;
import gy.gov.moh.nphrl.labplatform.results.ResultFlag;
import gy.gov.moh.nphrl.labplatform.shared.InstallationProvenanceListener;
import gy.gov.moh.nphrl.labplatform.shared.InstallationStamped;
import gy.gov.moh.nphrl.labplatform.shared.Provenance;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityListeners;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.hibernate.annotations.Filter;
import org.hibernate.annotations.Immutable;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.annotations.UuidGenerator;
import org.hibernate.type.SqlTypes;

/**
 * One part of a multi-part result (table {@code result_component}, V5). Part of the data model now, unused by the
 * seven MVP demo tests. Department-owned (the result's department, enforced by a composite FK). Written once with
 * its result ({@link Immutable}).
 */
@Entity
@Table(name = "result_component")
@Filter(name = DepartmentFilter.NAME)
@Immutable
@EntityListeners(InstallationProvenanceListener.class)
public class ResultComponent implements InstallationStamped {

    private static final Pattern CODE = Pattern.compile("[a-z][a-z0-9]*([_-][a-z0-9]+)*");

    @Id
    @GeneratedValue
    @UuidGenerator(style = UuidGenerator.Style.VERSION_7)
    private UUID id;

    @Column(name = "result_id", nullable = false, updatable = false)
    private UUID resultId;

    @Column(name = "department_id", nullable = false, updatable = false)
    private UUID departmentId;

    @Column(nullable = false, updatable = false)
    private String code;

    @Column(name = "display_order", nullable = false, updatable = false)
    private short displayOrder;

    @Column(name = "value_numeric", updatable = false)
    private BigDecimal valueNumeric;

    @Column(name = "value_text", updatable = false)
    private String valueText;

    @Column(updatable = false)
    private String interpretation;

    @Column(updatable = false)
    private String unit;

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(nullable = false, updatable = false)
    private String[] flags;

    /** Whether the row is real or synthetic: null until it is stamped, at insert, with what the installation states. */
    @Column(name = "is_synthetic", nullable = false, updatable = false)
    private Provenance provenance;

    protected ResultComponent() {
        // for JPA
    }

    /**
     * @param result the saved result this component belongs to (its department is copied)
     * @param code component code, unique within the result (lowercase snake/kebab)
     * @param displayOrder position when shown, 0 first
     * @param unit display unit of the numeric value; null if unitless or qualitative
     */
    public ResultComponent(Result result, String code, int displayOrder, ResultValue value, String unit) {
        Objects.requireNonNull(result, "result");
        if (code == null || !CODE.matcher(code).matches()) {
            throw new IllegalArgumentException("component code must be lowercase snake/kebab");
        }
        if (displayOrder < 0 || displayOrder > Short.MAX_VALUE) {
            throw new IllegalArgumentException("displayOrder must be between 0 and 32767");
        }
        Objects.requireNonNull(value, "value");
        this.resultId = Objects.requireNonNull(result.getId(), "result must be saved first");
        this.departmentId = result.getDepartmentId();
        this.code = code;
        this.displayOrder = (short) displayOrder;
        this.valueNumeric = value.numeric();
        this.valueText = value.text();
        this.interpretation = value.interpretation();
        this.flags = FlagColumns.toColumn(value.flags());
        this.unit = unit;
    }

    public UUID getId() {
        return id;
    }

    public UUID getResultId() {
        return resultId;
    }

    public UUID getDepartmentId() {
        return departmentId;
    }

    public String getCode() {
        return code;
    }

    public int getDisplayOrder() {
        return displayOrder;
    }

    public ResultValue getValue() {
        return new ResultValue(valueNumeric, valueText, interpretation, getFlags());
    }

    public Set<ResultFlag> getFlags() {
        return FlagColumns.fromColumn(flags);
    }

    public String getUnit() {
        return unit;
    }

    /**
     * For readers: whether the component is synthetic.
     *
     * @throws IllegalStateException before the component is saved, while nothing is stated yet
     */
    public boolean isSynthetic() {
        return provenance().synthetic();
    }

    /**
     * For copies: a record made from this component takes the same value.
     *
     * @throws IllegalStateException before the component is saved, while nothing is stated yet
     */
    public Provenance provenance() {
        if (provenance == null) {
            throw new IllegalStateException("The component's synthetic flag is not stated yet.");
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
            throw new IllegalStateException("The component's synthetic flag is already stated.");
        }
        this.provenance = stated;
    }
}
