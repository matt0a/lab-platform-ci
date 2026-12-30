package gy.gov.moh.nphrl.labplatform.shared.internal;

import gy.gov.moh.nphrl.labplatform.shared.FailureAnalyzerOrder;
import org.springframework.boot.diagnostics.AbstractFailureAnalyzer;
import org.springframework.boot.diagnostics.FailureAnalysis;
import org.springframework.core.annotation.Order;

/**
 * Turns {@link InstallationRefusedException} into Spring Boot's short "APPLICATION FAILED TO START" report, from the
 * exception's fixed texts only (main-application plan, section 5d, step M4.31b). Without it an operator would see no
 * reason: the redacting log appender withholds every exception's message. Registered in
 * {@code META-INF/spring.factories}, with the order of the application's specific analyzers (pinned by
 * {@code FailureAnalyzerOrderTest}).
 */
@Order(FailureAnalyzerOrder.SPECIFIC)
class InstallationRefusedFailureAnalyzer extends AbstractFailureAnalyzer<InstallationRefusedException> {

    @Override
    protected FailureAnalysis analyze(Throwable rootFailure, InstallationRefusedException cause) {
        return new FailureAnalysis(cause.description(), cause.action(), cause);
    }
}
