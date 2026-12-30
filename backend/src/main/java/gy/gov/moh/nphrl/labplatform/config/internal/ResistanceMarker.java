package gy.gov.moh.nphrl.labplatform.config.internal;

import gy.gov.moh.nphrl.labplatform.config.internal.MarkerReleaseFile.MarkerEntry;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.util.Objects;
import java.util.UUID;

/**
 * A resistance marker (table {@code resistance_marker}, migration R4; main-application plan, stage 6, step M6.4): a
 * kind of resistance named by its code, its standard name or the culture form's label (D51, D73, D75), never a choice
 * of antibiotic. Reference data, not department-owned. A stable row: created or updated by code from the markers
 * releases by the loader's ordered path ({@link MarkerProjection}); never deleted, retired instead. Which organism
 * groups it applies to is not its content: that is each release's membership set ({@link ResistanceMarkerGroup}).
 *
 * <p><b>Content</b> is the label, the standard name and {@code active}. {@code release_id} is the release that last
 * created or changed the content (5e (a)); neither it nor {@code version} is content.
 */
@Entity
@Table(name = "resistance_marker")
public class ResistanceMarker {

    @Id
    @Column(nullable = false, updatable = false)
    private String code;

    @Column(nullable = false)
    private String label;

    @Column(name = "standard_name", nullable = false)
    private String standardName;

    @Column(nullable = false)
    private boolean active;

    /** The release that last created or changed the content; null only for a row not written by the loader. */
    @Column(name = "release_id")
    private UUID releaseId;

    /** Null until the row is first saved, so Spring Data persists a new marker instead of merging it. */
    @Version
    private Long version;

    protected ResistanceMarker() {
        // for JPA
    }

    /** A new row, created by release {@code releaseId}. */
    ResistanceMarker(MarkerEntry entry, UUID releaseId) {
        this.code = Objects.requireNonNull(entry.code(), "code");
        update(entry);
        this.releaseId = Objects.requireNonNull(releaseId, "releaseId");
    }

    /** Takes over the content of a release's entry; the code never changes. */
    final void update(MarkerEntry entry) {
        this.label = entry.label();
        this.standardName = entry.standardName();
        this.active = entry.active();
    }

    /** True if the content (label, standard name, active) already equals the entry's. */
    boolean matches(MarkerEntry entry) {
        return label.equals(entry.label()) && standardName.equals(entry.standardName()) && active == entry.active();
    }

    /** Records the release that last created or changed the content (5e (a)). */
    void setReleaseId(UUID newReleaseId) {
        this.releaseId = Objects.requireNonNull(newReleaseId, "newReleaseId");
    }

    public String getCode() {
        return code;
    }

    public String getLabel() {
        return label;
    }

    public String getStandardName() {
        return standardName;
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
