package gy.gov.moh.nphrl.labplatform;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Migration rule (".claude/rules/migrations.md"): every table and every column carries a COMMENT. Checked over
 * the whole public schema after Flyway (V1 onwards), excluding only Flyway's own history table, so every
 * future migration is held to it too.
 */
@DataJpaTest
@Import(TestcontainersConfiguration.class)
class SchemaCommentsIT {

    private static final String FLYWAY_HISTORY = "flyway_schema_history";

    @Autowired
    private JdbcClient jdbc;

    @Test
    void theSchemaContainsTheS13Tables() {
        List<String> tables = jdbc.sql("""
                        SELECT table_name FROM information_schema.tables
                         WHERE table_schema = 'public' AND table_type = 'BASE TABLE'
                        """).query(String.class).list();

        assertThat(tables)
                .contains(
                        "department",
                        "test_definition",
                        "form_schema",
                        "permission",
                        "role",
                        "role_permission",
                        "app_user",
                        "user_department_role");
    }

    @Test
    void everyTableHasAComment() {
        List<String> uncommented = jdbc.sql("""
                        SELECT c.relname
                          FROM pg_class c
                          JOIN pg_namespace n ON n.oid = c.relnamespace
                         WHERE n.nspname = 'public' AND c.relkind IN ('r', 'p') AND c.relname <> :flyway
                           AND coalesce(btrim(obj_description(c.oid, 'pg_class')), '') = ''
                         ORDER BY c.relname
                        """)
                .param("flyway", FLYWAY_HISTORY)
                .query(String.class)
                .list();

        assertThat(uncommented).as("tables without COMMENT ON TABLE").isEmpty();
    }

    /**
     * Main-application plan M3.4 and M3.4b: the comments that list the roles name all seven seeded roles, so a reader
     * of the schema learns of Senior scientist, Viewer and Quality assurance, and the per-department ones are named as
     * per-department. The permission
     * table's comment names the migration by its description, never by a version number (plan Amendment 27 (b) rule 4:
     * the number is settled at merge, and a stored comment cannot follow it afterwards).
     */
    @Test
    void theRoleCommentsNameEverySeededRole() {
        String roleTable = comment("SELECT obj_description('role'::regclass, 'pg_class')");
        String scope = comment("""
                SELECT col_description('role'::regclass, a.attnum)
                  FROM pg_attribute a
                 WHERE a.attrelid = 'role'::regclass AND a.attname = 'all_departments'
                """);
        String grants = comment("SELECT obj_description('user_department_role'::regclass, 'pg_class')");
        List<String> seededNames = jdbc.sql("""
                        SELECT name FROM role
                         WHERE code IN ('ADMIN', 'DIRECTOR', 'QUALITY_ASSURANCE', 'LAB_HEAD', 'SENIOR_SCIENTIST',
                                        'DATA_ENTRY', 'VIEWER')
                        """).query(String.class).list();

        assertThat(seededNames)
                .containsExactlyInAnyOrder(
                        "Administrator",
                        "Director",
                        "Quality assurance",
                        "Lab head",
                        "Senior scientist",
                        "Data entry",
                        "Viewer");
        assertThat(roleTable)
                .contains(
                        "Admin",
                        "Director",
                        "Quality assurance",
                        "Lab head",
                        "Senior scientist",
                        "Data entry",
                        "Viewer");
        assertThat(scope).contains("Senior scientist", "Viewer", "Quality assurance");
        assertThat(grants).contains("Senior scientist", "Viewer", "Quality assurance");
        assertThat(comment("SELECT obj_description('permission'::regclass, 'pg_class')"))
                .contains("add_permissions_and_roles_for_identity_stage");
        assertThat(roleTable).contains("add_permissions_and_roles_for_identity_stage");
    }

    private String comment(String sql) {
        return jdbc.sql(sql).query(String.class).single();
    }

    @Test
    void everyColumnHasAComment() {
        List<String> uncommented = jdbc.sql("""
                        SELECT c.relname || '.' || a.attname
                          FROM pg_class c
                          JOIN pg_namespace n ON n.oid = c.relnamespace
                          JOIN pg_attribute a ON a.attrelid = c.oid AND a.attnum > 0 AND NOT a.attisdropped
                         WHERE n.nspname = 'public' AND c.relkind IN ('r', 'p') AND c.relname <> :flyway
                           AND coalesce(btrim(col_description(c.oid, a.attnum)), '') = ''
                         ORDER BY 1
                        """)
                .param("flyway", FLYWAY_HISTORY)
                .query(String.class)
                .list();

        assertThat(uncommented).as("columns without COMMENT ON COLUMN").isEmpty();
    }
}
