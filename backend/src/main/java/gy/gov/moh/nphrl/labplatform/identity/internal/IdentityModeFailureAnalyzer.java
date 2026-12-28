package gy.gov.moh.nphrl.labplatform.identity.internal;

import gy.gov.moh.nphrl.labplatform.shared.FailureAnalyzerOrder;
import org.springframework.boot.diagnostics.AbstractFailureAnalyzer;
import org.springframework.boot.diagnostics.FailureAnalysis;
import org.springframework.core.annotation.Order;

/**
 * Turns {@link IdentityModeException} into Spring Boot's short "APPLICATION FAILED TO START" report instead of a stack
 * trace (main-application plan M3.9). Uses only the exception's fixed message, which names settings and profiles and
 * never a value. Registered in {@code META-INF/spring.factories}, with the order of the application's specific
 * analyzers (plan M2.6w, Amendment 26; pinned by {@code FailureAnalyzerOrderTest}).
 */
@Order(FailureAnalyzerOrder.SPECIFIC)
class IdentityModeFailureAnalyzer extends AbstractFailureAnalyzer<IdentityModeException> {

    @Override
    protected FailureAnalysis analyze(Throwable rootFailure, IdentityModeException cause) {
        String description = cause.getMessage().replace(" " + IdentityModeException.ACTION, "");
        return new FailureAnalysis(description, IdentityModeException.ACTION, cause);
    }
}
