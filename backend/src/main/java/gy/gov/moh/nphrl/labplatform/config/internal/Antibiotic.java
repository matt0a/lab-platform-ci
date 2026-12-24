package gy.gov.moh.nphrl.labplatform.config.internal;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.util.Objects;
import java.util.UUID;

/**
 * An antibiotic of the reference list (table {@code antibiotic}, V32, plan S3b.13). Reference data, not
 * department-owned. Since main-application plan stage 6 (M6.2) the list is held as reviewed, numbered releases, and the
 * startup loader's ordered path ({@link ReferenceReleaseLoader}, through {@link AntibioticProjection}) keeps this table
 * in step with them, one release at a time. Never deleted; deactivated instead. Its code is its key (the WHONET code,
 * assigned from the file).
 *
 * <p><b>Content</b> is the name, the AWaRe group, {@code active} and {@code display_order} (the file's order, ranking
 * nothing: D51). {@code release_id} is the release that last created or changed the content (5e (a)), not content
 * itself; neither is {@code version}.
 */
@Entity
@Table(name = "antibiotic")
public class Antibiotic {

    @Id
    @Column(nullable = false, updatable = false)
    private String code;

    @Column(nullable = false)
    private String name;

    @Column(name = "aware_group", nullable = false)
    private String awareGroup;

    @Column(nullable = false)
    private boolean active;

    /**
     * The place in the release file's order (0 first); null only between migration R2 and the next successful start.
     */
    @Column(name = "display_order")
    private Integer displayOrder;

    /**
     * The release that last created or changed the content; null only between migration R2 and the next successful
     * start.
     */
    @Column(name = "release_id")
    private UUID releaseId;

    /**
     * Null until the row is first saved, so Spring Data persists a new antibiotic (its code is assigned, not
     * generated) instead of merging it.
     */
    @Version
    private Long version;

    protected Antibiotic() {
        // for JPA
    }

    /** A new row, created by release {@code releaseId}. */
    Antibiotic(String code, String name, String awareGroup, boolean active, int displayOrder, UUID releaseId) {
        this.code = Objects.requireNonNull(code, "code");
        update(name, awareGroup, active, displayOrder);
        this.releaseId = Objects.requireNonNull(releaseId, "releaseId");
    }

    /** Takes over the content of a release's entry; the code never changes. */
    final void update(String newName, String newAwareGroup, boolean newActive, int newDisplayOrder) {
        if (!ConfigFileReader.AWARE_GROUPS.contains(newAwareGroup)) {
            throw new IllegalArgumentException("awareGroup must be ACCESS, WATCH or RESERVE");
        }
        if (newDisplayOrder < 0) {
            throw new IllegalArgumentException("displayOrder must not be negative");
        }
        this.name = Objects.requireNonNull(newName, "newName");
        this.awareGroup = newAwareGroup;
        this.active = newActive;
        this.displayOrder = newDisplayOrder;
    }

    /** True if the content (name, AWaRe group, active, display order) already equals these values. */
    boolean matches(String otherName, String otherAwareGroup, boolean otherActive, int otherDisplayOrder) {
        return matchesExceptOrder(otherName, otherAwareGroup, otherActive)
                && displayOrder != null
                && displayOrder == otherDisplayOrder;
    }

    /** True if name, AWaRe group and active equal these values, whatever the display order. */
    boolean matchesExceptOrder(String otherName, String otherAwareGroup, boolean otherActive) {
        return name.equals(otherName) && awareGroup.equals(otherAwareGroup) && active == otherActive;
    }

    /** Records the release that last created or changed the content (5e (a)). */
    void setReleaseId(UUID newReleaseId) {
        this.releaseId = Objects.requireNonNull(newReleaseId, "newReleaseId");
    }

    /** Fills a display order the row did not have yet (the first successful start after R2); not a content change. */
    void fillDisplayOrder(int newDisplayOrder) {
        if (newDisplayOrder < 0) {
            throw new IllegalArgumentException("displayOrder must not be negative");
        }
        this.displayOrder = newDisplayOrder;
    }

    public String getCode() {
        return code;
    }

    public String getName() {
        return name;
    }

    public String getAwareGroup() {
        return awareGroup;
    }

    public boolean isActive() {
        return active;
    }

    public Integer getDisplayOrder() {
        return displayOrder;
    }

    public UUID getReleaseId() {
        return releaseId;
    }

    public Long getVersion() {
        return version;
    }
}
