package gy.gov.moh.nphrl.labplatform;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Schema-wide conventions of V5 (plan §2.3, step S1.4), checked from the PostgreSQL catalogue: every demo-data
 * table has {@code is_synthetic boolean NOT NULL DEFAULT true}, every department-owned table has a NOT NULL
 * {@code department_id} referencing {@code department}, the dashboard access paths are indexed, and the array
 * columns are real {@code text[]}.
 */
@DataJpaTest
@Import(TestcontainersConfiguration.class)
class AccessioningResultsQcSchemaIT {

    @Autowired
    private JdbcClient jdbc;

    @Test
    void theSchemaContainsTheS14Tables() {
        List<String> tables = jdbc.sql("""
                        SELECT table_name FROM information_schema.tables
                         WHERE table_schema = 'public' AND table_type = 'BASE TABLE'
                        """).query(String.class).list();

        assertThat(tables)
                .contains(
                        "patient",
                        "sample",
                        "result",
                        "result_component",
                        "result_isolate",
                        "qc_lot",
                        "qc_run",
                        "qc_measurement",
                        "audit_event");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "patient",
                "sample",
                "result",
                "result_component",
                "result_isolate",
                // S3b.13 U1d (V33).
                "result_isolate_susceptibility",
                "qc_lot",
                "qc_run",
                "qc_measurement"
            })
    void demoDataTableHasIsSyntheticNotNullDefaultTrue(String table) {
        String column = jdbc.sql("""
                        SELECT data_type || ' ' || is_nullable || ' ' || coalesce(column_default, '')
                          FROM information_schema.columns
                         WHERE table_schema = 'public' AND table_name = :table AND column_name = 'is_synthetic'
                        """).param("table", table).query(String.class).single();

        assertThat(column).isEqualTo("boolean NO true");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "sample",
                "result",
                "result_component",
                "result_isolate",
                // S3b.13 U1d (V33).
                "result_isolate_susceptibility",
                // Main-application plan, stage 7, M7.2 (migration A2); not in the is_synthetic default list above: no
                // default (class B's provenance rule).
                "ast_test",
                "ast_result",
                // Stage 7, M7.1 (migration A1; review of unit M7-U1, code 9).
                "interpretation_setting",
                "qc_lot",
                "qc_run",
                "qc_measurement"
            })
    void departmentOwnedTableHasANotNullDepartmentIdReferencingDepartment(String table) {
        String nullable =
                jdbc.sql("""
                        SELECT is_nullable FROM information_schema.columns
                         WHERE table_schema = 'public' AND table_name = :table AND column_name = 'department_id'
                        """).param("table", table).query(String.class).single();
        assertThat(nullable).isEqualTo("NO");

        // A single-column FK department_id -> department(id), as on every department-owned table.
        Integer fks = jdbc.sql("""
                        SELECT count(*)::int
                          FROM pg_constraint c
                         WHERE c.contype = 'f' AND c.conrelid = CAST(:table AS regclass)
                           AND c.confrelid = 'department'::regclass
                           AND c.conkey = ARRAY[(SELECT attnum FROM pg_attribute
                                                  WHERE attrelid = CAST(:table AS regclass)
                                                    AND attname = 'department_id')]
                        """).param("table", table).query(Integer.class).single();
        assertThat(fks).isEqualTo(1);
    }

    @Test
    void dashboardAccessPathsAreIndexed() {
        List<String> indexes = jdbc.sql("""
                        SELECT tablename || ' ' || substring(indexdef from '\\(.*\\)')
                          FROM pg_indexes WHERE schemaname = 'public'
                        """).query(String.class).list();

        assertThat(indexes)
                .contains(
                        // S3b.13 U1d: the antibiogram reads a department's susceptibility results by antibiotic.
                        "result_isolate_susceptibility (department_id, antibiotic_code)",
                        "result (department_id, received_at)",
                        "result (test_definition_id, received_at)",
                        "sample (department_id, received_at)",
                        "qc_measurement (qc_lot_id, measured_at)");
    }

    @Test
    void flagAndViolationColumnsAreTextArrays() {
        List<String> columns = jdbc.sql("""
                        SELECT table_name || '.' || column_name || ' ' || udt_name
                          FROM information_schema.columns
                         WHERE table_schema = 'public' AND column_name IN ('flags', 'violations')
                         ORDER BY 1
                        """).query(String.class).list();

        assertThat(columns)
                .containsExactly(
                        "qc_measurement.violations _text", "result.flags _text", "result_component.flags _text");
    }
}
