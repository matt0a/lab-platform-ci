package gy.gov.moh.nphrl.labplatform.shared.internal;

import gy.gov.moh.nphrl.labplatform.shared.FailureAnalyzerOrder;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;
import org.springframework.boot.context.config.InactiveConfigDataAccessException;
import org.springframework.boot.context.config.InvalidConfigDataPropertyException;
import org.springframework.boot.diagnostics.FailureAnalysis;
import org.springframework.boot.diagnostics.FailureAnalyzer;
import org.springframework.core.annotation.Order;

/**
 * Turns two refusals of Spring Boot's configuration loading into its "APPLICATION FAILED TO START" report
 * (main-application plan, Amendment 22, change (d), step M2.6r). Without it the operator would see class names only:
 * the start fails while its configuration loads, under the first logging configuration, which withholds every
 * exception's message. No analyzer of Spring Boot's handles either (fact 10).
 *
 * <ul>
 *   <li>{@link InvalidConfigDataPropertyException}: a loaded configuration document holds a property Spring Boot
 *       refuses there, such as the legacy {@code spring.profiles};
 *   <li>{@link InactiveConfigDataAccessException}: a document activated on a profile that is not active sets
 *       {@code spring.profiles.include}.
 * </ul>
 *
 * The description is the exception's own message: the property's name, the location and the origin (file, line and
 * column), never the property's value. That is a <b>deliberate disclosure of metadata</b>: a file name, a location or
 * a property-source name is supplied text, which {@code ENVIRONMENT.md} says never to put a secret in; the console's
 * encoder still replaces an identifier-shaped part.
 *
 * <p>It answers for whichever of the two comes first in the failure's chain. Registered in
 * {@code META-INF/spring.factories}; no order of its own.
 */
@Order(FailureAnalyzerOrder.SPECIFIC)
class ConfigDataPropertyFailureAnalyzer implements FailureAnalyzer {

    /** What the operator should do about a refused property. */
    static final String INVALID_ACTION = "Correct the configuration file the description names, at the place it"
            + " gives: remove the property, or replace it as the description says.";

    /** What the operator should do about a property in a document that is not active. */
    static final String INACTIVE_ACTION = "Correct the configuration file the description names, at the place it"
            + " gives: a document activated on a profile that is not active may not include other profiles; move the"
            + " setting into a document that is always active, or remove it.";

    @Override
    public FailureAnalysis analyze(Throwable failure) {
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Throwable cause = failure; cause != null && seen.add(cause); cause = cause.getCause()) {
            if (cause instanceof InvalidConfigDataPropertyException invalid) {
                return new FailureAnalysis(invalid.getMessage(), INVALID_ACTION, invalid);
            }
            if (cause instanceof InactiveConfigDataAccessException inactive) {
                return new FailureAnalysis(inactive.getMessage(), INACTIVE_ACTION, inactive);
            }
        }
        return null;
    }
}
