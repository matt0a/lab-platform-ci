package gy.gov.moh.nphrl.labplatform.shared.internal;

import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.shared.logging.MarkerAssertions;
import gy.gov.moh.nphrl.labplatform.shared.logging.MarkerBoundary;
import gy.gov.moh.nphrl.labplatform.shared.logging.SyntheticMarkers;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Properties;
import org.flywaydb.core.api.CoreErrorCode;
import org.flywaydb.core.api.ErrorDetails;
import org.flywaydb.core.api.exception.FlywayValidateException;
import org.flywaydb.core.internal.exception.FlywaySqlException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.BeanCreationException;
import org.springframework.boot.diagnostics.FailureAnalysis;
import org.springframework.boot.diagnostics.FailureAnalyzer;

/**
 * {@link FlywayValidationFailureAnalyzer} (plan M2.6c): a failed Flyway validation gives a report with Flyway's text,
 * found anywhere in the chain Spring builds around it; a failed migration ({@code FlywaySqlException}) gives none,
 * because its message repeats the database's. The analyser is registered where Spring Boot looks for it. All values
 * are synthetic.
 */
@MarkerBoundary
class FlywayValidationFailureAnalyzerTest {

    /** Text of the kind Flyway builds from migration versions, descriptions and checksums. */
    private static final String VALIDATION_TEXT = "Migration checksum mismatch for migration version 41\n"
            + "-> Applied to database : 1234567\n"
            + "-> Resolved locally    : 7654321";

    // The values (patient code, accession number, free text): the registry's SyntheticMarkers.ANALYSER_VALUES
    // (Amendment 14, correction 2).

    private final FlywayValidationFailureAnalyzer analyzer = new FlywayValidationFailureAnalyzer();

    @Test
    void aFailedValidationGivesAReportWithItsText() {
        FlywayValidateException validation = validation();
        // As Spring Boot meets it: the bean that runs Flyway failed to initialise.
        BeanCreationException failure = new BeanCreationException("flywayInitializer", "Init failed", validation);

        FailureAnalysis analysis = analyzer.analyze(failure);

        assertThat(analysis).isNotNull();
        assertThat(analysis.getDescription())
                .isEqualTo(validation.getMessage())
                .startsWith("Validate failed: Migrations have failed validation")
                .contains(VALIDATION_TEXT);
        assertThat(analysis.getAction()).isEqualTo(FlywayValidationFailureAnalyzer.ACTION);
        assertThat(analysis.getCause()).isSameAs(validation);
    }

    @Test
    void aFailedMigrationGivesNoReport() {
        SQLException database = new SQLException(
                SyntheticMarkers.compose("invalid input syntax for type uuid: ", SyntheticMarkers.ANALYSER_VALUES)
                        .boundaryText(),
                "22P02");
        FlywaySqlException migration = new FlywaySqlException("Migration V41__example.sql failed", database);
        BeanCreationException failure = new BeanCreationException("flywayInitializer", "Init failed", migration);

        // Not vacuous: the message repeats the database's.
        MarkerAssertions.holds(migration.getMessage(), SyntheticMarkers.ANALYSER_VALUES);
        assertThat(analyzer.analyze(migration)).isNull();
        assertThat(analyzer.analyze(failure)).isNull();
    }

    @Test
    void aFailureWithoutFlywayGivesNoReport() {
        assertThat(analyzer.analyze(new IllegalStateException("not a Flyway failure")))
                .isNull();
    }

    /** Registered in this module's {@code META-INF/spring.factories} under Spring Boot's failure analyser key. */
    @Test
    void theAnalyserIsRegistered() throws IOException {
        List<String> registered = new ArrayList<>();
        for (URL url : Collections.list(getClass().getClassLoader().getResources("META-INF/spring.factories"))) {
            Properties factories = new Properties();
            try (InputStream in = url.openStream()) {
                factories.load(in);
            }
            String analyzers = factories.getProperty(FailureAnalyzer.class.getName());
            if (analyzers != null) {
                Arrays.stream(analyzers.split(",")).map(String::strip).forEach(registered::add);
            }
        }

        assertThat(registered).contains(FlywayValidationFailureAnalyzer.class.getName());
    }

    private static FlywayValidateException validation() {
        return new FlywayValidateException(
                new ErrorDetails(CoreErrorCode.VALIDATE_ERROR, "Migrations have failed validation"), VALIDATION_TEXT);
    }
}
