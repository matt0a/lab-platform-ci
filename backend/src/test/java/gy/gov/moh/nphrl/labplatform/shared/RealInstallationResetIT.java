package gy.gov.moh.nphrl.labplatform.shared;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import gy.gov.moh.nphrl.labplatform.LabPlatformApplication;
import gy.gov.moh.nphrl.labplatform.SqlFixtures;
import gy.gov.moh.nphrl.labplatform.shared.internal.InstallationRefusedException;
import gy.gov.moh.nphrl.labplatform.shared.internal.InstallationRefusedException.Reason;
import gy.gov.moh.nphrl.labplatform.testsupport.IdentityModeArguments;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * An installation that says it is real never runs the data generator's reset (main-application plan, section 5d, unit
 * M4-C3b; the privacy review of unit M4-C3, note 2). Whole-application starts that ask for the generator and its reset,
 * on a database that is migrated already and holds one synthetic row:
 *
 * <ul>
 *   <li>with no profile, which states {@code real} and passes the installation's rule: the generator's own rule refuses
 *       it, before anything is deleted;
 *   <li>with {@code ci}, where a reset is allowed, stating {@code real}: the installation's rule refuses the
 *       contradiction, before the database is touched.
 * </ul>
 *
 * The row is synthetic on purpose: it is what a reset deletes. For the {@code ci} start, the planted fault of the step's
 * evidence shows that a reset let through deletes it (it then loads 180 days of data, so no case here does). For the
 * start with no profile that is not shown: the data generator holds its reset rule itself, so no fault outside it lets
 * that reset through. That case is held by the exact text of the refusal, and the rule by
 * {@code SyntheticSeedGatingTest}.
 *
 * <p>One case more (step M4.33d; Erratum 8, J107) holds the barrier behind both rules, where neither refuses: with
 * {@code ci} and nothing stated a reset is allowed, and a row flagged real stops it. It does not show a database whose
 * real rows were typed under {@code ci} and so are flagged synthetic (register item 176).
 */
@Testcontainers
@ExtendWith(OutputCaptureExtension.class)
class RealInstallationResetIT {

    private static final String JWT_SECRET = "fake-test-only-real-installation-reset-secret-0000";
    private static final String GENERATOR_PASSWORD = "fake-test-only-real-installation-password";
    private static final List<String> RESET =
            List.of("--labplatform.seed.enabled=true", "--labplatform.seed.reset=true");

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(DockerImageName.parse("postgres:17"))
            .withCommand("postgres", "-c", "fsync=off", "-c", "log_error_verbosity=terse");

    private static JdbcClient jdbc;

    private UUID patient;

    @BeforeAll
    static void aMigratedDatabase() {
        start("--spring.profiles.active=", IdentityModeArguments.OIDC_WITH_PLACEHOLDERS, List.of())
                .close();
        jdbc = JdbcClient.create(
                new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword()));
    }

    /** Each case has a row of its own, so a reset one case lets through does not decide the other. */
    @BeforeEach
    void oneSyntheticRow() {
        jdbc.sql("DELETE FROM patient WHERE patient_code = 'P-7F3K9Q'").update();
        patient = new SqlFixtures(jdbc).patient("P-7F3K9Q");
        assertThat(syntheticRows()).isEqualTo(1);
    }

    @Test
    void withNoProfileTheGeneratorRefusesAndNothingIsDeleted() {
        Throwable refused = catchThrowable(
                () -> start("--spring.profiles.active=", IdentityModeArguments.OIDC_WITH_PLACEHOLDERS, RESET)
                        .close());

        assertThat(syntheticRows()).as("the synthetic row").isEqualTo(1);
        assertThat(refused).isNotNull();
        assertThat(refused).rootCause().hasMessage("The synthetic seed runs only in the dev, demo or ci profile.");
    }

    @Test
    void withTheCiProfileTheContradictionIsRefusedAndNothingIsDeleted(CapturedOutput output) {
        int from = output.getAll().length();
        Throwable refused = catchThrowable(() -> start(
                        "--spring.profiles.active=ci",
                        List.of(
                                IdentityModeArguments.LOCAL,
                                "--labplatform.seed.user-password=" + GENERATOR_PASSWORD,
                                "--labplatform.data.installation=real"),
                        RESET)
                .close());

        assertThat(syntheticRows()).as("the synthetic row").isEqualTo(1);
        assertThat(refused).isNotNull();
        InstallationRefusedException expected = new InstallationRefusedException(Reason.SYNTHETIC_PROFILE_CONTRADICTED);
        assertThat(output.getAll().substring(from).lines().toList())
                .contains("APPLICATION FAILED TO START")
                .containsSequence("Description:", "", expected.description(), "", "Action:", "", expected.action());
    }

    /**
     * The start itself is refused by the generator's own check for real rows, and a real and a synthetic patient, each of
     * the case's own and stating its flag, are both still there. The rows are looked up by id and never printed: a failure
     * shows a count and two flags.
     */
    @Test
    void aRealRowStopsTheResetOfACiStart() {
        UUID real = patient("P-8G4KAR", false);
        UUID synthetic = patient("P-9H5MBT", true);
        try {
            Throwable refused = catchThrowable(() -> start(
                            "--spring.profiles.active=ci",
                            List.of(
                                    IdentityModeArguments.LOCAL,
                                    "--labplatform.seed.user-password=" + GENERATOR_PASSWORD),
                            RESET)
                    .close());

            assertThat(flags(real)).as("the real patient's flag").containsExactly(false);
            assertThat(flags(synthetic)).as("the synthetic patient's flag").containsExactly(true);
            assertThat(refused).as("the start was refused").isNotNull();
            // The generator's own exception as it is, no cause behind it: its check runs once the application is up.
            assertThat(refused)
                    .hasNoCause()
                    .hasMessage("The database holds rows that are not synthetic, so the synthetic seed refuses to write"
                            + " or delete anything.");
        } finally {
            // Neither row is left for the other cases: a real one would refuse a reset they must refuse themselves.
            jdbc.sql("DELETE FROM patient WHERE id IN (:real, :synthetic)")
                    .param("real", real)
                    .param("synthetic", synthetic)
                    .update();
        }
    }

    /** A patient whose flag is stated in its insert, never left to the column's default; returns its id. */
    private static UUID patient(String code, boolean synthetic) {
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO patient (id, patient_code, sex, age_band, region, created_at, is_synthetic)
                        VALUES (:id, :code, 'U', '25-34', 4, now(), :synthetic)
                        """)
                .param("id", id)
                .param("code", code)
                .param("synthetic", synthetic)
                .update();
        return id;
    }

    /** The flag of the patient {@code id}, or nothing if the row has gone. */
    private static List<Boolean> flags(UUID id) {
        return jdbc.sql("SELECT is_synthetic FROM patient WHERE id = :id")
                .param("id", id)
                .query(Boolean.class)
                .list();
    }

    private long syntheticRows() {
        return jdbc.sql("SELECT count(*) FROM patient WHERE id = :id AND is_synthetic")
                .param("id", patient)
                .query(Long.class)
                .single();
    }

    private static ConfigurableApplicationContext start(
            String profileArgument, List<String> identityMode, List<String> generator) {
        SpringApplication application = new SpringApplication(LabPlatformApplication.class);
        application.setRegisterShutdownHook(false);
        List<String> arguments = new ArrayList<>(List.of(
                profileArgument,
                "--spring.datasource.url=" + POSTGRES.getJdbcUrl(),
                "--spring.datasource.username=" + POSTGRES.getUsername(),
                "--spring.datasource.password=" + POSTGRES.getPassword(),
                "--spring.docker.compose.enabled=false",
                "--server.port=0",
                "--labplatform.jobs.worker.enabled=false",
                "--labplatform.security.jwt-secret=" + JWT_SECRET));
        arguments.addAll(identityMode);
        arguments.addAll(generator);
        return application.run(arguments.toArray(String[]::new));
    }
}
