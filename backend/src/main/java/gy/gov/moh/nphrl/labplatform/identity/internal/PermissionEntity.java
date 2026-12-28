package gy.gov.moh.nphrl.labplatform.identity.internal;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.util.UUID;
import org.hibernate.annotations.Immutable;

/**
 * A row of the {@code permission} table (V3), reference data seeded by V4. Named {@code PermissionEntity} so the
 * name {@code Permission} stays free for the permission enum services will check against (S1.6, plan §2.6).
 * Read-only: no constructor for new rows, Hibernate never updates it.
 */
@Entity
@Table(name = "permission")
@Immutable
public class PermissionEntity {

    @Id
    private UUID id;

    @Column(nullable = false)
    private String code;

    @Column(nullable = false)
    private String description;

    protected PermissionEntity() {
        // for JPA
    }

    public UUID getId() {
        return id;
    }

    /** The permission name, e.g. {@code RESULT_ENTER}; used as the Spring Security authority. */
    public String getCode() {
        return code;
    }

    public String getDescription() {
        return description;
    }
}
