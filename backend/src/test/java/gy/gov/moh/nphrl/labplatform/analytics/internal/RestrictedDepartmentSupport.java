package gy.gov.moh.nphrl.labplatform.analytics.internal;

import gy.gov.moh.nphrl.labplatform.identity.Permission;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.TestPropertySource;

/**
 * Shared fixture for the restricted-department tests of step S3b.1, before Microbiology exists (it arrives in S3b.2):
 * the metric test set-up ({@link MetricsApiSupport}) in a Spring context and database of its own (the property below
 * only separates the context), so the restricted department never reaches the other tests' database, where the Admin
 * still covers every department.
 *
 * <ul>
 *   <li>{@link #RESTRICTED}: a test-only restricted department ({@code restricted-fixture}, no config file, so no
 *       configured tests or dashboard), inserted with plain SQL;
 *   <li>role logins with the seed password: {@link #RESTRICTED_HEAD} (Lab head) and {@link #RESTRICTED_ENTRY} (Data
 *       entry) in the restricted department, and {@link #MIXED_ADMIN}, an Admin who also holds a Data entry grant
 *       there (the mixed grant of the plan);
 *   <li>the authorisation caches (grants and department catalog) cleared after the fixture is in place.
 * </ul>
 *
 * Synthetic only: role-style logins, no names.
 */
@TestPropertySource(properties = "labplatform.test.fixture=restricted-department")
abstract class RestrictedDepartmentSupport extends MetricsApiSupport {

    static final UUID RESTRICTED = UUID.fromString("01900000-0000-7000-8000-0000000001f1");
    static final String RESTRICTED_CODE = "restricted-fixture";

    static final String RESTRICTED_HEAD = "restricted.head";
    static final String RESTRICTED_ENTRY = "restricted.entry";
    static final String MIXED_ADMIN = "mixed.admin";

    /**
     * Main-application plan M3.5: an all-departments reader (the Admin's permissions without USER_ADMIN, a test-only
     * role) who also holds Data entry in the restricted department. The mixed grant of S3b.1 without a separation
     * conflict, which since M3.5 the {@link #MIXED_ADMIN} is.
     */
    static final String MIXED_READER = "mixed.reader";

    static final String ALL_DEPARTMENTS_READER_ROLE = "TEST_ALL_DEPARTMENTS_READER";

    /** Plan §2.4 (V4, V10, V24; D55) and main-application plan M3.4 (USER_ADMIN), as permissions. */
    static final Set<Permission> ADMIN_PERMISSIONS = EnumSet.of(
            Permission.RESULT_READ,
            Permission.DASHBOARD_READ,
            Permission.HUB_READ,
            Permission.QC_READ,
            Permission.EXPORT,
            Permission.ALERT_READ,
            Permission.AUDIT_READ,
            Permission.AI_ASK,
            Permission.USER_ADMIN);

    static final Set<Permission> DIRECTOR_PERMISSIONS = EnumSet.of(
            Permission.RESULT_READ,
            Permission.DASHBOARD_READ,
            Permission.HUB_READ,
            Permission.QC_READ,
            Permission.EXPORT,
            Permission.ALERT_READ,
            Permission.AUDIT_READ,
            Permission.AI_ASK,
            Permission.RESTRICTED_DEPARTMENT_ACCESS);

    /** Per department, the GLOBAL_ONLY permissions are not held (privacy review S3b.1, finding 6). */
    static final Set<Permission> ADMIN_IN_DEPARTMENT = inDepartment(ADMIN_PERMISSIONS);

    static final Set<Permission> DIRECTOR_IN_DEPARTMENT = inDepartment(DIRECTOR_PERMISSIONS);

    static final Set<Permission> DATA_ENTRY_PERMISSIONS = EnumSet.of(
            Permission.SAMPLE_REGISTER,
            Permission.RESULT_ENTER,
            Permission.RESULT_READ,
            Permission.DASHBOARD_READ,
            Permission.QC_ENTER,
            Permission.QC_READ,
            // S5.3 (create_import_batch_and_row) grants Data entry the import load (Erratum 2 to section 5c, E58).
            Permission.IMPORT_LOAD);

    /** Data entry's reads: what the mixed Admin keeps in the restricted department since M3.5 (D36). */
    static final Set<Permission> DATA_ENTRY_READS =
            EnumSet.of(Permission.RESULT_READ, Permission.DASHBOARD_READ, Permission.QC_READ);

    @Autowired
    private PasswordEncoder passwordEncoder;

    private static Set<Permission> inDepartment(Set<Permission> rolePermissions) {
        EnumSet<Permission> held = EnumSet.copyOf(rolePermissions);
        held.removeAll(Permission.GLOBAL_ONLY);
        return held;
    }

    @BeforeEach
    void restrictedDepartmentFixture() {
        jdbc.sql("""
                        INSERT INTO department (id, code, name, sensitivity, restricted, sealed, identified_view)
                        VALUES (:id, :code, 'Restricted fixture (test only)', 'SENSITIVE', true, false, false)
                        ON CONFLICT (id) DO NOTHING
                        """).param("id", RESTRICTED).param("code", RESTRICTED_CODE).update();
        user(RESTRICTED_HEAD, List.of(new Grant("LAB_HEAD", RESTRICTED)));
        user(RESTRICTED_ENTRY, List.of(new Grant("DATA_ENTRY", RESTRICTED)));
        user(MIXED_ADMIN, List.of(new Grant("ADMIN", null), new Grant("DATA_ENTRY", RESTRICTED)));
        allDepartmentsRole(
                ALL_DEPARTMENTS_READER_ROLE,
                ADMIN_PERMISSIONS.stream()
                        .filter(permission -> permission != Permission.USER_ADMIN)
                        .map(Permission::name)
                        .toList());
        user(MIXED_READER, List.of(new Grant(ALL_DEPARTMENTS_READER_ROLE, null), new Grant("DATA_ENTRY", RESTRICTED)));
        identityLookup.evictAll();
        accessContexts.evictDepartments();
    }

    record Grant(String role, UUID department) {}

    /** A test-only all-departments role holding exactly {@code permissions} (created once per database). */
    void allDepartmentsRole(String code, List<String> permissions) {
        jdbc.sql("""
                        INSERT INTO role (id, code, name, all_departments)
                        VALUES (:id, :code, 'Test role (test only)', true)
                        ON CONFLICT (code) DO NOTHING
                        """).param("id", UUID.randomUUID()).param("code", code).update();
        for (String permission : permissions) {
            jdbc.sql("""
                            INSERT INTO role_permission (role_id, permission_id)
                            SELECT r.id, p.id FROM role r, permission p WHERE r.code = :role AND p.code = :permission
                            ON CONFLICT DO NOTHING
                            """).param("role", code).param("permission", permission).update();
        }
    }

    /** A role login with the seed password and these grants (created once per database). */
    void user(String username, List<Grant> grants) {
        boolean exists = jdbc.sql("SELECT count(*) FROM app_user WHERE username = :username")
                        .param("username", username)
                        .query(Long.class)
                        .single()
                > 0;
        if (exists) {
            return;
        }
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO app_user (id, username, password_hash, display_name, enabled, created_at)
                        VALUES (:id, :username, :hash, 'Synthetic test login', true, now())
                        """)
                .param("id", id)
                .param("username", username)
                .param("hash", passwordEncoder.encode(SEED_PASSWORD))
                .update();
        for (Grant grant : grants) {
            jdbc.sql("""
                            INSERT INTO user_department_role (id, user_id, department_id, role_id, role_all_departments)
                            SELECT :id, :user, CAST(:department AS uuid), r.id, r.all_departments FROM role r WHERE r.code = :role
                            """)
                    .param("id", UUID.randomUUID())
                    .param("user", id)
                    .param("department", grant.department())
                    .param("role", grant.role())
                    .update();
        }
    }
}
