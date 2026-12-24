package gy.gov.moh.nphrl.labplatform.files.internal;

import org.springframework.boot.diagnostics.AbstractFailureAnalyzer;
import org.springframework.boot.diagnostics.FailureAnalysis;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;

/**
 * Turns {@link FilesRootRefusedException} into Spring Boot's short "APPLICATION FAILED TO START" report instead of a
 * stack trace (plan M2.13, pre-review point 6), as {@code InvalidJwtSecretFailureAnalyzer} does for the secret. The
 * description is the exception's fixed text and the action is {@link FilesRootRefusedException#ACTION}: neither holds
 * the configured value or a path. Registered in {@code META-INF/spring.factories}.
 *
 * <p>An analyzer of one specific failure, so it carries the order {@code FailureAnalyzerOrder.SPECIFIC} (plan M2.6w,
 * Amendment 26), written as its value because the files module depends on no other module, {@code shared} included;
 * {@code FailureAnalyzerOrderTest} pins the value and the name.
 */
@Order(Ordered.LOWEST_PRECEDENCE - 2) // = FailureAnalyzerOrder.SPECIFIC
class FilesRootRefusedFailureAnalyzer extends AbstractFailureAnalyzer<FilesRootRefusedException> {

    @Override
    protected FailureAnalysis analyze(Throwable rootFailure, FilesRootRefusedException cause) {
        return new FailureAnalysis(cause.getMessage(), FilesRootRefusedException.ACTION, cause);
    }
}
