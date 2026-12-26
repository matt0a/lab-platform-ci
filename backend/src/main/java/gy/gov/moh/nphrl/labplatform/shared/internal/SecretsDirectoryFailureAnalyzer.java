package gy.gov.moh.nphrl.labplatform.shared.internal;

import gy.gov.moh.nphrl.labplatform.shared.FailureAnalyzerOrder;
import gy.gov.moh.nphrl.labplatform.shared.internal.SecretsDirectoryGuard.SecretsDirectoryException;
import org.springframework.boot.diagnostics.AbstractFailureAnalyzer;
import org.springframework.boot.diagnostics.FailureAnalysis;
import org.springframework.core.annotation.Order;

/**
 * Turns a refused secrets directory into Spring Boot's "APPLICATION FAILED TO START" report (main-application plan,
 * Amendment 22, change (d), step M2.6q). The start fails while its configuration loads, before Spring Boot's logging
 * configuration, and the first logging configuration withholds every exception's message, so without this report the
 * operator would see class names only.
 *
 * <p>The report is a <b>deliberate disclosure of metadata</b>: it repeats {@link SecretsDirectoryException}'s message,
 * which is fixed text and the names of the files found (never their contents: {@code SecretsDirectoryGuard} reads
 * names only). A file name is supplied text and could itself hold a secret, which {@code ENVIRONMENT.md} forbids; the
 * console's encoder still replaces an identifier-shaped name.
 *
 * <p>Registered in {@code META-INF/spring.factories}. No order of its own: it answers for one exception type, which no
 * analyzer of Spring Boot's handles.
 */
@Order(FailureAnalyzerOrder.SPECIFIC)
class SecretsDirectoryFailureAnalyzer extends AbstractFailureAnalyzer<SecretsDirectoryException> {

    /** What the operator should do. */
    static final String ACTION = "Remove the files the description names from the secrets directory"
            + " (LABPLATFORM_SECRETS_DIR, /run/secrets/ by default). Only the file names in the \"File\" column of the"
            + " \"Secrets\" table in backend/ENVIRONMENT.md may be there.";

    @Override
    protected FailureAnalysis analyze(Throwable rootFailure, SecretsDirectoryException cause) {
        return new FailureAnalysis(cause.getMessage(), ACTION, cause);
    }
}
