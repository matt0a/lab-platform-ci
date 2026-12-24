package gy.gov.moh.nphrl.labplatform.retention.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

/**
 * {@link RetentionSwitchGuard}'s refusal of a schedule that fires too seldom (main-application plan, section 5d,
 * part (g); step M4.16a; the privacy review of unit M4-C1c, note 5), without a context: outside exactly {@code test}
 * and exactly {@code ci}, a cron that never fires or whose next two run times are more than 48 hours apart stops the
 * start with a fixed text naming the setting and never the value; the default and a daily or twice-daily cron start;
 * {@code -} is still the switch guard's own refusal first; the two exempt profiles accept a rare cron. The switch
 * itself ({@code -}) is also {@code RetentionJobIT}'s.
 */
class RetentionSwitchGuardTest {

    /** Once a year (1 January, midnight). */
    static final String YEARLY = "0 0 0 1 1 *";

    /** 30 February: a valid expression that never fires. */
    static final String NEVER = "0 0 0 30 2 *";

    /** Every third day: next two runs 72 hours apart. */
    static final String EVERY_THIRD_DAY = "0 45 3 */3 * *";

    @Test
    void aScheduleThatNeverFiresOrFiresLessThanEvery48HoursIsRefusedOutsideTestAndCi() {
        for (String cron : List.of(YEARLY, NEVER, EVERY_THIRD_DAY)) {
            for (List<String> profiles : List.of(List.<String>of(), List.of("dev"), List.of("ci", "test"))) {
                Throwable thrown = catchThrowable(() -> guard(cron, profiles));

                assertThat(thrown)
                        .as("%s with %s", cron, profiles)
                        .isInstanceOf(RetentionStartRefusedException.class)
                        .hasMessage(RetentionSwitchGuard.CADENCE_REFUSED + " "
                                + RetentionSwitchGuard.CADENCE_REFUSED_ACTION);
                assertThat(thrown.getMessage()).as("the value is not repeated").doesNotContain(cron);
            }
        }
    }

    @Test
    void theDefaultAndADailyOrTwiceDailyScheduleStart() {
        for (String cron : List.of(RetentionProperties.DEFAULT_CRON, "0 0 2 * * *", "0 0 2,14 * * *")) {
            assertThatCode(() -> guard(cron, List.of())).as(cron).doesNotThrowAnyException();
        }
        assertThat(RetentionSwitchGuard.firesTooSeldom(RetentionProperties.DEFAULT_CRON))
                .isFalse();
        assertThat(RetentionSwitchGuard.firesTooSeldom("0 0 3 */2 * *"))
                .as("every other day: 48 hours apart, at the limit")
                .isFalse();
    }

    @Test
    void theTwoExemptProfilesAcceptARareSchedule() {
        for (String profile : List.of("test", "ci")) {
            assertThatCode(() -> guard(YEARLY, List.of(profile))).as(profile).doesNotThrowAnyException();
        }
    }

    @Test
    void dashIsTheSwitchGuardsOwnRefusalFirst() {
        Throwable thrown = catchThrowable(() -> guard("-", List.of()));

        assertThat(thrown)
                .isInstanceOf(RetentionStartRefusedException.class)
                .hasMessage(RetentionSwitchGuard.SWITCH_REFUSED + " " + RetentionSwitchGuard.SWITCH_REFUSED_ACTION);
    }

    @Test
    void neverAndYearlyAreRecognisedFromTheFixedInstant() {
        assertThat(RetentionSwitchGuard.firesTooSeldom(NEVER)).isTrue();
        assertThat(RetentionSwitchGuard.firesTooSeldom(YEARLY)).isTrue();
        assertThat(RetentionSwitchGuard.firesTooSeldom(EVERY_THIRD_DAY)).isTrue();
        assertThat(RetentionSwitchGuard.firesTooSeldom("not a cron"))
                .as("never reached the parser")
                .isTrue();
    }

    /** The guard as Spring builds it: the bound record and an environment holding the same setting. */
    private static RetentionSwitchGuard guard(String cron, List<String> profiles) {
        MockEnvironment environment = new MockEnvironment().withProperty("labplatform.retention.cron", cron);
        environment.setActiveProfiles(profiles.toArray(String[]::new));
        return new RetentionSwitchGuard(new RetentionProperties(cron, null, null), environment);
    }
}
