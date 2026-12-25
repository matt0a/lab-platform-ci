package gy.gov.moh.nphrl.labplatform.config.internal;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.util.Objects;
import java.util.UUID;
import org.hibernate.annotations.UuidGenerator;

/**
 * A facility that sends samples (table {@code facility}, V27, plan S3b.2). Reference data, not department-owned. Since
 * main-application plan stage 6 (M6.3) the list is held as reviewed, numbered releases, and the startup loader's ordered
 * path ({@link ReferenceReleaseLoader}, through {@link FacilityProjection}) keeps this table in step with them, one
 * release at a time. Never deleted; deactivated instead.
 *
 * <p><b>Content</b> is the name, the region and {@code active}. {@code release_id} is the release that last created or
 * changed the content (5e (a)), not content itself; neither is {@code version}. {@code kind} (migration R3) is not
 * mapped: release 1 sets none, so every row keeps the column's default {@code OTHER}.
 */
@Entity
@Table(name = "facility")
public class Facility {

    @Id
    @GeneratedValue
    @UuidGenerator(style = UuidGenerator.Style.VERSION_7)
    private UUID id;

    @Column(nullable = false, updatable = false)
    private String code;

    @Column(nullable = false)
    private String name;

    @Column(nullable = false)
    private short region;

    @Column(nullable = false)
    private boolean active;

    /**
     * True for a made-up facility of the synthetic seed (V30, D66); never set here: the loader only ever creates real
     * (non-synthetic) facilities and leaves synthetic ones alone.
     */
    @Column(name = "is_synthetic", nullable = false, updatable = false)
    private boolean synthetic;

    /**
     * The release that last created or changed the content; null for the seed's made-up facilities (never from a
     * release), and otherwise only between migration R3 and the next successful start.
     */
    @Column(name = "release_id")
    private UUID releaseId;

    @Version
    private long version;

    protected Facility() {
        // for JPA
    }

    /** A new real facility, created by release {@code releaseId}. */
    Facility(String code, String name, int region, boolean active, UUID releaseId) {
        this.code = Objects.requireNonNull(code, "code");
        update(name, region, active);
        this.releaseId = Objects.requireNonNull(releaseId, "releaseId");
    }

    /** Takes over the content of a release's entry (name, region, active); the code never changes. */
    final void update(String newName, int newRegion, boolean newActive) {
        if (newRegion < 1 || newRegion > 10) {
            throw new IllegalArgumentException("region must be 1-10");
        }
        this.name = Objects.requireNonNull(newName, "newName");
        this.region = (short) newRegion;
        this.active = newActive;
    }

    /** True if name, region and active already equal these values. */
    boolean matches(String otherName, int otherRegion, boolean otherActive) {
        return name.equals(otherName) && region == otherRegion && active == otherActive;
    }

    /** Records the release that last created or changed the content (5e (a)). */
    void setReleaseId(UUID newReleaseId) {
        this.releaseId = Objects.requireNonNull(newReleaseId, "newReleaseId");
    }

    public UUID getReleaseId() {
        return releaseId;
    }

    public UUID getId() {
        return id;
    }

    public String getCode() {
        return code;
    }

    public String getName() {
        return name;
    }

    public int getRegion() {
        return region;
    }

    public boolean isActive() {
        return active;
    }

    /** True for a made-up facility of the synthetic seed (D66). */
    public boolean isSynthetic() {
        return synthetic;
    }

    public long getVersion() {
        return version;
    }
}
