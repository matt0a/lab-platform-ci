package gy.gov.moh.nphrl.labplatform.config.internal;

import gy.gov.moh.nphrl.labplatform.config.Organisms;
import gy.gov.moh.nphrl.labplatform.config.internal.OrganismReleaseFile.OrganismEntry;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.util.Objects;
import java.util.UUID;

/**
 * An organism of the organism list (table {@code organism}, migration R4; main-application plan, stage 6, step M6.4).
 * Reference data, not department-owned. A stable row: created or updated by code from the organisms releases by the
 * loader's ordered path ({@link OrganismProjection}); never deleted, retired instead. From migration R5,
 * {@code result_isolate.organism_code} names a row of this table.
 *
 * <p><b>Content</b> is the name, the group, the kind, the Gram reaction, {@code replaced_by}, {@code display_order} and
 * {@code active}. {@code release_id} is the release that last created or changed the content (5e (a)); neither it nor
 * {@code version} is content. A release never changes the kind (the projection refuses it); a hand edit of it is
 * restored like any other content.
 */
@Entity
@Table(name = "organism")
public class Organism {

    @Id
    @Column(nullable = false, updatable = false)
    private String code;

    @Column(nullable = false)
    private String name;

    @Column(name = "group_code", nullable = false)
    private String groupCode;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private Organisms.Kind kind;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private Organisms.Gram gram;

    @Column(name = "replaced_by")
    private String replacedBy;

    @Column(name = "display_order", nullable = false)
    private int displayOrder;

    @Column(nullable = false)
    private boolean active;

    /** The release that last created or changed the content; null only for a row not written by the loader. */
    @Column(name = "release_id")
    private UUID releaseId;

    /** Null until the row is first saved, so Spring Data persists a new organism instead of merging it. */
    @Version
    private Long version;

    protected Organism() {
        // for JPA
    }

    /** A new row, created by release {@code releaseId}. */
    Organism(OrganismEntry entry, UUID releaseId) {
        this.code = Objects.requireNonNull(entry.code(), "code");
        update(entry);
        this.releaseId = Objects.requireNonNull(releaseId, "releaseId");
    }

    /** Takes over the content of a release's entry; the code never changes. */
    final void update(OrganismEntry entry) {
        this.name = entry.name();
        this.groupCode = entry.groupCode();
        this.kind = entry.kind();
        this.gram = entry.gram();
        this.replacedBy = entry.replacedBy();
        this.displayOrder = entry.order();
        this.active = entry.active();
    }

    /** True if the content already equals the entry's. */
    boolean matches(OrganismEntry entry) {
        return name.equals(entry.name())
                && groupCode.equals(entry.groupCode())
                && kind == entry.kind()
                && gram == entry.gram()
                && Objects.equals(replacedBy, entry.replacedBy())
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

    public String getName() {
        return name;
    }

    public String getGroupCode() {
        return groupCode;
    }

    public Organisms.Kind getKind() {
        return kind;
    }

    public Organisms.Gram getGram() {
        return gram;
    }

    public String getReplacedBy() {
        return replacedBy;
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
