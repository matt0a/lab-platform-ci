package gy.gov.moh.nphrl.labplatform.shared.internal;

import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.shared.EntryProperties;
import gy.gov.moh.nphrl.labplatform.shared.logging.MarkerAssertions;
import gy.gov.moh.nphrl.labplatform.shared.logging.MarkerBoundary;
import gy.gov.moh.nphrl.labplatform.shared.logging.SyntheticMarkers;
import gy.gov.moh.nphrl.labplatformtest.refused.RefusingSettings;
import java.lang.reflect.Constructor;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.BindException;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.InvalidConfigurationPropertyValueException;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.boot.diagnostics.FailureAnalysis;
import org.springframework.boot.diagnostics.FailureAnalyzer;
import org.springframework.core.env.Environment;
import org.springframework.core.env.StandardEnvironment;

/**
 * A refused setting's value is not printed (plan M2.6w, Amendment 26): one case per shape, each with its control, the
 * report Spring Boot itself would give, which holds the marker. Cases (a) to (c) bind through Spring Boot's
 * {@link Binder}; case (d) constructs its exception. Every source map that holds a marker is the whole return value
 * of a named method. Cases (c2) to (c4) are the privacy review's note U6b-1: a record of the application is left to
 * Spring Boot only when it refuses with one of its own constants.
 */
@MarkerBoundary
class RefusedSettingFailureAnalyzerTest {

    private static final String LOCK_TIMEOUT = "labplatform.entry.lock-timeout";

    private final RefusedSettingFailureAnalyzer analyzer = new RefusedSettingFailureAnalyzer();

    /** (a) With a property: a {@code Duration} setting given a marker, which cannot be converted. */
    @Test
    void aValueRefusedWhileItIsConvertedIsNotPrinted() throws Exception {
        BindException failure = bindEntry(withAMarkerAsTheLockTimeout());
        assertThat(failure.getProperty())
                .as("refused while converted: a property")
                .isNotNull();

        FailureAnalysis analysis = analyzer.analyze(failure);

        assertThat(analysis).isNotNull();
        assertThat(analysis.getDescription())
                .startsWith("The setting '" + LOCK_TIMEOUT + "'")
                .contains("could not be bound to java.time.Duration")
                .endsWith(": its value was refused; the value is not shown here.");
        assertThat(analysis.getAction())
                .isEqualTo("Check this setting in the configuration it names; ENVIRONMENT.md lists the application's"
                        + " settings.");
        MarkerAssertions.lacks(
                analysis.getDescription() + "\n" + analysis.getAction(), SyntheticMarkers.REFUSED_SETTING_NOTE);
        // The control: Spring Boot's own report prints the value.
        MarkerAssertions.holds(springBootsBindReport(failure), SyntheticMarkers.REFUSED_SETTING_NOTE);
    }

    /** (b) Without a property, a target outside the application: a record's constructor refuses with a marker. */
    @Test
    void aRecordOutsideTheApplicationRefusingIsReportedWithoutItsReason() throws Exception {
        BindException failure = bind(Map.of("zz.refused.value", "any text"), "zz.refused", RefusingSettings.class);
        assertThat(failure.getProperty())
                .as("refused in a constructor: no property")
                .isNull();

        FailureAnalysis analysis = analyzer.analyze(failure);

        assertThat(analysis).isNotNull();
        assertThat(analysis.getDescription())
                .isEqualTo("A setting under 'zz.refused' could not be bound to " + RefusingSettings.class.getName()
                        + ": its value was refused; the value is not shown here.");
        MarkerAssertions.lacks(analysis.getDescription(), SyntheticMarkers.REFUSED_REASON_NOTE);
        // The control: Spring Boot's own report prints the constructor's message as its reason.
        MarkerAssertions.holds(springBootsBindReport(failure), SyntheticMarkers.REFUSED_REASON_NOTE);
    }

    /** (c) Without a property, a target of the application: the record's fixed refusal; this analyzer declines. */
    @Test
    void aRecordOfTheApplicationRefusingIsLeftToSpringBootsValueFreeReport() throws Exception {
        BindException failure = bindEntry(Map.of(LOCK_TIMEOUT, "PT0S"));
        assertThat(failure.getProperty())
                .as("refused in a constructor: no property")
                .isNull();

        assertThat(analyzer.analyze(failure)).as("declined").isNull();
        // The control: Spring Boot's report holds the record's fixed text and no value line.
        String report = springBootsBindReport(failure);
        assertThat(report).contains(EntryProperties.INVALID_LOCK_TIMEOUT).doesNotContain("Value:");
    }

    /**
     * (c2) Without a property, a target of the application that refuses with its value (planted): not one of its own
     * texts, so the fixed sentence, not Spring Boot's report.
     */
    @Test
    void aRecordOfTheApplicationRefusingWithItsValueGetsTheFixedSentence() throws Exception {
        BindException failure = bind(aMarkerAsThePlantedValue(), "zz.planted", RefusesWithItsValue.class);
        assertThat(failure.getProperty())
                .as("refused in a constructor: no property")
                .isNull();

        FailureAnalysis analysis = analyzer.analyze(failure);

        assertThat(analysis).as("answered, not declined").isNotNull();
        assertThat(analysis.getDescription())
                .isEqualTo("A setting under 'zz.planted' could not be bound to " + RefusesWithItsValue.class.getName()
                        + RefusedSettingFailureAnalyzer.VALUE_NOT_SHOWN);
        MarkerAssertions.lacks(
                analysis.getDescription() + "\n" + analysis.getAction(), SyntheticMarkers.REFUSED_SETTING_NOTE);
        // The control: Spring Boot's own report would print the value as its reason.
        MarkerAssertions.holds(springBootsBindReport(failure), SyntheticMarkers.REFUSED_SETTING_NOTE);
    }

    /** (c3) A nested record refusing with a constant of its enclosing class: one of its own texts, declined. */
    @Test
    void aNestedRecordRefusingWithItsEnclosingClasssConstantIsDeclined() {
        BindException failure = bind(Map.of("zz.nested.inner.value", " "), "zz.nested", PlantedSettings.class);
        assertThat(failure.getProperty())
                .as("refused in a constructor: no property")
                .isNull();

        assertThat(analyzer.analyze(failure)).as("declined").isNull();
        assertThat(RefusedSettingFailureAnalyzer.refusesWithItsOwnText(PlantedSettings.Inner.class, failure))
                .isTrue();
    }

    /**
     * (c4) The one refusal of today's records that is not a constant: {@code QcProperties} with a lock timeout so long
     * that converting it to milliseconds overflows ({@code ArithmeticException: long overflow}). Before note U6b-1
     * Spring Boot printed "long overflow" as its reason; now the fixed sentence is given. No value either way.
     */
    @Test
    void todaysOverflowOfTheQcLockTimeoutGetsTheFixedSentence() throws Exception {
        Class<?> qc = Class.forName("gy.gov.moh.nphrl.labplatform.qc.internal.QcProperties");
        BindException failure = bind(Map.of("labplatform.qc.lock-timeout", "PT3000000000000H"), "labplatform.qc", qc);
        assertThat(failure.getProperty())
                .as("refused in a constructor: no property")
                .isNull();

        FailureAnalysis analysis = analyzer.analyze(failure);

        assertThat(analysis).as("answered, not declined").isNotNull();
        assertThat(analysis.getDescription())
                .isEqualTo("A setting under 'labplatform.qc' could not be bound to " + qc.getName()
                        + RefusedSettingFailureAnalyzer.VALUE_NOT_SHOWN);
    }

    /** (d) An {@code InvalidConfigurationPropertyValueException}: the name only. */
    @Test
    void anInvalidValueExceptionIsReportedByItsNameOnly() throws Exception {
        Map<String, String> parts = aMarkedValueAndReason();
        InvalidConfigurationPropertyValueException failure =
                new InvalidConfigurationPropertyValueException(LOCK_TIMEOUT, parts.get("value"), parts.get("reason"));

        FailureAnalysis analysis = new RefusedSettingValueFailureAnalyzer().analyze(failure);

        assertThat(analysis).isNotNull();
        assertThat(analysis.getDescription())
                .isEqualTo("The setting '" + LOCK_TIMEOUT + "' was refused; the value is not shown here.");
        String ours = analysis.getDescription() + "\n" + analysis.getAction();
        MarkerAssertions.lacks(ours, SyntheticMarkers.REFUSED_SETTING_NOTE);
        MarkerAssertions.lacks(ours, SyntheticMarkers.REFUSED_REASON_NOTE);
        // The control: Spring Boot's own analyzer prints the value and the reason.
        FailureAnalyzer springBoot = springBootAnalyzer(
                "org.springframework.boot.diagnostics.analyzer.InvalidConfigurationPropertyValueFailureAnalyzer",
                Environment.class,
                new StandardEnvironment());
        FailureAnalysis control = springBoot.analyze(failure);
        String theirs = control.getDescription() + "\n" + control.getAction();
        MarkerAssertions.holds(theirs, SyntheticMarkers.REFUSED_SETTING_NOTE);
        MarkerAssertions.holds(theirs, SyntheticMarkers.REFUSED_REASON_NOTE);
    }

    // ---- The named source maps (the marker guard's rule L3: a whole return value) ----

    private static Map<String, String> withAMarkerAsTheLockTimeout() {
        return Map.of(LOCK_TIMEOUT, SyntheticMarkers.REFUSED_SETTING_NOTE.boundaryText());
    }

    private static Map<String, String> aMarkerAsThePlantedValue() {
        return Map.of("zz.planted.value", SyntheticMarkers.REFUSED_SETTING_NOTE.boundaryText());
    }

    private static Map<String, String> aMarkedValueAndReason() {
        return Map.of(
                "value",
                SyntheticMarkers.REFUSED_SETTING_NOTE.boundaryText(),
                "reason",
                SyntheticMarkers.REFUSED_REASON_NOTE.boundaryText());
    }

    // ---- Helpers ----

    static BindException bindEntry(Map<String, String> source) {
        return bind(source, "labplatform.entry", EntryProperties.class);
    }

    /** The {@link BindException} Spring Boot's {@code Binder} throws for {@code source}; fails if it binds. */
    static BindException bind(Map<String, String> source, String prefix, Class<?> target) {
        Binder binder = new Binder(new MapConfigurationPropertySource(source));
        try {
            binder.bind(prefix, Bindable.of(target));
        } catch (BindException refused) {
            return refused;
        }
        throw new AssertionError("the binding was expected to fail");
    }

    /** Spring Boot's own {@code BindFailureAnalyzer}'s description, action and nothing else, for the control. */
    private static String springBootsBindReport(BindException failure) throws Exception {
        FailureAnalysis analysis = springBootAnalyzer(
                        "org.springframework.boot.diagnostics.analyzer.BindFailureAnalyzer", null, null)
                .analyze(failure);
        assertThat(analysis).as("Spring Boot's BindFailureAnalyzer answers").isNotNull();
        return analysis.getDescription() + "\n" + analysis.getAction();
    }

    /** A package-private analyzer of Spring Boot's, built by reflection with one argument or none. */
    private static FailureAnalyzer springBootAnalyzer(String className, Class<?> parameter, Object argument)
            throws Exception {
        Class<?> type = Class.forName(className);
        Constructor<?> constructor =
                parameter == null ? type.getDeclaredConstructor() : type.getDeclaredConstructor(parameter);
        constructor.setAccessible(true);
        return (FailureAnalyzer) (parameter == null ? constructor.newInstance() : constructor.newInstance(argument));
    }

    /** Planted (privacy note U6b-1): a settings record of the application that refuses with its value. */
    record RefusesWithItsValue(String value) {
        RefusesWithItsValue {
            throw new IllegalArgumentException("not a valid value: " + value);
        }
    }

    /** Planted (privacy note U6b-1): a nested record that refuses with a constant of the record that holds it. */
    record PlantedSettings(Inner inner) {

        static final String INNER_REFUSED = "The planted inner setting must not be blank.";

        record Inner(String value) {
            Inner {
                if (value == null || value.isBlank()) {
                    throw new IllegalArgumentException(INNER_REFUSED);
                }
            }
        }
    }
}
