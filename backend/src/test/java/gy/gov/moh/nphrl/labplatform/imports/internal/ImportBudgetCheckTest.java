package gy.gov.moh.nphrl.labplatform.imports.internal;

import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.identity.RequestAdmission;
import java.time.Duration;
import java.util.Optional;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.LazyInitializationBeanFactoryPostProcessor;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/**
 * The start rule tying the upload's deadline to the session's budget (main-application plan 5c, step S5.10s, Erratum 6's
 * E177a): {@code labplatform.imports.request-deadline} is below {@code labplatform.session.request-budget}, or the start
 * fails with one fixed text that holds neither value. The start itself, with the import's settings bound and the budget
 * answered by a stand-in for {@link RequestAdmission}; that the real one answers the bound budget is
 * {@code RequestAdmissionReaderTest}'s.
 *
 * <p>Planted fault (E177a): the rule left out turns the refused cases red (the context starts).
 */
class ImportBudgetCheckTest {

    @ParameterizedTest
    @CsvSource({"PT50S, PT60S", "PT55S, PT60S"})
    void aDeadlineBelowTheBudgetStarts(String deadline, String budget) {
        start(deadline, budget).run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).hasSingleBean(ImportBudgetCheck.class);
        });
    }

    @ParameterizedTest
    @CsvSource({"PT50S, PT50S", "PT50S, PT45S"})
    void aDeadlineNotBelowTheBudgetStopsTheStartWithTheFixedTextAndNeitherValue(String deadline, String budget) {
        start(deadline, budget).run(context -> {
            assertThat(context).hasFailed();
            Throwable failure = context.getStartupFailure();
            assertThat(failure)
                    .rootCause()
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessage(
                            "labplatform.imports.request-deadline must be below labplatform.session.request-budget.");
            for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
                assertThat(String.valueOf(cause.getMessage()))
                        .as("the failure's messages")
                        .doesNotContain(deadline)
                        .doesNotContain(budget);
            }
        });
    }

    /** Amendment 21's rule: nothing depends on the check, so a lazy start would otherwise never run it. */
    @ParameterizedTest
    @CsvSource("PT50S, PT45S")
    void aLazyStartIsStoppedToo(String deadline, String budget) {
        start(deadline, budget)
                .withInitializer(context ->
                        context.addBeanFactoryPostProcessor(new LazyInitializationBeanFactoryPostProcessor()))
                .run(context -> assertThat(context).hasFailed());
    }

    private static ApplicationContextRunner start(String deadline, String budget) {
        return new ApplicationContextRunner()
                .withUserConfiguration(ImportsConfiguration.class, ImportBudgetCheck.class)
                .withBean(RequestAdmission.class, () -> new BudgetOnly(Duration.parse(budget)))
                .withPropertyValues("labplatform.imports.request-deadline=" + deadline);
    }

    /** The budget alone; no request is ever admitted here. */
    private record BudgetOnly(Duration requestBudget) implements RequestAdmission {

        @Override
        public Optional<Duration> sinceAdmission() {
            return Optional.empty();
        }
    }
}
