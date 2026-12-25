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
 * A facility that sends samples (table {@code facility}, V27, plan S3b.2). Reference data, not department-owned: kept
 * in step with {@code facilities.json} by the startup {@link ConfigLoader}. Never deleted; deactivated instead.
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

    @Version
    private long version;

    protected Facility() {
        // for JPA
    }

    public Facility(String code, String name, int region, boolean active) {
        this.code = Objects.requireNonNull(code, "code");
        update(name, region, active);
    }

    /** Takes over the fields kept in {@code facilities.json} (name, region, active); the code never changes. */
    public final void update(String newName, int newRegion, boolean newActive) {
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
