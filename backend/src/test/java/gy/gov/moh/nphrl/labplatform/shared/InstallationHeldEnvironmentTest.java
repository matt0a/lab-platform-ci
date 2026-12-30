package gy.gov.moh.nphrl.labplatform.shared;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import gy.gov.moh.nphrl.labplatform.shared.internal.InstallationRefusedException;
import gy.gov.moh.nphrl.labplatform.shared.internal.InstallationRefusedException.Reason;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.context.support.PropertySourcesPlaceholderConfigurer;
import org.springframework.core.env.Environment;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.PropertySource;
import org.springframework.mock.env.MockEnvironment;

/**
 * A configuration source that holds an environment refuses the start (main-application plan, section 5d, step M4.33f). A
 * class of its own, apart from {@link InstallationDataTest}: it hands an environment to Spring's placeholder configurer,
 * and in a file that does so {@code DotEnvStandInScanTest} counts every profile set beside one as a start. This file names
 * the one profile it sets, whose file imports nothing of a developer's, so the scan stays as strict here as anywhere.
 */
class InstallationHeldEnvironmentTest {

    /** Spring's own holder, as its placeholder configurer makes it; it answers nothing for the setting's own name. */
    @Test
    void aSourceThatHoldsAnEnvironmentIsRefused() {
        MockEnvironment inside = new MockEnvironment();
        inside.getPropertySources()
                .addLast(new MapPropertySource("inside", Map.of("LABPLATFORM_DATA_INSTALLATION", "real")));
        PropertySourcesPlaceholderConfigurer configurer = new PropertySourcesPlaceholderConfigurer();
        configurer.setEnvironment(inside);
        configurer.postProcessBeanFactory(new DefaultListableBeanFactory());
        PropertySource<?> holder =
                configurer.getAppliedPropertySources().iterator().next();
        assertThat(holder.getSource()).isInstanceOf(Environment.class);
        assertThat(holder.getProperty(InstallationData.SETTING))
                .as("the holder's answer")
                .isNull();

        MockEnvironment environment = new MockEnvironment();
        environment.setActiveProfiles("ci");
        environment
                .getPropertySources()
                .addLast(new MapPropertySource("strong", Map.of(InstallationData.SETTING, "synthetic")));
        environment.getPropertySources().addLast(holder);
        Throwable refusal = catchThrowable(() -> new InstallationData(environment));

        InstallationRefusedException expected = new InstallationRefusedException(Reason.UNKNOWN_SOURCE);
        assertThat(refusal)
                .isInstanceOf(InstallationRefusedException.class)
                .hasMessage(expected.description())
                .hasNoCause();
    }
}
