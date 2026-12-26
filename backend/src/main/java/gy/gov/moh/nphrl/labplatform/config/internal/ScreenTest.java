package gy.gov.moh.nphrl.labplatform.config.internal;

import gy.gov.moh.nphrl.labplatform.config.ScreeningTests;
import gy.gov.moh.nphrl.labplatform.config.internal.ScreeningTestReleaseFile.Entry;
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
 * A screening test (table {@code screen_test}, migration R6; main-application plan, stage 6, step M6.6).
 * Reference data, not department-owned. A stable row: created or updated by code from the screening-tests
 * releases by the loader's ordered path ({@link ScreeningTestProjection}); never deleted, retired instead.
 *
 * <p><b>Content</b> is the name, the result kind, {@code relates_to_marker}, {@code display_order} and {@code active}.
 * {@code release_id} is the release that last created or changed the content (5e (a)); neither it nor {@code version}
 * is content.
 */
@Entity
@Table(name = "screen_test")
public class ScreenTest {

    @Id
    @Column(nullable = false, updatable = false)
    private String code;

    @Column(nullable = false)
    private String name;

    @Enumerated(EnumType.STRING)
    @Column(name = "result_kind", nullable = false)
    private ScreeningTests.ResultKind resultKind;

    @Column(name = "relates_to_marker")
    private String relatesToMarker;

    @Column(name = "display_order", nullable = false)
    private int displayOrder;

    @Column(nullable = false)
    private boolean active;

    @Column(name = "release_id")
    private UUID releaseId;

    /** Null until the row is first saved, so Spring Data persists a new test (its code is assigned), not merges it. */
    @Version
    private Long version;

    protected ScreenTest() {
        // for JPA
    }

    /** A new row, created by release {@code releaseId}. */
    ScreenTest(Entry entry, UUID releaseId) {
        this.code = Objects.requireNonNull(entry.code(), "code");
        update(entry);
        this.releaseId = Objects.requireNonNull(releaseId, "releaseId");
    }

    /** Takes over the content of a release's entry; the code never changes. */
    final void update(Entry entry) {
        this.name = entry.name();
        this.resultKind = entry.resultKind();
        this.relatesToMarker = entry.relatesToMarker();
        this.displayOrder = entry.order();
        this.active = entry.active();
    }

    /** True if the content already equals the entry's. */
    boolean matches(Entry entry) {
        return name.equals(entry.name())
                && resultKind == entry.resultKind()
                && Objects.equals(relatesToMarker, entry.relatesToMarker())
                && displayOrder == entry.order()
                && active == entry.active();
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

    public ScreeningTests.ResultKind getResultKind() {
        return resultKind;
    }

    public String getRelatesToMarker() {
        return relatesToMarker;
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
