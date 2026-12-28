package gy.gov.moh.nphrl.labplatform.config.internal;

import gy.gov.moh.nphrl.labplatform.config.internal.CardReleaseFile.CardEntry;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.util.Objects;
import java.util.UUID;

/**
 * A susceptibility card (table {@code ast_card}, migration R7; main-application plan, stage 6, step M6.7).
 * Reference data, not department-owned. A stable row: created or updated by code from the cards releases by the
 * loader's ordered path ({@link CardProjection}); never deleted, retired instead. Its groups, entries and exclusions
 * are each release's membership rows, not its content.
 *
 * <p><b>Content</b> is the name, {@code display_order} and {@code active}; {@code release_id} is the release that last
 * created or changed it (5e (a)); neither it nor {@code version} is content.
 */
@Entity
@Table(name = "ast_card")
public class AstCard {

    @Id
    @Column(nullable = false, updatable = false)
    private String code;

    @Column(nullable = false)
    private String name;

    @Column(name = "display_order", nullable = false)
    private int displayOrder;

    @Column(nullable = false)
    private boolean active;

    @Column(name = "release_id")
    private UUID releaseId;

    /** Null until the row is first saved, so Spring Data persists a new card (its code is assigned), not merges it. */
    @Version
    private Long version;

    protected AstCard() {
        // for JPA
    }

    AstCard(CardEntry entry, UUID releaseId) {
        this.code = Objects.requireNonNull(entry.code(), "code");
        update(entry);
        this.releaseId = Objects.requireNonNull(releaseId, "releaseId");
    }

    final void update(CardEntry entry) {
        this.name = entry.name();
        this.displayOrder = entry.order();
        this.active = entry.active();
    }

    boolean matches(CardEntry entry) {
        return name.equals(entry.name()) && displayOrder == entry.order() && active == entry.active();
    }

    void setReleaseId(UUID newReleaseId) {
        this.releaseId = Objects.requireNonNull(newReleaseId, "newReleaseId");
    }

    public String getCode() {
        return code;
    }

    public String getName() {
        return name;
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
