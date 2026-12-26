package gy.gov.moh.nphrl.labplatform.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import gy.gov.moh.nphrl.labplatform.identity.DepartmentDirectory;
import gy.gov.moh.nphrl.labplatform.identity.Permission;
import gy.gov.moh.nphrl.labplatform.identity.UserPermissions;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * {@link UserPermissionsAdapter} answers on today's grants through {@link AccessContextBuilder} (plan Amendment 27,
 * K2; A27-U0): the effective permissions in a department, as the user's own request would get them. The grants and the
 * catalog are stubbed; the builder and the context are the real ones. Synthetic ids and role logins only.
 */
class UserPermissionsAdapterTest {

    private static final UUID HAEM = UUID.fromString("00000000-0000-7000-8000-00000000000a");
    private static final UUID SERO = UUID.fromString("00000000-0000-7000-8000-00000000000b");
    private static final UUID MICRO = UUID.fromString("00000000-0000-7000-8000-00000000000c");
    /** A department id the catalog does not know (for example one added after the catalog was cached). */
    private static final UUID UNCATALOGUED = UUID.fromString("00000000-0000-7000-8000-00000000000d");

    private static final UUID LAB_HEAD = UUID.fromString("00000000-0000-7000-8000-000000000101");
    private static final UUID DISABLED = UUID.fromString("00000000-0000-7000-8000-000000000102");
    private static final UUID UNKNOWN = UUID.fromString("00000000-0000-7000-8000-000000000103");
    private static final UUID DIRECTOR = UUID.fromString("00000000-0000-7000-8000-000000000104");
    private static final UUID ADMIN = UUID.fromString("00000000-0000-7000-8000-000000000105");
    private static final UUID MICRO_HEAD = UUID.fromString("00000000-0000-7000-8000-000000000106");
    private static final UUID UNCATALOGUED_HEAD = UUID.fromString("00000000-0000-7000-8000-000000000107");

    private final IdentityLookup lookup = mock(IdentityLookup.class);
    private final DepartmentDirectory directory = mock(DepartmentDirectory.class);
    private final UserPermissions permissions = new UserPermissionsAdapter(new AccessContextBuilder(lookup, directory));

    UserPermissionsAdapterTest() {
        when(directory.findAll())
                .thenReturn(List.of(
                        new DepartmentDirectory.Department(
                                HAEM, "haem-chem", "Haematology and Chemistry", false, false),
                        new DepartmentDirectory.Department(SERO, "serology", "Serology", false, false),
                        new DepartmentDirectory.Department(MICRO, "micro", "Microbiology", true, false)));
        when(lookup.loadGrants(UNKNOWN)).thenReturn(Optional.empty());
        when(lookup.loadGrants(LAB_HEAD))
                .thenReturn(Optional.of(user(
                        LAB_HEAD,
                        true,
                        new UserGrants.Grant("LAB_HEAD", false, HAEM, Set.of("RESULT_ENTER", "RESULT_READ")))));
        when(lookup.loadGrants(DISABLED))
                .thenReturn(Optional.of(user(
                        DISABLED,
                        false,
                        new UserGrants.Grant("LAB_HEAD", false, HAEM, Set.of("RESULT_ENTER", "RESULT_READ")))));
        when(lookup.loadGrants(DIRECTOR))
                .thenReturn(Optional.of(user(
                        DIRECTOR,
                        true,
                        new UserGrants.Grant(
                                "DIRECTOR",
                                true,
                                null,
                                Set.of("RESULT_READ", "AUDIT_READ", "RESTRICTED_DEPARTMENT_ACCESS")))));
        when(lookup.loadGrants(MICRO_HEAD))
                .thenReturn(Optional.of(user(
                        MICRO_HEAD,
                        true,
                        new UserGrants.Grant("LAB_HEAD", false, MICRO, Set.of("RESULT_ENTER", "RESULT_READ")))));
        when(lookup.loadGrants(UNCATALOGUED_HEAD))
                .thenReturn(Optional.of(user(
                        UNCATALOGUED_HEAD,
                        true,
                        new UserGrants.Grant("LAB_HEAD", false, UNCATALOGUED, Set.of("RESULT_ENTER", "RESULT_READ")))));
        when(lookup.loadGrants(ADMIN))
                .thenReturn(Optional.of(user(
                        ADMIN, true, new UserGrants.Grant("ADMIN", true, null, Set.of("RESULT_READ", "AUDIT_READ")))));
    }

    private static UserGrants user(UUID id, boolean enabled, UserGrants.Grant grant) {
        return new UserGrants(id, "synthetic.login", "Synthetic role", enabled, List.of(grant));
    }

    @Test
    void aDepartmentGrantHoldsItsPermissionsInItsDepartmentOnly() {
        assertThat(permissions.holds(LAB_HEAD, Permission.RESULT_ENTER, HAEM)).isTrue();
        assertThat(permissions.holds(LAB_HEAD, Permission.RESULT_ENTER, SERO)).isFalse();
        assertThat(permissions.holds(LAB_HEAD, Permission.QC_ENTER, HAEM)).isFalse();
    }

    @Test
    void anUnknownOrDisabledUserHoldsNothing() {
        assertThat(permissions.holds(UNKNOWN, Permission.RESULT_READ, HAEM)).isFalse();
        assertThat(permissions.holds(DISABLED, Permission.RESULT_ENTER, HAEM)).isFalse();
    }

    /**
     * A department the catalog does not know counts as sealed (fail closed), as for the user's own request
     * (main-application plan M3.6; before it, as restricted, which the Director's grant covered: code review of A27-U0,
     * round 1, finding 5a): no grant covering every department holds there, the Director's included, and a grant naming
     * another department does not either. Positive control: the Director holds the same permission in the restricted,
     * catalogued Microbiology.
     */
    @Test
    void aDepartmentTheCatalogDoesNotKnowCountsAsSealed() {
        assertThat(permissions.holds(DIRECTOR, Permission.RESULT_READ, MICRO))
                .as("positive control")
                .isTrue();
        assertThat(permissions.holds(DIRECTOR, Permission.RESULT_READ, UNCATALOGUED))
                .isFalse();
        assertThat(permissions.holds(ADMIN, Permission.RESULT_READ, UNCATALOGUED))
                .isFalse();
        assertThat(permissions.holds(LAB_HEAD, Permission.RESULT_READ, UNCATALOGUED))
                .isFalse();
    }

    /**
     * A grant naming a department the catalog does not know (for example one added after the catalog was cached) holds
     * its permissions there, as for the request: {@code AccessContext.forUser} keeps every department a grant names
     * (code review of A27-U0, round 2, finding 4).
     */
    @Test
    void aGrantNamingADepartmentTheCatalogDoesNotKnowHoldsThere() {
        assertThat(permissions.holds(UNCATALOGUED_HEAD, Permission.RESULT_ENTER, UNCATALOGUED))
                .isTrue();
        assertThat(permissions.holds(UNCATALOGUED_HEAD, Permission.QC_ENTER, UNCATALOGUED))
                .isFalse();
        assertThat(permissions.holds(UNCATALOGUED_HEAD, Permission.RESULT_ENTER, HAEM))
                .isFalse();
    }

    /** A department grant in a restricted department holds there, and only there (finding 5b). */
    @Test
    void aDepartmentGrantInARestrictedDepartmentHoldsThere() {
        assertThat(permissions.holds(MICRO_HEAD, Permission.RESULT_ENTER, MICRO))
                .isTrue();
        assertThat(permissions.holds(MICRO_HEAD, Permission.RESULT_ENTER, HAEM)).isFalse();
        assertThat(permissions.holds(MICRO_HEAD, Permission.RESULT_ENTER, UNCATALOGUED))
                .isFalse();
    }

    @Test
    void anAllDepartmentsGrantCoversARestrictedDepartmentOnlyWithRestrictedAccess() {
        assertThat(permissions.holds(DIRECTOR, Permission.RESULT_READ, SERO)).isTrue();
        assertThat(permissions.holds(DIRECTOR, Permission.RESULT_READ, MICRO)).isTrue();
        assertThat(permissions.holds(ADMIN, Permission.RESULT_READ, SERO)).isTrue();
        assertThat(permissions.holds(ADMIN, Permission.RESULT_READ, MICRO)).isFalse();
    }

    @Test
    void aGlobalOnlyPermissionIsNeverHeldInADepartment() {
        assertThat(permissions.holds(DIRECTOR, Permission.AUDIT_READ, SERO)).isFalse();
        assertThat(permissions.holds(DIRECTOR, Permission.RESTRICTED_DEPARTMENT_ACCESS, MICRO))
                .isFalse();
    }

    @Test
    void everyArgumentIsRequired() {
        assertThatThrownBy(() -> permissions.holds(null, Permission.RESULT_READ, HAEM))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> permissions.holds(LAB_HEAD, null, HAEM)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> permissions.holds(LAB_HEAD, Permission.RESULT_READ, null))
                .isInstanceOf(NullPointerException.class);
    }
}
