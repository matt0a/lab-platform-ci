package gy.gov.moh.nphrl.labplatform.identity.internal;

import gy.gov.moh.nphrl.labplatform.shared.Problems;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.web.ErrorResponseException;

/**
 * The whole refusal decision of account administration, as one pure method (main-application plan, section 5a (d)
 * "Rules" and (i), as Errata 4 to section 5a, X43, X46 and X59 have them; step M3.4d; D331, D344, D345, and the main
 * session's choices D335 (4) and D338 (1) and (2)). It reads nothing: the service resolves the department code against
 * the catalog without refusing, reloads the target inside the administration lock, counts the effective Admins the
 * change would leave, and passes what it found.
 *
 * <p><b>The one order</b> ({@link #firstRefusal} answers the first that applies, or none):
 *
 * <ol>
 *   <li>{@link Refusal#NOT_ADMINISTRATOR}: the caller, rechecked, holds no effective {@code USER_ADMIN};
 *   <li>{@link Refusal#SELF}: the account in the path is the caller's own (an id comparison, no look-up);
 *   <li>{@link Refusal#UNKNOWN_DEPARTMENT}: an unknown department code, for every caller, or a sealed one named by a
 *       caller who is not an effective Admin (one answer for both, so the two cannot differ); then
 *       {@link Refusal#ROLE_NOT_GIVABLE}: a role the change gives that the caller may not give ({@link GivableRoles});
 *   <li>{@link Refusal#WRONG_SCOPE}: the named role's scope has the wrong shape (a department role with no department
 *       included, which passes step 3);
 *   <li>{@link Refusal#UNKNOWN_ACCOUNT}: no such account, or, for a caller who is not an effective Admin, an account
 *       that holds a grant in a sealed department (the sealed tier's interim rule: taken as no account at every step);
 *   <li>(5a) {@link Refusal#STALE_VERSION}: a stale or missing {@code If-Match} on a change that takes one;
 *   <li>{@link Refusal#ADMIN_ACCOUNT_PROTECTED}: a caller who is not an effective Admin changing an account that holds
 *       an all-departments role (D345);
 *   <li>{@link Refusal#SEPARATION}: the result breaks a separation rule;
 *   <li>{@link Refusal#LAST_ADMIN}: the result leaves no effective Admin (D331). It implies the effective-administrator
 *       rule, which the service keeps counting as before.
 * </ol>
 *
 * <p><b>Called once or twice</b> (section 5a (i)): first with the {@link Request} alone ({@code reloaded} null), before
 * any look-up of the target, the username or the idempotency key, which judges steps 1 to 4, so a role the caller may
 * not give and an unknown or sealed code answer the same whether or not the account or username exists; then, after the
 * reload, with the whole case, which judges every step in order (an enable's roles, the account's own, are judged
 * there, at step 3). An invitation is judged once, with no target.
 *
 * <p>{@link #problemFor} builds the answers of the department and of D331's and D345's rules; the other kinds are
 * answered by the steps that build them, as approved. Nothing calls this class yet: the endpoints of steps M3.30a,
 * M3.31b and M3.32 will, and {@code AdministrationRulesArchitectureTest} keeps their refusals under these rules going
 * through it.
 */
final class AdministrationRules {

    /** The unknown department code's answer (section 5a (i), D341 (1)), built here only for these endpoints. */
    static final String DEPARTMENT_NOT_FOUND = "Department not found.";

    private AdministrationRules() {}

    /** The kind of administration change. */
    enum Change {
        INVITE,
        REOPEN,
        ENABLE,
        DISABLE,
        CANCEL,
        ADD_GRANT,
        REMOVE_GRANT;

        /** The changes that name a department and a role in their request. */
        boolean namesARole() {
            return this == INVITE || this == REOPEN || this == ADD_GRANT;
        }

        /** The changes that take {@code If-Match} (section 5a (i), (5a)). */
        boolean takesAVersion() {
            return this == ENABLE || this == DISABLE || this == CANCEL || this == ADD_GRANT || this == REMOVE_GRANT;
        }

        /** The five changes the protected-account rule covers (D345); an enable is judged at the role step instead. */
        boolean changesTheTarget() {
            return this == DISABLE || this == CANCEL || this == ADD_GRANT || this == REMOVE_GRANT || this == REOPEN;
        }
    }

    /** The department a request names, as the service resolved its code against the catalog without refusing. */
    enum NamedDepartment {
        /** No department named (an all-departments role, or a change that names none). */
        NONE,
        /** A code the catalog does not know. */
        UNKNOWN,
        /** A sealed department. */
        SEALED,
        /** A department that is not sealed. */
        ORDINARY
    }

    /** The ten answers, in the one order of section 5a (i). */
    enum Refusal {
        NOT_ADMINISTRATOR,
        SELF,
        UNKNOWN_DEPARTMENT,
        ROLE_NOT_GIVABLE,
        WRONG_SCOPE,
        UNKNOWN_ACCOUNT,
        STALE_VERSION,
        ADMIN_ACCOUNT_PROTECTED,
        SEPARATION,
        LAST_ADMIN
    }

    /**
     * The caller, as the actor recheck inside the lock established it.
     *
     * @param id the caller's account id
     * @param allDepartmentsRoleCodes the role codes of its all-departments grants
     * @param effectiveUserAdmin whether it holds {@code USER_ADMIN} with the separation rules applied
     */
    record Caller(UUID id, Set<String> allDepartmentsRoleCodes, boolean effectiveUserAdmin) {

        Caller {
            Objects.requireNonNull(id, "id");
            allDepartmentsRoleCodes = Set.copyOf(allDepartmentsRoleCodes);
        }
    }

    /**
     * What the request alone says, judged before any look-up.
     *
     * @param pathAccountId the account id in the path, null for an invitation and a re-opening
     * @param department the department the request names, resolved without refusing
     * @param roles the role the request names (an invitation, a re-opening, a grant), empty otherwise; an enable's roles
     *     are the account's own and come from the reloaded target
     * @param wrongScope whether the named role's scope has the wrong shape
     * @throws IllegalArgumentException if {@code roles} is not empty for a change that names no role (an enable, a
     *     disable, a cancel, the removal of a grant): refused here rather than ignored, so a service that passed, say,
     *     a removed grant's role would fail at once in its tests instead of having a removal judged as a "give" (code
     *     review of unit M3-U3a, round 1, finding 3); and unless {@code roles} holds exactly one role for a change that
     *     names one (an invitation, a re-opening, a grant), so a service that dropped the role cannot reach the write
     *     unjudged (confirm round, finding 5)
     */
    record Request(
            Caller caller,
            Change change,
            UUID pathAccountId,
            NamedDepartment department,
            List<GivableRoles.Role> roles,
            boolean wrongScope) {

        Request {
            Objects.requireNonNull(caller, "caller");
            Objects.requireNonNull(change, "change");
            Objects.requireNonNull(department, "department");
            roles = List.copyOf(roles);
            if (!change.namesARole() && !roles.isEmpty()) {
                throw new IllegalArgumentException("This change names no role.");
            }
            if (change.namesARole() && roles.size() != 1) {
                throw new IllegalArgumentException("This change names exactly one role.");
            }
        }
    }

    /**
     * The target as reloaded inside the lock: the account in the path, or for a re-opening the closed invitation
     * found by its username.
     *
     * @param roles the roles of every grant it holds, with their flags
     * @param holdsSealedGrant whether it holds a grant in a sealed department
     */
    record Target(UUID id, List<GivableRoles.Role> roles, boolean holdsSealedGrant) {

        Target {
            Objects.requireNonNull(id, "id");
            roles = List.copyOf(roles);
        }
    }

    /**
     * What the reload found and what the change would leave.
     *
     * @param target the reloaded target, empty if no such account exists
     * @param versionMatches whether the request's {@code If-Match} names the target's version (false when missing)
     * @param breaksSeparation whether the result breaks a separation rule
     * @param effectiveAdminsAfter the number of effective Admins the result would leave
     */
    record Reloaded(
            Optional<Target> target, boolean versionMatches, boolean breaksSeparation, int effectiveAdminsAfter) {

        Reloaded {
            Objects.requireNonNull(target, "target");
        }
    }

    /**
     * The first refusal in the one order, or none.
     *
     * @param reloaded null for the first call (steps 1 to 4 only); the reload's findings for the second
     */
    static Optional<Refusal> firstRefusal(Request request, Reloaded reloaded) {
        Objects.requireNonNull(request, "request");
        Caller caller = request.caller();
        Change change = request.change();
        boolean effectiveAdmin =
                GivableRoles.isEffectiveAdmin(caller.allDepartmentsRoleCodes(), caller.effectiveUserAdmin());

        // (1) the caller rechecked.
        if (!caller.effectiveUserAdmin()) {
            return Optional.of(Refusal.NOT_ADMINISTRATOR);
        }
        // (2) the self rule: an id comparison, no look-up.
        if (caller.id().equals(request.pathAccountId())) {
            return Optional.of(Refusal.SELF);
        }
        // The target as this caller may know it: an account holding a sealed grant is no account to a caller who is
        // not an effective Admin, at every step (D338 (1)). Plain code, no lambda: the decision depends on no
        // functional
        // type (AdministrationRulesArchitectureTest's purity rule, code review of unit M3-U3a, confirm round, 3).
        Optional<Target> visible = Optional.empty();
        if (reloaded != null && reloaded.target().isPresent()) {
            Target target = reloaded.target().get();
            if (effectiveAdmin || !target.holdsSealedGrant()) {
                visible = Optional.of(target);
            }
        }
        // (3) the department named, then the role.
        if (request.department() == NamedDepartment.UNKNOWN
                || (request.department() == NamedDepartment.SEALED && !effectiveAdmin)) {
            return Optional.of(Refusal.UNKNOWN_DEPARTMENT);
        }
        List<GivableRoles.Role> given = request.roles();
        if (change == Change.ENABLE) {
            given = visible.isPresent() ? visible.get().roles() : List.of();
        }
        for (GivableRoles.Role role : given) {
            if (!GivableRoles.mayGive(caller.allDepartmentsRoleCodes(), caller.effectiveUserAdmin(), role)) {
                return Optional.of(Refusal.ROLE_NOT_GIVABLE);
            }
        }
        // (4) the scope's shape.
        if (request.wrongScope()) {
            return Optional.of(Refusal.WRONG_SCOPE);
        }
        // The first call, and an invitation (no target), end here.
        if (reloaded == null || change == Change.INVITE) {
            return Optional.empty();
        }
        // (5) the target reloaded.
        if (visible.isEmpty()) {
            return Optional.of(Refusal.UNKNOWN_ACCOUNT);
        }
        // (5a) the version, a missing one answered as a stale one (D341 (4)).
        if (change.takesAVersion() && !reloaded.versionMatches()) {
            return Optional.of(Refusal.STALE_VERSION);
        }
        // (6) the protected account (D345).
        if (change.changesTheTarget()
                && !GivableRoles.mayChange(
                        caller.allDepartmentsRoleCodes(),
                        caller.effectiveUserAdmin(),
                        visible.get().roles())) {
            return Optional.of(Refusal.ADMIN_ACCOUNT_PROTECTED);
        }
        // (7) the separation rules on the result.
        if (reloaded.breaksSeparation()) {
            return Optional.of(Refusal.SEPARATION);
        }
        // (8) one Admin always remains (D331).
        if (reloaded.effectiveAdminsAfter() < 1) {
            return Optional.of(Refusal.LAST_ADMIN);
        }
        return Optional.empty();
    }

    /**
     * The answer of a refusal this decision owns: the unknown department code's 404 (one place, so a sealed code and an
     * unknown one cannot get different bodies) and the three fixed 409s of section 5a (d) "Rules".
     *
     * @throws IllegalArgumentException for the other kinds, which the steps that build them answer as approved (the
     *     actor recheck's 403, the self rule's and the separation rules' 409, the 400, the unknown account's 404, the
     *     412)
     */
    static ErrorResponseException problemFor(Refusal refusal) {
        Objects.requireNonNull(refusal, "refusal");
        switch (refusal) {
            case UNKNOWN_DEPARTMENT:
                return Problems.notFound(DEPARTMENT_NOT_FOUND);
            case ROLE_NOT_GIVABLE:
                return Problems.roleNotGivable();
            case ADMIN_ACCOUNT_PROTECTED:
                return Problems.adminAccountProtected();
            case LAST_ADMIN:
                return Problems.lastAdmin();
            default:
                throw new IllegalArgumentException("This refusal is answered by the step that builds it.");
        }
    }
}
