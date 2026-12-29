package gy.gov.moh.nphrl.labplatform.identity.internal;

import gy.gov.moh.nphrl.labplatform.shared.FailureAnalyzerOrder;
import org.springframework.boot.diagnostics.AbstractFailureAnalyzer;
import org.springframework.boot.diagnostics.FailureAnalysis;
import org.springframework.core.annotation.Order;

/**
 * Turns {@link InvalidSeedPasswordException} into Spring Boot's short "APPLICATION FAILED TO START" report
 * instead of a stack trace. Uses only the exception's fixed message, never the configured value.
 * Registered in {@code META-INF/spring.factories}.
 */
@Order(FailureAnalyzerOrder.SPECIFIC)
class InvalidSeedPasswordFailureAnalyzer extends AbstractFailureAnalyzer<InvalidSeedPasswordException> {

    @Override
    protected FailureAnalysis analyze(Throwable rootFailure, InvalidSeedPasswordException cause) {
        String description = cause.getMessage().replace(" " + InvalidSeedPasswordException.ACTION, "");
        return new FailureAnalysis(description, InvalidSeedPasswordException.ACTION, cause);
    }
}
