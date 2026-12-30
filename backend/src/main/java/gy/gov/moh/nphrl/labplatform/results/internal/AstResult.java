package gy.gov.moh.nphrl.labplatform.results.internal;

import gy.gov.moh.nphrl.labplatform.identity.DepartmentFilter;
import gy.gov.moh.nphrl.labplatform.shared.Provenance;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.PostLoad;
import jakarta.persistence.PostPersist;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;
import java.math.BigDecimal;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.hibernate.annotations.Filter;
import org.hibernate.annotations.Immutable;
import org.springframework.data.domain.Persistable;

/**
 * One susceptibility result of a test (table {@code ast_result}, migration A2; main-application plan, stage 7, step
 * M7.2, design choice (c)): the outcome for one antibiotic, the category as reported, the MIC with its sign and unit, a
 * zone, the method and the reported flag. For a letter typed on the culture form, the id is the old letter row's id.
 * Department-owned (the test's department, enforced by a composite foreign key); the department filter and the write
 * guard apply. Written once with its test and never changed ({@link Immutable}). Figures only: it names no antibiotic
 * as a choice and ranks nothing.
 */
@Entity
@Table(name = "ast_result")
@Filter(name = DepartmentFilter.NAME)
@Immutable
public class AstResult implements Persistable<UUID> {

    /** {@code ast_result_outcome_check}. */
    public enum Outcome {
        /** A category was given. */
        TESTED,
        /** The card does not claim the antibiotic for the organism (no writer yet). */
        NOT_CLAIMED,
        /** Not tested (no writer yet; for letters, "not tested" stays an absence). */
        NOT_TESTED
    }

    /** {@code ast_result_method_check}: how the result was obtained. */
    public enum Method {
        VITEK2,
        DISK_DIFFUSION,
        GRADIENT_STRIP,
        BROTH_MICRODILUTION,
        /** Letters typed on the culture form. */
        NOT_RECORDED
    }

    /** {@code ast_result_reported_check}: whether the result was reported. */
    public enum Reported {
        REPORTED,
        NOT_REPORTED,
        UNKNOWN
    }

    /** The letters a letter's result takes ({@code ast_result_category_check}, as the old letters entity checks). */
    private static final Set<String> LETTERS = Set.of("S", "I", "R");

    /** {@code antibiotic_code_format_check} (V32), as the old letters entity checks it. */
    private static final Pattern ANTIBIOTIC_CODE = Pattern.compile("[A-Z][A-Z0-9_]{0,31}");

    @Id
    private UUID id;

    @Column(name = "ast_test_id", nullable = false, updatable = false)
    private UUID astTestId;

    @Column(name = "department_id", nullable = false, updatable = false)
    private UUID departmentId;

    @Column(name = "antibiotic_code", nullable = false, updatable = false)
    private String antibioticCode;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false)
    private Outcome outcome;

    /** S, I or R as reported ({@code ast_result_category_check}); null unless {@code TESTED}. */
    @Column(updatable = false)
    private String category;

    @Column(name = "mic_sign", updatable = false)
    private String micSign;

    @Column(name = "mic_value", updatable = false)
    private BigDecimal micValue;

    @Column(name = "mic_unit", updatable = false)
    private String micUnit;

    @Column(name = "zone_mm", updatable = false)
    private Integer zoneMm;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false)
    private Method method;

    @Enumerated(EnumType.STRING)
    @Column(updatable = false)
    private Reported reported;

    /** Whether the row is real or synthetic: its letter's value, copied; never stamped (section 5d, step M4.33b). */
    @Column(name = "is_synthetic", nullable = false, updatable = false)
    private Provenance provenance;

    /** True until the row is saved or loaded: the id is the letter's, assigned, so a save must insert (step M7.3). */
    @Transient
    private boolean newRow;

    protected AstResult() {
        // for JPA
    }

    /**
     * A letter's result in the new tables (step M7.3, design choice (c)): the letter's own id, its test, the letter as
     * the category, {@code TESTED}, {@code NOT_RECORDED}, {@code REPORTED}, the letter's flag; no measured value. From
     * step M7.6c (Erratum 1 to section 5f, Y19) it makes the old letters entity's checks: the antibiotic code is an
     * upper-case code and the letter is S, I or R, each refused with an {@link IllegalArgumentException} that names the
     * field and no value. Its one production caller, {@code CultureWriter}, passes letters the form's validator has
     * already accepted.
     *
     * @param letterId the id of the letter's row in the old letters table (the same id here)
     * @param antibioticCode the letter's antibiotic, an upper-case code ({@code antibiotic_code_format_check})
     * @param letter the letter as recorded: S, I or R ({@code ast_result_category_check})
     * @param provenance the letter's flag
     * @param test the letters test of the letter's isolate
     * @throws IllegalArgumentException if the code is missing or not an upper-case code, or the letter is not S, I or R
     */
    static AstResult letter(UUID letterId, String antibioticCode, String letter, Provenance provenance, AstTest test) {
        Objects.requireNonNull(test, "test");
        if (antibioticCode == null || !ANTIBIOTIC_CODE.matcher(antibioticCode).matches()) {
            throw new IllegalArgumentException("antibiotic code must be an upper-case code");
        }
        if (letter == null || !LETTERS.contains(letter)) {
            throw new IllegalArgumentException("interpretation must be S, I or R");
        }
        AstResult row = new AstResult();
        row.id = Objects.requireNonNull(letterId, "the letter must be saved first");
        row.astTestId = test.getId();
        row.departmentId = test.getDepartmentId();
        row.antibioticCode = antibioticCode;
        row.outcome = Outcome.TESTED;
        row.category = letter;
        row.method = Method.NOT_RECORDED;
        row.reported = Reported.REPORTED;
        row.provenance = Objects.requireNonNull(provenance, "provenance");
        row.newRow = true;
        return row;
    }

    @Override
    public boolean isNew() {
        return newRow;
    }

    @PostPersist
    @PostLoad
    void stored() {
        newRow = false;
    }

    public UUID getId() {
        return id;
    }

    public UUID getAstTestId() {
        return astTestId;
    }

    public UUID getDepartmentId() {
        return departmentId;
    }

    public String getAntibioticCode() {
        return antibioticCode;
    }

    public Outcome getOutcome() {
        return outcome;
    }

    public String getCategory() {
        return category;
    }

    public String getMicSign() {
        return micSign;
    }

    public BigDecimal getMicValue() {
        return micValue;
    }

    public String getMicUnit() {
        return micUnit;
    }

    public Integer getZoneMm() {
        return zoneMm;
    }

    public Method getMethod() {
        return method;
    }

    public Reported getReported() {
        return reported;
    }

    public boolean isSynthetic() {
        return provenance.synthetic();
    }
}
