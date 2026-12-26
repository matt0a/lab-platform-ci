package gy.gov.moh.nphrl.labplatform.config.internal;

import gy.gov.moh.nphrl.labplatform.config.internal.ExpertVocabularyReleaseFile.ConfidenceEntry;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.util.Objects;
import java.util.UUID;

/**
 * A confidence level of the expert system (table {@code expert_confidence}, migration R6; main-application plan, stage
 * 6, step M6.6). Reference data, not department-owned. A stable row, as {@link ScreenTest}.
 * <b>Content</b> is the label, {@code display_order} and {@code active}.
 */
@Entity
@Table(name = "expert_confidence")
public class ExpertConfidence {

    @Id
    @Column(nullable = false, updatable = false)
    private String code;

    @Column(nullable = false)
    private String label;

    @Column(name = "display_order", nullable = false)
    private int displayOrder;

    @Column(nullable = false)
    private boolean active;

    @Column(name = "release_id")
    private UUID releaseId;

    @Version
    private Long version;

    protected ExpertConfidence() {
        // for JPA
    }

    ExpertConfidence(ConfidenceEntry entry, UUID releaseId) {
        this.code = Objects.requireNonNull(entry.code(), "code");
        update(entry);
        this.releaseId = Objects.requireNonNull(releaseId, "releaseId");
    }

    final void update(ConfidenceEntry entry) {
        this.label = entry.label();
        this.displayOrder = entry.order();
        this.active = entry.active();
    }

    boolean matches(ConfidenceEntry entry) {
        return label.equals(entry.label()) && displayOrder == entry.order() && active == entry.active();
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

    public int getDisplayOrder() {
        return displayOrder;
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
