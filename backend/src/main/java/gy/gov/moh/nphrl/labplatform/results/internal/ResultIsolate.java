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
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;
import org.hibernate.annotations.Filter;
import org.hibernate.annotations.Immutable;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.annotations.UuidGenerator;
import org.hibernate.type.SqlTypes;

/**
 * One organism isolated in a Microbiology culture (table {@code result_isolate}, V29, plan S3b.4): the normalised copy
 * of one entry of the culture's isolates field, written with its result in the same transaction for the AMR metrics.
 * Department-owned (the result's department, enforced by a composite FK); the department filter and the write guard
 * apply. Written once with its result ({@link Immutable}).
 */
@Entity
@Table(name = "result_isolate")
@Filter(name = DepartmentFilter.NAME)
@Immutable
@EntityListeners(InstallationProvenanceListener.class)
public class ResultIsolate implements InstallationStamped {

    /** {@code result_isolate_position_check} (V29). */
    public static final int MAX_POSITION = 3;

    /** {@code result_isolate_organism_code_check} (V29). */
    private static final Pattern ORGANISM_CODE = Pattern.compile("[A-Z][A-Z0-9_]{0,31}");

    @Id
    @GeneratedValue
    @UuidGenerator(style = UuidGenerator.Style.VERSION_7)
    private UUID id;

    @Column(name = "result_id", nullable = false, updatable = false)
    private UUID resultId;

    @Column(name = "department_id", nullable = false, updatable = false)
    private UUID departmentId;

    @Column(nullable = false, updatable = false)
    private short position;

    @Column(name = "organism_code", nullable = false, updatable = false)
    private String organismCode;

    @Column(name = "screen_complete", nullable = false, updatable = false)
    private boolean screenComplete;

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(nullable = false, updatable = false)
    private String[] phenotypes;

    /** Whether the row is real or synthetic: null until it is stamped, at insert, with what the installation states. */
    @Column(name = "is_synthetic", nullable = false, updatable = false)
    private Provenance provenance;

    protected ResultIsolate() {
        // for JPA
    }

    /**
     * @param result the saved culture result this isolate belongs to (its department is copied)
     * @param position the isolate's number within the culture, 1 to {@value #MAX_POSITION}
     * @param organismCode a code of the form version's organism list
     * @param screenComplete true if every phenotype that applies to the organism was assessed
     * @param phenotypes the phenotypes detected, each once; empty unless the screen is complete
     */
    public ResultIsolate(
            Result result, int position, String organismCode, boolean screenComplete, List<String> phenotypes) {
        Objects.requireNonNull(result, "result");
        if (position < 1 || position > MAX_POSITION) {
            throw new IllegalArgumentException("position must be between 1 and " + MAX_POSITION);
        }
        if (organismCode == null || !ORGANISM_CODE.matcher(organismCode).matches()) {
            throw new IllegalArgumentException("organism code must be an upper-case code");
        }
        Objects.requireNonNull(phenotypes, "phenotypes");
        if (phenotypes.stream().anyMatch(Objects::isNull)
                || new LinkedHashSet<>(phenotypes).size() != phenotypes.size()) {
            throw new IllegalArgumentException("phenotypes must be distinct codes");
        }
        if (!screenComplete && !phenotypes.isEmpty()) {
            throw new IllegalArgumentException("phenotypes are recorded only with a complete screen");
        }
        this.resultId = Objects.requireNonNull(result.getId(), "result must be saved first");
        this.departmentId = result.getDepartmentId();
        this.position = (short) position;
        this.organismCode = organismCode;
        this.screenComplete = screenComplete;
        this.phenotypes = phenotypes.toArray(String[]::new);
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

    public int getPosition() {
        return position;
    }

    public String getOrganismCode() {
        return organismCode;
    }

    public boolean isScreenComplete() {
        return screenComplete;
    }

    /** The phenotypes detected, in the order entered. */
    public List<String> getPhenotypes() {
        return List.of(phenotypes);
    }

    /**
     * For readers: whether the isolate is synthetic.
     *
     * @throws IllegalStateException before the isolate is saved, while nothing is stated yet
     */
    public boolean isSynthetic() {
        return provenance().synthetic();
    }

    /**
     * For copies: a record made from this isolate takes the same value.
     *
     * @throws IllegalStateException before the isolate is saved, while nothing is stated yet
     */
    public Provenance provenance() {
        if (provenance == null) {
            throw new IllegalStateException("The isolate's synthetic flag is not stated yet.");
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
            throw new IllegalStateException("The isolate's synthetic flag is already stated.");
        }
        this.provenance = stated;
    }
}
