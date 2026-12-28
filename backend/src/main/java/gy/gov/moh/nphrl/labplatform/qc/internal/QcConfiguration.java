package gy.gov.moh.nphrl.labplatform.qc.internal;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/** Infrastructure of the QC module: its settings (plan S2.3b). */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(QcProperties.class)
class QcConfiguration {}
