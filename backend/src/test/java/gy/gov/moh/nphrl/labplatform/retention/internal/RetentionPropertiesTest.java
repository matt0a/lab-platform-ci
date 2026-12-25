package gy.gov.moh.nphrl.labplatform.retention.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import gy.gov.moh.nphrl.labplatform.shared.RetentionPeriod;
import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.lang.reflect.RecordComponent;
import java.time.Period;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * {@link RetentionProperties} (main-application plan, section 5d, part (g); step M4.16a), without a context: each
 * default (an assumption to confirm, S4-Q1) and each limit, every refusal with its fixed text and never the value, and
 * {@link RetentionProperties#periodFor} for each bound name and for any other. Also the schedule's wiring on
 * {@link RetentionJob}: the placeholder, the default and the zone.
 */
class RetentionPropertiesTest {

    /** Shaped so that a refusal repeating it would be noticed. */
    private static final String MARKED = "P91D";

    @Test
    void theDefaultsAreThePlansAssumptions() {
        RetentionProperties defaults = new RetentionProperties(null, null, null);

        assertThat(defaults.cron()).isEqualTo("0 45 3 * * *");
        assertThat(defaults.projectionAcks()).isEqualTo("P7D");
        assertThat(defaults.importStaging()).isEqualTo("P30D");
        assertThat(defaults.switchedOff()).isFalse();
    }

    /**
     * The binding defaults are the same texts, on the canonical constructor's parameters Spring Boot binds
     * ({@code @DefaultValue} targets parameters, so on a record component it lands on that constructor's parameter, not
     * on the component).
     */
    @Test
    void theBindingDefaultsAreOnTheComponents() throws NoSuchMethodException {
        assertThat(RetentionProperties.class
                        .getAnnotation(ConfigurationProperties.class)
                        .value())
                .isEqualTo("labplatform.retention");
        Map<String, String> defaults = Map.of(
                "cron", RetentionProperties.DEFAULT_CRON,
                "projectionAcks", RetentionProperties.DEFAULT_PROJECTION_ACKS,
                "importStaging", RetentionProperties.DEFAULT_IMPORT_STAGING);
        RecordComponent[] components = RetentionProperties.class.getRecordComponents();
        assertThat(components).hasSize(3);
        Parameter[] parameters = RetentionProperties.class
                .getDeclaredConstructor(
                        Arrays.stream(components).map(RecordComponent::getType).toArray(Class<?>[]::new))
                .getParameters();
        for (int i = 0; i < components.length; i++) {
            String name = components[i].getName();
            DefaultValue value = parameters[i].getAnnotation(DefaultValue.class);
            assertThat(value).as(name).isNotNull();
            assertThat(value.value()).as(name).containsExactly(defaults.get(name));
            assertThat(components[i].getType())
                    .as("plain texts (round 5, suggestion 8)")
                    .isEqualTo(String.class);
        }
    }

    @Test
    void periodForGivesEachBoundNameItsPeriodAndNothingElse() {
        RetentionProperties properties = new RetentionProperties(null, "P10D", "P1M");

        assertThat(properties.periodFor(RetentionProperties.PROJECTION_ACKS))
                .contains(RetentionPeriod.of(Period.ofDays(10)));
        assertThat(properties.periodFor(RetentionProperties.IMPORT_STAGING))
                .contains(RetentionPeriod.of(Period.ofMonths(1)));
        assertThat(RetentionProperties.PROJECTION_ACKS).isEqualTo("projection-acks");
        assertThat(RetentionProperties.IMPORT_STAGING).isEqualTo("import-staging");
        assertThat(properties.periodFor("planted-target")).isEmpty();
        assertThat(properties.periodFor("Projection-Acks")).isEmpty();
        assertThat(properties.periodFor(null)).isEmpty();
    }

    @Test
    void eachDaySettingAcceptsItsLimitsAndThePeriodsBetween() {
        for (String value : List.of("P1D", "P7D", "P30D", "P90D", "P1M", "P2M", "P12W")) {
            RetentionProperties properties = new RetentionProperties(null, value, value);

            assertThat(properties.periodFor(RetentionProperties.PROJECTION_ACKS))
                    .as(value)
                    .contains(RetentionPeriod.parse(value));
            assertThat(properties.periodFor(RetentionProperties.IMPORT_STAGING))
                    .as(value)
                    .contains(RetentionPeriod.parse(value));
        }
    }

    @Test
    void eachDaySettingRefusesOutsideItsLimitsWithItsOwnTextAndNoValue() {
        List<String> refused = List.of(MARKED, "P3M", "P1Y", "keep", "P0D", "-P7D", "PT12H", "seven days", "");
        for (String value : refused) {
            assertRefused(
                    () -> new RetentionProperties(null, value, null),
                    RetentionProperties.INVALID_PROJECTION_ACKS,
                    value);
            assertRefused(
                    () -> new RetentionProperties(null, null, value),
                    RetentionProperties.INVALID_IMPORT_STAGING,
                    value);
        }
    }

    @Test
    void theCronIsDashOrAValidExpression() {
        assertThat(new RetentionProperties("-", null, null).switchedOff()).isTrue();
        assertThat(new RetentionProperties("0 0 0 29 2 *", null, null).switchedOff())
                .isFalse();
        for (String value : List.of("never", "0 45 3 * *", "61 0 0 * * *", "")) {
            assertRefused(() -> new RetentionProperties(value, null, null), RetentionProperties.INVALID_CRON, value);
        }
    }

    /** The refusals are constants of the record, so Spring Boot's report prints them and no value. */
    @Test
    void everyRefusalTextIsAConstantThatNamesItsSettingAndNoValue() {
        for (String text : List.of(
                RetentionProperties.INVALID_CRON,
                RetentionProperties.INVALID_PROJECTION_ACKS,
                RetentionProperties.INVALID_IMPORT_STAGING)) {
            assertThat(text).startsWith("labplatform.retention.").doesNotContain(MARKED);
        }
    }

    /** The schedule: the setting's placeholder with the record's default, read in Guyana time. */
    @Test
    void theJobRunsOnTheSettingInGuyanaTime() throws NoSuchMethodException {
        Method scheduled = RetentionJob.class.getDeclaredMethod("scheduled");
        Scheduled schedule = scheduled.getAnnotation(Scheduled.class);

        assertThat(schedule.cron()).isEqualTo("${labplatform.retention.cron:0 45 3 * * *}");
        assertThat(schedule.zone()).isEqualTo("America/Guyana");
        assertThat(RetentionJob.SCHEDULE).isEqualTo(schedule.cron());
    }

    private static void assertRefused(Runnable construction, String text, String value) {
        Throwable thrown = catchThrowable(construction::run);

        assertThat(thrown).as("[%s]", value).isInstanceOf(IllegalArgumentException.class);
        assertThat(thrown.getMessage()).as("[%s]", value).isEqualTo(text);
        assertThat(thrown.getCause()).as("[%s]", value).isNull();
    }
}
