package gy.gov.moh.nphrl.labplatform.identity.internal;

import gy.gov.moh.nphrl.labplatform.identity.AccessContext;
import gy.gov.moh.nphrl.labplatform.identity.DepartmentCatalog;
import gy.gov.moh.nphrl.labplatform.identity.Permission;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * What one user may do, as loaded by {@link IdentityLookup}: the enabled flag and the user's role grants with
 * their permissions. Never taken from the token.
 *
 * @param userId the user ({@code app_user.id}, the JWT {@code sub})
 * @param username login name (a role login such as {@code haemchem.head})
 * @param displayName role description shown in the UI (never a person's name)
 * @param enabled false blocks login and every request with an existing token
 * @param grants one entry per {@code user_department_role} row
 */
public record UserGrants(UUID userId, String username, String displayName, boolean enabled, List<Grant> grants) {

    public UserGrants {
        Objects.requireNonNull(userId, "userId");
        grants = List.copyOf(grants);
    }

    /** Masks the username so it cannot reach a log through this record. */
    @Override
    public String toString() {
        return "UserGrants[userId=" + userId + ", username=******, enabled=" + enabled + ", grants=" + grants + "]";
    }

    /**
     * Union of the permission codes of all grants as stored, sorted: BEFORE scoping. It ignores what a grant can give
     * (a department grant's {@code USER_ADMIN}, an all-departments grant's {@code IDENTIFIED_VIEW}), the
     * separation-of-duties rules and each department's identified-view flag (M3.8), all of which
     * {@link #toAccessContext} applies. So it holds what M3.4, M3.5 and M3.8 withhold (privacy review of unit M3-U2,
     * P3). <strong>It must never feed a response, a claim or an access check</strong>; only the effective context does.
     * Tests use it to see the stored rows.
     */
    public Set<String> grantedCodesBeforeScoping() {
        return grants.stream()
                .flatMap(grant -> grant.permissions().stream())
                .collect(Collectors.collectingAndThen(
                        Collectors.toCollection(TreeSet::new), Collections::unmodifiableSet));
    }

    /**
     * True if any grant is an all-departments role (Admin, Director, Quality assurance). Says nothing about what the
     * grant covers: for that (restricted departments, S3b.1) use {@link AccessContext#allDepartments()} of
     * {@link #toAccessContext}.
     */
    public boolean allDepartments() {
        return grants.stream().anyMatch(Grant::allDepartments);
    }

    /** Departments named by per-department grants (Lab head, Data entry); empty for all-departments roles. */
    public Set<UUID> departmentIds() {
        return grants.stream()
                .map(Grant::departmentId)
                .filter(Objects::nonNull)
                .collect(Collectors.toUnmodifiableSet());
    }

    /**
     * The access context of this user (plan §2.6 layer 1): one {@link AccessContext.Grant} per role grant, with
     * the permissions mapped to {@link Permission}, and the effective permissions per department computed against
     * {@code catalog} (S3b.1). Fails closed: an unknown permission code grants nothing, and a per-department grant
     * without a department is ignored. Enabled-ness is checked by the caller. Production code builds contexts through
     * {@link AccessContextBuilder}, which supplies the current catalog.
     */
    public AccessContext toAccessContext(DepartmentCatalog catalog) {
        List<AccessContext.Grant> accessGrants = new ArrayList<>();
        for (Grant grant : grants) {
            EnumSet<Permission> permissions = EnumSet.noneOf(Permission.class);
            grant.permissions().forEach(code -> Permission.fromCode(code).ifPresent(permissions::add));
            if (grant.allDepartments()) {
                accessGrants.add(AccessContext.Grant.allDepartments(permissions));
            } else if (grant.departmentId() != null) {
                accessGrants.add(AccessContext.Grant.inDepartment(grant.departmentId(), permissions));
            }
        }
        return AccessContext.forUser(userId, accessGrants, catalog);
    }

    /** Codes of the granted roles. */
    public Set<String> roleCodes() {
        return grants.stream().map(Grant::roleCode).collect(Collectors.toUnmodifiableSet());
    }

    /**
     * One role grant.
     *
     * @param roleCode e.g. {@code LAB_HEAD}
     * @param allDepartments true for Admin, Director and Quality assurance (then {@code departmentId} is null)
     * @param departmentId the department of a per-department grant, null for all-departments roles
     * @param permissions permission names the role grants
     */
    public record Grant(String roleCode, boolean allDepartments, UUID departmentId, Set<String> permissions) {

        public Grant {
            Objects.requireNonNull(roleCode, "roleCode");
            permissions = Set.copyOf(permissions);
        }
    }
}
