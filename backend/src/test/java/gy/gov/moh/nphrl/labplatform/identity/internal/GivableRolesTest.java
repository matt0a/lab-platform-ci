package gy.gov.moh.nphrl.labplatform.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * {@link GivableRoles} (main-application plan, section 5a (d) "Rules", Errata 4 to section 5a, X43 and X46; step
 * M3.4d), without a Spring context. The seven roles and their flags are written out here from the plan (V4, the
 * identity stage's migration, M3.4b's migration), never read from the database or the code under test. D331: a
 * holder of the quality assurance role gives department roles, never the Admin or the Director role; D344: nor the
 * quality assurance role; D345: it changes no account that holds an all-departments role.
 */
class GivableRolesTest {

    private static final GivableRoles.Role ADMIN = new GivableRoles.Role("ADMIN", true);
    private static final GivableRoles.Role DIRECTOR = new GivableRoles.Role("DIRECTOR", true);
    private static final GivableRoles.Role QUALITY_ASSURANCE = new GivableRoles.Role("QUALITY_ASSURANCE", true);
    private static final GivableRoles.Role LAB_HEAD = new GivableRoles.Role("LAB_HEAD", false);
    private static final GivableRoles.Role SENIOR_SCIENTIST = new GivableRoles.Role("SENIOR_SCIENTIST", false);
    private static final GivableRoles.Role DATA_ENTRY = new GivableRoles.Role("DATA_ENTRY", false);
    private static final GivableRoles.Role VIEWER = new GivableRoles.Role("VIEWER", false);

    private static final List<GivableRoles.Role> ALL_DEPARTMENTS_ROLES = List.of(ADMIN, DIRECTOR, QUALITY_ASSURANCE);
    private static final List<GivableRoles.Role> DEPARTMENT_ROLES =
            List.of(LAB_HEAD, SENIOR_SCIENTIST, DATA_ENTRY, VIEWER);
    private static final List<GivableRoles.Role> SEVEN =
            List.of(ADMIN, DIRECTOR, QUALITY_ASSURANCE, LAB_HEAD, SENIOR_SCIENTIST, DATA_ENTRY, VIEWER);

    /** The role codes of each kind of caller's all-departments grants. */
    private static final Set<String> AN_ADMIN = Set.of("ADMIN");

    private static final Set<String> A_HOLDER = Set.of("QUALITY_ASSURANCE");
    private static final Set<String> BOTH = Set.of("ADMIN", "QUALITY_ASSURANCE");

    @Test
    void anAdminMayGiveEachOfTheSevenRoles() {
        for (GivableRoles.Role role : SEVEN) {
            assertThat(GivableRoles.mayGive(AN_ADMIN, true, role))
                    .as(role.code())
                    .isTrue();
        }
        assertThat(GivableRoles.isEffectiveAdmin(AN_ADMIN, true)).isTrue();
    }

    /** D331 and D344: exactly the four department roles. */
    @Test
    void aHolderMayGiveExactlyTheFourDepartmentRoles() {
        for (GivableRoles.Role role : DEPARTMENT_ROLES) {
            assertThat(GivableRoles.mayGive(A_HOLDER, true, role))
                    .as(role.code())
                    .isTrue();
        }
        for (GivableRoles.Role role : ALL_DEPARTMENTS_ROLES) {
            assertThat(GivableRoles.mayGive(A_HOLDER, true, role))
                    .as(role.code())
                    .isFalse();
        }
        assertThat(GivableRoles.isEffectiveAdmin(A_HOLDER, true)).isFalse();
    }

    /**
     * A department role named with no department is givable by the holder at this check: the department is not an
     * input here, and the scope check answers it (the main session's choice D338 (2)).
     */
    @Test
    void aDepartmentRoleNamedWithNoDepartmentIsGivableByTheHolderHere() {
        assertThat(GivableRoles.mayGive(A_HOLDER, true, LAB_HEAD)).isTrue();
    }

    @Test
    void aCallerHoldingBothRolesMayGiveEachOfTheSeven() {
        for (GivableRoles.Role role : SEVEN) {
            assertThat(GivableRoles.mayGive(BOTH, true, role)).as(role.code()).isTrue();
        }
    }

    /** An Admin whose USER_ADMIN a separation conflict strips (D36) is not an administrator: it gives nothing. */
    @Test
    void anAdminWhoseUserAdminIsStrippedMayGiveNone() {
        for (GivableRoles.Role role : SEVEN) {
            assertThat(GivableRoles.mayGive(AN_ADMIN, false, role))
                    .as(role.code())
                    .isFalse();
        }
        assertThat(GivableRoles.isEffectiveAdmin(AN_ADMIN, false)).isFalse();
    }

    /** The rule reads the role's flag, not a list of codes (the main session's choice D335 (2)). */
    @Test
    void aMadeUpRoleIsJudgedByItsFlag() {
        assertThat(GivableRoles.mayGive(A_HOLDER, true, new GivableRoles.Role("TEST_DEPARTMENT_ROLE", false)))
                .isTrue();
        assertThat(GivableRoles.mayGive(A_HOLDER, true, new GivableRoles.Role("TEST_ALL_DEPARTMENTS_ROLE", true)))
                .isFalse();
    }

    @Test
    void anAdminMayChangeEveryAccount() {
        for (GivableRoles.Role held : SEVEN) {
            assertThat(GivableRoles.mayChange(AN_ADMIN, true, List.of(held)))
                    .as(held.code())
                    .isTrue();
        }
    }

    /** A caller holding both roles is an effective Admin: it changes every account (code review, round 1, finding 3). */
    @Test
    void aCallerHoldingBothRolesMayChangeEveryAccount() {
        for (GivableRoles.Role held : SEVEN) {
            assertThat(GivableRoles.mayChange(BOTH, true, List.of(held)))
                    .as(held.code())
                    .isTrue();
        }
        assertThat(GivableRoles.isEffectiveAdmin(BOTH, true)).isTrue();
    }

    /** D345: a holder changes only an account holding department roles alone. */
    @Test
    void aHolderMayChangeOnlyAnAccountWithoutAnAllDepartmentsRole() {
        for (GivableRoles.Role held : ALL_DEPARTMENTS_ROLES) {
            assertThat(GivableRoles.mayChange(A_HOLDER, true, List.of(held)))
                    .as(held.code())
                    .isFalse();
            assertThat(GivableRoles.mayChange(A_HOLDER, true, List.of(LAB_HEAD, held)))
                    .as("%s beside a department role", held.code())
                    .isFalse();
        }
        assertThat(GivableRoles.mayChange(A_HOLDER, true, List.of(LAB_HEAD))).isTrue();
        assertThat(GivableRoles.mayChange(A_HOLDER, true, List.of(DATA_ENTRY, VIEWER)))
                .isTrue();
        assertThat(GivableRoles.mayChange(A_HOLDER, true, List.of()))
                .as("no grant")
                .isTrue();
    }

    @Test
    void aMadeUpAllDepartmentsRoleProtectsItsHolder() {
        assertThat(GivableRoles.mayChange(
                        A_HOLDER, true, List.of(new GivableRoles.Role("TEST_ALL_DEPARTMENTS_ROLE", true))))
                .isFalse();
        assertThat(GivableRoles.mayChange(
                        AN_ADMIN, true, List.of(new GivableRoles.Role("TEST_ALL_DEPARTMENTS_ROLE", true))))
                .isTrue();
    }

    /** A stripped Admin is not an effective Admin, so it is judged as any other caller here. */
    @Test
    void aStrippedAdminIsNotAnEffectiveAdminForTheProtectedAccounts() {
        assertThat(GivableRoles.mayChange(AN_ADMIN, false, List.of(DIRECTOR))).isFalse();
    }
}
