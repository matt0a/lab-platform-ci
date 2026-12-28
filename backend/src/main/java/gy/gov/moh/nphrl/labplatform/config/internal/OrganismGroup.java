package gy.gov.moh.nphrl.labplatform.config.internal;

import gy.gov.moh.nphrl.labplatform.config.internal.OrganismReleaseFile.GroupEntry;
import gy.gov.moh.nphrl.labplatform.shared.CanonicalJson;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.util.Objects;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import tools.jackson.databind.JsonNode;

/**
 * An organism group of the organism list (table {@code organism_group}, migration R4; main-application plan, stage 6,
 * step M6.4). Reference data, not department-owned. A stable row: created or updated by code from the organisms
 * releases by the loader's ordered path ({@link OrganismProjection}); never deleted, retired instead.
 *
 * <p><b>Content</b> is the label (its runs, compared in canonical form), {@code display_order} and {@code active}.
 * {@code release_id} is the release that last created or changed the content (5e (a)); neither it nor {@code version}
 * is content.
 */
@Entity
@Table(name = "organism_group")
public class OrganismGroup {

    @Id
    @Column(nullable = false, updatable = false)
    private String code;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false)
    private JsonNode label;

    @Column(name = "display_order", nullable = false)
    private int displayOrder;

    @Column(nullable = false)
    private boolean active;

    /** The release that last created or changed the content; null only for a row not written by the loader. */
    @Column(name = "release_id")
    private UUID releaseId;

    /** Null until the row is first saved, so Spring Data persists a new group (its code is assigned), not merges it. */
    @Version
    private Long version;

    protected OrganismGroup() {
        // for JPA
    }

    /** A new row, created by release {@code releaseId}. */
    OrganismGroup(GroupEntry entry, UUID releaseId) {
        this.code = Objects.requireNonNull(entry.code(), "code");
        update(entry);
        this.releaseId = Objects.requireNonNull(releaseId, "releaseId");
    }

    /** Takes over the content of a release's entry; the code never changes. */
    final void update(GroupEntry entry) {
        this.label = entry.label().deepCopy();
        this.displayOrder = entry.order();
        this.active = entry.active();
    }

    /** True if the content (label, display order, active) already equals the entry's. */
    boolean matches(GroupEntry entry) {
        return CanonicalJson.write(label).equals(CanonicalJson.write(entry.label()))
                && displayOrder == entry.order()
                && active == entry.active();
    }

    /** Records the release that last created or changed the content (5e (a)). */
    void setReleaseId(UUID newReleaseId) {
        this.releaseId = Objects.requireNonNull(newReleaseId, "newReleaseId");
    }

    public String getCode() {
        return code;
    }

    /** The caption's runs; must not be modified. */
    public JsonNode getLabel() {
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
