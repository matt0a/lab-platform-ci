package gy.gov.moh.nphrl.labplatform.shared;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.SQLException;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.DataIntegrityViolationException;

/**
 * The entry lock limit ({@code labplatform.entry.lock-timeout}, plan S2.13) is bounded and validated when the
 * application starts, and a lock timeout is recognised by its SQLSTATE wherever it sits in the cause chain.
 */
class EntryPropertiesTest {

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(EntryProperties.class)
    static class Settings {}

    private final ApplicationContextRunner context =
            new ApplicationContextRunner().withUserConfiguration(Settings.class);

    @Test
    void theDefaultIsThirtySeconds() {
        assertThat(new EntryProperties(null).lockTimeout()).isEqualTo(Duration.ofSeconds(30));
        context.run(started ->
                assertThat(started.getBean(EntryProperties.class).lockTimeout()).isEqualTo(Duration.ofSeconds(30)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"PT0S", "-PT1S", "PT0.0001S", "PT24H0.001S", "P2D"})
    void aLimitOutsideTheBoundsIsRefused(String value) {
        assertThatThrownBy(() -> new EntryProperties(Duration.parse(value)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage(EntryProperties.INVALID_LOCK_TIMEOUT);
    }

    @ParameterizedTest
    @ValueSource(strings = {"PT0.001S", "PT1S", "PT30S", "PT24H"})
    void aLimitWithinTheBoundsIsAccepted(String value) {
        assertThat(new EntryProperties(Duration.parse(value)).lockTimeout()).isEqualTo(Duration.parse(value));
    }

    @Test
    void anInvalidLimitStopsStartupWithTheFixedMessage() {
        context.withPropertyValues("labplatform.entry.lock-timeout=PT0S").run(started -> {
            assertThat(started).hasFailed();
            assertThat(started.getStartupFailure()).rootCause().hasMessage(EntryProperties.INVALID_LOCK_TIMEOUT);
        });
    }

    @Test
    void aConfiguredLimitIsBound() {
        context.withPropertyValues("labplatform.entry.lock-timeout=PT2S")
                .run(started -> assertThat(
                                started.getBean(EntryProperties.class).lockTimeout())
                        .isEqualTo(Duration.ofSeconds(2)));
    }

    @Test
    void theSettingIsInWholeMilliseconds() {
        assertThat(BoundedLockWaits.setting(Duration.ofSeconds(1))).isEqualTo("1000ms");
        assertThat(BoundedLockWaits.setting(Duration.ofMillis(1))).isEqualTo("1ms");
        assertThatThrownBy(() -> BoundedLockWaits.setting(Duration.ZERO)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> BoundedLockWaits.setting(null)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aLockTimeoutIsRecognisedAnywhereInTheCauseChain() {
        SQLException timeout = new SQLException("canceling statement due to lock timeout", "55P03");
        SQLException other = new SQLException("duplicate key", "23505");

        assertThat(BoundedLockWaits.isLockTimeout(timeout)).isTrue();
        assertThat(BoundedLockWaits.isLockTimeout(new CannotAcquireLockException("wrapped", timeout)))
                .isTrue();
        assertThat(BoundedLockWaits.isLockTimeout(
                        new IllegalStateException("outer", new CannotAcquireLockException("wrapped", timeout))))
                .isTrue();
        assertThat(BoundedLockWaits.isLockTimeout(new DataIntegrityViolationException("other", other)))
                .isFalse();
        assertThat(BoundedLockWaits.isLockTimeout(new IllegalStateException("no SQL")))
                .isFalse();
        assertThat(BoundedLockWaits.isLockTimeout(null)).isFalse();
    }

    @Test
    void theRecordBusyAnswerIsFixed() {
        RecordBusyException busy = new RecordBusyException();

        assertThat(busy.getStatusCode().value()).isEqualTo(503);
        assertThat(busy.getBody().getType()).isEqualTo(RecordBusyException.TYPE);
        assertThat(busy.getBody().getType().toString()).endsWith("/problems/record-busy");
        assertThat(busy.getBody().getTitle()).isEqualTo("This record is busy");
        assertThat(busy.getBody().getDetail()).isEqualTo(RecordBusyException.DETAIL);
        assertThat(busy.getHeaders().getFirst("Retry-After")).isEqualTo("5");
        assertThat(busy.getCause()).isNull();
    }
}
