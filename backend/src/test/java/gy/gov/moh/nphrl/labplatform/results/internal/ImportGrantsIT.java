package gy.gov.moh.nphrl.labplatform.results.internal;

import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.testsupport.TwoAccountDatabase;
import java.sql.Connection;
import java.sql.Statement;
import java.util.List;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The write manifest's grants with the two accounts of a deployment (main-application plan, stage 5, S5.9a; section
 * 5c, (m) as changed by erratum E34): a context on {@link TwoAccountDatabase.Install}, which runs as the runtime login
 * with Flyway as the owner. The runtime account holds exactly {@code SELECT}, {@code INSERT} and {@code MAINTAIN} on
 * {@code import_write} (class B, section 5d (d)), and its {@code ANALYZE} of {@code result} and {@code import_write}
 * ends with no warning (without {@code MAINTAIN}, PostgreSQL only warns and skips the table). Nothing here needs the
 * owner's connection.
 */
@SpringBootTest
@Import(TwoAccountDatabase.Install.class)
class ImportGrantsIT {

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private DataSource dataSource;

    @Test
    void theRuntimeAccountHoldsExactlySelectInsertAndMaintainOnTheManifest() {
        assertThat(jdbc.sql("SELECT current_user").query(String.class).single())
                .as("the context runs as the runtime login")
                .isEqualTo(TwoAccountDatabase.RUNTIME);
        for (String held : List.of("SELECT", "INSERT", "MAINTAIN")) {
            assertThat(privilege(held)).as("%s on import_write", held).isTrue();
        }
        for (String refused : List.of("UPDATE", "DELETE", "TRUNCATE", "REFERENCES", "TRIGGER")) {
            assertThat(privilege(refused)).as("%s on import_write", refused).isFalse();
        }
        assertThat(jdbc.sql("SELECT has_table_privilege(current_user, 'import_batch', 'UPDATE')")
                        .query(Boolean.class)
                        .single())
                .as("positive control: an ordinary table keeps UPDATE through the default privileges")
                .isTrue();
    }

    @Test
    void theRuntimeAccountAnalysesTheResultsAndTheManifestWithNoWarning() throws Exception {
        try (Connection connection = dataSource.getConnection();
                Statement statement = connection.createStatement()) {
            for (String table : List.of("result", "import_write")) {
                statement.execute("ANALYZE " + table);
                Object warnings = statement.getWarnings(); // an SQLWarning is also an Iterable: no overload doubt
                assertThat(warnings).as("ANALYZE %s", table).isNull();
                statement.clearWarnings();
            }
        }
    }

    private boolean privilege(String privilege) {
        return jdbc.sql("SELECT has_table_privilege(current_user, 'import_write', :privilege)")
                .param("privilege", privilege)
                .query(Boolean.class)
                .single();
    }
}
