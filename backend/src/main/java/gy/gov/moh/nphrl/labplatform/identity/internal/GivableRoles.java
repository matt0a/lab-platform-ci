package gy.gov.moh.nphrl.labplatform.identity.internal;

import java.util.Collection;
import java.util.Objects;
import java.util.Set;

/**
 * Which roles a caller may give, and whose account it may change (main-application plan, section 5a (d) "Rules", as
 * Errata 4 to section 5a, X43 and X46 have them; step M3.4d). Pure: no database, no bean, no clock; the caller passes
 * what the actor recheck established.
 *
 * <ul>
 *   <li><b>An effective Admin</b> is a caller that holds effective {@code USER_ADMIN} (with the separation rules
 *       applied) <em>and</em> an all-departments grant of {@code ADMIN}. It may give every role and change every
 *       account.
 *   <li><b>Any other caller with effective {@code USER_ADMIN}</b> (today the quality assurance role, M3.4b) may give only
 *       a role whose {@code all_departments} flag is false (D331: never {@code ADMIN} or {@code DIRECTOR}; D344: never
 *       {@code QUALITY_ASSURANCE}), and may change only an account that holds no all-departments grant (D345). The
 *       rule reads the role's flag, never a list of codes, so a later all-departments role is not givable by such a
 *       caller and protects its holders until an erratum says otherwise (the main session's choice D335 (2)).
 *   <li><b>A caller without effective {@code USER_ADMIN}</b> may give nothing.
 * </ul>
 *
 * <p>The department is not an input: the one order of section 5a (i) judges the department before the role
 * ({@link AdministrationRules}). A department role named without a department is givable here; the scope check
 * answers it. Called only by {@link AdministrationRules} ({@code AdministrationRulesArchitectureTest}), so every
 * endpoint refuses under these rules through the one decision.
 */
final class GivableRoles {

    /** The Admin role's code (V4). The one role code these rules read: the effective Admin is defined by it (D331). */
    static final String ADMIN = "ADMIN";

    private GivableRoles() {}

    /**
     * A role to give or held by an account: its code and its {@code role.all_departments} flag.
     *
     * @param code the role code, e.g. {@code LAB_HEAD}
     * @param allDepartments true for a role granted for all departments (today Admin, Director, Quality assurance)
     */
    record Role(String code, boolean allDepartments) {

        Role {
            Objects.requireNonNull(code, "code");
        }
    }

    /**
     * True if the caller is an effective Admin: effective {@code USER_ADMIN} and an all-departments {@code ADMIN} grant.
     *
     * @param allDepartmentsRoleCodes the role codes of the caller's all-departments grants
     * @param effectiveUserAdmin whether the caller holds {@code USER_ADMIN} after the separation rules
     */
    static boolean isEffectiveAdmin(Set<String> allDepartmentsRoleCodes, boolean effectiveUserAdmin) {
        Objects.requireNonNull(allDepartmentsRoleCodes, "allDepartmentsRoleCodes");
        return effectiveUserAdmin && allDepartmentsRoleCodes.contains(ADMIN);
    }

    /**
     * True if the caller may give {@code role}: every role for an effective Admin; only a role whose flag is false for
     * any other caller holding effective {@code USER_ADMIN}; nothing for a caller without it.
     */
    static boolean mayGive(Set<String> allDepartmentsRoleCodes, boolean effectiveUserAdmin, Role role) {
        Objects.requireNonNull(role, "role");
        if (!effectiveUserAdmin) {
            return false;
        }
        return isEffectiveAdmin(allDepartmentsRoleCodes, effectiveUserAdmin) || !role.allDepartments();
    }

    /**
     * True if the caller may change a target account (disable it, cancel its invitation, remove a grant from it, add a
     * grant to it, replace its grants at a re-opening): always for an effective Admin; for any other caller only if the
     * target holds no all-departments grant (D345).
     *
     * @param targetRoles the roles of every grant the target holds, with their flags
     */
    static boolean mayChange(
            Set<String> allDepartmentsRoleCodes, boolean effectiveUserAdmin, Collection<Role> targetRoles) {
        Objects.requireNonNull(targetRoles, "targetRoles");
        if (isEffectiveAdmin(allDepartmentsRoleCodes, effectiveUserAdmin)) {
            return true;
        }
        for (Role role : targetRoles) {
            if (role.allDepartments()) {
                return false;
            }
        }
        return true;
    }
}
