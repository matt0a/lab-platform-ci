package gy.gov.moh.nphrl.labplatform.jobs.internal;

import gy.gov.moh.nphrl.labplatform.shared.FailureAnalyzerOrder;
import org.springframework.boot.diagnostics.AbstractFailureAnalyzer;
import org.springframework.boot.diagnostics.FailureAnalysis;
import org.springframework.core.annotation.Order;

/**
 * Turns {@link PurgeSwitchRefusedException} into Spring Boot's short "APPLICATION FAILED TO START" report instead of a
 * stack trace (Amendment 18), from the guard's fixed texts only. Registered in {@code META-INF/spring.factories}.
 * Spring Boot hands every analyzer the whole failure; this one finds the exception anywhere in the cause chain, so the
 * bean-creation exceptions that wrap a refusal from {@link PurgeSwitchGuard}'s constructor do not hide it.
 */
@Order(FailureAnalyzerOrder.SPECIFIC)
class PurgeSwitchRefusedFailureAnalyzer extends AbstractFailureAnalyzer<PurgeSwitchRefusedException> {

    @Override
    protected FailureAnalysis analyze(Throwable rootFailure, PurgeSwitchRefusedException cause) {
        return new FailureAnalysis(PurgeSwitchGuard.SWITCH_REFUSED, PurgeSwitchGuard.SWITCH_REFUSED_ACTION, cause);
    }
}
