package gy.gov.moh.nphrl.labplatform.retention.internal;

import gy.gov.moh.nphrl.labplatform.shared.FailureAnalyzerOrder;
import org.springframework.boot.diagnostics.AbstractFailureAnalyzer;
import org.springframework.boot.diagnostics.FailureAnalysis;
import org.springframework.core.annotation.Order;

/**
 * Turns {@link RetentionStartRefusedException} into Spring Boot's short "APPLICATION FAILED TO START" report instead of
 * a stack trace (the pattern of {@code PurgeSwitchRefusedFailureAnalyzer}, Amendment 18), from the exception's fixed
 * texts only. Registered in {@code META-INF/spring.factories}. It finds the exception anywhere in the cause chain, so
 * the bean-creation exceptions that wrap a refusal from a constructor do not hide it.
 */
@Order(FailureAnalyzerOrder.SPECIFIC)
class RetentionStartRefusedFailureAnalyzer extends AbstractFailureAnalyzer<RetentionStartRefusedException> {

    @Override
    protected FailureAnalysis analyze(Throwable rootFailure, RetentionStartRefusedException cause) {
        return new FailureAnalysis(cause.description(), cause.action(), cause);
    }
}
