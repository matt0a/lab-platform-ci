package gy.gov.moh.nphrl.labplatform.identity.internal;

import static gy.gov.moh.nphrl.labplatform.identity.internal.AdministrationRules.Change.ADD_GRANT;
import static gy.gov.moh.nphrl.labplatform.identity.internal.AdministrationRules.Change.CANCEL;
import static gy.gov.moh.nphrl.labplatform.identity.internal.AdministrationRules.Change.DISABLE;
import static gy.gov.moh.nphrl.labplatform.identity.internal.AdministrationRules.Change.ENABLE;
import static gy.gov.moh.nphrl.labplatform.identity.internal.AdministrationRules.Change.INVITE;
import static gy.gov.moh.nphrl.labplatform.identity.internal.AdministrationRules.Change.REMOVE_GRANT;
import static gy.gov.moh.nphrl.labplatform.identity.internal.AdministrationRules.Change.REOPEN;
import static gy.gov.moh.nphrl.labplatform.identity.internal.AdministrationRules.NamedDepartment.NONE;
import static gy.gov.moh.nphrl.labplatform.identity.internal.AdministrationRules.NamedDepartment.ORDINARY;
import static gy.gov.moh.nphrl.labplatform.identity.internal.AdministrationRules.NamedDepartment.SEALED;
import static gy.gov.moh.nphrl.labplatform.identity.internal.AdministrationRules.NamedDepartment.UNKNOWN;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import gy.gov.moh.nphrl.labplatform.identity.internal.AdministrationRules.Caller;
import gy.gov.moh.nphrl.labplatform.identity.internal.AdministrationRules.Change;
import gy.gov.moh.nphrl.labplatform.identity.internal.AdministrationRules.NamedDepartment;
import gy.gov.moh.nphrl.labplatform.identity.internal.AdministrationRules.Refusal;
import gy.gov.moh.nphrl.labplatform.identity.internal.AdministrationRules.Reloaded;
import gy.gov.moh.nphrl.labplatform.identity.internal.AdministrationRules.Request;
import gy.gov.moh.nphrl.labplatform.identity.internal.AdministrationRules.Target;
import gy.gov.moh.nphrl.labplatform.shared.Problems;
import java.net.URI;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.ErrorResponseException;

/**
 * {@link AdministrationRules#firstRefusal} and {@link AdministrationRules#problemFor} (main-application plan, section
 * 5a (d) "Rules" and (i), Errata 4 to section 5a, X43, X46 and X59; step M3.4d), without a Spring context. One case for
 * every answer, each built so that every <em>later</em> check fails too, so the case proves the order; the pairs where
 * an unknown and a sealed department code could be told apart, each asserted equal; and the answers this decision
 * builds. The holder is a holder of the quality assurance role: D331 (department roles only, never Admin or
 * Director, one Admin always), D344 (not the quality assurance role), D345 (no change to an account holding an
 * all-departments role); the sealed tier's interim rule is the main session's choice D338 (1).
 */
class AdministrationRulesTest {

    private static final GivableRoles.Role ADMIN = new GivableRoles.Role("ADMIN", true);
    private static final GivableRoles.Role DIRECTOR = new GivableRoles.Role("DIRECTOR", true);
    private static final GivableRoles.Role QUALITY_ASSURANCE = new GivableRoles.Role("QUALITY_ASSURANCE", true);
    private static final GivableRoles.Role LAB_HEAD = new GivableRoles.Role("LAB_HEAD", false);
    private static final List<GivableRoles.Role> ALL_DEPARTMENTS_ROLES = List.of(ADMIN, DIRECTOR, QUALITY_ASSURANCE);

    private static final Caller AN_ADMIN = new Caller(UUID.randomUUID(), Set.of("ADMIN"), true);
    private static final Caller A_HOLDER = new Caller(UUID.randomUUID(), Set.of("QUALITY_ASSURANCE"), true);
    private static final Caller NO_ADMINISTRATOR = new Caller(UUID.randomUUID(), Set.of("ADMIN"), false);
    private static final Caller ADMIN_AND_HOLDER =
            new Caller(UUID.randomUUID(), Set.of("ADMIN", "QUALITY_ASSURANCE"), true);

    /** An account id that exists in no case: the reload finds nothing. */
    private static final UUID MISSING = UUID.randomUUID();

    /** The five changes the protected-account rule covers (D345). */
    private static final List<Change> FIVE = List.of(DISABLE, CANCEL, REMOVE_GRANT, ADD_GRANT, REOPEN);

    /** The six changes on an existing account (the sealed tier's interim rule). */
    private static final List<Change> SIX = List.of(ADD_GRANT, REMOVE_GRANT, DISABLE, ENABLE, CANCEL, REOPEN);

    // ---- one case per answer, each with every later check failing ----

    @Test
    void aCallerWithoutEffectiveUserAdminIsRefusedFirst() {
        Request request = request(NO_ADMINISTRATOR, ADD_GRANT, NO_ADMINISTRATOR.id(), UNKNOWN, ADMIN, true);

        assertThat(firstOnly(request)).contains(Refusal.NOT_ADMINISTRATOR);
        assertThat(AdministrationRules.firstRefusal(request, failingEverywhere(null)))
                .contains(Refusal.NOT_ADMINISTRATOR);
    }

    /** Errata 3, X6's case: a holder adding the Admin role to its own account meets the self rule first. */
    @Test
    void aHolderAddingTheAdminRoleToItsOwnAccountIsTheSelfRule() {
        Request request = request(A_HOLDER, ADD_GRANT, A_HOLDER.id(), UNKNOWN, ADMIN, true);

        assertThat(firstOnly(request)).contains(Refusal.SELF);
        assertThat(AdministrationRules.firstRefusal(request, failingEverywhere(null)))
                .contains(Refusal.SELF);
        assertThat(firstOnly(request(AN_ADMIN, DISABLE, AN_ADMIN.id(), NONE, null, false)))
                .as("an Admin disabling itself")
                .contains(Refusal.SELF);
    }

    /** Step (3): the department before the role; an unknown code for everyone, a sealed code for a non-Admin. */
    @Test
    void anUnknownCodeForEveryCallerAndASealedCodeForAHolderAreTheUnknownDepartment() {
        for (Request request : List.of(
                request(AN_ADMIN, ADD_GRANT, MISSING, UNKNOWN, ADMIN, true),
                request(A_HOLDER, ADD_GRANT, MISSING, UNKNOWN, ADMIN, true),
                request(A_HOLDER, ADD_GRANT, MISSING, SEALED, ADMIN, true),
                request(A_HOLDER, INVITE, null, SEALED, ADMIN, true),
                request(A_HOLDER, REOPEN, null, SEALED, ADMIN, true))) {
            assertThat(firstOnly(request)).as("%s", request).contains(Refusal.UNKNOWN_DEPARTMENT);
            assertThat(AdministrationRules.firstRefusal(request, failingEverywhere(null)))
                    .as("%s", request)
                    .contains(Refusal.UNKNOWN_DEPARTMENT);
        }
    }

    /** The control: an Admin's sealed code passes step (3) (M3-Q10's assumption, the Admin unchanged). */
    @Test
    void anAdminsSealedCodePassesTheDepartmentStep() {
        Request scopeWrong = request(AN_ADMIN, ADD_GRANT, MISSING, SEALED, LAB_HEAD, true);
        Request fine = request(AN_ADMIN, ADD_GRANT, MISSING, SEALED, LAB_HEAD, false);

        assertThat(firstOnly(scopeWrong)).as("reaches step (4)").contains(Refusal.WRONG_SCOPE);
        assertThat(firstOnly(fine)).isEmpty();
        assertThat(AdministrationRules.firstRefusal(fine, passing(target(LAB_HEAD))))
                .isEmpty();
    }

    /** D331 and D344: each all-departments role, named by a holder, and the enable of an account holding one. */
    @Test
    void aHolderGivingAnAllDepartmentsRoleIsRoleNotGivable() {
        for (GivableRoles.Role role : ALL_DEPARTMENTS_ROLES) {
            for (Change change : List.of(ADD_GRANT, INVITE, REOPEN)) {
                Request request = request(A_HOLDER, change, change == ADD_GRANT ? MISSING : null, NONE, role, true);
                assertThat(firstOnly(request)).as("%s %s", change, role.code()).contains(Refusal.ROLE_NOT_GIVABLE);
                assertThat(AdministrationRules.firstRefusal(request, failingEverywhere(null)))
                        .as("%s %s", change, role.code())
                        .contains(Refusal.ROLE_NOT_GIVABLE);
            }
            Request enable = request(A_HOLDER, ENABLE, UUID.randomUUID(), NONE, null, false);
            assertThat(AdministrationRules.firstRefusal(enable, failingEverywhere(target(LAB_HEAD, role))))
                    .as("the enable of an account holding %s gives it back", role.code())
                    .contains(Refusal.ROLE_NOT_GIVABLE);
        }
    }

    /** Step (4): the scope's shape, after the role (a holder naming QUALITY_ASSURANCE with a department is told role). */
    @Test
    void theWrongScopeComesAfterTheRole() {
        Request adminQaInDepartment = request(AN_ADMIN, ADD_GRANT, MISSING, ORDINARY, QUALITY_ASSURANCE, true);
        Request holderQaInDepartment = request(A_HOLDER, ADD_GRANT, MISSING, ORDINARY, QUALITY_ASSURANCE, true);
        Request holderLabHeadWithoutDepartment = request(A_HOLDER, ADD_GRANT, MISSING, NONE, LAB_HEAD, true);

        assertThat(AdministrationRules.firstRefusal(adminQaInDepartment, failingEverywhere(null)))
                .contains(Refusal.WRONG_SCOPE);
        assertThat(AdministrationRules.firstRefusal(holderQaInDepartment, failingEverywhere(null)))
                .contains(Refusal.ROLE_NOT_GIVABLE);
        assertThat(AdministrationRules.firstRefusal(holderLabHeadWithoutDepartment, failingEverywhere(null)))
                .as("a department role with no department passes step (3) and is the scope check's (D338 (2))")
                .contains(Refusal.WRONG_SCOPE);
        assertThat(firstOnly(holderLabHeadWithoutDepartment)).contains(Refusal.WRONG_SCOPE);
    }

    @Test
    void anUnknownAccountComesAfterAGivableRoleAndAfterTheRoleRefusal() {
        Request givable = request(A_HOLDER, ADD_GRANT, MISSING, ORDINARY, LAB_HEAD, false);
        Request notGivable = request(A_HOLDER, ADD_GRANT, MISSING, NONE, ADMIN, false);

        assertThat(AdministrationRules.firstRefusal(givable, failingEverywhere(null)))
                .contains(Refusal.UNKNOWN_ACCOUNT);
        assertThat(AdministrationRules.firstRefusal(notGivable, failingEverywhere(null)))
                .contains(Refusal.ROLE_NOT_GIVABLE);
        assertThat(firstOnly(givable))
                .as("the first call judges steps (1) to (4) only")
                .isEmpty();
    }

    /**
     * D338 (1): to a holder, each of the six changes on an account holding a grant in a sealed department answers
     * exactly as for an id that does not exist, the account alone and with the Director role (the enable of a
     * disabled one included); an Admin's same changes pass the step.
     */
    @Test
    void toAHolderAnAccountWithASealedGrantIsAnAccountThatDoesNotExist() {
        for (Change change : SIX) {
            Request request = changeOf(A_HOLDER, change);
            Optional<Refusal> missing = AdministrationRules.firstRefusal(request, passing(null));
            assertThat(missing).as("%s, an id that does not exist", change).contains(Refusal.UNKNOWN_ACCOUNT);
            for (Target hidden : List.of(sealedTarget(LAB_HEAD), sealedTarget(LAB_HEAD, DIRECTOR))) {
                assertThat(AdministrationRules.firstRefusal(request, passing(hidden)))
                        .as("%s on %s", change, hidden.roles())
                        .isEqualTo(missing);
                assertThat(AdministrationRules.firstRefusal(changeOf(AN_ADMIN, change), passing(hidden)))
                        .as("control: the Admin's %s on %s", change, hidden.roles())
                        .isEmpty();
            }
        }
    }

    /** Step (5a) before (6): a holder's disable of the Director with a stale version answers the version (D338 (2)). */
    @Test
    void aStaleVersionComesBeforeTheProtectedAccount() {
        Target director = target(DIRECTOR);
        Request disable = changeOf(A_HOLDER, DISABLE);

        assertThat(AdministrationRules.firstRefusal(disable, failingEverywhere(director)))
                .contains(Refusal.STALE_VERSION);
        // A missing If-Match reaches the decision as a version that does not match (D341 (4)): the same answer.
        assertThat(AdministrationRules.firstRefusal(disable, new Reloaded(Optional.of(director), false, false, 1)))
                .contains(Refusal.STALE_VERSION);
        assertThat(AdministrationRules.firstRefusal(changeOf(AN_ADMIN, REOPEN), failingVersionOnly(target(LAB_HEAD))))
                .as("a re-opening takes no version")
                .isEmpty();
    }

    /** D345: each of the five changes on an account holding each all-departments role. */
    @Test
    void aHolderChangingAnAccountWithAnAllDepartmentsRoleIsAdminAccountProtected() {
        for (Change change : FIVE) {
            for (GivableRoles.Role role : ALL_DEPARTMENTS_ROLES) {
                Reloaded reloaded = new Reloaded(Optional.of(target(role)), true, true, 0);
                assertThat(AdministrationRules.firstRefusal(changeOf(A_HOLDER, change), reloaded))
                        .as("%s on an account holding %s", change, role.code())
                        .contains(Refusal.ADMIN_ACCOUNT_PROTECTED);
                // A caller holding both the Admin role and the quality assurance role is an effective Admin: the
                // protected-account step passes, and the separation result (a conflict here) answers next (code
                // review of unit M3-U3a, round 1, finding 3).
                assertThat(AdministrationRules.firstRefusal(changeOf(ADMIN_AND_HOLDER, change), reloaded))
                        .as("the caller with both roles: %s on an account holding %s", change, role.code())
                        .contains(Refusal.SEPARATION);
            }
        }
    }

    /**
     * Roles are refused in a request for a change that names none (code review of unit M3-U3a, round 1, finding 3):
     * an enable's roles are the account's own, and a disable, a cancel or a removal gives nothing, so a service passing
     * a role there (a removed grant's, say) fails at once instead of having the change judged as a "give".
     */
    @Test
    void aRequestForAChangeThatNamesNoRoleRefusesRoles() {
        for (Change change : List.of(ENABLE, DISABLE, CANCEL, REMOVE_GRANT)) {
            assertThatThrownBy(() -> request(A_HOLDER, change, MISSING, NONE, LAB_HEAD, false))
                    .as("%s", change)
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage("This change names no role.");
            assertThat(request(A_HOLDER, change, MISSING, NONE, null, false).roles())
                    .as("control: %s with no role", change)
                    .isEmpty();
        }
        for (Change change : List.of(INVITE, REOPEN, ADD_GRANT)) {
            assertThat(request(A_HOLDER, change, null, ORDINARY, LAB_HEAD, false)
                            .roles())
                    .as("%s names its role", change)
                    .containsExactly(LAB_HEAD);
        }
    }

    /**
     * A change that names a role carries exactly one (code review of unit M3-U3a, confirm round, finding 5): with none,
     * or with two, the request is refused, so a service that dropped or doubled the role cannot reach the write
     * unjudged.
     */
    @Test
    void aRequestForAChangeThatNamesARoleCarriesExactlyOne() {
        for (Change change : List.of(INVITE, REOPEN, ADD_GRANT)) {
            UUID path = change == ADD_GRANT ? MISSING : null;
            assertThatThrownBy(() -> request(A_HOLDER, change, path, ORDINARY, null, false))
                    .as("%s with no role", change)
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage("This change names exactly one role.");
            assertThatThrownBy(() -> new Request(A_HOLDER, change, path, ORDINARY, List.of(LAB_HEAD, LAB_HEAD), false))
                    .as("%s with two roles", change)
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage("This change names exactly one role.");
        }
    }

    @Test
    void aSeparationConflictComesBeforeTheLastAdmin() {
        Reloaded reloaded = new Reloaded(Optional.of(target(LAB_HEAD)), true, true, 0);

        assertThat(AdministrationRules.firstRefusal(changeOf(AN_ADMIN, ADD_GRANT), reloaded))
                .contains(Refusal.SEPARATION);
    }

    /**
     * D331: the protected-account check passes (an Admin's change to another Admin) and the result leaves no effective
     * Admin. No endpoint reaches this branch meanwhile; this case is its standing test.
     */
    @Test
    void anAdminsChangeThatLeavesNoEffectiveAdminIsTheLastAdmin() {
        Reloaded noAdminLeft = new Reloaded(Optional.of(target(ADMIN)), true, false, 0);

        for (Change change : List.of(DISABLE, REMOVE_GRANT, CANCEL)) {
            assertThat(AdministrationRules.firstRefusal(changeOf(AN_ADMIN, change), noAdminLeft))
                    .as("%s", change)
                    .contains(Refusal.LAST_ADMIN);
        }
        assertThat(AdministrationRules.firstRefusal(
                        changeOf(AN_ADMIN, DISABLE), new Reloaded(Optional.of(target(ADMIN)), true, false, 1)))
                .as("control: another Admin remains")
                .isEmpty();
    }

    @Test
    void anAdminsOrdinaryChangeAndAHoldersChangeToALabAccountAreNotRefused() {
        for (Change change : SIX) {
            assertThat(AdministrationRules.firstRefusal(changeOf(AN_ADMIN, change), passing(target(LAB_HEAD))))
                    .as("the Admin's %s", change)
                    .isEmpty();
            assertThat(AdministrationRules.firstRefusal(changeOf(A_HOLDER, change), passing(target(LAB_HEAD))))
                    .as("the holder's %s", change)
                    .isEmpty();
        }
        assertThat(firstOnly(request(A_HOLDER, INVITE, null, ORDINARY, LAB_HEAD, false)))
                .isEmpty();
    }

    // ---- the pairs where an unknown and a sealed code could be told apart (D338 (2)) ----

    @Test
    void anUnknownAndASealedCodeAnswerAlikeOnEveryPath() {
        // A holder's grant to its own id: both the self rule.
        assertThat(firstOnly(request(A_HOLDER, ADD_GRANT, A_HOLDER.id(), SEALED, LAB_HEAD, false)))
                .isEqualTo(firstOnly(request(A_HOLDER, ADD_GRANT, A_HOLDER.id(), UNKNOWN, LAB_HEAD, false)))
                .contains(Refusal.SELF);
        // A grant to an account id that does not exist: both the department, on the first and on the second call.
        Request sealedToMissing = request(A_HOLDER, ADD_GRANT, MISSING, SEALED, LAB_HEAD, false);
        Request unknownToMissing = request(A_HOLDER, ADD_GRANT, MISSING, UNKNOWN, LAB_HEAD, false);
        assertThat(AdministrationRules.firstRefusal(sealedToMissing, passing(null)))
                .isEqualTo(AdministrationRules.firstRefusal(unknownToMissing, passing(null)))
                .contains(Refusal.UNKNOWN_DEPARTMENT);
        assertThat(firstOnly(sealedToMissing))
                .isEqualTo(firstOnly(unknownToMissing))
                .contains(Refusal.UNKNOWN_DEPARTMENT);
        // An invitation of either: the department on its one call, before any look-up.
        assertThat(firstOnly(request(A_HOLDER, INVITE, null, SEALED, LAB_HEAD, false)))
                .isEqualTo(firstOnly(request(A_HOLDER, INVITE, null, UNKNOWN, LAB_HEAD, false)))
                .contains(Refusal.UNKNOWN_DEPARTMENT);
    }

    // ---- the answers this decision builds ----

    @Test
    void problemForBuildsTheThreeFixedConflicts() {
        assertConflict(
                AdministrationRules.problemFor(Refusal.ROLE_NOT_GIVABLE),
                "/problems/role-not-givable",
                "Role not available",
                "Only an account with the Admin role can give this role.");
        assertConflict(
                AdministrationRules.problemFor(Refusal.LAST_ADMIN),
                "/problems/last-admin",
                "The last Admin must remain",
                "This change would leave no active account with the Admin role. At least one must remain.");
        assertConflict(
                AdministrationRules.problemFor(Refusal.ADMIN_ACCOUNT_PROTECTED),
                "/problems/admin-account-protected",
                "Account not available",
                "Only an account with the Admin role can turn off this account, cancel its invitation or change its"
                        + " roles.");
    }

    /**
     * The unknown department code's answer exactly (D341 (1)): 404, "Not Found", the fixed detail, and the type left
     * unset as every built "Department not found." answer leaves it (Spring Framework 7's {@code ProblemDetail} has no
     * default type; RFC 9457 reads an absent type as {@code about:blank}). Equal to the answer the reads, the metric
     * API and the exports build with {@code Problems.notFound("Department not found.")}.
     */
    @Test
    void problemForAnswersTheUnknownDepartmentAsTheUnknownCodeIsAnswered() {
        ErrorResponseException answer = AdministrationRules.problemFor(Refusal.UNKNOWN_DEPARTMENT);

        assertThat(answer.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(answer.getCause()).isNull();
        ProblemDetail problem = answer.getBody();
        assertThat(problem.getStatus()).isEqualTo(404);
        assertThat(problem.getType()).isNull();
        assertThat(problem.getTitle()).isEqualTo("Not Found");
        assertThat(problem.getDetail()).isEqualTo("Department not found.");
        assertThat(problem.getProperties()).isNullOrEmpty();
        assertThat(problem).isEqualTo(Problems.notFound("Department not found.").getBody());
    }

    @Test
    void problemForRefusesTheKindsOtherStepsAnswer() {
        EnumSet<Refusal> others = EnumSet.complementOf(EnumSet.of(
                Refusal.UNKNOWN_DEPARTMENT,
                Refusal.ROLE_NOT_GIVABLE,
                Refusal.ADMIN_ACCOUNT_PROTECTED,
                Refusal.LAST_ADMIN));
        assertThat(others).hasSize(6);
        for (Refusal refusal : others) {
            assertThatThrownBy(() -> AdministrationRules.problemFor(refusal))
                    .as("%s", refusal)
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    // ---- helpers ----

    private static Optional<Refusal> firstOnly(Request request) {
        return AdministrationRules.firstRefusal(request, null);
    }

    private static Request request(
            Caller caller,
            Change change,
            UUID pathAccountId,
            NamedDepartment department,
            GivableRoles.Role role,
            boolean wrongScope) {
        return new Request(
                caller, change, pathAccountId, department, role == null ? List.of() : List.of(role), wrongScope);
    }

    /** A well-formed request of {@code change} on another account: a Lab head in an ordinary department where named. */
    private static Request changeOf(Caller caller, Change change) {
        return switch (change) {
            case ADD_GRANT -> request(caller, change, MISSING, ORDINARY, LAB_HEAD, false);
            case INVITE, REOPEN -> request(caller, change, null, ORDINARY, LAB_HEAD, false);
            default -> request(caller, change, MISSING, NONE, null, false);
        };
    }

    private static Target target(GivableRoles.Role... roles) {
        return new Target(MISSING, List.of(roles), false);
    }

    private static Target sealedTarget(GivableRoles.Role... roles) {
        return new Target(MISSING, List.of(roles), true);
    }

    /** Every check after the reload passes (the version matches, no conflict, an effective Admin remains). */
    private static Reloaded passing(Target target) {
        return new Reloaded(Optional.ofNullable(target), true, false, 1);
    }

    /** Every check after the reload fails (stale version, a conflict, no effective Admin left). */
    private static Reloaded failingEverywhere(Target target) {
        return new Reloaded(Optional.ofNullable(target), false, true, 0);
    }

    private static Reloaded failingVersionOnly(Target target) {
        return new Reloaded(Optional.ofNullable(target), false, false, 1);
    }

    private static void assertConflict(ErrorResponseException answer, String type, String title, String detail) {
        assertThat(answer.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(answer.getCause()).isNull();
        ProblemDetail problem = answer.getBody();
        assertThat(problem.getType()).isEqualTo(URI.create(type));
        assertThat(problem.getTitle()).isEqualTo(title);
        assertThat(problem.getDetail()).isEqualTo(detail);
        assertThat(problem.getProperties()).isNullOrEmpty();
    }
}
