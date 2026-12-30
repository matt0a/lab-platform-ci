package gy.gov.moh.nphrl.labplatform.analytics.internal;

import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Test-only access to the analytics fixtures for the PDF summary's integration tests in {@code exports} (plan S3.10):
 * the real rollup recompute of one key (as the listener runs it after a save), and Microbiology cultures written as
 * result entry stores them ({@link MicroCultureFixtures}). Test code only; production code never sees it.
 *
 * <p>Synthetic only: coded patients, standard organism and phenotype vocabulary, illustrative facility codes.
 */
public final class SummaryTestFixtures {

    private SummaryTestFixtures() {}

    /** Recomputes the daily rollup of one department, test and Guyana day, in the system scope. */
    public static void recompute(ApplicationContext context, UUID department, UUID test, LocalDate day) {
        RollupService rollups = context.getBean(RollupService.class);
        AccessContextHolder.runInSystemScope("pdf-summary-test", () -> rollups.recompute(department, test, day));
    }

    /** A new coded patient; returns its id. */
    public static UUID patient(JdbcClient jdbc, UUID cultureTest, UUID enteredBy) {
        return new MicroCultureFixtures(jdbc, cultureTest, enteredBy).patient(MetricsApiSupport.patientCode());
    }

    /**
     * One culture of {@code patient} at {@code facility} (a facility code), with at most one isolate.
     *
     * @param organism the isolate's organism code, or null for no isolate
     * @return the result id
     */
    public static UUID culture(
            JdbcClient jdbc,
            UUID cultureTest,
            UUID enteredBy,
            UUID patient,
            Instant receivedAt,
            String facility,
            String specimen,
            String category,
            String organism,
            boolean screenComplete,
            String... phenotypes) {
        return culture(
                jdbc,
                cultureTest,
                enteredBy,
                patient,
                receivedAt,
                facility,
                specimen,
                category,
                organism,
                screenComplete,
                Map.of(),
                phenotypes);
    }

    /**
     * The culture above with the isolate's susceptibility letters (S3b.13 U6c), antibiotic code to S, I or R, written
     * into the attributes and into {@code ast_test} and {@code ast_result} as result entry stores them.
     */
    public static UUID culture(
            JdbcClient jdbc,
            UUID cultureTest,
            UUID enteredBy,
            UUID patient,
            Instant receivedAt,
            String facility,
            String specimen,
            String category,
            String organism,
            boolean screenComplete,
            Map<String, String> letters,
            String... phenotypes) {
        MicroCultureFixtures fixtures = new MicroCultureFixtures(jdbc, cultureTest, enteredBy);
        MicroCultureFixtures.Isolate[] isolates = organism == null
                ? new MicroCultureFixtures.Isolate[0]
                : new MicroCultureFixtures.Isolate[] {
                    new MicroCultureFixtures.Isolate(organism, screenComplete, List.of(phenotypes), letters)
                };
        return fixtures.culture(
                MetricsApiSupport.accessionNo(), receivedAt, patient, facility, specimen, category, isolates);
    }
}
