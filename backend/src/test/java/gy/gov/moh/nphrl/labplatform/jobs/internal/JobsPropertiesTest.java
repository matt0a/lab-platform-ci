package gy.gov.moh.nphrl.labplatform.jobs.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.BindException;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * The job queue's settings (plans M2.5, M2.6), bound the way Spring Boot binds them at startup: the defaults (a
 * 5-minute lease, 5 attempts, batches of 10), values in both the duration and the plain form, and the refusals (a zero
 * or negative lease, fewer than 1 attempt, a batch of fewer than 1), whose messages never repeat the value. M2.7 adds
 * the polling and purge settings: a 2-second interval, the worker on, 7 and 30 days, a daily purge at 03:30; refused are
 * a zero or negative interval or done-row period, a failed-row period shorter than the done-row period (Amendment 15)
 * and a purge cron that is neither {@code -} nor valid. Amendment 18 adds the longest keeping time: exactly 90 days is
 * accepted for either period, anything longer (to the nanosecond) is refused with its own text, in a fixed order of the
 * checks. The record still accepts {@code -}; whether a start may use it is {@code PurgeSwitchGuardTest}'s.
 */
class JobsPropertiesTest {

    @Test
    void theDefaultsAreAFiveMinuteLeaseAndFiveAttempts() {
        JobsProperties properties = bind(Map.of());

        assertThat(properties.lease()).isEqualTo(Duration.ofMinutes(5));
        assertThat(properties.maxAttempts()).isEqualTo(5);
        assertThat(properties.batchSize()).isEqualTo(10);
    }

    @Test
    void setValuesAreBound() {
        JobsProperties properties = bind(Map.of("labplatform.jobs.lease", "90s", "labplatform.jobs.max-attempts", "3"));

        assertThat(properties.lease()).isEqualTo(Duration.ofSeconds(90));
        assertThat(properties.maxAttempts()).isEqualTo(3);
        assertThat(bind(Map.of("labplatform.jobs.lease", "PT1M")).lease()).isEqualTo(Duration.ofMinutes(1));
        assertThat(bind(Map.of("labplatform.jobs.max-attempts", "1")).maxAttempts())
                .isOne();
        assertThat(bind(Map.of("labplatform.jobs.batch-size", "25")).batchSize())
                .isEqualTo(25);
        assertThat(bind(Map.of("labplatform.jobs.batch-size", "1")).batchSize()).isOne();
    }

    @Test
    void aBatchOfFewerThanOneStopsStartup() {
        for (String size : new String[] {"0", "-1"}) {
            assertThatThrownBy(() -> bind(Map.of("labplatform.jobs.batch-size", size)))
                    .as(size)
                    .isInstanceOf(BindException.class)
                    .rootCause()
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage(JobsProperties.INVALID_BATCH_SIZE);
        }
    }

    @Test
    void aZeroOrNegativeLeaseStopsStartup() {
        for (String lease : new String[] {"0s", "PT0S", "-1s", "-PT5M"}) {
            assertThatThrownBy(() -> bind(Map.of("labplatform.jobs.lease", lease)))
                    .as(lease)
                    .isInstanceOf(BindException.class)
                    .rootCause()
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage(JobsProperties.INVALID_LEASE);
        }
    }

    @Test
    void fewerThanOneAttemptStopsStartup() {
        for (String attempts : new String[] {"0", "-1"}) {
            assertThatThrownBy(() -> bind(Map.of("labplatform.jobs.max-attempts", attempts)))
                    .as(attempts)
                    .isInstanceOf(BindException.class)
                    .rootCause()
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage(JobsProperties.INVALID_MAX_ATTEMPTS);
        }
    }

    @Test
    void theRecordRefusesTheSameValuesWhenBuiltDirectly() {
        assertThat(new JobsProperties(null, 5, 10).lease()).isEqualTo(Duration.ofMinutes(5));
        assertThatThrownBy(() -> new JobsProperties(Duration.ZERO, 5, 10))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage(JobsProperties.INVALID_LEASE);
        assertThatThrownBy(() -> new JobsProperties(Duration.ofSeconds(-1), 5, 10))
                .hasMessage(JobsProperties.INVALID_LEASE);
        assertThatThrownBy(() -> new JobsProperties(Duration.ofMinutes(5), 0, 10))
                .hasMessage(JobsProperties.INVALID_MAX_ATTEMPTS);
        assertThatThrownBy(() -> new JobsProperties(Duration.ofMinutes(5), 5, 0))
                .hasMessage(JobsProperties.INVALID_BATCH_SIZE);
    }

    // ---- polling and maintenance (plan M2.7, Amendment 15) ----

    @Test
    void thePollingAndPurgeDefaultsAreTwoSecondsTheWorkerOnSevenAndThirtyDaysAndOnceADay() {
        JobsProperties properties = bind(Map.of());

        assertThat(properties.pollInterval()).isEqualTo(Duration.ofSeconds(2));
        assertThat(properties.worker().enabled()).isTrue();
        assertThat(properties.purgeDoneAfter()).isEqualTo(Duration.ofDays(7));
        assertThat(properties.purgeFailedAfter()).isEqualTo(Duration.ofDays(30));
        assertThat(properties.purgeCron()).isEqualTo("0 30 3 * * *");
        // The three-setting constructor of the tests of M2.5 and M2.6 gives the same defaults.
        assertThat(new JobsProperties(Duration.ofMinutes(5), 5, 10)).isEqualTo(properties);
    }

    @Test
    void thePollingAndPurgeSettingsAreBound() {
        JobsProperties properties = bind(Map.of(
                "labplatform.jobs.poll-interval", "500ms",
                "labplatform.jobs.worker.enabled", "false",
                "labplatform.jobs.purge-done-after", "1d",
                "labplatform.jobs.purge-failed-after", "P2D",
                "labplatform.jobs.purge-cron", "0 0 4 * * *"));

        assertThat(properties.pollInterval()).isEqualTo(Duration.ofMillis(500));
        assertThat(properties.worker().enabled()).isFalse();
        assertThat(properties.purgeDoneAfter()).isEqualTo(Duration.ofDays(1));
        assertThat(properties.purgeFailedAfter()).isEqualTo(Duration.ofDays(2));
        assertThat(properties.purgeCron()).isEqualTo("0 0 4 * * *");
        assertThat(bind(Map.of("labplatform.jobs.poll-interval", "PT1S")).pollInterval())
                .isEqualTo(Duration.ofSeconds(1));
        assertThat(bind(Map.of("labplatform.jobs.worker.enabled", "true"))
                        .worker()
                        .enabled())
                .isTrue();
        assertThat(bind(Map.of("labplatform.jobs.purge-cron", "-")).purgeCron())
                .as("switched off, as labplatform.events.recovery-cron")
                .isEqualTo("-");
        // A failed-row period equal to the done-row period is allowed.
        assertThat(bind(Map.of("labplatform.jobs.purge-failed-after", "P7D")).purgeFailedAfter())
                .isEqualTo(Duration.ofDays(7));
    }

    @Test
    void aZeroOrNegativePollIntervalStopsStartup() {
        for (String interval : new String[] {"0s", "PT0S", "0", "-1s", "-PT2S"}) {
            assertThatThrownBy(() -> bind(Map.of("labplatform.jobs.poll-interval", interval)))
                    .as(interval)
                    .isInstanceOf(BindException.class)
                    .rootCause()
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage(JobsProperties.INVALID_POLL_INTERVAL);
        }
    }

    @Test
    void aZeroOrNegativeDoneRowPeriodStopsStartup() {
        for (String period : new String[] {"0s", "P0D", "-1d", "-P7D"}) {
            assertThatThrownBy(() -> bind(Map.of("labplatform.jobs.purge-done-after", period)))
                    .as(period)
                    .isInstanceOf(BindException.class)
                    .rootCause()
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage(JobsProperties.INVALID_PURGE_DONE_AFTER);
        }
    }

    /** Amendment 15: a failed job is kept at least as long as a finished one. */
    @Test
    void aFailedRowPeriodShorterThanTheDoneRowPeriodStopsStartup() {
        for (Map<String, String> values : List.of(
                Map.of("labplatform.jobs.purge-failed-after", "P6D"),
                Map.of("labplatform.jobs.purge-failed-after", "PT167H59M59S"),
                Map.of("labplatform.jobs.purge-failed-after", "0s"),
                Map.of("labplatform.jobs.purge-failed-after", "-P30D"),
                Map.of("labplatform.jobs.purge-done-after", "P31D"),
                Map.of("labplatform.jobs.purge-done-after", "P2D", "labplatform.jobs.purge-failed-after", "P1D"))) {
            assertThatThrownBy(() -> bind(values))
                    .as(values.toString())
                    .isInstanceOf(BindException.class)
                    .rootCause()
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage(JobsProperties.INVALID_PURGE_FAILED_AFTER);
        }
    }

    @Test
    void aPurgeCronThatIsNeitherOffNorValidStopsStartup() {
        for (String cron : new String[] {"--", "every day", "0 30 3 * *", "0 61 3 * * *"}) {
            assertThatThrownBy(() -> bind(Map.of("labplatform.jobs.purge-cron", cron)))
                    .as("[%s]", cron)
                    .isInstanceOf(BindException.class)
                    .rootCause()
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage(JobsProperties.INVALID_PURGE_CRON);
        }
    }

    @Test
    void theRecordRefusesThePollingAndPurgeValuesWhenBuiltDirectly() {
        Duration lease = Duration.ofMinutes(5);
        JobsProperties.Worker on = new JobsProperties.Worker(true);
        Duration week = Duration.ofDays(7);
        Duration month = Duration.ofDays(30);
        String cron = JobsProperties.DEFAULT_PURGE_CRON;

        assertThatThrownBy(() -> new JobsProperties(lease, 5, 10, Duration.ZERO, on, week, month, cron))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage(JobsProperties.INVALID_POLL_INTERVAL);
        assertThatThrownBy(() -> new JobsProperties(lease, 5, 10, Duration.ofSeconds(-1), on, week, month, cron))
                .hasMessage(JobsProperties.INVALID_POLL_INTERVAL);
        assertThatThrownBy(() -> new JobsProperties(lease, 5, 10, null, on, Duration.ZERO, month, cron))
                .hasMessage(JobsProperties.INVALID_PURGE_DONE_AFTER);
        assertThatThrownBy(() -> new JobsProperties(lease, 5, 10, null, on, week, Duration.ofDays(6), cron))
                .hasMessage(JobsProperties.INVALID_PURGE_FAILED_AFTER);
        assertThatThrownBy(() -> new JobsProperties(lease, 5, 10, null, on, week, month, "not a cron"))
                .hasMessage(JobsProperties.INVALID_PURGE_CRON);
        JobsProperties defaults = new JobsProperties(lease, 5, 10, null, null, null, null, null);
        assertThat(defaults.pollInterval()).isEqualTo(Duration.ofSeconds(2));
        assertThat(defaults.worker()).isEqualTo(on);
        assertThat(defaults.purgeDoneAfter()).isEqualTo(week);
        assertThat(defaults.purgeFailedAfter()).isEqualTo(month);
        assertThat(defaults.purgeCron()).isEqualTo(cron);
    }

    /**
     * The two schedules read these settings, and their placeholders fall back to the same defaults as the record, so a
     * start without the settings (and {@code ENVIRONMENT.md}) agrees with the bound values.
     */
    @Test
    void theSchedulesReadTheSettingsWithTheRecordsDefaults() throws NoSuchMethodException {
        Scheduled poll = JobPoller.class.getDeclaredMethod("poll").getAnnotation(Scheduled.class);
        assertThat(poll.fixedDelayString()).isEqualTo("${labplatform.jobs.poll-interval:PT2S}");
        assertThat(Duration.parse("PT2S")).isEqualTo(bind(Map.of()).pollInterval());

        Scheduled purge = JobMaintenance.class.getDeclaredMethod("scheduled").getAnnotation(Scheduled.class);
        assertThat(purge.cron()).isEqualTo("${labplatform.jobs.purge-cron:0 30 3 * * *}");
        assertThat(purge.zone()).isEqualTo("America/Guyana");
        assertThat(bind(Map.of()).purgeCron()).isEqualTo("0 30 3 * * *");
    }

    /** No refusal repeats the value it refused (the messages are constants; this pins that none holds a value). */
    @Test
    void theRefusalsOfM27NameTheSettingOnly() {
        assertThat(List.of(
                        JobsProperties.INVALID_POLL_INTERVAL,
                        JobsProperties.INVALID_PURGE_DONE_AFTER,
                        JobsProperties.INVALID_PURGE_FAILED_AFTER,
                        JobsProperties.INVALID_PURGE_CRON))
                .allSatisfy(message ->
                        assertThat(message).startsWith("labplatform.jobs.").doesNotContainPattern("\\d"));
    }

    // ---- the longest keeping time (Amendment 18, D214) ----

    private static final String DONE_AFTER = "labplatform.jobs.purge-done-after";
    private static final String FAILED_AFTER = "labplatform.jobs.purge-failed-after";

    @Test
    void exactlyNinetyDaysIsAccepted() {
        JobsProperties both = bind(Map.of(DONE_AFTER, "P90D", FAILED_AFTER, "P90D"));
        assertThat(both.purgeDoneAfter()).isEqualTo(Duration.ofDays(90));
        assertThat(both.purgeFailedAfter()).isEqualTo(Duration.ofDays(90));
        assertThat(bind(Map.of(FAILED_AFTER, "P90D")).purgeFailedAfter()).isEqualTo(Duration.ofDays(90));
        for (String ninety : new String[] {"90d", "PT2160H"}) {
            assertThat(bind(Map.of(DONE_AFTER, ninety, FAILED_AFTER, ninety)).purgeDoneAfter())
                    .as(ninety)
                    .isEqualTo(Duration.ofDays(90));
            assertThat(bind(Map.of(FAILED_AFTER, ninety)).purgeFailedAfter())
                    .as(ninety)
                    .isEqualTo(Duration.ofDays(90));
        }
    }

    @Test
    void aDoneRowPeriodOverNinetyDaysStopsStartup() {
        for (Map<String, String> values : List.of(
                Map.of(DONE_AFTER, "P90DT0.000000001S"),
                Map.of(DONE_AFTER, "PT2160H0.000000001S"),
                Map.of(DONE_AFTER, "P91D"),
                Map.of(DONE_AFTER, "91d"),
                Map.of(DONE_AFTER, "P3650D"),
                Map.of(DONE_AFTER, "P91D", FAILED_AFTER, "P100D"))) {
            assertRefused(values, JobsProperties.INVALID_PURGE_DONE_AFTER_TOO_LONG);
        }
    }

    /**
     * The order of the checks: the done-row period's limit comes before the "not shorter" rule, so done {@code P91D}
     * with failed {@code P30D} (written out, and the failed-row default of 30 days) gets the too-long text.
     */
    @Test
    void aDoneRowPeriodOverNinetyDaysIsReportedBeforeAShorterFailedRowPeriod() {
        String tooLong = JobsProperties.INVALID_PURGE_DONE_AFTER_TOO_LONG;
        assertRefused(Map.of(DONE_AFTER, "P91D", FAILED_AFTER, "P30D"), tooLong);
        assertRefused(Map.of(DONE_AFTER, "P91D"), tooLong);
    }

    @Test
    void aFailedRowPeriodOverNinetyDaysStopsStartup() {
        for (String period : new String[] {"P90DT0.000000001S", "P91D", "P3650D"}) {
            assertRefused(Map.of(FAILED_AFTER, period), JobsProperties.INVALID_PURGE_FAILED_AFTER_TOO_LONG);
        }
    }

    @Test
    void theNotShorterRuleIsKeptBesideTheLimit() {
        assertRefused(Map.of(DONE_AFTER, "P90D", FAILED_AFTER, "P89D"), JobsProperties.INVALID_PURGE_FAILED_AFTER);
        assertThat(bind(Map.of(DONE_AFTER, "P90D", FAILED_AFTER, "P90D")).purgeFailedAfter())
                .isEqualTo(Duration.ofDays(90));
    }

    @Test
    void theRecordAppliesTheLimitWhenBuiltDirectly() {
        Duration lease = Duration.ofMinutes(5);
        Duration ninety = Duration.ofDays(90);
        Duration overNinety = Duration.ofDays(90).plusNanos(1);

        JobsProperties atTheLimit = new JobsProperties(lease, 5, 10, null, null, ninety, ninety, null);
        assertThat(atTheLimit.purgeDoneAfter()).isEqualTo(ninety);
        assertThat(atTheLimit.purgeFailedAfter()).isEqualTo(ninety);
        assertThat(new JobsProperties(lease, 5, 10, null, null, null, ninety, null).purgeFailedAfter())
                .isEqualTo(ninety);
        assertThatThrownBy(() -> new JobsProperties(lease, 5, 10, null, null, overNinety, overNinety, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage(JobsProperties.INVALID_PURGE_DONE_AFTER_TOO_LONG);
        assertThatThrownBy(() -> new JobsProperties(lease, 5, 10, null, null, null, overNinety, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage(JobsProperties.INVALID_PURGE_FAILED_AFTER_TOO_LONG);
    }

    /** The two new texts name the setting and the limit, a constant of the code, never the refused value. */
    @Test
    void theLimitsTextsNameTheSettingAndTheLimitOnly() {
        assertThat(JobsProperties.INVALID_PURGE_DONE_AFTER_TOO_LONG)
                .isEqualTo("labplatform.jobs.purge-done-after must not be longer than 90 days.");
        assertThat(JobsProperties.INVALID_PURGE_FAILED_AFTER_TOO_LONG)
                .isEqualTo("labplatform.jobs.purge-failed-after must not be longer than 90 days.");
        assertThat(List.of(
                        JobsProperties.INVALID_PURGE_DONE_AFTER_TOO_LONG,
                        JobsProperties.INVALID_PURGE_FAILED_AFTER_TOO_LONG))
                .allSatisfy(message -> assertThat(message)
                        .startsWith("labplatform.jobs.")
                        .doesNotContain("91")
                        .doesNotContain("3650")
                        .doesNotContain("0.000000001")
                        .doesNotContain("2160"));
        assertThat(JobsProperties.LONGEST_KEPT).isEqualTo(Duration.ofDays(90));
    }

    /** The binding fails with exactly {@code message} as the record's refusal. */
    private static void assertRefused(Map<String, String> values, String message) {
        assertThatThrownBy(() -> bind(values))
                .as(values.toString())
                .isInstanceOf(BindException.class)
                .rootCause()
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage(message);
    }

    private static JobsProperties bind(Map<String, String> values) {
        return new Binder(new MapConfigurationPropertySource(values))
                .bindOrCreate("labplatform.jobs", JobsProperties.class);
    }
}
