package gy.gov.moh.nphrl.labplatform.shared.internal;

import gy.gov.moh.nphrl.labplatform.shared.EntryProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/** Settings of sample registration and result entry (plan S2.13): {@code labplatform.entry.*}. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(EntryProperties.class)
class EntryConfiguration {}
