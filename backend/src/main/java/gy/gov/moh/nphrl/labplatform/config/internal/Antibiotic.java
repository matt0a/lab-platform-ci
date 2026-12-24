package gy.gov.moh.nphrl.labplatform.config.internal;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.util.Objects;

/**
 * An antibiotic of the reference list (table {@code antibiotic}, V32, plan S3b.13). Reference data, not
 * department-owned: kept in step with {@code antibiotics.json} by the startup {@link ConfigLoader}. Never deleted;
 * deactivated instead. Its code is its key (the WHONET code, assigned from the file).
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
     * Null until the row is first saved, so Spring Data persists a new antibiotic (its code is assigned, not
     * generated) instead of merging it.
     */
    @Version
    private Long version;

    protected Antibiotic() {
        // for JPA
    }

    public Antibiotic(String code, String name, String awareGroup, boolean active) {
        this.code = Objects.requireNonNull(code, "code");
        update(name, awareGroup, active);
    }

    /** Takes over the fields kept in {@code antibiotics.json} (name, AWaRe group, active); the code never changes. */
    public final void update(String newName, String newAwareGroup, boolean newActive) {
        if (!ConfigFileReader.AWARE_GROUPS.contains(newAwareGroup)) {
            throw new IllegalArgumentException("awareGroup must be ACCESS, WATCH or RESERVE");
        }
        this.name = Objects.requireNonNull(newName, "newName");
        this.awareGroup = newAwareGroup;
        this.active = newActive;
    }

    /** True if name, AWaRe group and active already equal these values. */
    boolean matches(String otherName, String otherAwareGroup, boolean otherActive) {
        return name.equals(otherName) && awareGroup.equals(otherAwareGroup) && active == otherActive;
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

    public Long getVersion() {
        return version;
    }
}
