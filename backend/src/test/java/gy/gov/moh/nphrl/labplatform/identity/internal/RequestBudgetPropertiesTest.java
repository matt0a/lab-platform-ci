package gy.gov.moh.nphrl.labplatform.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import gy.gov.moh.nphrl.labplatform.shared.BoundedLockWaits;
import gy.gov.moh.nphrl.labplatform.shared.EntryProperties;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

/**
 * The request budget's start rule (main-application plan M3.11a, section 5a (c), "The budget"): at least the longest
 * lock wait of a request ({@code labplatform.entry.lock-timeout}, {@code labplatform.qc.lock-timeout}) plus 15 seconds.
 * The rule itself, and a real start of the check with the settings bound.
 */
class RequestBudgetPropertiesTest {

    private static final Duration THIRTY = Duration.ofSeconds(30);

    private final ApplicationContextRunner contexts =
            new ApplicationContextRunner().withUserConfiguration(BudgetOnly.class);

    @Test
    void theDefaultBudgetIsSixtySecondsAndPassesTheDefaultLockWaits() {
        contexts.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(RequestBudgetProperties.class).requestBudget())
                    .isEqualTo(Duration.ofSeconds(60));
        });
    }

    @Test
    void aBudgetBelowTheLongestLockWaitPlusFifteenSecondsFailsTheStart() {
        contexts.withPropertyValues("labplatform.session.request-budget=PT44S").run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure()).rootCause().hasMessage(RequestBudgetCheck.TOO_SHORT);
        });
        contexts.withPropertyValues("labplatform.session.request-budget=PT60S", "labplatform.qc.lock-timeout=PT50S")
                .run(context -> assertThat(context).hasFailed());
        contexts.withPropertyValues("labplatform.session.request-budget=PT60S", "labplatform.entry.lock-timeout=PT46S")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void theRuleAcceptsExactlyTheLongestWaitPlusFifteenSeconds() {
        assertThatCode(() -> RequestBudgetCheck.check(Duration.ofSeconds(45), THIRTY, THIRTY))
                .doesNotThrowAnyException();
        assertThatThrownBy(() -> RequestBudgetCheck.check(Duration.ofSeconds(45).minusMillis(1), THIRTY, THIRTY))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage(RequestBudgetCheck.TOO_SHORT);
        assertThatThrownBy(() -> RequestBudgetCheck.check(
                        Duration.ofSeconds(60), Duration.ofSeconds(10), Duration.ofSeconds(46)))
                .as("the QC wait counts as much as the entry wait")
                .isInstanceOf(IllegalStateException.class);
    }

    /**
     * Errata G4 item 4, with the QC property unset: a boundary pair at exactly the shared default plus 15 seconds. The
     * entry wait is set short ({@code PT1S}) so the QC wait is the longer one. Trace: the constructor parses the
     * placeholder's default ({@code BoundedLockWaits.QC_LOCK_TIMEOUT_DEFAULT}) and {@code check} compares the budget with
     * it plus the margin, so the pair measures exactly the default the check uses.
     */
    @Test
    void withTheQcSettingUnsetTheSharedDefaultPlusFifteenSecondsIsTheBoundary() {
        Duration atTheBoundary =
                Duration.parse(BoundedLockWaits.QC_LOCK_TIMEOUT_DEFAULT).plus(RequestBudgetCheck.MARGIN);
        contexts.withPropertyValues(
                        "labplatform.entry.lock-timeout=PT1S", "labplatform.session.request-budget=" + atTheBoundary)
                .run(context -> assertThat(context).hasNotFailed());
        contexts.withPropertyValues(
                        "labplatform.entry.lock-timeout=PT1S",
                        "labplatform.session.request-budget=" + atTheBoundary.minusMillis(1))
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure()).rootCause().hasMessage(RequestBudgetCheck.TOO_SHORT);
                });
        assertThat(Duration.parse(BoundedLockWaits.QC_LOCK_TIMEOUT_DEFAULT))
                .as("the shared constant is QC's default (QcProperties takes it from there)")
                .isEqualTo(THIRTY);
    }

    /** Errata G4 item 4: with {@code labplatform.qc.lock-timeout=PT45S}, 60 seconds starts and 59 seconds fails. */
    @Test
    void anExplicitQcLockWaitMovesTheBoundary() {
        contexts.withPropertyValues("labplatform.qc.lock-timeout=PT45S", "labplatform.session.request-budget=PT60S")
                .run(context -> assertThat(context).hasNotFailed());
        contexts.withPropertyValues("labplatform.qc.lock-timeout=PT45S", "labplatform.session.request-budget=PT59S")
                .run(context -> assertThat(context).hasFailed());
    }

    /** A zero or negative budget is refused by the record itself, with its fixed text naming the setting only. */
    @Test
    void aBudgetThatIsNotPositiveIsRefused() {
        for (String value : new String[] {"PT0S", "-PT60S"}) {
            contexts.withPropertyValues("labplatform.session.request-budget=" + value)
                    .run(context -> {
                        assertThat(context).hasFailed();
                        assertThat(context.getStartupFailure())
                                .rootCause()
                                .hasMessage(RequestBudgetProperties.NOT_POSITIVE);
                    });
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties({RequestBudgetProperties.class, EntryProperties.class})
    @Import(RequestBudgetCheck.class)
    static class BudgetOnly {}
}
