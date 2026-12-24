package gy.gov.moh.nphrl.labplatform.analytics.internal;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Infrastructure of the daily rollups (plan S2.4a): their settings and {@code @Scheduled} support for the nightly
 * rebuild (the first scheduled job of the application).
 */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@EnableConfigurationProperties(RollupProperties.class)
class RollupConfiguration {}
