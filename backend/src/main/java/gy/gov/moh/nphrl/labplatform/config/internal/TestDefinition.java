package gy.gov.moh.nphrl.labplatform.config.internal;

import gy.gov.moh.nphrl.labplatform.identity.DepartmentFilter;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.util.Objects;
import java.util.UUID;
import org.hibernate.annotations.Filter;
import org.hibernate.annotations.UuidGenerator;

/**
 * A test performed by one department (table {@code test_definition}, V2). Department-owned: the department
 * filter scopes it by {@link #getDepartmentId()}. References are plain ids, not associations, so
 * the entity never loads rows across the scoping boundary by navigation.
 */
@Entity
@Table(name = "test_definition")
@Filter(name = DepartmentFilter.NAME)
public class TestDefinition {

    @Id
    @GeneratedValue
    @UuidGenerator(style = UuidGenerator.Style.VERSION_7)
    private UUID id;

    @Column(name = "department_id", nullable = false, updatable = false)
    private UUID departmentId;

    @Column(nullable = false, updatable = false)
    private String code;

    @Column(nullable = false)
    private String name;

    @Enumerated(EnumType.STRING)
    @Column(name = "result_type", nullable = false, updatable = false)
    private ResultType resultType;

    private String unit;

    @Column(name = "display_decimals")
    private Short displayDecimals;

    @Column(name = "current_form_schema_id")
    private UUID currentFormSchemaId;

    @Version
    private long version;

    protected TestDefinition() {
        // for JPA
    }

    private TestDefinition(
            UUID departmentId, String code, String name, ResultType resultType, String unit, Short displayDecimals) {
        this.departmentId = Objects.requireNonNull(departmentId, "departmentId");
        this.code = Objects.requireNonNull(code, "code");
        this.name = Objects.requireNonNull(name, "name");
        this.resultType = resultType;
        this.unit = unit;
        this.displayDecimals = displayDecimals;
    }

    /** A numeric test, e.g. glucose in mmol/L shown with 1 decimal; {@code unit} may be null for ratios. */
    public static TestDefinition numeric(
            UUID departmentId, String code, String name, String unit, int displayDecimals) {
        if (displayDecimals < 0 || displayDecimals > 6) {
            throw new IllegalArgumentException("displayDecimals must be between 0 and 6");
        }
        return new TestDefinition(departmentId, code, name, ResultType.NUMERIC, unit, (short) displayDecimals);
    }

    /** A qualitative test, e.g. Dengue NS1 (POS/NEG/EQV): no unit, no display precision. */
    public static TestDefinition qualitative(UUID departmentId, String code, String name) {
        return new TestDefinition(departmentId, code, name, ResultType.QUALITATIVE, null, null);
    }

    /**
     * Makes {@code formSchema} the version new results are entered on. It must be a saved version of this test
     * (also enforced by the composite FK {@code test_definition_current_form_schema_fk}): save the new version
     * first, then call this and save the test definition.
     *
     * @throws IllegalStateException if the form schema is not saved yet
     * @throws IllegalArgumentException if it belongs to another test
     */
    public void useFormSchema(FormSchema formSchema) {
        Objects.requireNonNull(formSchema, "formSchema");
        if (formSchema.getId() == null) {
            throw new IllegalStateException("save the form schema before making it the current version");
        }
        if (!Objects.equals(formSchema.getTestDefinitionId(), id)) {
            throw new IllegalArgumentException("form schema belongs to another test");
        }
        this.currentFormSchemaId = formSchema.getId();
    }

    public void rename(String newName) {
        this.name = Objects.requireNonNull(newName, "newName");
    }

    /**
     * Sets the unit and display precision of a numeric test (taken from the value field of its current form schema
     * version, so a new version may change them). Only assigns when a value differs, so an unchanged configuration
     * never makes the row dirty.
     *
     * @throws IllegalStateException for a qualitative test (no unit, no display precision)
     */
    public void updateNumericDisplay(String newUnit, int newDisplayDecimals) {
        if (resultType != ResultType.NUMERIC) {
            throw new IllegalStateException("only numeric tests have a unit and display precision");
        }
        if (newDisplayDecimals < 0 || newDisplayDecimals > 6) {
            throw new IllegalArgumentException("displayDecimals must be between 0 and 6");
        }
        if (!Objects.equals(unit, newUnit)) {
            this.unit = newUnit;
        }
        if (displayDecimals == null || displayDecimals != newDisplayDecimals) {
            this.displayDecimals = (short) newDisplayDecimals;
        }
    }

    public UUID getId() {
        return id;
    }

    public UUID getDepartmentId() {
        return departmentId;
    }

    public String getCode() {
        return code;
    }

    public String getName() {
        return name;
    }

    public ResultType getResultType() {
        return resultType;
    }

    public String getUnit() {
        return unit;
    }

    /** Display precision for numeric tests; null for qualitative tests. */
    public Integer getDisplayDecimals() {
        return displayDecimals == null ? null : displayDecimals.intValue();
    }

    public UUID getCurrentFormSchemaId() {
        return currentFormSchemaId;
    }

    public long getVersion() {
        return version;
    }
}
