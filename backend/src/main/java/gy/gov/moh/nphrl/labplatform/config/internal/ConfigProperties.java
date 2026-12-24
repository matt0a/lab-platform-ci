package gy.gov.moh.nphrl.labplatform.config.internal;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Where the department configuration files live ({@code labplatform.config.*}).
 *
 * @param location base location of {@code departments/} and {@code forms/}: the files packaged with the application
 *     by default; tests point it at a copy (e.g. {@code file:/tmp/config/}) to simulate a new or changed version
 */
@ConfigurationProperties("labplatform.config")
record ConfigProperties(@DefaultValue("classpath:config/") String location) {}
