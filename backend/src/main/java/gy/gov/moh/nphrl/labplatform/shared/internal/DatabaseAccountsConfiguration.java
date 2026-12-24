package gy.gov.moh.nphrl.labplatform.shared.internal;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/** Settings of the database accounts (main-application plan M4.2): {@code labplatform.db.*}. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(DatabaseAccountsProperties.class)
class DatabaseAccountsConfiguration {}
