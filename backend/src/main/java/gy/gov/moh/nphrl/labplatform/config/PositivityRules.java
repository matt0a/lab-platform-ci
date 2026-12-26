package gy.gov.moh.nphrl.labplatform.config;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Which interpretation codes count as positive, and which are left out of the positivity denominator, per configured
 * test ({@code positiveValues} and {@code excludeFromPositivityDenominator} in the department file,
 * department-config skill). Part of the config module's public API, first used by the daily rollups (step S2.4a).
 *
 * <p>Call inside the caller's transaction and access scope: only departments the scope can see are answered.
 */
public interface PositivityRules {

    /**
     * The rule of {@code testDefinitionId} in {@code departmentId}; empty when the scope cannot see the department, or
     * the test is not in the department's configuration (unknown, another department's, or not configured).
     *
     * @throws IllegalStateException with no access scope (fail closed) or outside a transaction
     */
    Optional<PositivityRule> forTest(UUID departmentId, UUID testDefinitionId);

    /**
     * One test's positivity rule.
     *
     * @param positiveValues interpretation codes counted as positive; empty for numeric tests (no positivity)
     * @param excludedFromDenominator interpretation codes counted neither as positive nor as negative, e.g. {@code EQV}
     */
    record PositivityRule(List<String> positiveValues, List<String> excludedFromDenominator) {

        public PositivityRule {
            positiveValues = List.copyOf(positiveValues);
            excludedFromDenominator = List.copyOf(excludedFromDenominator);
        }

        /** No positivity (numeric or unconfigured tests). */
        public static final PositivityRule NONE = new PositivityRule(List.of(), List.of());

        /** True if the test has a positivity rate at all. */
        public boolean hasPositivity() {
            return !positiveValues.isEmpty();
        }
    }
}
