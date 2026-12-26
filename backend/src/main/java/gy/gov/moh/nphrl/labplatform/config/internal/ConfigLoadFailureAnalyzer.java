package gy.gov.moh.nphrl.labplatform.config.internal;

import gy.gov.moh.nphrl.labplatform.shared.FailureAnalyzerOrder;
import org.springframework.boot.diagnostics.AbstractFailureAnalyzer;
import org.springframework.boot.diagnostics.FailureAnalysis;
import org.springframework.core.annotation.Order;

/**
 * Turns {@link ConfigLoadException} into Spring Boot's short "APPLICATION FAILED TO START" report with the
 * exception's fixed message. Registered in {@code META-INF/spring.factories}.
 */
@Order(FailureAnalyzerOrder.SPECIFIC)
class ConfigLoadFailureAnalyzer extends AbstractFailureAnalyzer<ConfigLoadException> {

    @Override
    protected FailureAnalysis analyze(Throwable rootFailure, ConfigLoadException cause) {
        return new FailureAnalysis(
                "The department configuration could not be loaded: " + cause.getMessage(),
                ConfigLoadException.ACTION,
                cause);
    }
}
