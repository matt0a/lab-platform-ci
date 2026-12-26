package gy.gov.moh.nphrl.labplatform.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.TestcontainersConfiguration;
import gy.gov.moh.nphrl.labplatform.config.SeededDepartments;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * {@link IdentityLookup} on PostgreSQL 17 (plan §2.2 {@code UserScope} bootstrap): returns exactly one user's
 * enabled flag, permissions and departments, caches them for 60 s per user id, and sees a disabled user once
 * the entry expires or is evicted. The cache clock is a controllable ticker, so the TTL path is deterministic.
 * Synthetic role logins only; each test rolls back.
 */
@DataJpaTest
@Import(TestcontainersConfiguration.class)
class IdentityLookupIT {

    private static final String HASH = new BCryptPasswordEncoder(4).encode("synthetic-test-only");

    private final AtomicLong nanos = new AtomicLong();

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private AppUserRepository users;

    @Autowired
    private RoleRepository roles;

    @Autowired
    private UserDepartmentRoleRepository grants;

    private IdentityLookup lookup;

    @BeforeEach
    void createLookup() {
        lookup = new IdentityLookup(jdbc, transactionManager, nanos::get);
    }

    @Test
    void labHeadGetsTheRolePermissionsInOneDepartment() {
        AppUser head = user("probe.head");
        grant(UserDepartmentRole.inDepartment(
                head, roles.findById(SeededRoles.LAB_HEAD_ID).orElseThrow(), SeededDepartments.SEROLOGY_ID));

        UserGrants loaded = lookup.loadGrants(head.getId()).orElseThrow();

        assertThat(loaded.userId()).isEqualTo(head.getId());
        assertThat(loaded.username()).isEqualTo("probe.head");
        assertThat(loaded.enabled()).isTrue();
        assertThat(loaded.allDepartments()).isFalse();
        assertThat(loaded.departmentIds()).containsExactly(SeededDepartments.SEROLOGY_ID);
        assertThat(loaded.roleCodes()).containsExactly("LAB_HEAD");
        // The role's permission codes as stored: main-application plan M3.4's migration adds IDENTIFIED_VIEW (effective
        // in the access context only where the department switches the identified view on, M3.8; none shipped) and
        // RESULT_VERIFY.
        assertThat(loaded.grantedCodesBeforeScoping())
                .containsExactly(
                        "AI_ASK",
                        "ALERT_READ",
                        "DASHBOARD_READ",
                        "EXPORT",
                        "IDENTIFIED_VIEW",
                        // S5.3 (create_import_batch_and_row) grants the Lab head both import permissions (E58).
                        "IMPORT_ACCEPT",
                        "IMPORT_LOAD",
                        "QC_CORRECTIVE_ACTION",
                        "QC_ENTER",
                        "QC_READ",
                        "RESULT_ENTER",
                        "RESULT_READ",
                        "RESULT_VERIFY",
                        "SAMPLE_REGISTER");
    }

    @Test
    void directorGetsAllDepartmentsWithoutDepartmentRows() {
        AppUser director = user("probe.director");
        grant(UserDepartmentRole.allDepartments(
                director, roles.findById(SeededRoles.DIRECTOR_ID).orElseThrow()));

        UserGrants loaded = lookup.loadGrants(director.getId()).orElseThrow();

        assertThat(loaded.allDepartments()).isTrue();
        assertThat(loaded.departmentIds()).isEmpty();
        assertThat(loaded.grantedCodesBeforeScoping())
                .containsExactlyInAnyOrder(
                        "RESULT_READ",
                        "DASHBOARD_READ",
                        "HUB_READ",
                        "QC_READ",
                        "EXPORT",
                        "ALERT_READ",
                        "AUDIT_READ",
                        "AI_ASK",
                        "RESTRICTED_DEPARTMENT_ACCESS");
    }

    @Test
    void onlyTheRequestedUsersGrantsAreReturned() {
        AppUser entry = user("probe.entry");
        grant(UserDepartmentRole.inDepartment(
                entry, roles.findById(SeededRoles.DATA_ENTRY_ID).orElseThrow(), SeededDepartments.HAEM_CHEM_ID));
        AppUser other = user("probe.other");
        grant(UserDepartmentRole.allDepartments(
                other, roles.findById(SeededRoles.ADMIN_ID).orElseThrow()));

        UserGrants loaded = lookup.loadGrants(entry.getId()).orElseThrow();

        assertThat(loaded.grants()).hasSize(1);
        assertThat(loaded.allDepartments()).isFalse();
        assertThat(loaded.departmentIds()).containsExactly(SeededDepartments.HAEM_CHEM_ID);
        assertThat(loaded.grantedCodesBeforeScoping()).doesNotContain("AUDIT_READ", "EXPORT", "HUB_READ");
    }

    @Test
    void userWithoutGrantsHasNoPermissions() {
        AppUser bare = user("probe.bare");

        UserGrants loaded = lookup.loadGrants(bare.getId()).orElseThrow();

        assertThat(loaded.grants()).isEmpty();
        assertThat(loaded.grantedCodesBeforeScoping()).isEmpty();
        assertThat(loaded.allDepartments()).isFalse();
        assertThat(loaded.departmentIds()).isEmpty();
    }

    @Test
    void unknownUserIsEmpty() {
        assertThat(lookup.loadGrants(UUID.randomUUID())).isEmpty();
    }

    @Test
    void disabledUserIsSeenAfterTheCacheEntryExpires() {
        AppUser entry = user("probe.disabled");
        assertThat(lookup.loadGrants(entry.getId()).orElseThrow().enabled()).isTrue();

        disable(entry);

        advanceSeconds(59);
        assertThat(lookup.loadGrants(entry.getId()).orElseThrow().enabled())
                .as("still cached within 60 s")
                .isTrue();
        advanceSeconds(1);
        assertThat(lookup.loadGrants(entry.getId()).orElseThrow().enabled())
                .as("reloaded after 60 s")
                .isFalse();
    }

    @Test
    void disabledUserIsSeenAtOnceAfterEviction() {
        AppUser entry = user("probe.evicted");
        assertThat(lookup.loadGrants(entry.getId()).orElseThrow().enabled()).isTrue();

        disable(entry);
        lookup.evict(entry.getId());

        assertThat(lookup.loadGrants(entry.getId()).orElseThrow().enabled()).isFalse();
    }

    @Test
    void evictAllForgetsEveryUser() {
        AppUser entry = user("probe.all");
        lookup.loadGrants(entry.getId());

        disable(entry);
        lookup.evictAll();

        assertThat(lookup.loadGrants(entry.getId()).orElseThrow().enabled()).isFalse();
    }

    @Test
    void grantChangesAreSeenAfterExpiry() {
        AppUser entry = user("probe.granted");
        assertThat(lookup.loadGrants(entry.getId()).orElseThrow().grantedCodesBeforeScoping())
                .isEmpty();

        grant(UserDepartmentRole.inDepartment(
                entry, roles.findById(SeededRoles.DATA_ENTRY_ID).orElseThrow(), SeededDepartments.HAEM_CHEM_ID));
        assertThat(lookup.loadGrants(entry.getId()).orElseThrow().grantedCodesBeforeScoping())
                .isEmpty();

        advanceSeconds(60);
        assertThat(lookup.loadGrants(entry.getId()).orElseThrow().grantedCodesBeforeScoping())
                .contains("RESULT_ENTER");
    }

    /**
     * {@link IdentityLookup#grantScopesOf} (main-application plan M3.7, erratum F8): where each user holds grants, and
     * nothing else. A user with grants only in a sealed fixture department, one with a sealed and an ordinary
     * department grant, one with an all-departments grant, and one with none (absent from the answer, as an unknown id
     * is). Read fresh: a grant added after a first call is in the next answer, with no eviction.
     */
    @Test
    void grantScopesOfAnswersWhereEachUserHoldsGrants() {
        UUID sealed = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO department (id, code, name, sensitivity, restricted, sealed, identified_view)
                        VALUES (:id, :code, 'Sealed lookup fixture (test only)', 'SENSITIVE', true, true, false)
                        """)
                .param("id", sealed)
                .param("code", "sealed-lookup-" + Long.toString(System.nanoTime(), 36))
                .update();
        AppUser sealedOnly = user("probe.sealed.only");
        grant(UserDepartmentRole.inDepartment(
                sealedOnly, roles.findById(SeededRoles.LAB_HEAD_ID).orElseThrow(), sealed));
        AppUser sealedAndOrdinary = user("probe.sealed.mixed");
        grant(UserDepartmentRole.inDepartment(
                sealedAndOrdinary, roles.findById(SeededRoles.LAB_HEAD_ID).orElseThrow(), sealed));
        grant(UserDepartmentRole.inDepartment(
                sealedAndOrdinary,
                roles.findById(SeededRoles.DATA_ENTRY_ID).orElseThrow(),
                SeededDepartments.HAEM_CHEM_ID));
        AppUser director = user("probe.scopes.director");
        grant(UserDepartmentRole.allDepartments(
                director, roles.findById(SeededRoles.DIRECTOR_ID).orElseThrow()));
        AppUser none = user("probe.scopes.none");
        UUID unknown = UUID.randomUUID();

        Map<UUID, IdentityLookup.GrantScopes> scopes = lookup.grantScopesOf(
                List.of(sealedOnly.getId(), sealedAndOrdinary.getId(), director.getId(), none.getId(), unknown));

        assertThat(scopes).containsOnlyKeys(sealedOnly.getId(), sealedAndOrdinary.getId(), director.getId());
        assertThat(scopes.get(sealedOnly.getId())).isEqualTo(new IdentityLookup.GrantScopes(false, Set.of(sealed)));
        assertThat(scopes.get(sealedAndOrdinary.getId()))
                .isEqualTo(new IdentityLookup.GrantScopes(false, Set.of(sealed, SeededDepartments.HAEM_CHEM_ID)));
        assertThat(scopes.get(director.getId())).isEqualTo(new IdentityLookup.GrantScopes(true, Set.of()));
        assertThat(scopes.get(sealedOnly.getId()).onlyIn(sealed::equals)).isTrue();
        assertThat(scopes.get(sealedAndOrdinary.getId()).onlyIn(sealed::equals)).isFalse();
        assertThat(scopes.get(director.getId()).onlyIn(department -> true)).isFalse();
        assertThat(lookup.grantScopesOf(List.of())).isEmpty();

        grant(UserDepartmentRole.inDepartment(
                none, roles.findById(SeededRoles.VIEWER_ID).orElseThrow(), SeededDepartments.SEROLOGY_ID));
        assertThat(lookup.grantScopesOf(List.of(none.getId())))
                .as("read fresh, not cached")
                .containsExactly(Map.entry(
                        none.getId(), new IdentityLookup.GrantScopes(false, Set.of(SeededDepartments.SEROLOGY_ID))));
    }

    /**
     * {@link IdentityLookup#usersGrantedOnlyOutside} (unit M3-U3, review 1, finding 1): the users whose every grant is a
     * department grant outside the given departments, exactly those {@link IdentityLookup.GrantScopes#onlyIn} accepts
     * for "not one of them", checked user by user on the same fixtures: the sealed-only user is in it; the user who also
     * holds a grant in a shown department, the all-departments user and the user with no grant are not. With no
     * department shown, every user with only department grants is in it, never the all-departments one. Read fresh.
     */
    @Test
    void usersGrantedOnlyOutsideAnswersExactlyTheUsersTheGrantScopesSayAreOnlyThere() {
        UUID sealed = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO department (id, code, name, sensitivity, restricted, sealed, identified_view)
                        VALUES (:id, :code, 'Sealed outside fixture (test only)', 'SENSITIVE', true, true, false)
                        """)
                .param("id", sealed)
                .param("code", "sealed-outside-" + Long.toString(System.nanoTime(), 36))
                .update();
        AppUser sealedOnly = user("probe.outside.sealed.only");
        grant(UserDepartmentRole.inDepartment(
                sealedOnly, roles.findById(SeededRoles.LAB_HEAD_ID).orElseThrow(), sealed));
        AppUser sealedAndShown = user("probe.outside.mixed");
        grant(UserDepartmentRole.inDepartment(
                sealedAndShown, roles.findById(SeededRoles.LAB_HEAD_ID).orElseThrow(), sealed));
        grant(UserDepartmentRole.inDepartment(
                sealedAndShown,
                roles.findById(SeededRoles.DATA_ENTRY_ID).orElseThrow(),
                SeededDepartments.HAEM_CHEM_ID));
        AppUser director = user("probe.outside.director");
        grant(UserDepartmentRole.allDepartments(
                director, roles.findById(SeededRoles.DIRECTOR_ID).orElseThrow()));
        AppUser none = user("probe.outside.none");
        Set<UUID> shown =
                Set.of(SeededDepartments.HAEM_CHEM_ID, SeededDepartments.SEROLOGY_ID, SeededDepartments.MICRO_ID);
        List<UUID> fixtures = List.of(sealedOnly.getId(), sealedAndShown.getId(), director.getId(), none.getId());

        Set<UUID> outside = lookup.usersGrantedOnlyOutside(shown);

        assertThat(outside)
                .contains(sealedOnly.getId())
                .doesNotContain(sealedAndShown.getId(), director.getId(), none.getId());
        Map<UUID, IdentityLookup.GrantScopes> scopes = lookup.grantScopesOf(fixtures);
        for (UUID user : fixtures) {
            IdentityLookup.GrantScopes held = scopes.get(user);
            boolean onlyOutside = held != null && held.onlyIn(department -> !shown.contains(department));
            assertThat(outside.contains(user))
                    .as("the same rule as the grant scopes, %s", user)
                    .isEqualTo(onlyOutside);
        }
        assertThat(lookup.usersGrantedOnlyOutside(Set.of()))
                .as("no department shown: every user with only department grants")
                .contains(sealedOnly.getId(), sealedAndShown.getId())
                .doesNotContain(director.getId(), none.getId());

        grant(UserDepartmentRole.inDepartment(
                none, roles.findById(SeededRoles.VIEWER_ID).orElseThrow(), sealed));
        assertThat(lookup.usersGrantedOnlyOutside(shown))
                .as("read fresh, not cached")
                .contains(none.getId());
    }

    private AppUser user(String username) {
        return users.saveAndFlush(new AppUser(username, HASH, "Probe user", Instant.parse("2026-11-17T12:00:00Z")));
    }

    private void grant(UserDepartmentRole grant) {
        grants.saveAndFlush(grant);
    }

    private void disable(AppUser user) {
        user.disable();
        users.saveAndFlush(user);
    }

    private void advanceSeconds(long seconds) {
        nanos.addAndGet(TimeUnit.SECONDS.toNanos(seconds));
    }
}
