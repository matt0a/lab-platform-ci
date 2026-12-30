package gy.gov.moh.nphrl.labplatform.testsupport;

import gy.gov.moh.nphrl.labplatform.shared.InstallationData;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;

/**
 * Gives every {@code @DataJpaTest} slice its {@link InstallationData} (main-application plan, section 5d, step M4.32). A
 * slice scans no component, yet Hibernate builds the listener of every scanned entity with the session factory, and
 * that listener needs the bean.
 *
 * <p>No test class names this configuration: it is listed in the test resource
 * {@code META-INF/spring/org.springframework.boot.data.jpa.test.autoconfigure.AutoConfigureDataJpa.imports}, which
 * {@code @DataJpaTest} itself loads (Spring Boot reads every file of that name on the class path). So a new slice has
 * the bean without asking, and a full context, which never reads that list, keeps the one scanned bean.
 */
@TestConfiguration(proxyBeanMethods = false)
public class InstallationDataSliceConfiguration {

    @Bean
    @ConditionalOnMissingBean
    InstallationData installationData(Environment environment) {
        return new InstallationData(environment);
    }
}
