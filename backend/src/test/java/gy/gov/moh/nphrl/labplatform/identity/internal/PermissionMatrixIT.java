package gy.gov.moh.nphrl.labplatform.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.MigrationVersions;
import gy.gov.moh.nphrl.labplatform.TestcontainersConfiguration;
import gy.gov.moh.nphrl.labplatform.config.SeededDepartments;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.stream.Collectors;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * The permission x role matrix seeded by V4 (with V10, V24 and M3.4's migration) must equal plan §2.4 with
 * main-application plan M3.4 exactly: no missing grant, no extra grant, no extra permission or role. The expected matrix is written out here
 * independently of the migrations. It is the matrix as stored: the three department roles hold IDENTIFIED_VIEW, which
 * the access context switches off until M3.8 ({@code EffectivePermissionsTest}, {@code MeEndpointIT}).
 */
@DataJpaTest
@Import(TestcontainersConfiguration.class)
class PermissionMatrixIT {

    private static final Set<String> ALL_PERMISSIONS = Set.of(
            "SAMPLE_REGISTER",
            "RESULT_ENTER",
            "RESULT_READ",
            "DASHBOARD_READ",
            "HUB_READ",
            "QC_ENTER",
            "QC_READ",
            "QC_CORRECTIVE_ACTION",
            "EXPORT",
            "ALERT_READ",
            "AUDIT_READ",
            "AI_ASK",
            "RESTRICTED_DEPARTMENT_ACCESS",
            "USER_ADMIN",
            "RESULT_VERIFY",
            "IDENTIFIED_VIEW",
            "IDENTITY_STORE_READ");

    /** D36 (V10, M3.4): Admin is read-only for laboratory data; these five are never Admin's. */
    private static final Set<String> LAB_DATA_WRITES =
            Set.of("SAMPLE_REGISTER", "RESULT_ENTER", "QC_ENTER", "QC_CORRECTIVE_ACTION", "RESULT_VERIFY");

    /** Plan §2.4 and M3.4, column by column. */
    private static final Map<String, Set<String>> EXPECTED = Map.of(
            "ADMIN",
                    Set.of(
                            "RESULT_READ",
                            "DASHBOARD_READ",
                            "HUB_READ",
                            "QC_READ",
                            "EXPORT",
                            "ALERT_READ",
                            "AUDIT_READ",
                            "AI_ASK",
                            "USER_ADMIN"),
            "DIRECTOR",
                    Set.of(
                            "RESULT_READ",
                            "DASHBOARD_READ",
                            "HUB_READ",
                            "QC_READ",
                            "EXPORT",
                            "ALERT_READ",
                            "AUDIT_READ",
                            "AI_ASK",
                            "RESTRICTED_DEPARTMENT_ACCESS"),
            "LAB_HEAD",
                    Set.of(
                            "SAMPLE_REGISTER",
                            "RESULT_ENTER",
                            "RESULT_READ",
                            "RESULT_VERIFY",
                            "DASHBOARD_READ",
                            "QC_ENTER",
                            "QC_READ",
                            "QC_CORRECTIVE_ACTION",
                            "EXPORT",
                            "ALERT_READ",
                            "AI_ASK",
                            "IDENTIFIED_VIEW"),
            "SENIOR_SCIENTIST",
                    Set.of(
                            "SAMPLE_REGISTER",
                            "RESULT_ENTER",
                            "RESULT_READ",
                            "RESULT_VERIFY",
                            "DASHBOARD_READ",
                            "QC_ENTER",
                            "QC_READ",
                            "QC_CORRECTIVE_ACTION",
                            "IDENTIFIED_VIEW"),
            "DATA_ENTRY",
                    Set.of(
                            "SAMPLE_REGISTER",
                            "RESULT_ENTER",
                            "RESULT_READ",
                            "DASHBOARD_READ",
                            "QC_ENTER",
                            "QC_READ",
                            "IDENTIFIED_VIEW"),
            "VIEWER", Set.of("DASHBOARD_READ"));

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private RoleRepository roles;

    @Autowired
    private DataSource dataSource;

    /** M3.4's migration, by its description: its number is settled at merge (plan Amendment 27 (b) rule 4). */
    private static final String M3_4_MIGRATION = "add_permissions_and_roles_for_identity_stage";

    @Test
    void seededMatrixEqualsThePlanExactly() {
        assertThat(sorted(seededMatrix())).isEqualTo(sorted(EXPECTED));
    }

    /** Thirteen until M3.4's migration; seventeen since. */
    @Test
    void exactlyThePlanPermissionsExist() {
        List<String> codes =
                jdbc.sql("SELECT code FROM permission").query(String.class).list();

        assertThat(codes).containsExactlyInAnyOrderElementsOf(ALL_PERMISSIONS);
    }

    @Test
    void onlyAdminAndDirectorApplyToAllDepartments() {
        Map<String, Boolean> flags = jdbc
                .sql("SELECT code, all_departments FROM role")
                .query((rs, rowNum) -> Map.entry(rs.getString("code"), rs.getBoolean("all_departments")))
                .list()
                .stream()
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));

        assertThat(flags)
                .containsExactlyInAnyOrderEntriesOf(Map.of(
                        "ADMIN", true,
                        "DIRECTOR", true,
                        "LAB_HEAD", false,
                        "SENIOR_SCIENTIST", false,
                        "DATA_ENTRY", false,
                        "VIEWER", false));
    }

    /** M3.4: the two new roles carry the fixed ids that {@link SeededRoles} mirrors, and their display names. */
    @Test
    void theNewRolesHaveTheirFixedIdsAndNames() {
        Map<String, String> names = jdbc
                .sql("SELECT code, name FROM role WHERE id IN (:senior, :viewer)")
                .param("senior", SeededRoles.SENIOR_SCIENTIST_ID)
                .param("viewer", SeededRoles.VIEWER_ID)
                .query((rs, rowNum) -> Map.entry(rs.getString("code"), rs.getString("name")))
                .list()
                .stream()
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));

        assertThat(names)
                .containsExactlyInAnyOrderEntriesOf(Map.of("SENIOR_SCIENTIST", "Senior scientist", "VIEWER", "Viewer"));
    }

    @Test
    void roleEntitiesExposeTheSameMatrix() {
        Map<String, Set<String>> fromEntities = roles.findAllByOrderByCode().stream()
                .collect(Collectors.toMap(Role::getCode, Role::getPermissionCodes));

        assertThat(sorted(fromEntities)).isEqualTo(sorted(EXPECTED));
    }

    @Test
    void spotChecksFromThePlan() {
        Map<String, Set<String>> matrix = seededMatrix();

        assertThat(matrix.get("DIRECTOR"))
                .contains("HUB_READ", "EXPORT", "AUDIT_READ")
                .doesNotContain("RESULT_ENTER", "SAMPLE_REGISTER", "QC_CORRECTIVE_ACTION");
        assertThat(matrix.get("DATA_ENTRY"))
                .doesNotContain("QC_CORRECTIVE_ACTION", "EXPORT", "ALERT_READ", "AUDIT_READ", "HUB_READ", "AI_ASK");
        assertThat(matrix.get("LAB_HEAD")).contains("QC_CORRECTIVE_ACTION").doesNotContain("HUB_READ", "AUDIT_READ");
        assertThat(matrix.get("ADMIN"))
                .as("D36: the Admin manages accounts and reads; it never creates laboratory records")
                .doesNotContainAnyElementsOf(LAB_DATA_WRITES)
                .contains("AUDIT_READ", "RESULT_READ");
        assertThat(matrix.entrySet())
                .as("D55: the Admin and the Director read the audit log; department roles never do")
                .filteredOn(entry -> entry.getValue().contains("AUDIT_READ"))
                .extracting(Map.Entry::getKey)
                .containsExactlyInAnyOrder("ADMIN", "DIRECTOR");
        assertThat(matrix.entrySet())
                .as("S3b.1 (V24, D50): only the Director's all-departments grant covers restricted departments")
                .filteredOn(entry -> entry.getValue().contains("RESTRICTED_DEPARTMENT_ACCESS"))
                .extracting(Map.Entry::getKey)
                .containsExactly("DIRECTOR");
        assertThat(matrix.entrySet())
                .as("M3.4: only the Admin administers users")
                .filteredOn(entry -> entry.getValue().contains("USER_ADMIN"))
                .extracting(Map.Entry::getKey)
                .containsExactly("ADMIN");
        assertThat(matrix.entrySet())
                .as("M3.4: the Lab head and the Senior scientist verify")
                .filteredOn(entry -> entry.getValue().contains("RESULT_VERIFY"))
                .extracting(Map.Entry::getKey)
                .containsExactlyInAnyOrder("LAB_HEAD", "SENIOR_SCIENTIST");
        assertThat(matrix.entrySet())
                .as("M3.4: the identified view is held by department roles only (and is off)")
                .filteredOn(entry -> entry.getValue().contains("IDENTIFIED_VIEW"))
                .extracting(Map.Entry::getKey)
                .containsExactlyInAnyOrder("LAB_HEAD", "SENIOR_SCIENTIST", "DATA_ENTRY");
        assertThat(matrix.entrySet())
                .as("M3.4: no role reads the identity store yet")
                .filteredOn(entry -> entry.getValue().contains("IDENTITY_STORE_READ"))
                .isEmpty();
        assertThat(matrix.get("VIEWER")).containsExactly("DASHBOARD_READ");
    }

    /**
     * Plan section 5a, errata G7: a migration that changes {@code role_permission} raises the version of every holder of
     * a changed role, in the same migration. On a database migrated to the migration before M3.4's, with users already
     * there, M3.4's migration raises the version of each user holding ADMIN, LAB_HEAD or DATA_ENTRY by exactly one
     * (also a user with two such grants), and leaves the Director (whose role it does not change) and a user without a
     * grant as they were. Starting versions differ from zero, so a reset would show. Its own schema, dropped afterwards.
     */
    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void theMigrationRaisesTheVersionOfEveryHolderOfAChangedRoleOnce() {
        String version = MigrationVersions.of(M3_4_MIGRATION);
        String before = Long.toString(Long.parseLong(version) - 1);
        String schema = "m34_upgrade_" + Long.toString(System.nanoTime(), 36);
        try {
            flyway(schema, before).migrate();
            assertThat(jdbc.sql("SELECT count(*) FROM " + schema + ".permission WHERE code = 'USER_ADMIN'")
                            .query(Long.class)
                            .single())
                    .as("positive control: the schema stands before M3.4's migration")
                    .isZero();
            Map<String, Long> versionsBefore = new LinkedHashMap<>();
            versionsBefore.put("upgrade.admin", 3L);
            versionsBefore.put("upgrade.head", 0L);
            versionsBefore.put("upgrade.entry", 5L);
            versionsBefore.put("upgrade.head.and.entry", 2L);
            versionsBefore.put("upgrade.director", 7L);
            versionsBefore.put("upgrade.nogrant", 1L);
            Map<String, UUID> ids = new LinkedHashMap<>();
            versionsBefore.forEach((username, start) -> ids.put(username, upgradeUser(schema, username, start)));
            upgradeGrant(schema, ids.get("upgrade.admin"), SeededRoles.ADMIN_ID, null);
            upgradeGrant(schema, ids.get("upgrade.head"), SeededRoles.LAB_HEAD_ID, SeededDepartments.HAEM_CHEM_ID);
            upgradeGrant(schema, ids.get("upgrade.entry"), SeededRoles.DATA_ENTRY_ID, SeededDepartments.SEROLOGY_ID);
            upgradeGrant(
                    schema, ids.get("upgrade.head.and.entry"), SeededRoles.LAB_HEAD_ID, SeededDepartments.HAEM_CHEM_ID);
            upgradeGrant(
                    schema,
                    ids.get("upgrade.head.and.entry"),
                    SeededRoles.DATA_ENTRY_ID,
                    SeededDepartments.SEROLOGY_ID);
            upgradeGrant(schema, ids.get("upgrade.director"), SeededRoles.DIRECTOR_ID, null);

            flyway(schema, version).migrate();

            Map<String, Long> versionsAfter = new LinkedHashMap<>();
            ids.forEach((username, id) -> versionsAfter.put(
                    username,
                    jdbc.sql("SELECT version FROM " + schema + ".app_user WHERE id = :id")
                            .param("id", id)
                            .query(Long.class)
                            .single()));
            assertThat(versionsAfter)
                    .containsExactlyInAnyOrderEntriesOf(Map.of(
                            "upgrade.admin", 4L,
                            "upgrade.head", 1L,
                            "upgrade.entry", 6L,
                            "upgrade.head.and.entry", 3L,
                            "upgrade.director", 7L,
                            "upgrade.nogrant", 1L));
            assertThat(jdbc.sql("SELECT count(*) FROM " + schema + ".permission WHERE code = 'USER_ADMIN'")
                            .query(Long.class)
                            .single())
                    .as("positive control: M3.4's migration ran")
                    .isEqualTo(1L);
        } finally {
            jdbc.sql("DROP SCHEMA IF EXISTS " + schema + " CASCADE").update();
        }
    }

    private Flyway flyway(String schema, String target) {
        return Flyway.configure()
                .dataSource(dataSource)
                .schemas(schema)
                .locations("classpath:db/migration")
                .target(target)
                .load();
    }

    private UUID upgradeUser(String schema, String username, long version) {
        UUID id = UUID.randomUUID();
        jdbc.sql("INSERT INTO " + schema + ".app_user (id, username, password_hash, display_name, enabled, created_at,"
                        + " version) VALUES (:id, :username, :hash, 'Synthetic test login', true, now(), :version)")
                .param("id", id)
                .param("username", username)
                .param("hash", "$2a$10$" + "a".repeat(53))
                .param("version", version)
                .update();
        return id;
    }

    private void upgradeGrant(String schema, UUID user, UUID role, UUID department) {
        jdbc.sql("INSERT INTO " + schema + ".user_department_role (id, user_id, department_id, role_id,"
                        + " role_all_departments) VALUES (:id, :user, CAST(:department AS uuid), :role, :all)")
                .param("id", UUID.randomUUID())
                .param("user", user)
                .param("department", department)
                .param("role", role)
                .param("all", department == null)
                .update();
    }

    private Map<String, Set<String>> seededMatrix() {
        return jdbc
                .sql("""
                        SELECT r.code AS role_code, p.code AS permission_code
                          FROM role r
                          LEFT JOIN role_permission rp ON rp.role_id = r.id
                          LEFT JOIN permission p ON p.id = rp.permission_id
                        """)
                .query((rs, rowNum) ->
                        Map.entry(rs.getString("role_code"), String.valueOf(rs.getString("permission_code"))))
                .list()
                .stream()
                .collect(Collectors.groupingBy(
                        Map.Entry::getKey, Collectors.mapping(Map.Entry::getValue, Collectors.toSet())));
    }

    private static Map<String, Set<String>> sorted(Map<String, Set<String>> matrix) {
        Map<String, Set<String>> result = new TreeMap<>();
        matrix.forEach((role, permissions) -> result.put(role, new TreeSet<>(permissions)));
        return result;
    }
}
