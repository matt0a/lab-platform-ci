package gy.gov.moh.nphrl.labplatform.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.MigrationVersions;
import gy.gov.moh.nphrl.labplatform.TestcontainersConfiguration;
import gy.gov.moh.nphrl.labplatform.config.SeededDepartments;
import gy.gov.moh.nphrl.labplatform.identity.Permission;
import gy.gov.moh.nphrl.labplatform.identity.SeparationOfDutiesTest;
import java.util.ArrayList;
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
 * The permission x role matrix seeded by V4 (with V10, V24, M3.4's migration and stage 5's
 * {@code create_import_batch_and_row}) must equal plan §2.4 with main-application plan M3.4 and stage 5's S5.3
 * exactly: no missing grant, no extra grant, no extra permission or role. The expected matrix is written out here
 * independently of the migrations. It is the matrix as stored: the three department roles hold IDENTIFIED_VIEW, which
 * the access context gives only where the department switches the identified view on, which no shipped department
 * does (M3.8; {@code EffectivePermissionsTest}, {@code MeEndpointIT}, {@code IdentifiedViewIT}).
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
            "IDENTITY_STORE_READ",
            "IMPORT_LOAD",
            "IMPORT_ACCEPT");

    /**
     * D36 (V10, M3.4): the laboratory-data writes, never the Admin's, by name. Taken from
     * {@link SeparationOfDutiesTest#PLANNED_LAB_DATA_WRITES}, the hand-written plan list that the partition test forces
     * every new {@link Permission} into or out of, so a write added there reaches this file's invariant and spot check
     * without anyone editing it (code review of unit M3-U2, round 2, finding 1). Never the code's own list.
     */
    private static final Set<String> LAB_DATA_WRITES = SeparationOfDutiesTest.PLANNED_LAB_DATA_WRITES.stream()
            .map(Permission::name)
            .collect(Collectors.toUnmodifiableSet());

    /** Plan §2.4, M3.4, stage 5's S5.3 and S5.3a and M3.4b, column by column. */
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
                            "IDENTIFIED_VIEW",
                            "IMPORT_LOAD",
                            "IMPORT_ACCEPT"),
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
                            "IDENTIFIED_VIEW",
                            "IMPORT_LOAD",
                            "IMPORT_ACCEPT"),
            "DATA_ENTRY",
                    Set.of(
                            "SAMPLE_REGISTER",
                            "RESULT_ENTER",
                            "RESULT_READ",
                            "DASHBOARD_READ",
                            "QC_ENTER",
                            "QC_READ",
                            "IDENTIFIED_VIEW",
                            "IMPORT_LOAD"),
            "VIEWER", Set.of("DASHBOARD_READ"),
            // M3.4b (D324; the code, the two permissions and the grant form are the main session's proposal): the
            // audit log and account management only.
            "QUALITY_ASSURANCE", Set.of("AUDIT_READ", "USER_ADMIN"));

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private RoleRepository roles;

    @Autowired
    private DataSource dataSource;

    /** M3.4's migration, by its description: its number is settled at merge (plan Amendment 27 (b) rule 4). */
    private static final String M3_4_MIGRATION = "add_permissions_and_roles_for_identity_stage";

    /** Stage 5's migration (S5.3), by its description, for the same reason. */
    private static final String S5_3_MIGRATION = "create_import_batch_and_row";

    /** Stage 5's migration of S5.3a, by its description, for the same reason. */
    private static final String S5_3A_MIGRATION = "grant_import_to_senior_scientist";

    @Test
    void seededMatrixEqualsThePlanExactly() {
        assertThat(sorted(seededMatrix())).isEqualTo(sorted(EXPECTED));
    }

    /** Thirteen until M3.4's migration; seventeen since; nineteen with stage 5's two import permissions (S5.3). */
    @Test
    void exactlyThePlanPermissionsExist() {
        List<String> codes =
                jdbc.sql("SELECT code FROM permission").query(String.class).list();

        assertThat(codes).containsExactlyInAnyOrderElementsOf(ALL_PERMISSIONS);
    }

    /** The all-departments roles: Admin, Director and (M3.4b) Quality assurance; every other role is per department. */
    @Test
    void onlyTheAllDepartmentsRolesApplyToAllDepartments() {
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
                        "QUALITY_ASSURANCE", true,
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

    /**
     * M3.4b (D324): the quality assurance role, by the fixed id {@link SeededRoles#QUALITY_ASSURANCE_ID} mirrors, has
     * its code and display name, applies to all departments, and holds exactly the audit log and account management:
     * none of the permissions that read or export results, show a dashboard or the hub, receive alerts or ask the
     * assistant.
     */
    @Test
    void theQualityAssuranceRoleHasItsFixedIdNameAndOnlyItsTwoPermissions() {
        Map<String, Object> role = jdbc.sql("SELECT code, name, all_departments FROM role WHERE id = :id")
                .param("id", SeededRoles.QUALITY_ASSURANCE_ID)
                .query((rs, rowNum) -> Map.<String, Object>of(
                        "code", rs.getString("code"),
                        "name", rs.getString("name"),
                        "all_departments", rs.getBoolean("all_departments")))
                .single();
        List<String> permissions = jdbc.sql("""
                        SELECT p.code FROM role_permission rp JOIN permission p ON p.id = rp.permission_id
                         WHERE rp.role_id = :id
                        """)
                .param("id", SeededRoles.QUALITY_ASSURANCE_ID)
                .query(String.class)
                .list();

        assertThat(role)
                .containsExactlyInAnyOrderEntriesOf(
                        Map.of("code", "QUALITY_ASSURANCE", "name", "Quality assurance", "all_departments", true));
        assertThat(permissions)
                .containsExactlyInAnyOrder("AUDIT_READ", "USER_ADMIN")
                .doesNotContain("RESULT_READ", "EXPORT", "HUB_READ", "DASHBOARD_READ", "ALERT_READ", "AI_ASK");
    }

    @Test
    void roleEntitiesExposeTheSameMatrix() {
        Map<String, Set<String>> fromEntities = roles.findAllByOrderByCode().stream()
                .collect(Collectors.toMap(Role::getCode, Role::getPermissionCodes));

        assertThat(sorted(fromEntities)).isEqualTo(sorted(EXPECTED));
    }

    /**
     * Each laboratory-data write and the read it presupposes (privacy review of unit M3-U2's fix, NOTE 2). The by-id
     * write paths answer 404 unless the caller holds the read OR the path's own write in the record's department
     * ({@code QcEntryService.enteringRun}, {@code QcReviewService.correctingRun}, {@code QcEntryService.newReading}); a
     * role holding the write without the read would be told a record exists that it may not read, so that rule is only
     * as safe as this invariant. The writes must be exactly {@link #LAB_DATA_WRITES}, which comes from the plan list
     * the partition test forces every new permission into or out of, and each pair must be a read (in
     * {@code NOT_LAB_DATA_WRITES}, never the write itself). Checking it per role suffices because no all-departments
     * role holds a laboratory-data write: D40 removes the all-departments {@code RESULT_READ} and leaves the grant's
     * other permissions, so a write there could outlive its read. Pairs:
     *
     * <ul>
     *   <li>{@code QC_ENTER} and {@code QC_CORRECTIVE_ACTION} need {@code QC_READ}: the QC write paths above.
     *   <li>{@code RESULT_ENTER} and {@code RESULT_VERIFY} need {@code RESULT_READ}: entering or verifying a result
     *       one may not read back is meaningless, and the verify path (test-only until verification is built,
     *       {@code ScopingTestConfiguration.verifyChecked}) answers 404 without {@code RESULT_READ}.
     *   <li>{@code SAMPLE_REGISTER} needs {@code RESULT_READ}: reading a sample, by id or accession number, needs
     *       {@code RESULT_READ} (there is no sample-read permission), so a registrar must be able to read what it
     *       registers.
     *   <li>{@code IMPORT_LOAD} and {@code IMPORT_ACCEPT} need {@code RESULT_READ} (stage 5, S5.3): a PROPOSAL,
     *       pending the import track's reviewed erratum to plan section 5c, not a settled decision. A load writes
     *       results, and whoever loads or accepts them must be able to read the results of the department; Data entry
     *       and the Lab head, and (S5.3a) the Senior scientist, the roles granted them, all hold {@code RESULT_READ}.
     * </ul>
     *
     * No other permission is a write with a read beside it: {@code USER_ADMIN} and {@code IDENTITY_STORE_READ} are
     * all-departments administration with no department read to pair, {@code EXPORT} and the {@code *_READ} codes are
     * reads, and {@code RESTRICTED_DEPARTMENT_ACCESS} and {@code IDENTIFIED_VIEW} widen what a read shows.
     */
    private static final Map<String, String> WRITE_NEEDS_READ = Map.of(
            "QC_ENTER", "QC_READ",
            "QC_CORRECTIVE_ACTION", "QC_READ",
            "RESULT_ENTER", "RESULT_READ",
            "RESULT_VERIFY", "RESULT_READ",
            "SAMPLE_REGISTER", "RESULT_READ",
            // Stage 5: a PROPOSAL pending the import track's reviewed erratum to plan section 5c (see above).
            "IMPORT_LOAD", "RESULT_READ",
            "IMPORT_ACCEPT", "RESULT_READ");

    @Test
    void everyRoleHoldingALabDataWriteAlsoHoldsItsRead() {
        assertThat(WRITE_NEEDS_READ.keySet())
                .as("every laboratory-data write in SeparationOfDutiesTest.PLANNED_LAB_DATA_WRITES (D36) needs its read"
                        + " pair in WRITE_NEEDS_READ: decide which read a holder of the new write must also hold")
                .containsExactlyInAnyOrderElementsOf(LAB_DATA_WRITES);
        // A pair is a read: never the write itself and never another write (code review round 3, suggestion 1).
        Set<String> notWrites = SeparationOfDutiesTest.NOT_LAB_DATA_WRITES.stream()
                .map(Permission::name)
                .collect(Collectors.toUnmodifiableSet());
        WRITE_NEEDS_READ.forEach((write, read) -> {
            assertThat(read)
                    .as("the read pair of %s is not the write itself", write)
                    .isNotEqualTo(write);
            assertThat(notWrites)
                    .as("the read pair of %s is in SeparationOfDutiesTest.NOT_LAB_DATA_WRITES, not a write", write)
                    .contains(read);
        });

        List<String> violations = new ArrayList<>();
        sorted(seededMatrix())
                .forEach((role, permissions) -> WRITE_NEEDS_READ.forEach((write, read) -> {
                    if (permissions.contains(write) && !permissions.contains(read)) {
                        violations.add(role + " holds " + write + " without " + read);
                    }
                }));

        assertThat(violations)
                .as("A role with a write but not its read would learn that records exist which it may not read:"
                        + " QcEntryService.enteringRun (and QcReviewService.correctingRun, QcEntryService.newReading)"
                        + " answer 404 only without the read AND the write")
                .isEmpty();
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
                .as("D55 and D324: the Admin, the Director and the quality assurance role read the audit log;"
                        + " department roles never do")
                .filteredOn(entry -> entry.getValue().contains("AUDIT_READ"))
                .extracting(Map.Entry::getKey)
                .containsExactlyInAnyOrder("ADMIN", "DIRECTOR", "QUALITY_ASSURANCE");
        assertThat(matrix.entrySet())
                .as("S3b.1 (V24, D50): only the Director's all-departments grant covers restricted departments")
                .filteredOn(entry -> entry.getValue().contains("RESTRICTED_DEPARTMENT_ACCESS"))
                .extracting(Map.Entry::getKey)
                .containsExactly("DIRECTOR");
        assertThat(matrix.entrySet())
                .as("stage 5, S5.3 and S5.3a (plan 5c (i)): Data entry, Lab head and Senior scientist load files;"
                        + " Admin, Director and Viewer never (D36)")
                .filteredOn(entry -> entry.getValue().contains("IMPORT_LOAD"))
                .extracting(Map.Entry::getKey)
                .containsExactlyInAnyOrder("DATA_ENTRY", "LAB_HEAD", "SENIOR_SCIENTIST");
        assertThat(matrix.entrySet())
                .as("stage 5, S5.3 and S5.3a: the Lab head and the Senior scientist accept or reverse a load")
                .filteredOn(entry -> entry.getValue().contains("IMPORT_ACCEPT"))
                .extracting(Map.Entry::getKey)
                .containsExactlyInAnyOrder("LAB_HEAD", "SENIOR_SCIENTIST");
        assertThat(matrix.entrySet())
                .as("M3.4 and M3.4b (D324): the Admin and the quality assurance role administer users")
                .filteredOn(entry -> entry.getValue().contains("USER_ADMIN"))
                .extracting(Map.Entry::getKey)
                .containsExactlyInAnyOrder("ADMIN", "QUALITY_ASSURANCE");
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

    /**
     * Plan section 5a, errata G7, for stage 5's migration (S5.3), the same way as for M3.4's above: on a database
     * migrated to the migration before it, with users already there, it raises the version of each user holding
     * LAB_HEAD or DATA_ENTRY (the roles it grants the import permissions to) by exactly one, also a user with both, and
     * leaves the holders of roles it does not change (Admin, Director, Senior scientist) and a user without a grant as
     * they were. Starting versions differ from zero, so a reset would show. Its own schema, dropped afterwards.
     */
    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void theImportMigrationRaisesTheVersionOfEveryHolderOfAChangedRoleOnce() {
        String version = MigrationVersions.of(S5_3_MIGRATION);
        String before = Long.toString(Long.parseLong(version) - 1);
        String schema = "s53_upgrade_" + Long.toString(System.nanoTime(), 36);
        try {
            flyway(schema, before).migrate();
            assertThat(jdbc.sql("SELECT count(*) FROM " + schema + ".permission WHERE code = 'IMPORT_LOAD'")
                            .query(Long.class)
                            .single())
                    .as("positive control: the schema stands before S5.3's migration")
                    .isZero();
            Map<String, Long> versionsBefore = new LinkedHashMap<>();
            versionsBefore.put("upgrade.head", 2L);
            versionsBefore.put("upgrade.entry", 0L);
            versionsBefore.put("upgrade.head.and.entry", 4L);
            versionsBefore.put("upgrade.admin", 3L);
            versionsBefore.put("upgrade.director", 7L);
            versionsBefore.put("upgrade.senior", 5L);
            versionsBefore.put("upgrade.nogrant", 1L);
            Map<String, UUID> ids = new LinkedHashMap<>();
            versionsBefore.forEach((username, start) -> ids.put(username, upgradeUser(schema, username, start)));
            upgradeGrant(schema, ids.get("upgrade.head"), SeededRoles.LAB_HEAD_ID, SeededDepartments.HAEM_CHEM_ID);
            upgradeGrant(schema, ids.get("upgrade.entry"), SeededRoles.DATA_ENTRY_ID, SeededDepartments.SEROLOGY_ID);
            upgradeGrant(
                    schema, ids.get("upgrade.head.and.entry"), SeededRoles.LAB_HEAD_ID, SeededDepartments.HAEM_CHEM_ID);
            upgradeGrant(
                    schema,
                    ids.get("upgrade.head.and.entry"),
                    SeededRoles.DATA_ENTRY_ID,
                    SeededDepartments.SEROLOGY_ID);
            upgradeGrant(schema, ids.get("upgrade.admin"), SeededRoles.ADMIN_ID, null);
            upgradeGrant(schema, ids.get("upgrade.director"), SeededRoles.DIRECTOR_ID, null);
            upgradeGrant(
                    schema, ids.get("upgrade.senior"), SeededRoles.SENIOR_SCIENTIST_ID, SeededDepartments.HAEM_CHEM_ID);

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
                            "upgrade.head", 3L,
                            "upgrade.entry", 1L,
                            "upgrade.head.and.entry", 5L,
                            "upgrade.admin", 3L,
                            "upgrade.director", 7L,
                            "upgrade.senior", 5L,
                            "upgrade.nogrant", 1L));
            assertThat(jdbc.sql("SELECT count(*) FROM " + schema + ".permission WHERE code = 'IMPORT_LOAD'")
                            .query(Long.class)
                            .single())
                    .as("positive control: S5.3's migration ran")
                    .isEqualTo(1L);
        } finally {
            jdbc.sql("DROP SCHEMA IF EXISTS " + schema + " CASCADE").update();
        }
    }

    /**
     * Plan section 5a, errata G7, for stage 5's migration of S5.3a, the same way as for the two above: on a database
     * migrated to the migration before it, with users already there, it raises the version of each user holding
     * SENIOR_SCIENTIST (the one role it changes) by exactly one, also a user with a second role, and leaves the holders
     * of the roles it does not change (Lab head, Data entry, Viewer) and a user without a grant as they were. Starting
     * versions differ from zero, so a reset would show. Its own schema, dropped afterwards.
     */
    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void theSeniorScientistImportMigrationRaisesTheVersionOfEveryHolderOfAChangedRoleOnce() {
        String version = MigrationVersions.of(S5_3A_MIGRATION);
        String before = Long.toString(Long.parseLong(version) - 1);
        String schema = "s53a_upgrade_" + Long.toString(System.nanoTime(), 36);
        try {
            flyway(schema, before).migrate();
            assertThat(seniorImportGrants(schema))
                    .as("positive control: the schema stands before S5.3a's migration")
                    .isZero();
            Map<String, Long> versionsBefore = new LinkedHashMap<>();
            versionsBefore.put("upgrade.senior", 2L);
            versionsBefore.put("upgrade.senior.and.entry", 4L);
            versionsBefore.put("upgrade.head", 3L);
            versionsBefore.put("upgrade.entry", 1L);
            versionsBefore.put("upgrade.viewer", 5L);
            versionsBefore.put("upgrade.nogrant", 6L);
            Map<String, UUID> ids = new LinkedHashMap<>();
            versionsBefore.forEach((username, start) -> ids.put(username, upgradeUser(schema, username, start)));
            upgradeGrant(
                    schema, ids.get("upgrade.senior"), SeededRoles.SENIOR_SCIENTIST_ID, SeededDepartments.HAEM_CHEM_ID);
            upgradeGrant(
                    schema,
                    ids.get("upgrade.senior.and.entry"),
                    SeededRoles.SENIOR_SCIENTIST_ID,
                    SeededDepartments.HAEM_CHEM_ID);
            upgradeGrant(
                    schema,
                    ids.get("upgrade.senior.and.entry"),
                    SeededRoles.DATA_ENTRY_ID,
                    SeededDepartments.SEROLOGY_ID);
            upgradeGrant(schema, ids.get("upgrade.head"), SeededRoles.LAB_HEAD_ID, SeededDepartments.HAEM_CHEM_ID);
            upgradeGrant(schema, ids.get("upgrade.entry"), SeededRoles.DATA_ENTRY_ID, SeededDepartments.SEROLOGY_ID);
            upgradeGrant(schema, ids.get("upgrade.viewer"), SeededRoles.VIEWER_ID, SeededDepartments.HAEM_CHEM_ID);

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
                            "upgrade.senior", 3L,
                            "upgrade.senior.and.entry", 5L,
                            "upgrade.head", 3L,
                            "upgrade.entry", 1L,
                            "upgrade.viewer", 5L,
                            "upgrade.nogrant", 6L));
            assertThat(seniorImportGrants(schema))
                    .as("positive control: S5.3a's migration ran")
                    .isEqualTo(2L);
        } finally {
            jdbc.sql("DROP SCHEMA IF EXISTS " + schema + " CASCADE").update();
        }
    }

    /** How many import permissions the Senior scientist holds in {@code schema}. */
    private long seniorImportGrants(String schema) {
        return jdbc.sql("SELECT count(*) FROM " + schema + ".role_permission rp"
                        + " JOIN " + schema + ".role r ON r.id = rp.role_id"
                        + " JOIN " + schema + ".permission p ON p.id = rp.permission_id"
                        + " WHERE r.code = 'SENIOR_SCIENTIST' AND p.code IN ('IMPORT_LOAD', 'IMPORT_ACCEPT')")
                .query(Long.class)
                .single();
    }

    /**
     * Flyway for a schema of its own, migrated to {@code target}. The audit log's migration (M4.2,
     * {@code make_audit_event_append_only}) needs the {@code app_role} placeholder: empty here, as in
     * {@code application.yaml} for the test slices (one account: its grants are skipped).
     */
    private Flyway flyway(String schema, String target) {
        return Flyway.configure()
                .dataSource(dataSource)
                .schemas(schema)
                .locations("classpath:db/migration")
                .placeholders(Map.of("app_role", ""))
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
