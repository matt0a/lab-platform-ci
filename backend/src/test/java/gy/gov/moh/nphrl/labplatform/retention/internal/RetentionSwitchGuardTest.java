package gy.gov.moh.nphrl.labplatform.retention.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

/**
 * {@link RetentionSwitchGuard}'s refusal of a schedule that fires too seldom (main-application plan, section 5d,
 * part (g); step M4.16a; the privacy review of unit M4-C1c, note 5; the code review of its round 2, finding 4), without
 * a context: outside exactly {@code test} and exactly {@code ci}, a cron that never fires or that leaves more than 48
 * hours between two consecutive run times anywhere in the guard's 28-year walk stops the start with a fixed text naming
 * the setting and never the value; the default, a daily, twice-daily, every-minute or every-other-day cron starts;
 * {@code -} is still the switch guard's own refusal first; the two exempt profiles accept a rare cron. The switch itself
 * ({@code -}) is also {@code RetentionJobIT}'s.
 */
class RetentionSwitchGuardTest {

    /** Once a year (1 January, midnight). */
    static final String YEARLY = "0 0 0 1 1 *";

    /** 30 February: a valid expression that never fires. */
    static final String NEVER = "0 0 0 30 2 *";

    /** Every third day of the month: runs 72 hours apart. */
    static final String EVERY_THIRD_DAY = "0 45 3 */3 * *";

    /** Daily in January only: 24 hours apart for a month, then eleven months with none. The old check passed it. */
    static final String DAILY_IN_JANUARY_ONLY = "0 45 3 * 1 *";

    /** Weekly, on Mondays. */
    static final String WEEKLY = "0 45 3 * * MON";

    /** The last day of each month only. */
    static final String LAST_DAY_OF_EACH_MONTH = "0 45 3 L * *";

    /** 29 February only: once in four years. */
    static final String LEAP_DAY_ONLY = "0 45 3 29 2 *";

    /** Monday to Friday: 72 hours from Friday to Monday. */
    static final String WEEKDAYS_ONLY = "0 45 3 * * MON-FRI";

    /** Every other day of the month: 48 hours at most (29 April to 1 May; 27 February to 1 March in a common year). */
    static final String EVERY_OTHER_DAY = "0 0 3 */2 * *";

    /** Monday to Saturday: 48 hours from Saturday to Monday, at the limit. */
    static final String MONDAY_TO_SATURDAY = "0 45 3 * * MON-SAT";

    static final String EVERY_MINUTE = "0 * * * * *";

    static final String EVERY_SECOND = "* * * * * *";

    @Test
    void aScheduleThatNeverFiresOrFiresLessThanEvery48HoursIsRefusedOutsideTestAndCi() {
        for (String cron :
                List.of(YEARLY, NEVER, EVERY_THIRD_DAY, WEEKLY, LAST_DAY_OF_EACH_MONTH, LEAP_DAY_ONLY, WEEKDAYS_ONLY)) {
            assertRefusedWithoutTheValue(cron);
        }
    }

    /** The fault the first check missed: its first two run times are 24 hours apart, the next year's gap is not. */
    @Test
    void aScheduleDailyInJanuaryOnlyIsRefused() {
        assertRefusedWithoutTheValue(DAILY_IN_JANUARY_ONLY);
        assertThat(RetentionSwitchGuard.firesTooSeldom(DAILY_IN_JANUARY_ONLY)).isTrue();
    }

    @Test
    void theDefaultAndADailyOrTwiceDailyScheduleStart() {
        for (String cron : List.of(RetentionProperties.DEFAULT_CRON, "0 0 2 * * *", "0 0 2,14 * * *")) {
            assertThatCode(() -> guard(cron, List.of())).as(cron).doesNotThrowAnyException();
        }
        assertThat(RetentionSwitchGuard.firesTooSeldom(RetentionProperties.DEFAULT_CRON))
                .isFalse();
    }

    @Test
    void schedulesWhoseLongestGapIsExactly48HoursStart() {
        for (String cron : List.of(EVERY_OTHER_DAY, MONDAY_TO_SATURDAY)) {
            assertThat(RetentionSwitchGuard.firesTooSeldom(cron)).as(cron).isFalse();
            assertThatCode(() -> guard(cron, List.of())).as(cron).doesNotThrowAnyException();
        }
    }

    /**
     * A schedule that runs at least every 24 hours needs at most one call per day of the walk (each step moves more than
     * 24 hours), far under the walk's limit: an every-minute or every-second cron does not make the start slow.
     */
    @Test
    void aFrequentScheduleStartsAndTheWalkStaysWithinItsBound() {
        assertThat(RetentionSwitchGuard.DAYS_IN_CYCLE).isEqualTo(10_227L);
        assertThat(RetentionSwitchGuard.SEARCH_CALLS).isEqualTo(17);
        assertThat(RetentionSwitchGuard.CALL_LIMIT).isEqualTo(19L * 10_227L);
        for (String cron : List.of(EVERY_MINUTE, EVERY_SECOND, RetentionProperties.DEFAULT_CRON)) {
            RetentionSwitchGuard.Cadence cadence = RetentionSwitchGuard.measure(cron);

            assertThat(cadence.tooSeldom()).as(cron).isFalse();
            assertThat(cadence.calls()).as(cron).isPositive().isLessThanOrEqualTo(RetentionSwitchGuard.DAYS_IN_CYCLE);
            assertThatCode(() -> guard(cron, List.of())).as(cron).doesNotThrowAnyException();
        }
    }

    /**
     * Both the resolved schedule and the bound record are walked when they differ (the second walk is skipped only for
     * the same text): a rare value on either side alone stops the start (code review round 3, suggestion 2).
     */
    @Test
    void aRareValueOnEitherSideAloneIsRefused() {
        for (boolean rareInTheRecord : List.of(true, false)) {
            String inTheRecord = rareInTheRecord ? DAILY_IN_JANUARY_ONLY : RetentionProperties.DEFAULT_CRON;
            String inTheEnvironment = rareInTheRecord ? RetentionProperties.DEFAULT_CRON : DAILY_IN_JANUARY_ONLY;
            MockEnvironment environment =
                    new MockEnvironment().withProperty("labplatform.retention.cron", inTheEnvironment);

            assertThat(catchThrowable(() ->
                            new RetentionSwitchGuard(new RetentionProperties(inTheRecord, null, null), environment)))
                    .as("rare in the record: %s", rareInTheRecord)
                    .isInstanceOf(RetentionStartRefusedException.class)
                    .hasMessage(
                            RetentionSwitchGuard.CADENCE_REFUSED + " " + RetentionSwitchGuard.CADENCE_REFUSED_ACTION);
        }
    }

    @Test
    void theTwoExemptProfilesAcceptARareSchedule() {
        for (String profile : List.of("test", "ci")) {
            for (String cron : List.of(YEARLY, DAILY_IN_JANUARY_ONLY)) {
                assertThatCode(() -> guard(cron, List.of(profile)))
                        .as("%s in %s", cron, profile)
                        .doesNotThrowAnyException();
            }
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
        assertThat(RetentionSwitchGuard.measure("not a cron"))
                .as("never reached the parser")
                .isEqualTo(new RetentionSwitchGuard.Cadence(true, 0));
    }

    /** Refused with no profile, {@code dev} and {@code ci,test}, with the fixed text, which never holds the value. */
    private static void assertRefusedWithoutTheValue(String cron) {
        for (List<String> profiles : List.of(List.<String>of(), List.of("dev"), List.of("ci", "test"))) {
            Throwable thrown = catchThrowable(() -> guard(cron, profiles));

            assertThat(thrown)
                    .as("%s with %s", cron, profiles)
                    .isInstanceOf(RetentionStartRefusedException.class)
                    .hasMessage(
                            RetentionSwitchGuard.CADENCE_REFUSED + " " + RetentionSwitchGuard.CADENCE_REFUSED_ACTION);
            assertThat(thrown.getMessage()).as("the value is not repeated").doesNotContain(cron);
        }
    }

    /** The guard as Spring builds it: the bound record and an environment holding the same setting. */
    private static RetentionSwitchGuard guard(String cron, List<String> profiles) {
        MockEnvironment environment = new MockEnvironment().withProperty("labplatform.retention.cron", cron);
        environment.setActiveProfiles(profiles.toArray(String[]::new));
        return new RetentionSwitchGuard(new RetentionProperties(cron, null, null), environment);
    }
}
