package gy.gov.moh.nphrl.labplatform.imports.internal;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/** Registers the file import's settings ({@link ImportsProperties}; main-application plan 5c (i), S5.10a). */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(ImportsProperties.class)
class ImportsConfiguration {}
