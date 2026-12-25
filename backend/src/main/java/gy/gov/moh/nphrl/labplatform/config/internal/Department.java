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

    @Version
    private long version;

    protected Department() {
        // for JPA
    }

    public Department(String code, String name, Sensitivity sensitivity, boolean restricted) {
        this.code = Objects.requireNonNull(code, "code");
        this.name = Objects.requireNonNull(name, "name");
        this.sensitivity = Objects.requireNonNull(sensitivity, "sensitivity");
        this.restricted = restricted;
    }

    /** Updates the fields kept in the department config file (name, sensitivity, restricted). */
    public void update(String newName, Sensitivity newSensitivity, boolean newRestricted) {
        this.name = Objects.requireNonNull(newName, "newName");
        this.sensitivity = Objects.requireNonNull(newSensitivity, "newSensitivity");
        this.restricted = newRestricted;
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

    public long getVersion() {
        return version;
    }
}
