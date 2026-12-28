package gy.gov.moh.nphrl.labplatform.identity.internal;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.util.Objects;
import java.util.UUID;
import org.hibernate.annotations.Immutable;
import org.hibernate.annotations.UuidGenerator;

/**
 * A role granted to a user (table {@code user_department_role}, V3): in one department (Lab head, Data entry)
 * or, for all-department roles (Admin, Director, Quality assurance), with no department. Grants are created or
 * deleted, never changed ({@link Immutable}). This is identity data, not department-owned data: the department filter
 * does not apply here, and at request time it is read only through {@code IdentityLookup} (S1.6, plan §2.2).
 */
@Entity
@Table(name = "user_department_role")
@Immutable
public class UserDepartmentRole {

    @Id
    @GeneratedValue
    @UuidGenerator(style = UuidGenerator.Style.VERSION_7)
    private UUID id;

    @Column(name = "user_id", nullable = false, updatable = false)
    private UUID userId;

    /** Null exactly when the role is an all-departments role. */
    @Column(name = "department_id", updatable = false)
    private UUID departmentId;

    @Column(name = "role_id", nullable = false, updatable = false)
    private UUID roleId;

    /** Copy of {@code role.all_departments}, kept equal by a composite FK in the database. */
    @Column(name = "role_all_departments", nullable = false, updatable = false)
    private boolean roleAllDepartments;

    protected UserDepartmentRole() {
        // for JPA
    }

    private UserDepartmentRole(UUID userId, UUID departmentId, Role role) {
        this.userId = Objects.requireNonNull(userId, "userId");
        this.departmentId = departmentId;
        this.roleId = Objects.requireNonNull(role.getId(), "role.id");
        this.roleAllDepartments = role.isAllDepartments();
    }

    /** Grants a per-department role (Lab head, Data entry) in {@code departmentId}. */
    public static UserDepartmentRole inDepartment(AppUser user, Role role, UUID departmentId) {
        Objects.requireNonNull(role, "role");
        if (role.isAllDepartments()) {
            throw new IllegalArgumentException("role " + role.getCode() + " applies to all departments");
        }
        return new UserDepartmentRole(userId(user), Objects.requireNonNull(departmentId, "departmentId"), role);
    }

    /** Grants an all-departments role (Admin, Director, Quality assurance). */
    public static UserDepartmentRole allDepartments(AppUser user, Role role) {
        Objects.requireNonNull(role, "role");
        if (!role.isAllDepartments()) {
            throw new IllegalArgumentException("role " + role.getCode() + " is granted per department");
        }
        return new UserDepartmentRole(userId(user), null, role);
    }

    private static UUID userId(AppUser user) {
        Objects.requireNonNull(user, "user");
        return Objects.requireNonNull(user.getId(), "user must be saved first");
    }

    public UUID getId() {
        return id;
    }

    public UUID getUserId() {
        return userId;
    }

    public UUID getDepartmentId() {
        return departmentId;
    }

    public UUID getRoleId() {
        return roleId;
    }

    public boolean isRoleAllDepartments() {
        return roleAllDepartments;
    }
}
