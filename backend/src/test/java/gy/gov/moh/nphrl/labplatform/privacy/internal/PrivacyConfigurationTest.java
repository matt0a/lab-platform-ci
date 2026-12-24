package gy.gov.moh.nphrl.labplatform.privacy.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import gy.gov.moh.nphrl.labplatform.privacy.Audience;
import gy.gov.moh.nphrl.labplatform.privacy.PrivacyProperties;
import gy.gov.moh.nphrl.labplatform.privacy.SmallCounts;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/**
 * The settings of plan M4.8 as the application binds them: {@code labplatform.privacy.minimum-count} (default 5, from 5
 * to 50, anything else stops the start with a fixed message) and {@code labplatform.privacy.hide-for-record-readers}
 * (default false), and the one engine bean that uses both.
 */
class PrivacyConfigurationTest {

    private static final String INVALID = "labplatform.privacy.minimum-count must be a whole number from 5 to 50.";

    private final ApplicationContextRunner context =
            new ApplicationContextRunner().withUserConfiguration(PrivacyConfiguration.class);

    @Test
    void theDefaultsAreFiveAndExactValuesForRecordReaders() {
        context.run(started -> {
            assertThat(started).hasNotFailed();
            PrivacyProperties properties = started.getBean(PrivacyProperties.class);
            assertThat(properties.minimumCount()).isEqualTo(5);
            assertThat(properties.hideForRecordReaders()).isFalse();
            SmallCounts engine = started.getBean(SmallCounts.class);
            assertThat(engine.count(3, 5, Audience.RECORD_READER).isHidden()).isFalse();
        });
    }

    @Test
    void theEngineBeanHidesForRecordReadersWhenTheSettingIsOn() {
        context.withPropertyValues("labplatform.privacy.hide-for-record-readers=true")
                .run(started -> {
                    SmallCounts engine = started.getBean(SmallCounts.class);
                    assertThat(engine.count(3, 5, Audience.RECORD_READER).isHidden())
                            .isTrue();
                });
    }

    @Test
    void theEngineBeanUsesTheConfiguredThreshold() {
        context.withPropertyValues("labplatform.privacy.minimum-count=10").run(started -> {
            SmallCounts engine = started.getBean(SmallCounts.class);
            assertThat(engine.count(9, 10, Audience.FIGURES_ONLY).isHidden()).isTrue();
            assertThatThrownBy(() -> engine.count(9, 5, Audience.FIGURES_ONLY))
                    .as("a department threshold below the setting is refused")
                    .isInstanceOf(IllegalArgumentException.class);
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"4", "0", "-5", "51", "1000"})
    void aThresholdOutsideFiveToFiftyStopsTheStart(String value) {
        context.withPropertyValues("labplatform.privacy.minimum-count=" + value).run(started -> {
            assertThat(started).hasFailed();
            assertThat(started.getStartupFailure()).rootCause().hasMessage(INVALID);
        });
    }

    @ParameterizedTest
    @ValueSource(ints = {5, 6, 49, 50})
    void aThresholdFromFiveToFiftyIsAccepted(int value) {
        assertThat(new PrivacyProperties(value, false).minimumCount()).isEqualTo(value);
    }

    @Test
    void theRefusalIsTheFixedMessageWithoutTheValue() {
        assertThatThrownBy(() -> new PrivacyProperties(37000, false))
                .hasMessage(INVALID)
                .message()
                .doesNotContain("37000");
    }
}
