package gy.gov.moh.nphrl.labplatform.privacy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The count rule (plan M4.8; R1, R2, R3; D140, D244): for a figures-only reader a count from 1 to {@code k - 1} is
 * hidden with "Fewer than {@code k}", 0 and every count from {@code k} are shown, and each count is decided on its own.
 */
class SmallCountsTest {

    private final SmallCounts engine = new SmallCounts(new PrivacyProperties(5, false));

    private static final Audience FIGURES_ONLY = Audience.FIGURES_ONLY;

    @Test
    void zeroIsShown() {
        ShownCount zero = engine.count(0, 5, FIGURES_ONLY);

        assertThat(zero.isHidden()).isFalse();
        assertThat(zero.value()).isZero();
        assertThat(zero.fewerThan()).isNull();
        assertThat(zero.isZero()).isTrue();
    }

    @ParameterizedTest
    @ValueSource(longs = {1, 2, 3, 4})
    void oneToFourAreHiddenUnderFive(long raw) {
        ShownCount count = engine.count(raw, 5, FIGURES_ONLY);

        assertThat(count.isHidden()).isTrue();
        assertThat(count.value()).isNull();
        assertThat(count.fewerThan()).isEqualTo(5);
        assertThat(count.isZero()).isFalse();
        assertThat(count).hasToString("Fewer than 5");
    }

    @ParameterizedTest
    @ValueSource(longs = {5, 6, 29, 30, 1284})
    void fiveAndAboveAreShown(long raw) {
        ShownCount count = engine.count(raw, 5, FIGURES_ONLY);

        assertThat(count.isHidden()).isFalse();
        assertThat(count.value()).isEqualTo(raw);
        assertThat(count.fewerThan()).isNull();
    }

    @Test
    void aDepartmentThresholdOfTenHidesNineAndShowsTen() {
        ShownCount nine = engine.count(9, 10, FIGURES_ONLY);
        ShownCount ten = engine.count(10, 10, FIGURES_ONLY);

        assertThat(nine.isHidden()).isTrue();
        assertThat(nine.fewerThan()).isEqualTo(10);
        assertThat(nine).hasToString("Fewer than 10");
        assertThat(ten.isHidden()).isFalse();
        assertThat(ten.value()).isEqualTo(10L);
    }

    /** D244: no complementary suppression. A hidden count beside others hides nothing else, totals included. */
    @Test
    void aHiddenCountChangesNoOtherValue() {
        ShownCount hiddenDay = engine.count(3, 5, FIGURES_ONLY);
        ShownCount shownDay = engine.count(6, 5, FIGURES_ONLY);
        ShownCount week = engine.count(9, 5, FIGURES_ONLY);
        ShownCount otherShown = engine.count(6, 5, FIGURES_ONLY);

        assertThat(hiddenDay.isHidden()).isTrue();
        assertThat(shownDay.value()).isEqualTo(6L);
        assertThat(week.value())
                .as("the total computed before hiding stays shown")
                .isEqualTo(9L);
        assertThat(shownDay).isEqualTo(otherShown);
    }

    @Test
    void aThresholdBelowTheSettingOrAboveFiftyIsRefused() {
        SmallCounts withSeven = new SmallCounts(new PrivacyProperties(7, false));

        assertThatThrownBy(() -> withSeven.count(3, 6, FIGURES_ONLY)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> engine.count(3, 51, FIGURES_ONLY)).isInstanceOf(IllegalArgumentException.class);
        assertThat(withSeven.count(6, 7, FIGURES_ONLY).isHidden()).isTrue();
        assertThat(engine.count(49, 50, FIGURES_ONLY).isHidden()).isTrue();
    }

    @Test
    void aNegativeCountIsRefused() {
        assertThatThrownBy(() -> engine.count(-1, 5, FIGURES_ONLY)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void anAudienceIsRequired() {
        assertThatThrownBy(() -> engine.count(3, 5, null)).isInstanceOf(NullPointerException.class);
    }

    @Test
    void aRecordReaderSeesSmallCountsExactlyByDefault() {
        ShownCount three = engine.count(3, 5, Audience.RECORD_READER);

        assertThat(three.isHidden()).isFalse();
        assertThat(three.value()).isEqualTo(3L);
        assertThat(three.fewerThan()).isNull();
        assertThat(three).hasToString("3");
    }

    @Test
    void aShownCountPrintsItsGroupedValue() {
        assertThat(engine.count(1284, 5, FIGURES_ONLY)).hasToString("1,284");
    }
}
