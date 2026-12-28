package gy.gov.moh.nphrl.labplatform.qc.internal;

import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.TestcontainersConfiguration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * V22 (plan S2.5b, privacy review round 1) on PostgreSQL 17: the partial index behind the QC readiness counts covers
 * only unevaluated readings, by department and test, and carries its comment.
 */
@DataJpaTest
@Import(TestcontainersConfiguration.class)
class QcMeasurementUnevaluatedIndexIT {

    @Autowired
    private JdbcClient jdbc;

    @Test
    void theUnevaluatedIndexCoversOnlyUnevaluatedReadingsByDepartmentAndTest() {
        String definition = jdbc.sql("SELECT indexdef FROM pg_indexes WHERE tablename = 'qc_measurement'"
                        + " AND indexname = 'qc_measurement_unevaluated_idx'")
                .query(String.class)
                .single();

        assertThat(definition)
                .contains("ON public.qc_measurement")
                .contains("(department_id, test_definition_id)")
                .contains("WHERE (evaluated_at IS NULL)");
    }

    @Test
    void theIndexIsCommented() {
        String comment = jdbc.sql("SELECT obj_description('qc_measurement_unevaluated_idx'::regclass, 'pg_class')")
                .query(String.class)
                .single();

        assertThat(comment).contains("not yet evaluated");
    }
}
