package gy.gov.moh.nphrl.labplatform.results.internal;

import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.TestcontainersConfiguration;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The foreign keys that refer to {@code result} (main-application plan S5.9b; plan 5c (g)): a reverse deletes the
 * results a load inserted, all or nothing, and refuses when a row of another table refers to one. So every table that
 * refers to {@code result} is either the result's own ({@code result_component}, deleted with it) or one
 * {@link ImportWriteJdbc#REFERRING_TABLES} checks. A new foreign key to {@code result} fails this test until the reverse
 * handles it, so no foreign key can make a reverse fail at every attempt.
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class ResultReferencesIT {

    @Autowired
    private JdbcClient jdbc;

    @Test
    void theTablesThatReferToAResultAreExactlyItsComponentsAndTheTwoTheReverseChecks() {
        List<String> referring = jdbc.sql("""
                        SELECT k.conrelid::regclass::text
                          FROM pg_constraint k
                         WHERE k.contype = 'f' AND k.confrelid = 'public.result'::regclass
                         ORDER BY 1
                        """).query(String.class).list();

        assertThat(referring)
                .as("tables with a foreign key to result (V5, V25, V29)")
                .containsExactlyInAnyOrder("result_component", "alert_event", "result_isolate");
        Set<String> handled = new HashSet<>(ImportWriteJdbc.REFERRING_TABLES);
        handled.add(ImportWriteJdbc.OWN_TABLE);
        assertThat(new HashSet<>(referring))
                .as("every referring table is the result's own or checked by the reverse")
                .isEqualTo(handled);
    }
}
