package gy.gov.moh.nphrl.labplatform.exports.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.ConfigurationPropertiesBindException;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/**
 * {@code labplatform.exports.max-rows} (plan S3.1: default 100,000) and {@code labplatform.exports.max-concurrent}
 * (privacy review S3.1: default 2), both validated at startup.
 */
class ExportPropertiesTest {

    private final ApplicationContextRunner runner =
            new ApplicationContextRunner().withUserConfiguration(ExportConfiguration.class);

    @Test
    void defaultsTo100000RowsAndTwoAtATime() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(ExportProperties.class).maxRows()).isEqualTo(100_000);
            assertThat(context.getBean(ExportProperties.class).maxConcurrent()).isEqualTo(2);
        });
        assertThat(new ExportProperties(null, null).maxRows()).isEqualTo(100_000);
        assertThat(new ExportProperties(null, null).maxConcurrent()).isEqualTo(2);
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 25, 100_000, ExportProperties.LARGEST_MAX_ROWS})
    void acceptsARowLimitWithinTheBounds(int value) {
        runner.withPropertyValues("labplatform.exports.max-rows=" + value).run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(ExportProperties.class).maxRows()).isEqualTo(value);
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "-5", "1048576", "2147483647"})
    void refusesARowLimitOutsideTheBoundsAtStartup(String value) {
        runner.withPropertyValues("labplatform.exports.max-rows=" + value).run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure())
                    .isInstanceOf(ConfigurationPropertiesBindException.class)
                    .rootCause()
                    // A fixed text: the refused value is never repeated.
                    .hasMessage(ExportProperties.INVALID_MAX_ROWS);
        });
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 2, ExportProperties.LARGEST_MAX_CONCURRENT})
    void acceptsAConcurrencyLimitWithinTheBounds(int value) {
        runner.withPropertyValues("labplatform.exports.max-concurrent=" + value).run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(ExportProperties.class).maxConcurrent()).isEqualTo(value);
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "-1", "17", "1000"})
    void refusesAConcurrencyLimitOutsideTheBoundsAtStartup(String value) {
        runner.withPropertyValues("labplatform.exports.max-concurrent=" + value).run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure())
                    .isInstanceOf(ConfigurationPropertiesBindException.class)
                    .rootCause()
                    .hasMessage(ExportProperties.INVALID_MAX_CONCURRENT);
        });
    }

    @Test
    void refusesANonNumberAtStartup() {
        runner.withPropertyValues("labplatform.exports.max-rows=lots")
                .run(context -> assertThat(context).hasFailed());
        runner.withPropertyValues("labplatform.exports.max-concurrent=many")
                .run(context -> assertThat(context).hasFailed());
        assertThatThrownBy(() -> new ExportProperties(0, null)).hasMessage(ExportProperties.INVALID_MAX_ROWS);
        assertThatThrownBy(() -> new ExportProperties(null, 0)).hasMessage(ExportProperties.INVALID_MAX_CONCURRENT);
    }
}
