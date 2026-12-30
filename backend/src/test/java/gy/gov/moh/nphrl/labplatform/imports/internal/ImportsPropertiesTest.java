package gy.gov.moh.nphrl.labplatform.imports.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.ConfigurationPropertiesBindException;
import org.springframework.boot.test.context.assertj.AssertableApplicationContext;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/**
 * The file import's settings at start (main-application plan 5c (c); steps S5.10b, S5.10i, S5.10j, S5.10c and S5.10r, with
 * Erratum 4's E92 and E94): the defaults of the three deadlines, the upload slots, the four limits of (c)'s table and the
 * request's lock wait; the start rules (the receive deadline at most {@code request-deadline} minus
 * {@code write-allowance} minus 5 s; the write allowance at least the 2 s phase 3 needs; the request deadline at most
 * 55 s; each limit from 1 to its hard bound; the lock wait from 1 ms to 55 s and below the request deadline). Each
 * refusal is its own fixed text, and nothing the start failure says, its whole cause chain read, repeats the value. The
 * gate's setting has its own context test ({@code ImportGateContextTest}).
 */
class ImportsPropertiesTest {

    private final ApplicationContextRunner runner =
            new ApplicationContextRunner().withUserConfiguration(ImportsConfiguration.class);

    /** E92 New (3): with no setting, 50 s, 20 s and 20 s. */
    @Test
    void withNoSettingTheDeadlinesAreThePlans() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            ImportsProperties properties = context.getBean(ImportsProperties.class);
            assertThat(properties.requestDeadline()).isEqualTo(Duration.ofSeconds(50));
            assertThat(properties.writeAllowance()).isEqualTo(Duration.ofSeconds(20));
            assertThat(properties.receiveDeadline()).isEqualTo(Duration.ofSeconds(20));
            assertThat(properties.openOutsideSyntheticProfiles()).isEqualTo("false");
        });
    }

    /** With the other defaults, 50 - 20 - 5 = 25 s is the latest receive deadline: exactly it is accepted. */
    @ParameterizedTest
    @ValueSource(strings = {"PT0.001S", "PT1S", "PT20S", "PT25S"})
    void aReceiveDeadlineThatLeavesParsingFiveSecondsIsAccepted(String value) {
        runner.withPropertyValues("labplatform.imports.receive-deadline=" + value)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBean(ImportsProperties.class).receiveDeadline())
                            .isEqualTo(Duration.parse(value));
                });
    }

    /** (c) phase 1: the start refuses a receive deadline above request-deadline - write-allowance - 5 s, or none. */
    @ParameterizedTest
    @ValueSource(strings = {"PT25.001S", "PT26S", "PT0S", "-PT1S"})
    void aReceiveDeadlineThatWouldSqueezeParsingIsRefusedAtStart(String value) {
        runner.withPropertyValues("labplatform.imports.receive-deadline=" + value)
                .run(context -> assertRefused(context, ImportsProperties.INVALID_RECEIVE_DEADLINE, value));
    }

    /** The rule reads the other two settings: with 40 s and 10 s, 25 s is the latest. */
    @Test
    void theRuleFollowsTheRequestDeadlineAndTheWriteAllowance() {
        runner.withPropertyValues(
                        "labplatform.imports.request-deadline=PT40S",
                        "labplatform.imports.write-allowance=PT10S",
                        "labplatform.imports.receive-deadline=PT25S")
                .run(context -> assertThat(context).hasNotFailed());
        runner.withPropertyValues(
                        "labplatform.imports.request-deadline=PT40S",
                        "labplatform.imports.write-allowance=PT10S",
                        "labplatform.imports.receive-deadline=PT25.5S")
                .run(context -> assertRefused(context, ImportsProperties.INVALID_RECEIVE_DEADLINE, "PT25.5S"));
        runner.withPropertyValues(
                        "labplatform.imports.request-deadline=PT30S", "labplatform.imports.receive-deadline=PT5S")
                .run(context ->
                        assertThat(context).as("30 - 20 - 5 = 5 s, exactly").hasNotFailed());
        runner.withPropertyValues(
                        "labplatform.imports.request-deadline=PT30S", "labplatform.imports.receive-deadline=PT5.001S")
                .run(context -> assertRefused(context, ImportsProperties.INVALID_RECEIVE_DEADLINE, "PT5.001S"));
    }

    /** S5.10c: exactly 55 s is accepted (with a receive deadline that fits: 55 - 20 - 5 = 30 s). */
    @Test
    void aRequestDeadlineOfFiftyFiveSecondsIsAccepted() {
        runner.withPropertyValues("labplatform.imports.request-deadline=PT55S")
                .run(context -> assertThat(
                                context.getBean(ImportsProperties.class).requestDeadline())
                        .isEqualTo(Duration.ofSeconds(55)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"PT0S", "-PT1S", "PT55.001S", "PT56S"})
    void aRequestDeadlineOfNothingOrOverFiftyFiveSecondsIsRefused(String value) {
        runner.withPropertyValues("labplatform.imports.request-deadline=" + value)
                .run(context -> assertRefused(context, ImportsProperties.INVALID_REQUEST_DEADLINE, value));
    }

    /**
     * Code review round 1, finding 6: a write allowance under the 2 s phase 3 needs at its start is refused with its own
     * text; exactly 2 s is accepted.
     */
    @ParameterizedTest
    @ValueSource(strings = {"PT0S", "PT1.999S"})
    void aWriteAllowanceBelowWhatPhaseThreeNeedsIsRefused(String value) {
        runner.withPropertyValues("labplatform.imports.write-allowance=" + value)
                .run(context -> assertRefused(context, ImportsProperties.WRITE_ALLOWANCE_BELOW_PHASE_3, value));
    }

    @Test
    void aWriteAllowanceOfExactlyTwoSecondsIsAccepted() {
        runner.withPropertyValues("labplatform.imports.write-allowance=PT2S")
                .run(context -> assertThat(
                                context.getBean(ImportsProperties.class).writeAllowance())
                        .isEqualTo(Duration.ofSeconds(2)));
    }

    /** The write allowance is less than the whole request (with a receive deadline that fits). */
    @ParameterizedTest
    @ValueSource(strings = {"PT50S", "PT60S"})
    void aWriteAllowanceOfTheWholeRequestIsRefused(String value) {
        runner.withPropertyValues(
                        "labplatform.imports.write-allowance=" + value, "labplatform.imports.receive-deadline=PT1S")
                .run(context -> assertRefused(context, ImportsProperties.INVALID_WRITE_ALLOWANCE, value));
    }

    /** S5.10i, E92: the upload slots, 2 with no setting, from 1 to 4. */
    @Test
    void withNoSettingThereAreTwoUploadSlots() {
        runner.run(
                context -> assertThat(context.getBean(ImportsProperties.class).uploadsAtOnce())
                        .isEqualTo(2));
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 4})
    void uploadSlotsFromOneToFourAreAccepted(int value) {
        runner.withPropertyValues("labplatform.imports.uploads-at-once=" + value)
                .run(context -> assertThat(
                                context.getBean(ImportsProperties.class).uploadsAtOnce())
                        .isEqualTo(value));
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 5})
    void uploadSlotsOutsideOneToFourAreRefused(int value) {
        runner.withPropertyValues("labplatform.imports.uploads-at-once=" + value)
                .run(context ->
                        assertRefused(context, ImportsProperties.INVALID_UPLOADS_AT_ONCE, "uploads-at-once=" + value));
    }

    /** S5.10r (Erratum 6, E176): one person's uploads per hour, 30 with no setting, from 1 to 600. */
    @Test
    void withNoSettingOnePersonMayUploadThirtyFilesAnHour() {
        runner.run(
                context -> assertThat(context.getBean(ImportsProperties.class).uploadsPerPersonPerHour())
                        .isEqualTo(30));
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 600})
    void uploadsPerPersonFromOneToSixHundredAreAccepted(int value) {
        runner.withPropertyValues("labplatform.imports.uploads-per-person-per-hour=" + value)
                .run(context -> assertThat(
                                context.getBean(ImportsProperties.class).uploadsPerPersonPerHour())
                        .isEqualTo(value));
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 601})
    void uploadsPerPersonOutsideOneToSixHundredAreRefused(int value) {
        runner.withPropertyValues("labplatform.imports.uploads-per-person-per-hour=" + value)
                .run(context -> assertRefused(
                        context,
                        "labplatform.imports.uploads-per-person-per-hour must be from 1 to 600.",
                        "uploads-per-person-per-hour=" + value));
    }

    // ==== S5.10j: (c)'s four limits and the request's lock wait as settings (E92, E94) ====

    /** With no setting: the defaults of (c)'s table, which are the reader's own defaults, and a lock wait of 5 s. */
    @Test
    void withNoSettingTheLimitsAreThoseOfTheTable() {
        runner.run(context -> {
            ImportsProperties properties = context.getBean(ImportsProperties.class);
            assertThat(properties.bodyLimitBytes()).isEqualTo(5 * 1024 * 1024);
            assertThat(properties.maxRows()).isEqualTo(10_000);
            assertThat(properties.maxCellChars()).isEqualTo(1_000);
            assertThat(properties.maxRecordChars()).isEqualTo(65_536);
            assertThat(properties.readerLimits()).isEqualTo(CsvRowSource.Limits.DEFAULTS);
            assertThat(properties.requestLockTimeout()).isEqualTo(Duration.ofSeconds(5));
        });
    }

    /** Each limit at 1 and at its hard bound is accepted. */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "labplatform.imports.body-limit-bytes=1",
                "labplatform.imports.body-limit-bytes=10485760",
                "labplatform.imports.max-rows=1",
                "labplatform.imports.max-rows=20000",
                "labplatform.imports.max-cell-chars=1",
                "labplatform.imports.max-cell-chars=32767",
                "labplatform.imports.max-record-chars=1",
                "labplatform.imports.max-record-chars=1048576"
            })
    void aLimitFromOneToItsHardBoundIsAccepted(String setting) {
        runner.withPropertyValues(setting)
                .run(context -> assertThat(context).as(setting).hasNotFailed());
    }

    /** Each limit at 0 and one above its hard bound is refused, each with its own fixed text. */
    @ParameterizedTest
    @CsvSource({
        "body-limit-bytes, 0, " + ImportsProperties.INVALID_BODY_LIMIT,
        "body-limit-bytes, 10485761, " + ImportsProperties.INVALID_BODY_LIMIT,
        "max-rows, 0, " + ImportsProperties.INVALID_MAX_ROWS,
        "max-rows, 20001, " + ImportsProperties.INVALID_MAX_ROWS,
        "max-cell-chars, 0, " + ImportsProperties.INVALID_MAX_CELL_CHARS,
        "max-cell-chars, 32768, " + ImportsProperties.INVALID_MAX_CELL_CHARS,
        "max-record-chars, 0, " + ImportsProperties.INVALID_MAX_RECORD_CHARS,
        "max-record-chars, 1048577, " + ImportsProperties.INVALID_MAX_RECORD_CHARS
    })
    void aLimitAtZeroOrOverItsHardBoundIsRefusedWithItsOwnText(String setting, String value, String text) {
        runner.withPropertyValues("labplatform.imports." + setting + "=" + value)
                .run(context -> assertRefused(context, text, setting + "=" + value));
    }

    /** The reader is given the settings' limits. */
    @Test
    void theReadersLimitsFollowTheSettings() {
        runner.withPropertyValues(
                        "labplatform.imports.max-rows=50",
                        "labplatform.imports.max-cell-chars=200",
                        "labplatform.imports.max-record-chars=4096")
                .run(context -> assertThat(
                                context.getBean(ImportsProperties.class).readerLimits())
                        .isEqualTo(new CsvRowSource.Limits(50, 200, 4096)));
    }

    /**
     * E94 as the main session decided on 26 Dec 2026 (for the next erratum to section 5c): accepted at 1 ms, and one
     * millisecond below the request deadline at the request deadline's 55 s maximum. E94's "55 s accepted" is dropped: a
     * lock timeout must be strictly below the request deadline, which S5.10c bounds at 55 s.
     */
    @Test
    void aRequestLockTimeoutOfOneMillisecondOrJustBelowTheRequestDeadlineIsAccepted() {
        runner.withPropertyValues("labplatform.imports.request-lock-timeout=PT0.001S")
                .run(context -> assertThat(
                                context.getBean(ImportsProperties.class).requestLockTimeout())
                        .isEqualTo(Duration.ofMillis(1)));
        runner.withPropertyValues(
                        "labplatform.imports.request-deadline=PT55S",
                        "labplatform.imports.request-lock-timeout=PT54.999S")
                .run(context -> assertThat(
                                context.getBean(ImportsProperties.class).requestLockTimeout())
                        .isEqualTo(Duration.ofMillis(54_999)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"PT0S", "PT55.001S"})
    void aRequestLockTimeoutOutsideOneMillisecondToFiftyFiveSecondsIsRefused(String value) {
        runner.withPropertyValues("labplatform.imports.request-lock-timeout=" + value)
                .run(context -> assertRefused(context, ImportsProperties.INVALID_REQUEST_LOCK_TIMEOUT, value));
    }

    @Test
    void aRequestLockTimeoutEqualToTheRequestDeadlineIsRefused() {
        runner.withPropertyValues("labplatform.imports.request-lock-timeout=PT50S")
                .run(context ->
                        assertRefused(context, ImportsProperties.REQUEST_LOCK_TIMEOUT_NOT_BELOW_DEADLINE, "PT50S"));
    }

    /**
     * Erratum 6's E181 (b): a duration the converter cannot read stops the start in the converter too, before the record's
     * own check. Recorded as it answers: its message repeats the value, which is not sensitive.
     */
    @Test
    void aDurationThatCannotBeReadStopsTheStartInBootsConverter() {
        runner.withPropertyValues("labplatform.imports.request-deadline=PT5X").run(context -> {
            assertThat(context).hasFailed();
            assertThat(chain(context.getStartupFailure()))
                    .as("not the record's fixed text")
                    .doesNotContain(ImportsProperties.INVALID_REQUEST_DEADLINE)
                    .contains("PT5X");
        });
    }

    /**
     * Code review round 1, finding 10: a value too large for an int fails in Boot's converter, before the record's own
     * check, so it does not get the setting's fixed text. Recorded as it answers: the start stops, and the converter's
     * failure ({@code NumberFormatException}) repeats the value, which is not sensitive (privacy review round 1, check 5).
     */
    @Test
    void aValueTooLargeForAnIntStopsTheStartInBootsConverter() {
        runner.withPropertyValues("labplatform.imports.max-rows=99999999999").run(context -> {
            assertThat(context).hasFailed();
            assertThat(chain(context.getStartupFailure()))
                    .as("not the record's fixed text")
                    .doesNotContain(ImportsProperties.INVALID_MAX_ROWS)
                    .contains("99999999999");
            assertThat(context.getStartupFailure()).hasRootCauseInstanceOf(NumberFormatException.class);
        });
    }

    /**
     * The refusal is the binding's failure, its root cause the fixed text, and no message of the whole cause chain holds
     * the value as a token of its own (code review round 1, finding 10: the real failure is read, not the constant). A
     * value given as {@code setting=value} is checked by its value.
     */
    private static void assertRefused(AssertableApplicationContext context, String text, String value) {
        assertThat(context).as(value).hasFailed();
        Throwable failure = context.getStartupFailure();
        assertThat(failure)
                .as(value)
                .isInstanceOf(ConfigurationPropertiesBindException.class)
                .rootCause()
                .hasMessage(text);
        String bare = value.substring(value.indexOf('=') + 1);
        java.util.regex.Pattern token = java.util.regex.Pattern.compile(
                "(?<![0-9A-Za-z.+-])" + java.util.regex.Pattern.quote(bare) + "(?![0-9A-Za-z.])");
        assertThat(token.matcher(chain(failure)).find())
                .as("the start failure's whole cause chain repeats %s", value)
                .isFalse();
    }

    /** Every message of the cause chain, joined. */
    private static String chain(Throwable failure) {
        StringBuilder messages = new StringBuilder();
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            messages.append(cause.getClass().getName())
                    .append(": ")
                    .append(cause.getMessage())
                    .append('\n');
        }
        return messages.toString();
    }
}
