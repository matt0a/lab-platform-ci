package gy.gov.moh.nphrl.labplatform.identity;

import java.util.Collection;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.security.access.AccessDeniedException;

/**
 * What the code currently running may see and do (plan §2.2, §2.6): its {@link ExecutionScope}, the departments
 * it may see ({@link #allDepartments()} or {@link #departmentIds()}) and its permissions per department.
 * Immutable. The current one is held by {@link AccessContextHolder}.
 *
 * <p><b>Effective permissions (plan §2.6 item 0, S3b.1).</b> A user's grants are (scope, role): the scope is one
 * department or all of them.
 *
 * <ul>
 *   <li>A department grant (Lab head, Data entry) <em>covers</em> only its department.
 *   <li>An all-departments grant (Admin, Director) covers every department that is not restricted, and the restricted
 *       ones (Microbiology, D54) only if its role holds {@link Permission#RESTRICTED_DEPARTMENT_ACCESS} (the
 *       Director; not the Admin). A department missing from the {@link DepartmentCatalog} the context was built with
 *       counts as restricted (fail closed).
 *   <li>The permissions held in a department are the union of the permissions of the grants that cover it. A user who
 *       is Lab head in one department and Data entry in another therefore cannot record a corrective action in the
 *       second; an all-departments reader who also holds a Data entry grant in a restricted department has exactly
 *       Data entry's permissions there.
 *   <li>Separation of duties (main-application plan M3.5, {@link SeparationOfDuties}): a user whose grants break a
 *       rule holds neither side of it. An Admin who also holds a Data entry grant keeps the reads but loses
 *       {@code USER_ADMIN} and every lab-data write, in every department.
 *   <li>The allowed departments are those with any effective permission. {@link #allDepartments()} is true only if
 *       an all-departments grant covers every department, restricted and unknown ones included, which takes
 *       {@code RESTRICTED_DEPARTMENT_ACCESS} (Director: yes; Admin: never, also while no department is restricted).
 *       Only then are the department filter and the native SQL scoping bypassed; every other context reads through
 *       its explicit allowed list (S3b.1 review: a department the catalog does not know yet must never be read).
 *       {@link #coversEveryKnownDepartment()} says whether the grants cover every department of the catalog (what
 *       {@code /me} shows as "all departments").
 * </ul>
 *
 * <p>Service checks: {@link #requireDepartment(UUID, Permission)} before reading or writing one department's
 * data, {@link #requirePermission(Permission)} for department-independent actions, and
 * {@link #hasPermission(UUID, Permission)} to treat a loaded row of a department the caller may not read as
 * "not found" (404, never confirming that it exists). Refusals throw {@link AccessDeniedException} (403) with a
 * fixed message that names neither the department nor the user.
 */
public final class AccessContext {

    private final ExecutionScope scope;
    private final boolean allDepartments;
    private final boolean coversEveryKnownDepartment;
    private final DepartmentCatalog catalog;

    /**
     * Permissions of the all-departments grants (empty without one): department-independent permissions such as
     * {@link Permission#AUDIT_READ} are checked against these ({@link #hasGlobalPermission}).
     */
    private final Set<Permission> global;

    /** Permissions held in every department, restricted and unknown ones included (system scope, Director). */
    private final Set<Permission> everywhere;

    /** Effective permissions per catalog department and per department of a department grant. */
    private final Map<UUID, Set<Permission>> effective;

    /** The allowed departments (any effective permission) when not {@link #allDepartments}; empty otherwise. */
    private final Set<UUID> departmentIds;

    private final Set<Permission> union;

    private AccessContext(
            ExecutionScope scope,
            boolean allDepartments,
            boolean coversEveryKnownDepartment,
            Set<Permission> global,
            DepartmentCatalog catalog,
            Set<Permission> everywhere,
            Map<UUID, Set<Permission>> effective,
            Set<Permission> union) {
        this.scope = Objects.requireNonNull(scope, "scope");
        this.allDepartments = allDepartments;
        this.coversEveryKnownDepartment = coversEveryKnownDepartment;
        this.global = immutable(global);
        this.catalog = catalog;
        this.everywhere = immutable(everywhere);
        Map<UUID, Set<Permission>> copy = new HashMap<>();
        effective.forEach((department, permissions) -> copy.put(department, immutable(permissions)));
        this.effective = Map.copyOf(copy);
        Set<UUID> allowed = new HashSet<>();
        if (!allDepartments) {
            this.effective.forEach((department, permissions) -> {
                if (!permissions.isEmpty()) {
                    allowed.add(department);
                }
            });
        }
        this.departmentIds = Set.copyOf(allowed);
        this.union = immutable(union);
    }

    /**
     * The context of a signed-in user, from their grants in the database (never from the token).
     *
     * @param grants one entry per role grant; no grants means no permissions and no department. A grant without any
     *     permission covers nothing; a department grant never gives a {@link Permission#GLOBAL_ONLY} permission
     *     ({@code AUDIT_READ}, {@code RESTRICTED_DEPARTMENT_ACCESS}, {@code USER_ADMIN}), an all-departments grant
     *     never gives a {@link Permission#DEPARTMENT_ONLY} one ({@code IDENTIFIED_VIEW}, {@code IMPORT_LOAD},
     *     {@code IMPORT_ACCEPT}), and no grant gives {@code IDENTIFIED_VIEW} (off until
     *     M3.8), whatever its role holds
     * @param catalog the departments that exist and which are restricted, read when the context is built
     */
    public static AccessContext forUser(UUID userId, Collection<Grant> grants, DepartmentCatalog catalog) {
        Objects.requireNonNull(userId, "userId");
        Objects.requireNonNull(catalog, "catalog");
        EnumSet<Permission> coveringAll = EnumSet.noneOf(Permission.class);
        EnumSet<Permission> coveringUnrestricted = EnumSet.noneOf(Permission.class);
        Map<UUID, EnumSet<Permission>> perDepartment = new HashMap<>();
        boolean restrictedAccess = false;
        EnumSet<Permission> union = EnumSet.noneOf(Permission.class);
        // Separation of duties (M3.5, D36, D40): a user whose grants break a rule holds neither side of it.
        for (Grant grant : SeparationOfDuties.enforce(grants)) {
            boolean global = grant.departmentId() == null;
            EnumSet<Permission> granted = usable(grant);
            if (granted.isEmpty()) {
                continue; // fails closed: a grant that allows nothing covers nothing
            }
            union.addAll(granted);
            if (global) {
                coveringUnrestricted.addAll(granted);
                if (granted.contains(Permission.RESTRICTED_DEPARTMENT_ACCESS)) {
                    restrictedAccess = true;
                    coveringAll.addAll(granted);
                }
            } else {
                perDepartment
                        .computeIfAbsent(grant.departmentId(), id -> EnumSet.noneOf(Permission.class))
                        .addAll(granted);
            }
        }
        // GLOBAL_ONLY permissions (AUDIT_READ, RESTRICTED_DEPARTMENT_ACCESS, USER_ADMIN) belong to no department: they
        // never make a department visible and are not listed per department (privacy review S3b.1, finding 6).
        coveringAll.removeAll(Permission.GLOBAL_ONLY);
        EnumSet<Permission> departmentLevelUnrestricted = EnumSet.copyOf(coveringUnrestricted);
        departmentLevelUnrestricted.removeAll(Permission.GLOBAL_ONLY);
        Map<UUID, Set<Permission>> effective = new HashMap<>();
        Set<UUID> departments = new HashSet<>(catalog.departments());
        departments.addAll(perDepartment.keySet());
        for (UUID department : departments) {
            EnumSet<Permission> held = EnumSet.copyOf(coveringAll);
            if (catalog.isUnrestricted(department)) {
                held.addAll(departmentLevelUnrestricted);
            }
            held.addAll(perDepartment.getOrDefault(department, EnumSet.noneOf(Permission.class)));
            effective.put(department, held);
        }
        // Only a grant with RESTRICTED_DEPARTMENT_ACCESS covers every department, also restricted ones and ones the
        // catalog does not know (yet): only then may database scoping be bypassed. Any all-departments grant covers
        // every catalog department while none is restricted (shown by /me, never used for scoping).
        boolean allDepartments = restrictedAccess && !coveringAll.isEmpty();
        boolean coversEveryKnownDepartment = allDepartments
                || (!departmentLevelUnrestricted.isEmpty()
                        && catalog.restricted().isEmpty());
        return new AccessContext(
                new ExecutionScope.UserScope(userId),
                allDepartments,
                coversEveryKnownDepartment,
                coveringUnrestricted,
                catalog,
                coveringAll,
                effective,
                union);
    }

    /**
     * {@code permissions}, only in {@code departmentId}. Never a cross-department permission (audit, hub, AI,
     * restricted-department access).
     *
     * @throws IllegalArgumentException if {@code permissions} is not within {@link Permission#DEPARTMENT_LEVEL}
     */
    static AccessContext forDepartmentTask(UUID departmentId, String reason, Set<Permission> permissions) {
        Objects.requireNonNull(permissions, "permissions");
        if (!Permission.DEPARTMENT_LEVEL.containsAll(permissions)) {
            throw new IllegalArgumentException(
                    "A department task may hold department-level permissions only (no audit, hub or AI).");
        }
        return new AccessContext(
                new ExecutionScope.DepartmentTaskScope(departmentId, reason),
                false,
                false,
                Set.of(),
                DepartmentCatalog.EMPTY,
                Set.of(),
                Map.of(departmentId, permissions),
                permissions);
    }

    /** Every permission: every department-level one in every department, and the global ones. */
    static AccessContext forSystem(String reason) {
        Set<Permission> all = EnumSet.allOf(Permission.class);
        Set<Permission> departmentLevel = EnumSet.complementOf(EnumSet.copyOf(Permission.GLOBAL_ONLY));
        return new AccessContext(
                new ExecutionScope.SystemScope(reason),
                true,
                true,
                all,
                DepartmentCatalog.EMPTY,
                departmentLevel,
                Map.of(),
                all);
    }

    public ExecutionScope scope() {
        return scope;
    }

    /** The signed-in user, for a {@link ExecutionScope.UserScope}; empty for task and system scopes. */
    public Optional<UUID> userId() {
        return scope instanceof ExecutionScope.UserScope user ? Optional.of(user.userId()) : Optional.empty();
    }

    /**
     * True if every department is visible, restricted ones and ones the catalog does not know included (the Director
     * through RESTRICTED_DEPARTMENT_ACCESS, a system scope; never the Admin). Only then are the department filter
     * disabled and native SQL allowed to read every department; otherwise both use {@link #departmentIds()}.
     */
    public boolean allDepartments() {
        return allDepartments;
    }

    /**
     * True if the grants cover every department of the catalog the context was built with (the Director; the Admin
     * while no department is restricted). For display only ({@code /me}'s "all departments"): never a reason to bypass
     * database scoping, which follows {@link #allDepartments()}.
     */
    public boolean coversEveryKnownDepartment() {
        return coversEveryKnownDepartment;
    }

    /**
     * The allowed departments (those with any effective permission) when not {@link #allDepartments()}; empty
     * otherwise.
     */
    public Set<UUID> departmentIds() {
        return departmentIds;
    }

    /** True if rows of {@code departmentId} are visible: any effective permission there. */
    public boolean canSeeDepartment(UUID departmentId) {
        return !permissionsIn(departmentId).isEmpty();
    }

    /**
     * True if the caller may be told that {@code departmentId} exists although it cannot see it: a restricted
     * department withheld from the caller's all-departments grant (the Admin in Microbiology). Department endpoints
     * then answer 403 instead of the 404 of an unknown department (plan S3b.1); records of it stay 404, and lists such
     * as {@code /me} and {@code /departments} still leave it out.
     */
    public boolean isWithheldByRestriction(UUID departmentId) {
        Objects.requireNonNull(departmentId, "departmentId");
        return !global.isEmpty() && catalog.isRestricted(departmentId) && !canSeeDepartment(departmentId);
    }

    /**
     * True if a department endpoint may name {@code departmentId} to the caller: it can see the department, or the
     * department is {@linkplain #isWithheldByRestriction withheld by restriction} (then the permission check that
     * follows answers 403). False means "unknown department" (404).
     */
    public boolean knowsDepartment(UUID departmentId) {
        return canSeeDepartment(departmentId) || isWithheldByRestriction(departmentId);
    }

    /** Every permission held through at least one grant (the Spring Security authorities). */
    public Set<Permission> permissions() {
        return union;
    }

    /** True if {@code permission} is held through at least one grant. */
    public boolean hasPermission(Permission permission) {
        return union.contains(permission);
    }

    /** True if {@code permission} is held in {@code departmentId} (an effective permission there). */
    public boolean hasPermission(UUID departmentId, Permission permission) {
        Objects.requireNonNull(permission, "permission");
        return permissionsIn(departmentId).contains(permission);
    }

    /**
     * The effective permissions in {@code departmentId}: the union of the permissions of the grants that cover it
     * (empty for a department the context cannot see), without the {@link Permission#GLOBAL_ONLY} ones, which belong
     * to no department ({@link #hasGlobalPermission}). What {@code /me} shows per department.
     */
    public Set<Permission> permissionsIn(UUID departmentId) {
        Objects.requireNonNull(departmentId, "departmentId");
        Set<Permission> held = effective.get(departmentId);
        return held != null ? held : everywhere;
    }

    /**
     * True if {@code permission} is held through an all-departments grant (or a system scope). The check for
     * department-independent permissions that are not narrowed by department, above all {@link Permission#AUDIT_READ}
     * (D55): the audit log of every department, restricted ones included, is read by holders of a global
     * {@code AUDIT_READ} (Admin, Director); a department grant never gives it, and the restricted-department rule does
     * not apply to it.
     */
    public boolean hasGlobalPermission(Permission permission) {
        Objects.requireNonNull(permission, "permission");
        return global.contains(permission);
    }

    /**
     * @throws AccessDeniedException if {@code permission} is not held through an all-departments grant
     */
    public void requireGlobalPermission(Permission permission) {
        if (!hasGlobalPermission(permission)) {
            throw new AccessDeniedException("Not permitted.");
        }
    }

    /**
     * @throws AccessDeniedException if {@code permission} is not held in {@code departmentId}
     */
    public void requireDepartment(UUID departmentId, Permission permission) {
        if (!hasPermission(departmentId, permission)) {
            throw new AccessDeniedException("Not permitted in this department.");
        }
    }

    /**
     * @throws AccessDeniedException if {@code permission} is not held through any grant
     */
    public void requirePermission(Permission permission) {
        Objects.requireNonNull(permission, "permission");
        if (!hasPermission(permission)) {
            throw new AccessDeniedException("Not permitted.");
        }
    }

    @Override
    public String toString() {
        return "AccessContext[scope=" + scope.getClass().getSimpleName() + ", allDepartments=" + allDepartments
                + ", departments=" + departmentIds.size() + ", permissions=" + union + "]";
    }

    /**
     * What one grant can give at all, before any department is looked at (main-application plan M3.4): a department
     * grant never gives a {@link Permission#GLOBAL_ONLY} permission (D55, S3b.1; {@code USER_ADMIN} included), an
     * all-departments grant never gives a {@link Permission#DEPARTMENT_ONLY} one ({@code IDENTIFIED_VIEW}, and from
     * stage 5 {@code IMPORT_LOAD} and {@code IMPORT_ACCEPT}), and no grant
     * gives {@link Permission#IDENTIFIED_VIEW} while {@link #identifiedViewSwitchedOn()} is false.
     */
    static EnumSet<Permission> usable(Grant grant) {
        return usable(grant, identifiedViewSwitchedOn());
    }

    /**
     * {@link #usable(Grant)} with the identified-view switch given: a seam so a test proves the
     * {@link Permission#DEPARTMENT_ONLY} rule on its own, which the switch (off) would otherwise hide until M3.8.
     */
    static EnumSet<Permission> usable(Grant grant, boolean identifiedViewOn) {
        EnumSet<Permission> granted = EnumSet.noneOf(Permission.class);
        granted.addAll(grant.permissions());
        if (grant.departmentId() == null) {
            granted.removeAll(Permission.DEPARTMENT_ONLY);
        } else {
            granted.removeAll(Permission.GLOBAL_ONLY);
        }
        if (!identifiedViewOn) {
            granted.remove(Permission.IDENTIFIED_VIEW);
        }
        return granted;
    }

    /**
     * The identified view (D139) is off for every user: a constant, so no role yields
     * {@link Permission#IDENTIFIED_VIEW} in a user context ({@code /me}, the authorities, any check made on a user's
     * context), whatever the roles hold (plan (e): fail closed from the first step). It applies to user contexts only:
     * a system scope holds every permission ({@link #forSystem}), {@code IDENTIFIED_VIEW} included, until M3.8's
     * {@code canSeeIdentified} and {@code IdentifiedViewGate} refuse it there (privacy review of unit M3-U2, P5); no
     * code checks it in a system scope today. Main-application plan M3.8 replaces this constant by the department's
     * {@code identified_view} flag.
     */
    private static boolean identifiedViewSwitchedOn() {
        return false;
    }

    private static Set<Permission> immutable(Set<Permission> permissions) {
        return permissions.isEmpty() ? Set.of() : Collections.unmodifiableSet(EnumSet.copyOf(permissions));
    }

    /**
     * One role grant as seen by the access context.
     *
     * @param departmentId the department of a per-department grant; null for an all-departments grant
     * @param permissions what the grant allows
     */
    public record Grant(UUID departmentId, Set<Permission> permissions) {

        public Grant {
            permissions = permissions.isEmpty() ? Set.of() : Collections.unmodifiableSet(EnumSet.copyOf(permissions));
        }

        /** An all-departments grant (Admin, Director). */
        public static Grant allDepartments(Set<Permission> permissions) {
            return new Grant(null, permissions);
        }

        /** A grant in one department (Lab head, Data entry). */
        public static Grant inDepartment(UUID departmentId, Set<Permission> permissions) {
            return new Grant(Objects.requireNonNull(departmentId, "departmentId"), permissions);
        }
    }
}
