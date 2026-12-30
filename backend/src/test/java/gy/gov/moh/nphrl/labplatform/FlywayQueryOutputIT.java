package gy.gov.moh.nphrl.labplatform;

import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.shared.logging.MarkerAssertions;
import gy.gov.moh.nphrl.labplatform.shared.logging.SyntheticMarkers;
import gy.gov.moh.nphrl.labplatform.shared.logging.SyntheticMarkers.Marker;
import java.util.List;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.flyway.autoconfigure.FlywayConfigurationCustomizer;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DelegatingDataSource;

/**
 * Migrations print no rows (plan M2.6c, Amendment 13, correction 4). Flyway prints at INFO the rows of any statement
 * in a migration that returns columns (a {@code SELECT}, and an {@code INSERT}, {@code UPDATE} or {@code DELETE} with
 * {@code RETURNING}); {@code application.yaml} sets {@code spring.flyway.output-query-results=false}, and the
 * application's {@code FlywayQueryOutputConfiguration} switches it off whatever is set.
 *
 * <ul>
 *   <li>The started application's Flyway has query output off (the effective configuration, not the file).
 *   <li>A Flyway configured as the application's (a copy of its whole configuration) runs the test-only location
 *       {@code db/flyway-output-probe}, one script with a {@code SELECT} and one with an {@code UPDATE … RETURNING},
 *       each returning three made-up values: the captured output holds none of them.
 *   <li>Not vacuous: the same copy with query output switched back on prints the free-text values (the identifier
 *       shapes would be scrubbed by the encoder anyway, so the free text is what shows the rows reach the console).
 * </ul>
 *
 * Each run uses a schema of its own, dropped afterwards; the application's schema and history are not touched. The
 * same context as {@code LabPlatformApplicationTests} (no extra container).
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@ExtendWith(OutputCaptureExtension.class)
class FlywayQueryOutputIT {

    /**
     * The values the probe scripts write ({@code db/flyway-output-probe}, test resources): the two identifiers and a
     * free text per script, all registry constants (Amendment 14, correction 2; the scripts' texts are tied to them by
     * the marker guard's rule L1).
     */
    static final List<Marker> VALUES = List.of(
            SyntheticMarkers.IdentifierShaped.PATIENT,
            SyntheticMarkers.IdentifierShaped.ACCESSION,
            SyntheticMarkers.FLYWAY_SELECT,
            SyntheticMarkers.FLYWAY_RETURNING);

    static final List<Marker> FREE_TEXTS = List.of(SyntheticMarkers.FLYWAY_SELECT, SyntheticMarkers.FLYWAY_RETURNING);

    static final String PROBE_LOCATION = "classpath:db/flyway-output-probe";

    @Autowired
    private Flyway flyway;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private DataSource dataSource;

    /**
     * A provider, not a required list (correction 5, B1): with no customizer at all the test still starts and fails at
     * its assertion, instead of at its injection.
     */
    @Autowired
    private ObjectProvider<FlywayConfigurationCustomizer> applicationCustomizers;

    @Test
    void theApplicationsFlywayHasQueryOutputOff() {
        assertThat(flyway.getConfiguration().isOutputQueryResults()).isFalse();
    }

    /**
     * The early privacy read of M2.6c: the setting cannot switch the row printing back on. Spring Boot's own Flyway
     * auto-configuration, started with {@code spring.flyway.output-query-results=true}, this test's data source and
     * the application's {@link FlywayConfigurationCustomizer} beans, migrates the probe location in a schema of its
     * own: the effective configuration has query output off, and the captured output holds none of the values. Planted
     * faults (correction 5, B1): {@code FlywayQueryOutputConfiguration} removed, and this test fails at its assertion;
     * the customizer and the {@code application.yaml} line both removed, and {@link
     * #theApplicationsFlywayHasQueryOutputOff()} fails too.
     */
    @Test
    void theSettingSetToTrueHasNoEffect(CapturedOutput output) {
        String schema = "flyway_output_property";
        ApplicationContextRunner runner = new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(FlywayAutoConfiguration.class))
                // A delegate, not the pool itself: closing the runner's context closes an AutoCloseable bean, and the
                // pool belongs to this test's shared context.
                .withBean(DataSource.class, () -> new DelegatingDataSource(dataSource))
                .withPropertyValues(
                        "spring.flyway.output-query-results=true",
                        "spring.flyway.locations=" + PROBE_LOCATION,
                        "spring.flyway.schemas=" + schema,
                        "spring.flyway.default-schema=" + schema,
                        "spring.flyway.create-schemas=true");
        List<FlywayConfigurationCustomizer> customizers =
                applicationCustomizers.orderedStream().toList();
        for (int i = 0; i < customizers.size(); i++) {
            FlywayConfigurationCustomizer customizer = customizers.get(i);
            runner =
                    runner.withBean("applicationCustomizer" + i, FlywayConfigurationCustomizer.class, () -> customizer);
        }
        int start = output.getAll().length();
        try {
            runner.run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(context.getBean(Flyway.class).getConfiguration().isOutputQueryResults())
                        .as("query output, with the setting at true")
                        .isFalse();
            });
        } finally {
            jdbc.sql("DROP SCHEMA IF EXISTS " + schema + " CASCADE").update();
        }
        String written = output.getAll().substring(start);

        assertThat(written).as("the probe ran (Flyway's progress lines)").contains(schema);
        for (Marker value : VALUES) {
            MarkerAssertions.lacks(written, value);
        }
    }

    @Test
    void migrationsConfiguredAsTheApplicationsPrintNoRow(CapturedOutput output) {
        int start = output.getAll().length();
        runProbe("flyway_output_probe", flyway.getConfiguration().isOutputQueryResults());
        String written = output.getAll().substring(start);

        assertThat(written).as("the probe ran (Flyway's progress lines)").contains("flyway_output_probe");
        for (Marker value : VALUES) {
            MarkerAssertions.lacks(written, value);
        }
    }

    @Test
    void theControlWithQueryOutputOnPrintsTheRows(CapturedOutput output) {
        int start = output.getAll().length();
        runProbe("flyway_output_control", true);
        String written = output.getAll().substring(start);

        for (Marker freeText : FREE_TEXTS) {
            MarkerAssertions.holds(written, freeText);
        }
    }

    /** Runs the probe location in {@code schema} with a copy of the application's Flyway configuration. */
    private void runProbe(String schema, boolean outputQueryResults) {
        try {
            Flyway.configure()
                    .configuration(flyway.getConfiguration())
                    .locations(PROBE_LOCATION)
                    .schemas(schema)
                    .defaultSchema(schema)
                    .createSchemas(true)
                    .outputQueryResults(outputQueryResults)
                    .load()
                    .migrate();
        } finally {
            jdbc.sql("DROP SCHEMA IF EXISTS " + schema + " CASCADE").update();
        }
    }
}
