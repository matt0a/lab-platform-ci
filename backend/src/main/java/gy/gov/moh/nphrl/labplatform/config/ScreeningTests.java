package gy.gov.moh.nphrl.labplatform.config;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * The screening tests as the current release gives them (main-application plan, stage 6, step M6.6):
 * the {@code screen_test} rows, which the startup config loader keeps in step with the releases of
 * {@code config/reference/screening-tests.json}. Part of the config module's public API.
 *
 * <p>A screening test is a test a susceptibility card carries, with a positive or negative result, recorded as a test of
 * its own. Reference data, not department-owned, and no patient data. Answers come from the database (5e (d)), so only
 * a committed load changes them; a retired test is still answered, with {@code active} false. Nothing here names an
 * antibiotic as a choice, ranks antibiotics or gives advice (D51, D71, D73, D75).
 *
 * <p>Call inside a transaction or not at all: the implementation opens its own read-only one.
 */
public interface ScreeningTests {

    /** Every screening test, active and retired, in the release's order; empty before any release is stored. */
    List<ScreeningTest> list();

    /** The screening test with this code, active or retired; empty for an unknown code. */
    Optional<ScreeningTest> find(String code);

    /** How a screening test's result is read: positive or negative, the only kind (5e, M6.6). */
    enum ResultKind {
        POS_NEG
    }

    /**
     * One screening test.
     *
     * @param relatesToMarker the resistance marker code the test relates to, as a fact about the test; null when none
     * @param active false once a release has retired it
     */
    record ScreeningTest(String code, String name, ResultKind resultKind, String relatesToMarker, boolean active) {

        public ScreeningTest {
            Objects.requireNonNull(code, "code");
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(resultKind, "resultKind");
        }
    }
}
