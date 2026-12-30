package gy.gov.moh.nphrl.labplatform.shared.internal;

import java.util.Objects;

/**
 * The start was refused because the installation does not say, or contradicts itself about, whether it holds real or
 * synthetic data (main-application plan, section 5d, step M4.31). It holds one of five fixed pairs of texts and never a
 * value that was given: a text names at most the profiles, the setting and its two allowed words. No action leads an
 * operator towards the wrong flag: each says what to do for real data and for made-up data, not how to silence the
 * refusal.
 */
public final class InstallationRefusedException extends IllegalStateException {

    /** Why a start is refused, with the texts the operator reads. */
    public enum Reason {
        MALFORMED("labplatform.data.installation must be exactly real or synthetic.", "Correct the setting."),
        PROD_CONTRADICTED(
                "The prod profile makes this a real installation, but labplatform.data.installation says synthetic.",
                "If this installation holds real data, remove the setting or make it real. If its data is made up,"
                        + " start it with the dev, demo or ci profile and without prod."),
        SYNTHETIC_PROFILE_CONTRADICTED(
                "The dev, demo or ci profile makes this a synthetic installation, but labplatform.data.installation"
                        + " says real.",
                "If this installation holds real data, start it with the prod profile and without dev, demo or ci."
                        + " Remove the setting only if all its data is made up."),
        SYNTHETIC_OUTSIDE_TESTS(
                "labplatform.data.installation=synthetic is accepted only in tests.",
                "For made-up data, start with the dev, demo or ci profile; for real data, start with the prod"
                        + " profile."),
        NOT_STATED(
                "This installation has not stated whether it holds real or synthetic data.",
                "For real data, start with the prod profile or set labplatform.data.installation to real; for made-up"
                        + " data, start with the dev, demo or ci profile.");

        private final String description;
        private final String action;

        Reason(String description, String action) {
            this.description = description;
            this.action = action;
        }
    }

    private final Reason reason;

    public InstallationRefusedException(Reason reason) {
        super(Objects.requireNonNull(reason, "reason").description);
        this.reason = reason;
    }

    /** What is wrong, as a fixed text. */
    public String description() {
        return reason.description;
    }

    /** What to do about it, as a fixed text. */
    public String action() {
        return reason.action;
    }
}
