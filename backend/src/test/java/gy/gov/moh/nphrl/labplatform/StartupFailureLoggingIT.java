package gy.gov.moh.nphrl.labplatform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import gy.gov.moh.nphrl.labplatform.shared.logging.MarkerAssertions;
import gy.gov.moh.nphrl.labplatform.shared.logging.MarkerBoundary;
import gy.gov.moh.nphrl.labplatform.shared.logging.SyntheticMarkers;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.dao.TypeMismatchDataAccessException;
import org.springframework.jdbc.UncategorizedSQLException;

/**
 * A failed start prints no value of the failure's chain (plan M2.6c, Amendment 13). Two bare starts (no configuration
 * files, no beans but one, logging initialised by Spring Boot as at production startup, as in {@code LoggingPinsIT})
 * fail on a bean whose creation throws; the COMPLETE captured output of each (standard output and standard error) is
 * read:
 *
 * <ul>
 *   <li>an exception chain ending in an {@link SQLException} with the three values in its message, wrapped as Spring's
 *       translator wraps it (so the values are in every message of the chain, Spring's bean-creation messages
 *       included);
 *   <li>a {@link TypeMismatchDataAccessException} built like Spring's {@code SingleColumnRowMapper} builds it
 *       ({@code "Type mismatch affecting row number … : "} and the values), with no {@code SQLException} in the
 *       chain.
 * </ul>
 *
 * In both the output holds the refresh line's prefix with the class name ({@code LogTextRules}, row (e)),
 * {@code Application run failed}, each class name of the chain, and none of the three values. The existing
 * configuration reports are unchanged: the existing start-up tests ({@code ConfigLoaderStartupIT},
 * {@code DevUserSeederStartupIT}, {@code DevUserSeederPasswordSyncIT}, {@code ConfigTreeSecretsTest},
 * {@code JwtPropertiesTest}) stay green, unedited. All values are synthetic.
 */
@MarkerBoundary
@ExtendWith(OutputCaptureExtension.class)
class StartupFailureLoggingIT {

    static final String PATIENT = "P-7F3K9Q";
    static final String ACCESSION = "NPHRL-261208-0012";
    /** Free text the scrubber does not know: only the withheld messages and the rules keep it out. */
    // The free text the scrubber does not know, and the values with it, are the registry's
    // SyntheticMarkers.STARTUP_NOTE
    // and SyntheticMarkers.STARTUP_VALUES (Amendment 14, correction 2).

    /** The refresh line's prefix (Spring Framework 7.0.10, {@code AbstractApplicationContext.refresh}). */
    static final String REFRESH_PREFIX =
            "Exception encountered during context initialization - cancelling refresh attempt: ";

    @Test
    void aStartThatFailsOnAnSqlExceptionPrintsNoValue(CapturedOutput output) {
        Throwable failure = catchThrowable(() -> start(FailsWithAnSqlException.class));

        List<Throwable> chain = chain(failure);
        assertThat(chain)
                .as("not vacuous: the chain ends in the SQLException")
                .last()
                .isInstanceOf(SQLException.class);
        assertThat(chain)
                .as("not vacuous: the values are in the messages Spring built")
                .allSatisfy(link -> MarkerAssertions.holds(link.getMessage(), SyntheticMarkers.STARTUP_VALUES));

        assertTheReport(output.getAll(), failure, chain);
        assertThat(output.getAll()).contains("[message withheld; SQLSTATE 23505]");
    }

    @Test
    void aStartThatFailsOnATypeMismatchPrintsNoValue(CapturedOutput output) {
        Throwable failure = catchThrowable(() -> start(FailsWithATypeMismatch.class));

        List<Throwable> chain = chain(failure);
        assertThat(chain).as("not vacuous: no SQLException in the chain").noneMatch(SQLException.class::isInstance);
        assertThat(chain)
                .as("not vacuous: the chain holds the type mismatch")
                .anyMatch(TypeMismatchDataAccessException.class::isInstance);
        assertThat(chain)
                .as("not vacuous: the values are in the messages Spring built")
                .allSatisfy(link -> MarkerAssertions.holds(link.getMessage(), SyntheticMarkers.STARTUP_VALUES));

        assertTheReport(output.getAll(), failure, chain);
        assertThat(output.getAll()).doesNotContain("SQLSTATE");
    }

    /** The refresh line with the class name, {@code Application run failed}, every class name, no value. */
    private static void assertTheReport(String all, Throwable failure, List<Throwable> chain) {
        assertThat(failure).as("the start failed").isNotNull();
        assertThat(all)
                .contains(REFRESH_PREFIX + failure.getClass().getName() + " [message withheld]")
                .contains("Application run failed")
                .contains("[message withheld");
        for (Throwable link : chain) {
            assertThat(all)
                    .as("class name in the output")
                    .contains(link.getClass().getName());
        }
        MarkerAssertions.lacks(all, SyntheticMarkers.STARTUP_VALUES);
        // The fragments the scrubber would leave if a value were cut before it: none either.
        assertThat(all).doesNotContain(PATIENT.substring(2)).doesNotContain(ACCESSION.substring(6));
    }

    /** A bare start, as {@code LoggingRedactionIT} starts: no configuration files, no web server, one bean. */
    private static void start(Class<?> configuration) {
        SpringApplication application = new SpringApplication(configuration);
        application.setWebApplicationType(WebApplicationType.NONE);
        application.setRegisterShutdownHook(false);
        ConfigurableApplicationContext context = application.run(
                "--spring.profiles.active=test", "--spring.config.name=" + ProfileFilesWithoutDotEnv.NO_CONFIG_FILES);
        context.close();
    }

    /** The failure and its causes, each once. */
    private static List<Throwable> chain(Throwable failure) {
        List<Throwable> chain = new ArrayList<>();
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Throwable link = failure; link != null && seen.add(link); link = link.getCause()) {
            chain.add(link);
        }
        return chain;
    }

    /** A bean whose creation throws what Spring's SQL exception translator would: the driver's message inside. */
    @Configuration(proxyBeanMethods = false)
    static class FailsWithAnSqlException {

        @Bean
        Object failingLoader() {
            SQLException driver = new SQLException(
                    SyntheticMarkers.compose("duplicate key value: ", SyntheticMarkers.STARTUP_VALUES)
                            .boundaryText(),
                    "23505");
            throw new UncategorizedSQLException("load", "SELECT code FROM patient", driver);
        }
    }

    /** A bean whose creation throws a type mismatch built like Spring's, with no {@code SQLException} behind it. */
    @Configuration(proxyBeanMethods = false)
    static class FailsWithATypeMismatch {

        @Bean
        Object failingMapper() {
            throw new TypeMismatchDataAccessException(SyntheticMarkers.compose(
                            "Type mismatch affecting row number 0 and column type 'varchar': ",
                            SyntheticMarkers.STARTUP_VALUES)
                    .boundaryText());
        }
    }
}
