package gy.gov.moh.nphrl.labplatform.identity.internal;

import gy.gov.moh.nphrl.labplatform.shared.FailureAnalyzerOrder;
import org.springframework.boot.diagnostics.AbstractFailureAnalyzer;
import org.springframework.boot.diagnostics.FailureAnalysis;
import org.springframework.core.annotation.Order;

/**
 * Turns {@link InvalidJwtSecretException} into Spring Boot's short "APPLICATION FAILED TO START" report
 * instead of a stack trace. Uses only the exception's fixed message, never the configured value.
 * Registered in {@code META-INF/spring.factories}.
 */
@Order(FailureAnalyzerOrder.SPECIFIC)
class InvalidJwtSecretFailureAnalyzer extends AbstractFailureAnalyzer<InvalidJwtSecretException> {

    @Override
    protected FailureAnalysis analyze(Throwable rootFailure, InvalidJwtSecretException cause) {
        String description = cause.getMessage().replace(" " + InvalidJwtSecretException.ACTION, "");
        return new FailureAnalysis(description, InvalidJwtSecretException.ACTION, cause);
    }
}
