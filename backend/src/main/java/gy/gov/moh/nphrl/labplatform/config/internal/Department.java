package gy.gov.moh.nphrl.labplatform.config.internal;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.util.Objects;
import java.util.UUID;
import org.hibernate.annotations.UuidGenerator;

/** A laboratory department (table {@code department}, V2). Reference data; the two MVP rows are seeded by V4. */
@Entity
@Table(name = "department")
public class Department {

    @Id
    @GeneratedValue
    @UuidGenerator(style = UuidGenerator.Style.VERSION_7)
    private UUID id;

    @Column(nullable = false, updatable = false)
    private String code;

    @Column(nullable = false)
    private String name;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private Sensitivity sensitivity;

    /** Restricted department (S3b.1, V23): all-departments grants cover it only with RESTRICTED_DEPARTMENT_ACCESS. */
    @Column(nullable = false)
    private boolean restricted;

    /**
     * Sealed department (main-application plan M3.6, migration add_department_sealed): always also restricted; no
     * all-departments grant covers it, only department grants in it do.
     */
    @Column(nullable = false)
    private boolean sealed;

    /**
     * The identified view is switched on in this department (main-application plan M3.8, D139; migration
     * add_department_identified_view): {@code IDENTIFIED_VIEW} is effective only through a department grant here. Off
     * in every shipped department until a plan amendment records decision rows 3 and 4.
     */
    @Column(name = "identified_view", nullable = false)
    private boolean identifiedView;

    @Version
    private long version;

    protected Department() {
        // for JPA
    }

    /**
     * @throws IllegalArgumentException if {@code sealed} without {@code restricted} (the CHECK of migration
     *     add_department_sealed, refused before the database sees it)
     */
    public Department(String code, String name, Sensitivity sensitivity, boolean restricted, boolean sealed) {
        this(code, name, sensitivity, restricted, sealed, false);
    }

    /**
     * @param identifiedView the identified view switched on here (M3.8)
     * @throws IllegalArgumentException if {@code sealed} without {@code restricted} (the CHECK of migration
     *     add_department_sealed, refused before the database sees it)
     */
    public Department(
            String code,
            String name,
            Sensitivity sensitivity,
            boolean restricted,
            boolean sealed,
            boolean identifiedView) {
        this.code = Objects.requireNonNull(code, "code");
        this.name = Objects.requireNonNull(name, "name");
        this.sensitivity = Objects.requireNonNull(sensitivity, "sensitivity");
        requireSealedIsRestricted(restricted, sealed);
        this.restricted = restricted;
        this.sealed = sealed;
        this.identifiedView = identifiedView;
    }

    /**
     * Updates the fields kept in the department config file (name, sensitivity, restricted, sealed, identified view).
     *
     * @throws IllegalArgumentException if {@code newSealed} without {@code newRestricted}
     */
    public void update(
            String newName,
            Sensitivity newSensitivity,
            boolean newRestricted,
            boolean newSealed,
            boolean newIdentifiedView) {
        requireSealedIsRestricted(newRestricted, newSealed);
        this.name = Objects.requireNonNull(newName, "newName");
        this.sensitivity = Objects.requireNonNull(newSensitivity, "newSensitivity");
        this.restricted = newRestricted;
        this.sealed = newSealed;
        this.identifiedView = newIdentifiedView;
    }

    private static void requireSealedIsRestricted(boolean restricted, boolean sealed) {
        if (sealed && !restricted) {
            throw new IllegalArgumentException("A sealed department must also be restricted.");
        }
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

    public Sensitivity getSensitivity() {
        return sensitivity;
    }

    public boolean isRestricted() {
        return restricted;
    }

    public boolean isSealed() {
        return sealed;
    }

    public boolean isIdentifiedView() {
        return identifiedView;
    }

    public long getVersion() {
        return version;
    }
}
