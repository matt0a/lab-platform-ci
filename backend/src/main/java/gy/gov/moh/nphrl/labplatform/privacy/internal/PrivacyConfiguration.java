package gy.gov.moh.nphrl.labplatform.privacy.internal;

import gy.gov.moh.nphrl.labplatform.privacy.PrivacyProperties;
import gy.gov.moh.nphrl.labplatform.privacy.SmallCounts;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Binds {@code labplatform.privacy.*} and makes the one engine (plan M4.8). The engine itself has no Spring annotation:
 * it is pure, and tests construct it directly.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(PrivacyProperties.class)
class PrivacyConfiguration {

    @Bean
    SmallCounts smallCounts(PrivacyProperties properties) {
        return new SmallCounts(properties);
    }
}
