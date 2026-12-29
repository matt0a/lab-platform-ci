package gy.gov.moh.nphrl.labplatform.accessioning.internal;

import gy.gov.moh.nphrl.labplatform.identity.DepartmentFilter;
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
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;
import org.hibernate.annotations.Filter;
import org.hibernate.annotations.UuidGenerator;

/**
 * A registered sample (table {@code sample}, V5). Department-owned: it belongs to the department that registered
 * it (Decision D7), and the department filter scopes it by {@link #getDepartmentId()}. The patient is
 * referenced by id, not by association, so loading a sample never navigates to other rows.
 *
 * <p>The accession number is an identifier: never logged or put in exception messages (no {@code toString}).
 */
@Entity
@Table(name = "sample")
@Filter(name = DepartmentFilter.NAME)
@EntityListeners(InstallationProvenanceListener.class)
public class Sample implements InstallationStamped {

    /** {@code NPHRL-YYMMDD-NNNN} (same rule as the database CHECK). */
    public static final Pattern ACCESSION_NO = Pattern.compile("NPHRL-[0-9]{6}-[0-9]{4}");

    @Id
    @GeneratedValue
    @UuidGenerator(style = UuidGenerator.Style.VERSION_7)
    private UUID id;

    @PatientIdentifier
    @Column(name = "accession_no", nullable = false, updatable = false)
    private String accessionNo;

    @Column(name = "patient_id", nullable = false, updatable = false)
    private UUID patientId;

    @Column(name = "department_id", nullable = false, updatable = false)
    private UUID departmentId;

    @Column(name = "collected_at")
    private Instant collectedAt;

    /**
     * Not updatable through JPA: {@code result.received_at} copies it through a cascading composite FK, so a
     * correction (none in the MVP) needs a deliberate service method, not a dirty-checked field.
     */
    @Column(name = "received_at", nullable = false, updatable = false)
    private Instant receivedAt;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private Priority priority;

    /** The facility that sent the sample (V27, S3b.2); null when none was recorded. Set once at registration. */
    @Column(name = "facility_id", updatable = false)
    private UUID facilityId;

    /**
     * Whether the row is real or synthetic: null until it is stamped, at insert, with what the installation states. A row
     * written before the stamp existed (step M4.32) carries true whatever its installation was, so its flag proves
     * nothing; the other entities follow with units M4-C3b and M4-C3c (register item 185).
     */
    @Column(name = "is_synthetic", nullable = false, updatable = false)
    private Provenance provenance;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Version
    private long version;

    protected Sample() {
        // for JPA
    }

    /** A sample without a facility (departments that do not record one, and the synthetic seed). */
    public Sample(
            String accessionNo,
            UUID patientId,
            UUID departmentId,
            Instant collectedAt,
            Instant receivedAt,
            Priority priority,
            Instant createdAt) {
        this(accessionNo, patientId, departmentId, collectedAt, receivedAt, priority, null, createdAt);
    }

    /**
     * @param patientId the saved coded patient
     * @param collectedAt when collected; null if not recorded, otherwise not after {@code receivedAt}
     * @param facilityId the facility that sent the sample; null if none was recorded
     */
    public Sample(
            String accessionNo,
            UUID patientId,
            UUID departmentId,
            Instant collectedAt,
            Instant receivedAt,
            Priority priority,
            UUID facilityId,
            Instant createdAt) {
        if (accessionNo == null || !ACCESSION_NO.matcher(accessionNo).matches()) {
            throw new IllegalArgumentException("accession number must match NPHRL-YYMMDD-NNNN");
        }
        Objects.requireNonNull(receivedAt, "receivedAt");
        if (collectedAt != null && collectedAt.isAfter(receivedAt)) {
            throw new IllegalArgumentException("collectedAt must not be after receivedAt");
        }
        this.accessionNo = accessionNo;
        this.patientId = Objects.requireNonNull(patientId, "patientId");
        this.departmentId = Objects.requireNonNull(departmentId, "departmentId");
        this.collectedAt = collectedAt;
        this.receivedAt = receivedAt;
        this.priority = Objects.requireNonNull(priority, "priority");
        this.facilityId = facilityId;
        this.createdAt = Objects.requireNonNull(createdAt, "createdAt");
    }

    public void changePriority(Priority newPriority) {
        this.priority = Objects.requireNonNull(newPriority, "newPriority");
    }

    public UUID getId() {
        return id;
    }

    public String getAccessionNo() {
        return accessionNo;
    }

    public UUID getPatientId() {
        return patientId;
    }

    public UUID getDepartmentId() {
        return departmentId;
    }

    public Instant getCollectedAt() {
        return collectedAt;
    }

    public Instant getReceivedAt() {
        return receivedAt;
    }

    public Priority getPriority() {
        return priority;
    }

    public UUID getFacilityId() {
        return facilityId;
    }

    /**
     * For readers: whether the sample is synthetic.
     *
     * @throws IllegalStateException before the sample is saved, while nothing is stated yet
     */
    public boolean isSynthetic() {
        return provenance().synthetic();
    }

    /**
     * For copies: a record made from this sample takes the same value.
     *
     * @throws IllegalStateException before the sample is saved, while nothing is stated yet
     */
    public Provenance provenance() {
        if (provenance == null) {
            throw new IllegalStateException("The sample's synthetic flag is not stated yet.");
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
            throw new IllegalStateException("The sample's synthetic flag is already stated.");
        }
        this.provenance = stated;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public long getVersion() {
        return version;
    }
}
