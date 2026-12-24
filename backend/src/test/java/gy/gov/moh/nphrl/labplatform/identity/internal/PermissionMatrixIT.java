package gy.gov.moh.nphrl.labplatform.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.TestcontainersConfiguration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The permission x role matrix seeded by V4 (with V10, V24 and stage 5's {@code create_import_batch_and_row}) must
 * equal plan §2.4 exactly: no missing grant, no
 * extra grant, no extra permission or role. The expected matrix is written out here independently of the migrations.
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
            "IMPORT_LOAD",
            "IMPORT_ACCEPT");

    /**
     * D36 (V10): Admin is read-only for laboratory data; these four are never Admin's, nor (stage 5, S5.3) the two
     * import permissions, which load laboratory data from files.
     */
    private static final Set<String> LAB_DATA_WRITES = Set.of(
            "SAMPLE_REGISTER", "RESULT_ENTER", "QC_ENTER", "QC_CORRECTIVE_ACTION", "IMPORT_LOAD", "IMPORT_ACCEPT");

    /** Plan §2.4, column by column. */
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
                            "AI_ASK"),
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
                            "DASHBOARD_READ",
                            "QC_ENTER",
                            "QC_READ",
                            "QC_CORRECTIVE_ACTION",
                            "EXPORT",
                            "ALERT_READ",
                            "AI_ASK",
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
                            "IMPORT_LOAD"));

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private RoleRepository roles;

    @Test
    void seededMatrixEqualsThePlanExactly() {
        assertThat(sorted(seededMatrix())).isEqualTo(sorted(EXPECTED));
    }

    @Test
    void exactlyTheFifteenPermissionsExist() {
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
                .containsExactlyInAnyOrderEntriesOf(
                        Map.of("ADMIN", true, "DIRECTOR", true, "LAB_HEAD", false, "DATA_ENTRY", false));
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
                .as("stage 5, S5.3 (plan 5c (i)): Data entry and Lab head load files; Admin and Director never (D36)")
                .filteredOn(entry -> entry.getValue().contains("IMPORT_LOAD"))
                .extracting(Map.Entry::getKey)
                .containsExactlyInAnyOrder("DATA_ENTRY", "LAB_HEAD");
        assertThat(matrix.entrySet())
                .as("stage 5, S5.3: only the Lab head accepts or reverses a load")
                .filteredOn(entry -> entry.getValue().contains("IMPORT_ACCEPT"))
                .extracting(Map.Entry::getKey)
                .containsExactly("LAB_HEAD");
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
