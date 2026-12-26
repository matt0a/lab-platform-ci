package gy.gov.moh.nphrl.labplatform.identity.internal;

import static gy.gov.moh.nphrl.labplatform.ConstraintAssertions.assertViolates;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import gy.gov.moh.nphrl.labplatform.TestcontainersConfiguration;
import gy.gov.moh.nphrl.labplatform.config.SeededDepartments;
import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

/**
 * Repository slice tests for the identity module on PostgreSQL 17 (V3 + V4): save/reload of users and role
 * grants, the seeded roles with their permissions, and the constraints that keep grants consistent (a Lab head
 * grant always names a department, a Director grant never does) and passwords hashed. Synthetic role logins
 * only. Each test rolls back.
 */
@DataJpaTest
@Import(TestcontainersConfiguration.class)
class IdentityRepositoriesIT {

    private static final Instant CREATED_AT = Instant.parse("2026-11-17T12:00:00Z");

    /** BCrypt of a throwaway test-only value; never a real password. */
    private static final String HASH = new BCryptPasswordEncoder(4).encode("synthetic-test-only");

    @Autowired
    private AppUserRepository users;

    @Autowired
    private RoleRepository roles;

    @Autowired
    private PermissionRepository permissions;

    @Autowired
    private UserDepartmentRoleRepository grants;

    @Autowired
    private EntityManager entityManager;

    @Autowired
    private JdbcClient jdbc;

    private Role labHead;
    private Role director;

    @BeforeEach
    void seededRoles() {
        labHead = roles.findById(SeededRoles.LAB_HEAD_ID).orElseThrow();
        director = roles.findById(SeededRoles.DIRECTOR_ID).orElseThrow();
    }

    // ---- save and reload ----

    @Test
    void seededRolesAndPermissionsLoadWithTheirFixedIds() {
        assertThat(roles.findByCode("ADMIN").orElseThrow().getId()).isEqualTo(SeededRoles.ADMIN_ID);
        assertThat(roles.findByCode("DIRECTOR").orElseThrow().getId()).isEqualTo(SeededRoles.DIRECTOR_ID);
        assertThat(roles.findByCode("LAB_HEAD").orElseThrow().getId()).isEqualTo(SeededRoles.LAB_HEAD_ID);
        assertThat(roles.findByCode("DATA_ENTRY").orElseThrow().getId()).isEqualTo(SeededRoles.DATA_ENTRY_ID);

        Role dataEntry = roles.findByCode("DATA_ENTRY").orElseThrow();
        assertThat(dataEntry.getName()).isEqualTo("Data entry");
        assertThat(dataEntry.isAllDepartments()).isFalse();
        assertThat(dataEntry.getPermissionCodes()).contains("RESULT_ENTER").doesNotContain("EXPORT");

        PermissionEntity export = permissions.findByCode("EXPORT").orElseThrow();
        assertThat(export.getId()).isEqualTo(UUID.fromString("01900000-0000-7000-8000-000000000209"));
        assertThat(export.getDescription()).isNotBlank();
    }

    @Test
    void userIsSavedWithAUuidV7AndReloaded() {
        AppUser saved = users.saveAndFlush(new AppUser("serology.entry", HASH, "Serology data entry", CREATED_AT));
        entityManager.clear();

        AppUser reloaded = users.findByUsername("serology.entry").orElseThrow();
        assertThat(reloaded.getId()).isEqualTo(saved.getId());
        assertThat(reloaded.getId().version()).isEqualTo(7);
        assertThat(reloaded.getPasswordHash()).isEqualTo(HASH);
        assertThat(reloaded.getDisplayName()).isEqualTo("Serology data entry");
        assertThat(reloaded.isEnabled()).isTrue();
        assertThat(reloaded.getCreatedAt()).isEqualTo(CREATED_AT);
        assertThat(reloaded.getVersion()).isZero();
        assertThat(reloaded.toString()).doesNotContain(HASH);
    }

    @Test
    void disablingAUserIncrementsItsOptimisticLockVersion() {
        AppUser user = users.saveAndFlush(new AppUser("haemchem.entry", HASH, "Haem/Chem data entry", CREATED_AT));

        user.disable();
        users.saveAndFlush(user);
        entityManager.clear();

        AppUser reloaded = users.findById(user.getId()).orElseThrow();
        assertThat(reloaded.isEnabled()).isFalse();
        assertThat(reloaded.getVersion()).isOne();
    }

    @Test
    void departmentAndAllDepartmentGrantsAreSavedAndReloaded() {
        AppUser head = users.saveAndFlush(new AppUser("serology.head", HASH, "Serology lab head", CREATED_AT));
        AppUser dir = users.saveAndFlush(new AppUser("director", HASH, "Director", CREATED_AT));

        UserDepartmentRole headGrant =
                grants.saveAndFlush(UserDepartmentRole.inDepartment(head, labHead, SeededDepartments.SEROLOGY_ID));
        UserDepartmentRole directorGrant = grants.saveAndFlush(UserDepartmentRole.allDepartments(dir, director));
        entityManager.clear();

        assertThat(grants.findByUserId(head.getId())).singleElement().satisfies(grant -> {
            assertThat(grant.getId()).isEqualTo(headGrant.getId());
            assertThat(grant.getId().version()).isEqualTo(7);
            assertThat(grant.getDepartmentId()).isEqualTo(SeededDepartments.SEROLOGY_ID);
            assertThat(grant.getRoleId()).isEqualTo(SeededRoles.LAB_HEAD_ID);
            assertThat(grant.isRoleAllDepartments()).isFalse();
        });
        assertThat(grants.findByUserId(dir.getId())).singleElement().satisfies(grant -> {
            assertThat(grant.getId()).isEqualTo(directorGrant.getId());
            assertThat(grant.getDepartmentId()).isNull();
            assertThat(grant.isRoleAllDepartments()).isTrue();
        });
    }

    @Test
    void grantFactoriesRejectTheWrongKindOfRole() {
        AppUser user = users.saveAndFlush(new AppUser("haemchem.head", HASH, "Haem/Chem lab head", CREATED_AT));

        assertThatThrownBy(() -> UserDepartmentRole.inDepartment(user, director, SeededDepartments.HAEM_CHEM_ID))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> UserDepartmentRole.allDepartments(user, labHead))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> UserDepartmentRole.inDepartment(user, labHead, null))
                .isInstanceOf(NullPointerException.class);
    }

    // ---- constraints ----

    @Test
    void duplicateUsernameIsRejected() {
        users.saveAndFlush(new AppUser("admin", HASH, "Administrator", CREATED_AT));

        assertViolates(
                "app_user_username_key",
                () -> users.saveAndFlush(new AppUser("admin", HASH, "Administrator again", CREATED_AT)));
    }

    @Test
    void plainTextPasswordIsRejected() {
        assertViolates(
                "app_user_password_hash_bcrypt_check",
                () -> users.saveAndFlush(new AppUser("admin", "not-a-hash", "Administrator", CREATED_AT)));
    }

    @Test
    void usernameMustBeARoleStyleLogin() {
        assertViolates(
                "app_user_username_format_check",
                () -> users.saveAndFlush(new AppUser("Lab Head@example", HASH, "Lab head", CREATED_AT)));
    }

    @Test
    void duplicateRolePermissionIsRejected() {
        assertViolates(
                "role_permission_pkey",
                () -> jdbc.sql("""
                                INSERT INTO role_permission (role_id, permission_id)
                                SELECT :role, id FROM permission WHERE code = 'RESULT_READ'
                                """).param("role", SeededRoles.DATA_ENTRY_ID).update());
    }

    @Test
    void rolePermissionForAnUnknownPermissionIsRejected() {
        assertViolates(
                "role_permission_permission_fk",
                () -> jdbc.sql("INSERT INTO role_permission (role_id, permission_id) VALUES (:role, :permission)")
                        .param("role", SeededRoles.DATA_ENTRY_ID)
                        .param("permission", UUID.randomUUID())
                        .update());
    }

    @Test
    void perDepartmentRoleWithoutADepartmentIsRejected() {
        AppUser user = users.saveAndFlush(new AppUser("haemchem.head", HASH, "Haem/Chem lab head", CREATED_AT));

        assertViolates(
                "user_department_role_scope_check",
                () -> insertGrantSql(user.getId(), null, SeededRoles.LAB_HEAD_ID, false));
    }

    @Test
    void allDepartmentsRoleWithADepartmentIsRejected() {
        AppUser user = users.saveAndFlush(new AppUser("director", HASH, "Director", CREATED_AT));

        assertViolates(
                "user_department_role_scope_check",
                () -> insertGrantSql(user.getId(), SeededDepartments.SEROLOGY_ID, SeededRoles.DIRECTOR_ID, true));
    }

    @Test
    void grantWhoseFlagContradictsTheRoleIsRejected() {
        AppUser user = users.saveAndFlush(new AppUser("haemchem.head", HASH, "Haem/Chem lab head", CREATED_AT));

        // Claims Lab head is an all-departments role to slip past the scope check: the composite FK refuses it.
        assertViolates(
                "user_department_role_role_fk",
                () -> insertGrantSql(user.getId(), null, SeededRoles.LAB_HEAD_ID, true));
    }

    /**
     * M3.4b: the quality assurance role is granted for all departments only, and the database alone refuses a grant
     * of it that names a department. Claimed as a per-department role (the flag false), the composite foreign key to
     * the role's own flag refuses it.
     */
    @Test
    void qualityAssuranceGrantNamingADepartmentAsAPerDepartmentRoleIsRejected() {
        AppUser user = users.saveAndFlush(new AppUser("qa.holder", HASH, "Quality assurance", CREATED_AT));

        assertViolates(
                "user_department_role_role_fk",
                () -> insertGrantSql(
                        user.getId(), SeededDepartments.HAEM_CHEM_ID, SeededRoles.QUALITY_ASSURANCE_ID, false));
    }

    /** M3.4b: with the role's true flag, a grant naming a department breaks the scope CHECK. */
    @Test
    void qualityAssuranceGrantNamingADepartmentIsRejected() {
        AppUser user = users.saveAndFlush(new AppUser("qa.holder", HASH, "Quality assurance", CREATED_AT));

        assertViolates(
                "user_department_role_scope_check",
                () -> insertGrantSql(
                        user.getId(), SeededDepartments.HAEM_CHEM_ID, SeededRoles.QUALITY_ASSURANCE_ID, true));
    }

    /** M3.4b, the control for the two cases above: the all-departments grant of the role is accepted. */
    @Test
    void qualityAssuranceAllDepartmentsGrantIsAccepted() {
        AppUser user = users.saveAndFlush(new AppUser("qa.holder", HASH, "Quality assurance", CREATED_AT));

        insertGrantSql(user.getId(), null, SeededRoles.QUALITY_ASSURANCE_ID, true);

        assertThat(jdbc.sql("""
                                SELECT count(*) FROM user_department_role
                                 WHERE user_id = :user AND role_id = :role AND department_id IS NULL
                                """)
                        .param("user", user.getId())
                        .param("role", SeededRoles.QUALITY_ASSURANCE_ID)
                        .query(Long.class)
                        .single())
                .isEqualTo(1L);
    }

    @Test
    void grantForANonExistentDepartmentIsRejected() {
        AppUser user = users.saveAndFlush(new AppUser("haemchem.head", HASH, "Haem/Chem lab head", CREATED_AT));

        assertViolates(
                "user_department_role_department_fk",
                () -> grants.saveAndFlush(UserDepartmentRole.inDepartment(user, labHead, UUID.randomUUID())));
    }

    @Test
    void duplicateDepartmentGrantIsRejected() {
        AppUser user = users.saveAndFlush(new AppUser("haemchem.head", HASH, "Haem/Chem lab head", CREATED_AT));
        grants.saveAndFlush(UserDepartmentRole.inDepartment(user, labHead, SeededDepartments.HAEM_CHEM_ID));

        assertViolates(
                "user_department_role_grant_key",
                () -> grants.saveAndFlush(
                        UserDepartmentRole.inDepartment(user, labHead, SeededDepartments.HAEM_CHEM_ID)));
    }

    @Test
    void duplicateAllDepartmentsGrantIsRejected() {
        AppUser user = users.saveAndFlush(new AppUser("director", HASH, "Director", CREATED_AT));
        grants.saveAndFlush(UserDepartmentRole.allDepartments(user, director));

        // NULLS NOT DISTINCT: two (user, NULL, DIRECTOR) rows count as duplicates.
        assertViolates(
                "user_department_role_grant_key",
                () -> grants.saveAndFlush(UserDepartmentRole.allDepartments(user, director)));
    }

    @Test
    void userWithGrantsCannotBeDeleted() {
        AppUser user = users.saveAndFlush(new AppUser("director", HASH, "Director", CREATED_AT));
        grants.saveAndFlush(UserDepartmentRole.allDepartments(user, director));

        assertViolates(
                "user_department_role_user_fk",
                () -> jdbc.sql("DELETE FROM app_user WHERE id = :id")
                        .param("id", user.getId())
                        .update());
    }

    @Test
    void roleWithPermissionsCannotBeDeleted() {
        assertViolates(
                "role_permission_role_fk",
                () -> jdbc.sql("DELETE FROM role WHERE id = :id")
                        .param("id", SeededRoles.ADMIN_ID)
                        .update());
    }

    private void insertGrantSql(UUID userId, UUID departmentId, UUID roleId, boolean roleAllDepartments) {
        jdbc.sql("""
                        INSERT INTO user_department_role (id, user_id, department_id, role_id, role_all_departments)
                        VALUES (:id, :user, :department, :role, :allDepartments)
                        """)
                .param("id", UUID.randomUUID())
                .param("user", userId)
                .param("department", departmentId)
                .param("role", roleId)
                .param("allDepartments", roleAllDepartments)
                .update();
    }
}
