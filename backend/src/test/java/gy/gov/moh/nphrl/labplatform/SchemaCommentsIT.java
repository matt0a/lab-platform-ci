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
