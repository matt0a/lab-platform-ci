package gy.gov.moh.nphrl.labplatform.config.internal;

import gy.gov.moh.nphrl.labplatform.config.internal.ExpertVocabularyReleaseFile.PhenotypeEntry;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.util.Objects;
import java.util.UUID;

/**
 * A phenotype wording of the expert system (table {@code expert_phenotype}, migration R6; main-application plan, stage
 * 6, step M6.6), read for reporting only. Reference data, not department-owned. A stable row, as
 * {@link ScreenTest}. <b>Content</b> is the label, the antibiotic class label, {@code relates_to_marker} and
 * {@code active}; the table has no display order (5e, M6.6), so readers order phenotypes by code.
 */
@Entity
@Table(name = "expert_phenotype")
public class ExpertPhenotype {

    @Id
    @Column(nullable = false, updatable = false)
    private String code;

    @Column(nullable = false)
    private String label;

    @Column(name = "antibiotic_class_label", nullable = false)
    private String antibioticClassLabel;

    @Column(name = "relates_to_marker")
    private String relatesToMarker;

    @Column(nullable = false)
    private boolean active;

    @Column(name = "release_id")
    private UUID releaseId;

    @Version
    private Long version;

    protected ExpertPhenotype() {
        // for JPA
    }

    ExpertPhenotype(PhenotypeEntry entry, UUID releaseId) {
        this.code = Objects.requireNonNull(entry.code(), "code");
        update(entry);
        this.releaseId = Objects.requireNonNull(releaseId, "releaseId");
    }

    final void update(PhenotypeEntry entry) {
        this.label = entry.label();
        this.antibioticClassLabel = entry.antibioticClassLabel();
        this.relatesToMarker = entry.relatesToMarker();
        this.active = entry.active();
    }

    boolean matches(PhenotypeEntry entry) {
        return label.equals(entry.label())
                && antibioticClassLabel.equals(entry.antibioticClassLabel())
                && Objects.equals(relatesToMarker, entry.relatesToMarker())
                && active == entry.active();
    }

    void setReleaseId(UUID newReleaseId) {
        this.releaseId = Objects.requireNonNull(newReleaseId, "newReleaseId");
    }

    public String getCode() {
        return code;
    }

    public String getLabel() {
        return label;
    }

    public String getAntibioticClassLabel() {
        return antibioticClassLabel;
    }

    public String getRelatesToMarker() {
        return relatesToMarker;
    }

    public boolean isActive() {
        return active;
    }

    public UUID getReleaseId() {
        return releaseId;
    }

    public Long getVersion() {
        return version;
    }
}
