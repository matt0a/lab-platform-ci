package gy.gov.moh.nphrl.labplatform.results.internal;

import gy.gov.moh.nphrl.labplatform.identity.DepartmentFilter;
import gy.gov.moh.nphrl.labplatform.shared.InstallationProvenanceListener;
import gy.gov.moh.nphrl.labplatform.shared.InstallationStamped;
import gy.gov.moh.nphrl.labplatform.shared.Provenance;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityListeners;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.hibernate.annotations.Filter;
import org.hibernate.annotations.Immutable;
import org.hibernate.annotations.UuidGenerator;

/**
 * One susceptibility result of a culture isolate (table {@code result_isolate_susceptibility}, V33, plan S3b.13): the
 * letter recorded for one antibiotic, the normalised copy of one member of the isolate's {@code susceptibility} object,
 * written with its result in the same transaction for the antibiogram. Department-owned (the isolate's department,
 * enforced by a composite FK); the department filter and the write guard apply. Written once with its result
 * ({@link Immutable}). The letter is stored as recorded, never reinterpreted.
 */
@Entity
@Table(name = "result_isolate_susceptibility")
@Filter(name = DepartmentFilter.NAME)
@Immutable
@EntityListeners(InstallationProvenanceListener.class)
public class ResultIsolateSusceptibility implements InstallationStamped {

    /** {@code result_isolate_susceptibility_interpretation_check} (V33). */
    public static final Set<String> INTERPRETATIONS = Set.of("S", "I", "R");

    /** {@code antibiotic_code_format_check} (V32). */
    private static final Pattern ANTIBIOTIC_CODE = Pattern.compile("[A-Z][A-Z0-9_]{0,31}");

    @Id
    @GeneratedValue
    @UuidGenerator(style = UuidGenerator.Style.VERSION_7)
    private UUID id;

    @Column(name = "isolate_id", nullable = false, updatable = false)
    private UUID isolateId;

    @Column(name = "department_id", nullable = false, updatable = false)
    private UUID departmentId;

    @Column(name = "antibiotic_code", nullable = false, updatable = false)
    private String antibioticCode;

    @Column(nullable = false, updatable = false)
    private String interpretation;

    /** Whether the row is real or synthetic: null until it is stamped, at insert, with what the installation states. */
    @Column(name = "is_synthetic", nullable = false, updatable = false)
    private Provenance provenance;

    protected ResultIsolateSusceptibility() {
        // for JPA
    }

    /**
     * @param isolate the saved isolate this result belongs to (its department is copied)
     * @param antibioticCode a code of the antibiotic reference list, e.g. {@code CIP}
     * @param interpretation the letter as recorded: S, I or R
     */
    public ResultIsolateSusceptibility(ResultIsolate isolate, String antibioticCode, String interpretation) {
        Objects.requireNonNull(isolate, "isolate");
        if (antibioticCode == null || !ANTIBIOTIC_CODE.matcher(antibioticCode).matches()) {
            throw new IllegalArgumentException("antibiotic code must be an upper-case code");
        }
        if (!INTERPRETATIONS.contains(interpretation)) {
            throw new IllegalArgumentException("interpretation must be S, I or R");
        }
        this.isolateId = Objects.requireNonNull(isolate.getId(), "isolate must be saved first");
        this.departmentId = isolate.getDepartmentId();
        this.antibioticCode = antibioticCode;
        this.interpretation = interpretation;
    }

    public UUID getId() {
        return id;
    }

    public UUID getIsolateId() {
        return isolateId;
    }

    public UUID getDepartmentId() {
        return departmentId;
    }

    public String getAntibioticCode() {
        return antibioticCode;
    }

    public String getInterpretation() {
        return interpretation;
    }

    /**
     * For readers: whether the susceptibility result is synthetic.
     *
     * @throws IllegalStateException before the susceptibility result is saved, while nothing is stated yet
     */
    public boolean isSynthetic() {
        return provenance().synthetic();
    }

    /**
     * For copies: a record made from this susceptibility result takes the same value.
     *
     * @throws IllegalStateException before the susceptibility result is saved, while nothing is stated yet
     */
    public Provenance provenance() {
        if (provenance == null) {
            throw new IllegalStateException("The susceptibility result's synthetic flag is not stated yet.");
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
            throw new IllegalStateException("The susceptibility result's synthetic flag is already stated.");
        }
        this.provenance = stated;
    }
}
