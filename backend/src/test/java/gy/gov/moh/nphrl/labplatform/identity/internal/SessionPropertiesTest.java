package gy.gov.moh.nphrl.labplatform.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

/**
 * The session lifetimes (main-application plan M3.10, section 5a (c), "Time-outs"; unit M3-U4, review 1, code finding 1
 * and the main session's decisions on code finding 6 and privacy finding 3): the plan's defaults, binding from the
 * setting names, each range accepted at both ends, and each value just outside refused with exactly its fixed text,
 * which names the setting and never the value. No Spring context.
 */
class SessionPropertiesTest {

    private static final Duration IDLE = Duration.ofMinutes(15);
    private static final Duration ABSOLUTE = Duration.ofHours(8);
    private static final Duration RETENTION = Duration.ofDays(7);

    @Test
    void theDefaultsAreThePlansWhenNothingIsSet() {
        SessionProperties bound = new Binder(new MapConfigurationPropertySource(Map.of("unrelated", "x")))
                .bindOrCreate("labplatform.session", SessionProperties.class);

        assertThat(bound.idleTimeout()).isEqualTo(Duration.ofMinutes(15));
        assertThat(bound.absoluteLifetime()).isEqualTo(Duration.ofHours(8));
        assertThat(bound.endedRetention()).isEqualTo(Duration.ofDays(7));
    }

    @Test
    void theSettingsBindFromTheirNames() {
        SessionProperties bound = new Binder(new MapConfigurationPropertySource(Map.of(
                        "labplatform.session.idle-timeout", "20m",
                        "labplatform.session.absolute-lifetime", "6h",
                        "labplatform.session.ended-retention", "30d")))
                .bindOrCreate("labplatform.session", SessionProperties.class);

        assertThat(bound.idleTimeout()).isEqualTo(Duration.ofMinutes(20));
        assertThat(bound.absoluteLifetime()).isEqualTo(Duration.ofHours(6));
        assertThat(bound.endedRetention()).isEqualTo(Duration.ofDays(30));
    }

    @Test
    void eachRangeIsAcceptedAtBothEnds() {
        // The idle limit: 5 and 60 minutes, and any whole second between.
        assertThat(new SessionProperties(Duration.ofMinutes(5), ABSOLUTE, RETENTION).idleTimeout())
                .isEqualTo(Duration.ofMinutes(5));
        assertThat(new SessionProperties(Duration.ofMinutes(60), ABSOLUTE, RETENTION).idleTimeout())
                .isEqualTo(Duration.ofMinutes(60));
        assertThat(new SessionProperties(Duration.ofSeconds(901), ABSOLUTE, RETENTION).idleTimeout())
                .isEqualTo(Duration.ofSeconds(901));
        // The absolute lifetime: equal to the idle limit, and 8 hours.
        assertThat(new SessionProperties(IDLE, IDLE, RETENTION).absoluteLifetime())
                .isEqualTo(IDLE);
        assertThat(new SessionProperties(Duration.ofMinutes(60), Duration.ofHours(8), RETENTION).absoluteLifetime())
                .isEqualTo(Duration.ofHours(8));
        // The retention: one hour and 90 days.
        assertThat(new SessionProperties(IDLE, ABSOLUTE, Duration.ofHours(1)).endedRetention())
                .isEqualTo(Duration.ofHours(1));
        assertThat(new SessionProperties(IDLE, ABSOLUTE, Duration.ofDays(90)).endedRetention())
                .isEqualTo(Duration.ofDays(90));
    }

    @Test
    void anIdleLimitOutsideFiveToSixtyMinutesOrNotWholeSecondsIsRefused() {
        for (Duration idle : new Duration[] {
            Duration.ofMinutes(5).minusSeconds(1),
            Duration.ofMinutes(60).plusSeconds(1),
            Duration.ZERO,
            Duration.ofMinutes(15).plusMillis(500),
            Duration.ofMinutes(15).plusNanos(1)
        }) {
            assertThatThrownBy(() -> new SessionProperties(idle, ABSOLUTE, RETENTION))
                    .as("idle limit %s", idle)
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessage(SessionProperties.IDLE_REFUSED);
        }
    }

    @Test
    void anAbsoluteLifetimeBelowTheIdleLimitOrAboveEightHoursIsRefused() {
        for (Duration absolute :
                new Duration[] {IDLE.minusSeconds(1), Duration.ofHours(8).plusSeconds(1), Duration.ofHours(12)}) {
            assertThatThrownBy(() -> new SessionProperties(IDLE, absolute, RETENTION))
                    .as("absolute lifetime %s", absolute)
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessage(SessionProperties.ABSOLUTE_REFUSED);
        }
        // The comparison is with the idle limit as set, not with its default.
        assertThatThrownBy(() -> new SessionProperties(Duration.ofMinutes(60), Duration.ofMinutes(59), RETENTION))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage(SessionProperties.ABSOLUTE_REFUSED);
    }

    /**
     * Unit M3-U4, final code review, suggestion 1: the absolute lifetime is whole seconds too, so the deadline the
     * session service returns is the instant stored (PgJDBC would round a fraction of a microsecond). Each refused value
     * lies inside the range (at least the idle limit, at most 8 hours), so only the whole-seconds rule refuses it; the
     * positive control, a whole second just under 8 hours, is accepted.
     */
    @Test
    void anAbsoluteLifetimeNotInWholeSecondsIsRefused() {
        assertThat(new SessionProperties(IDLE, Duration.ofHours(8).minusSeconds(1), RETENTION).absoluteLifetime())
                .isEqualTo(Duration.ofHours(8).minusSeconds(1));
        for (Duration absolute : new Duration[] {
            Duration.ofHours(8).minusNanos(400), Duration.ofHours(2).plusMillis(500), IDLE.plusNanos(1)
        }) {
            assertThatThrownBy(() -> new SessionProperties(IDLE, absolute, RETENTION))
                    .as("absolute lifetime %s", absolute)
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessage(SessionProperties.ABSOLUTE_REFUSED);
        }
    }

    @Test
    void aRetentionOutsideOneHourToNinetyDaysIsRefused() {
        for (Duration retention : new Duration[] {
            Duration.ofHours(1).minusSeconds(1), Duration.ofDays(90).plusSeconds(1), Duration.ZERO, Duration.ofDays(365)
        }) {
            assertThatThrownBy(() -> new SessionProperties(IDLE, ABSOLUTE, retention))
                    .as("retention %s", retention)
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessage(SessionProperties.RETENTION_REFUSED);
        }
    }

    /**
     * Each refusal names its setting and holds no number of a refused value: they are constants of the record (the
     * tests above compare the thrown message with them), which is what Amendment 26's failure analyzer needs to let the
     * text through.
     */
    @Test
    void eachRefusalNamesItsSettingAndNeverAValue() {
        assertThat(SessionProperties.IDLE_REFUSED).startsWith("labplatform.session.idle-timeout ");
        assertThat(SessionProperties.ABSOLUTE_REFUSED).startsWith("labplatform.session.absolute-lifetime ");
        assertThat(SessionProperties.RETENTION_REFUSED).startsWith("labplatform.session.ended-retention ");
        assertThat(SessionProperties.IDLE_REFUSED).contains("5 to 60 minutes");
        assertThat(SessionProperties.ABSOLUTE_REFUSED).contains("whole seconds").contains("8 hours");
        assertThat(SessionProperties.RETENTION_REFUSED).contains("one hour to 90 days");
    }
}
