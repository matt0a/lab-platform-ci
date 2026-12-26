package gy.gov.moh.nphrl.labplatform.identity.internal;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.JoinTable;
import jakarta.persistence.ManyToMany;
import jakarta.persistence.Table;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.hibernate.annotations.Immutable;

/**
 * A role (table {@code role}, V3) and the permissions it grants through {@code role_permission}. Reference data
 * seeded by V4 exactly as the plan §2.4 matrix; read-only in the application.
 */
@Entity
@Table(name = "role")
@Immutable
public class Role {

    @Id
    private UUID id;

    @Column(nullable = false)
    private String code;

    @Column(nullable = false)
    private String name;

    @Column(name = "all_departments", nullable = false)
    private boolean allDepartments;

    @ManyToMany(fetch = FetchType.LAZY)
    @JoinTable(
            name = "role_permission",
            joinColumns = @JoinColumn(name = "role_id"),
            inverseJoinColumns = @JoinColumn(name = "permission_id"))
    @Immutable
    private Set<PermissionEntity> permissions = new HashSet<>();

    protected Role() {
        // for JPA
    }

    public UUID getId() {
        return id;
    }

    /** Stable role code, e.g. {@code LAB_HEAD}. Services check permissions, never role codes. */
    public String getCode() {
        return code;
    }

    public String getName() {
        return name;
    }

    /**
     * True for Admin, Director and Quality assurance (main-application plan M3.4b): granted without a department and
     * applies to every department.
     */
    public boolean isAllDepartments() {
        return allDepartments;
    }

    /** Codes of the permissions this role grants. Needs an open session (lazy collection). */
    public Set<String> getPermissionCodes() {
        return permissions.stream().map(PermissionEntity::getCode).collect(Collectors.toUnmodifiableSet());
    }
}
