package gy.gov.moh.nphrl.labplatform.identity.internal;

import java.util.Collection;

/**
 * The start was stopped by the identity mode's rules (main-application plan M3.9, section 5a (a)). Fixed texts that
 * name settings and profiles only, never a value: an unknown mode is not repeated, and a refused seed password is never
 * shown. Reported by {@link IdentityModeFailureAnalyzer}.
 */
public final class IdentityModeException extends IllegalStateException {

    static final String ACTION = "Set labplatform.identity.mode as backend/ENVIRONMENT.md describes under \"Identity"
            + " mode\": local only in the dev, demo, ci and test profiles; oidc everywhere else, with its settings.";

    static final String MISSING = "labplatform.identity.mode is not set. It must be local or oidc.";

    static final String UNKNOWN = "labplatform.identity.mode has a value that is neither local nor oidc.";

    static final String LOCAL_OUTSIDE_SYNTHETIC_PROFILES = "labplatform.identity.mode=local is allowed only when"
            + " every active profile is dev, demo, ci or test, and at least one is active.";

    static final String SEED_PASSWORD_IN_OIDC =
            "SEED_USER_PASSWORD (labplatform.seed.user-password) must not be set when labplatform.identity.mode=oidc.";

    static final String OIDC_SETTINGS_MISSING =
            "labplatform.identity.mode=oidc needs these settings, which are not set: ";

    private IdentityModeException(String message) {
        super(message + " " + ACTION);
    }

    static IdentityModeException missing() {
        return new IdentityModeException(MISSING);
    }

    static IdentityModeException unknown() {
        return new IdentityModeException(UNKNOWN);
    }

    static IdentityModeException localOutsideSyntheticProfiles() {
        return new IdentityModeException(LOCAL_OUTSIDE_SYNTHETIC_PROFILES);
    }

    static IdentityModeException seedPasswordInOidc() {
        return new IdentityModeException(SEED_PASSWORD_IN_OIDC);
    }

    /** @param settings the names of the missing settings (names only, sorted by the caller) */
    static IdentityModeException oidcSettingsMissing(Collection<String> settings) {
        return new IdentityModeException(OIDC_SETTINGS_MISSING + String.join(", ", settings) + ".");
    }
}
