package gy.gov.moh.nphrl.labplatform.shared.internal;

import gy.gov.moh.nphrl.labplatform.shared.FailureAnalyzerOrder;
import org.flywaydb.core.api.exception.FlywayValidateException;
import org.springframework.boot.diagnostics.AbstractFailureAnalyzer;
import org.springframework.boot.diagnostics.FailureAnalysis;
import org.springframework.core.annotation.Order;

/**
 * Turns a failed Flyway VALIDATION into Spring Boot's short "APPLICATION FAILED TO START" report (plan M2.6c,
 * Amendment 13). No logger keeps an exception's message, so a failed start is read from the failure analysers'
 * reports, the class names and SQLSTATE of the redacted chain under {@code Application run failed}, and the database's
 * own log; this report puts Flyway's validation text back in front of the operator.
 *
 * <p>It answers for {@link FlywayValidateException} only. Flyway 12.4.0 builds that exception's message
 * ({@code "Validate failed: " + errorDetails.errorMessage + "\n" + allValidateMessages + ...}, thrown from
 * {@code Flyway.migrate()} and {@code Flyway.validate()}) from migration versions, descriptions, checksums and the
 * schema's name, never from a row of the application's tables. A failed MIGRATION ({@code FlywaySqlException}, whose
 * message repeats the database's) gets no analyser, on purpose: the database's message can quote a value. Spring Boot's
 * own analysers stay; none of them analyses a database, JPA or Flyway exception.
 *
 * <p>Registered in {@code META-INF/spring.factories}.
 */
@Order(FailureAnalyzerOrder.SPECIFIC)
class FlywayValidationFailureAnalyzer extends AbstractFailureAnalyzer<FlywayValidateException> {

    /** What the operator should do. */
    static final String ACTION = "The migration files and the database's migration history (the table"
            + " flyway_schema_history) do not agree. A migration that has been applied is never edited: restore the"
            + " file as it was and add a new migration for the change. If the database belongs to another version of"
            + " the application, start that version instead.";

    @Override
    protected FailureAnalysis analyze(Throwable rootFailure, FlywayValidateException cause) {
        return new FailureAnalysis(cause.getMessage(), ACTION, cause);
    }
}
