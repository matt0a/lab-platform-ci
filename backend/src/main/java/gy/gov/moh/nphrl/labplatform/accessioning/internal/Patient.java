package gy.gov.moh.nphrl.labplatform.accessioning.internal;

import gy.gov.moh.nphrl.labplatform.shared.InstallationProvenanceListener;
import gy.gov.moh.nphrl.labplatform.shared.InstallationStamped;
import gy.gov.moh.nphrl.labplatform.shared.PatientIdentifier;
import gy.gov.moh.nphrl.labplatform.shared.Provenance;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityListeners;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;
import org.hibernate.annotations.Immutable;
import org.hibernate.annotations.UuidGenerator;

/**
 * A coded patient (table {@code patient}, V5). Holds no identifiers: a random code, sex, age band and region.
 * Shared across departments by design, so it is <em>not</em> department-owned and carries no department filter;
 * access to patients is only ever through a department's own samples (plan §2.3). Created once and never changed
 * in the MVP ({@link Immutable}).
 *
 * <p>The patient code is an identifier: it must never appear in logs or exception messages, so this class has no
 * {@code toString} and its validation messages do not echo the code.
 */
@Entity
@Table(name = "patient")
@Immutable
@EntityListeners(InstallationProvenanceListener.class)
public class Patient implements InstallationStamped {

    /** {@code P-} plus 6 characters from 2-9 and A-Z without I, L and O (same rule as the database CHECK). */
    public static final Pattern PATIENT_CODE = Pattern.compile("P-[2-9A-HJKMNP-Z]{6}");

    @Id
    @GeneratedValue
    @UuidGenerator(style = UuidGenerator.Style.VERSION_7)
    private UUID id;

    @PatientIdentifier
    @Column(name = "patient_code", nullable = false, updatable = false)
    private String patientCode;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false)
    private Sex sex;

    @Column(name = "age_band", nullable = false, updatable = false)
    private AgeBand ageBand;

    @Column(nullable = false, updatable = false)
    private short region;

    /**
     * Whether the row is real or synthetic: null until it is stamped, at insert, with what the installation states.
     * The application registers a patient by native SQL ({@link AccessioningSql#insertPatientIfAbsent}), which binds the
     * same value; the stamp serves a patient saved through JPA.
     */
    @Column(name = "is_synthetic", nullable = false, updatable = false)
    private Provenance provenance;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected Patient() {
        // for JPA
    }

    /**
     * @param region Guyana administrative region, 1-10
     */
    public Patient(String patientCode, Sex sex, AgeBand ageBand, int region, Instant createdAt) {
        if (patientCode == null || !PATIENT_CODE.matcher(patientCode).matches()) {
            throw new IllegalArgumentException("patient code must match P-XXXXXX (2-9, A-Z without I, L, O)");
        }
        if (region < 1 || region > 10) {
            throw new IllegalArgumentException("region must be between 1 and 10");
        }
        this.patientCode = patientCode;
        this.sex = Objects.requireNonNull(sex, "sex");
        this.ageBand = Objects.requireNonNull(ageBand, "ageBand");
        this.region = (short) region;
        this.createdAt = Objects.requireNonNull(createdAt, "createdAt");
    }

    public UUID getId() {
        return id;
    }

    public String getPatientCode() {
        return patientCode;
    }

    public Sex getSex() {
        return sex;
    }

    public AgeBand getAgeBand() {
        return ageBand;
    }

    public int getRegion() {
        return region;
    }

    /**
     * For readers: whether the patient is synthetic.
     *
     * @throws IllegalStateException before the patient is saved, while nothing is stated yet
     */
    public boolean isSynthetic() {
        return provenance().synthetic();
    }

    /**
     * For copies: a record made from this patient takes the same value.
     *
     * @throws IllegalStateException before the patient is saved, while nothing is stated yet
     */
    public Provenance provenance() {
        if (provenance == null) {
            throw new IllegalStateException("The patient's synthetic flag is not stated yet.");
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
            throw new IllegalStateException("The patient's synthetic flag is already stated.");
        }
        this.provenance = stated;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
