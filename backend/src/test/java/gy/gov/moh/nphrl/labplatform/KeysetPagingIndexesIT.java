package gy.gov.moh.nphrl.labplatform;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * V34 (plan M1.9) on PostgreSQL 17: the keyset paging indexes of the results and QC runs lists exist after migrating,
 * lead with the scoping column, end with the id tie-break, and carry their comments; the V5 indexes they sit beside
 * stay.
 */
@DataJpaTest
@Import(TestcontainersConfiguration.class)
class KeysetPagingIndexesIT {

    @Autowired
    private JdbcClient jdbc;

    @Test
    void theResultsListHasItsKeysetIndex() {
        assertThat(definition("result_department_received_at_id_idx"))
                .isEqualTo("CREATE INDEX result_department_received_at_id_idx ON public.result USING btree"
                        + " (department_id, received_at, id)");
    }

    @Test
    void theQcRunsListHasItsKeysetIndex() {
        assertThat(definition("qc_run_department_run_at_id_idx"))
                .isEqualTo("CREATE INDEX qc_run_department_run_at_id_idx ON public.qc_run USING btree"
                        + " (department_id, run_at, id)");
    }

    @Test
    void theV5IndexesStay() {
        assertThat(definition("result_department_received_at_idx")).endsWith("(department_id, received_at)");
        assertThat(definition("qc_run_department_run_at_idx")).endsWith("(department_id, run_at)");
    }

    @Test
    void bothIndexesAreCommented() {
        for (String index : List.of("result_department_received_at_id_idx", "qc_run_department_run_at_id_idx")) {
            String comment = jdbc.sql("SELECT obj_description(CAST(:index AS regclass), 'pg_class')")
                    .param("index", index)
                    .query(String.class)
                    .single();

            assertThat(comment).as(index).contains("keyset").contains("M1.9");
        }
    }

    @Test
    void v34IsApplied() {
        String description = jdbc.sql("SELECT description FROM flyway_schema_history WHERE version = '34' AND success")
                .query(String.class)
                .single();

        assertThat(description).isEqualTo("add keyset paging indexes");
    }

    private String definition(String index) {
        return jdbc.sql("SELECT indexdef FROM pg_indexes WHERE schemaname = 'public' AND indexname = :index")
                .param("index", index)
                .query(String.class)
                .single();
    }
}
