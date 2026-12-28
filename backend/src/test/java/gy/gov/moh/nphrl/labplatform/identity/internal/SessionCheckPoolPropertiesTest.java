package gy.gov.moh.nphrl.labplatform.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

/**
 * The session-check pool's three settings (main-application plan M3.10a, section 5a (c), "A fresh snapshot on its own
 * connection"): the defaults the plan states (2 connections, 1 second for a connection, 1 second for the answer), each
 * range at both ends, and the fixed refusals that name the setting and never the value. No Spring context.
 */
class SessionCheckPoolPropertiesTest {

    private static final Duration ONE_SECOND = Duration.ofSeconds(1);

    @Test
    void theDefaultsAreThePlansWhenNothingIsSet() {
        SessionCheckPoolProperties bound = new Binder(new MapConfigurationPropertySource(Map.of("unrelated", "x")))
                .bindOrCreate("labplatform.session.check-pool", SessionCheckPoolProperties.class);

        assertThat(bound.size()).isEqualTo(2);
        assertThat(bound.connectionTimeout()).isEqualTo(ONE_SECOND);
        assertThat(bound.queryTimeout()).isEqualTo(ONE_SECOND);
    }

    @Test
    void theSettingsBindFromTheirNames() {
        SessionCheckPoolProperties bound = new Binder(new MapConfigurationPropertySource(Map.of(
                        "labplatform.session.check-pool.size", "4",
                        "labplatform.session.check-pool.connection-timeout", "500ms",
                        "labplatform.session.check-pool.query-timeout", "3s")))
                .bindOrCreate("labplatform.session.check-pool", SessionCheckPoolProperties.class);

        assertThat(bound.size()).isEqualTo(4);
        assertThat(bound.connectionTimeout()).isEqualTo(Duration.ofMillis(500));
        assertThat(bound.queryTimeout()).isEqualTo(Duration.ofSeconds(3));
    }

    @Test
    void eachRangeIsAcceptedAtBothEnds() {
        new SessionCheckPoolProperties(1, Duration.ofMillis(250), ONE_SECOND);
        new SessionCheckPoolProperties(10, Duration.ofSeconds(10), Duration.ofSeconds(10));
    }

    @Test
    void aSizeOutsideOneToTenIsRefused() {
        for (int size : new int[] {0, -1, 11}) {
            assertThatThrownBy(() -> new SessionCheckPoolProperties(size, ONE_SECOND, ONE_SECOND))
                    .as("size %d", size)
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessage(SessionCheckPoolProperties.SIZE_REFUSED);
        }
    }

    @Test
    void aConnectionTimeoutOutsideItsRangeIsRefused() {
        for (Duration timeout : new Duration[] {Duration.ofMillis(249), Duration.ZERO, Duration.ofMillis(10_001)}) {
            assertThatThrownBy(() -> new SessionCheckPoolProperties(2, timeout, ONE_SECOND))
                    .as("connection time-out %s", timeout)
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessage(SessionCheckPoolProperties.CONNECTION_TIMEOUT_REFUSED);
        }
    }

    /** JDBC's query time-out is in whole seconds, so a fraction is refused rather than silently cut. */
    @Test
    void aQueryTimeoutOutsideItsRangeOrNotWholeSecondsIsRefused() {
        for (Duration timeout :
                new Duration[] {Duration.ofMillis(999), Duration.ZERO, Duration.ofSeconds(11), Duration.ofMillis(1_500)
                }) {
            assertThatThrownBy(() -> new SessionCheckPoolProperties(2, ONE_SECOND, timeout))
                    .as("query time-out %s", timeout)
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessage(SessionCheckPoolProperties.QUERY_TIMEOUT_REFUSED);
        }
    }

    /**
     * Each refusal names its setting. They are constants of the record (the tests above compare the thrown message with
     * them), which is what Amendment 26's failure analyzer needs to stay silent and let the text through.
     */
    @Test
    void eachRefusalNamesItsSetting() {
        assertThat(SessionCheckPoolProperties.SIZE_REFUSED).startsWith("labplatform.session.check-pool.size ");
        assertThat(SessionCheckPoolProperties.CONNECTION_TIMEOUT_REFUSED)
                .startsWith("labplatform.session.check-pool.connection-timeout ");
        assertThat(SessionCheckPoolProperties.QUERY_TIMEOUT_REFUSED)
                .startsWith("labplatform.session.check-pool.query-timeout ");
    }
}
