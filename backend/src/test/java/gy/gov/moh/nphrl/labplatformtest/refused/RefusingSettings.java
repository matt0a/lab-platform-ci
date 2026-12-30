package gy.gov.moh.nphrl.labplatformtest.refused;

import gy.gov.moh.nphrl.labplatform.shared.logging.MarkerAssertions;
import gy.gov.moh.nphrl.labplatform.shared.logging.SyntheticMarkers;

/**
 * A settings record outside the application's package (plan M2.6w, case (b)): its package does not start with
 * {@code gy.gov.moh.nphrl.labplatform.}, the dot included. Its constructor refuses every value with a registry marker in
 * its message, so a binding of it fails without a property, and the refusal's message is what Spring Boot's own report
 * would print as its reason. Bound only by {@code RefusedSettingFailureAnalyzerTest}, through Spring Boot's
 * {@code Binder}.
 *
 * @param value any text; always refused
 */
public record RefusingSettings(String value) {

    public RefusingSettings {
        if (refusesEveryValue()) {
            throw MarkerAssertions.exception(IllegalArgumentException.class, SyntheticMarkers.REFUSED_REASON_NOTE);
        }
    }

    /** Always true: written as a call, so that the constructor can still complete normally for the compiler. */
    private static boolean refusesEveryValue() {
        return true;
    }
}
