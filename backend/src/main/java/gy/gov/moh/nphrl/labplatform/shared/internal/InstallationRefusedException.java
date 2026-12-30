package gy.gov.moh.nphrl.labplatform.shared.internal;

import java.util.Objects;

/**
 * The start was refused because the installation does not say, or contradicts itself about, whether it holds real or
 * synthetic data (main-application plan, section 5d, steps M4.31 to M4.33f). It holds one of eight fixed pairs of texts
 * and never a value that was given: a text names at most the profiles, the setting and its two allowed words, and Spring
 * Boot's JSON setting. No action leads an operator towards the wrong flag: each says what to do for real data and for
 * made-up data, not how to silence the refusal. {@link Reason#UNKNOWN_SOURCE} alone has no such choice to offer: the
 * start is not to be made at all. No text says which sources are at fault, since what a source calls itself can hold a
 * folder's path or a file's name.
 */
public final class InstallationRefusedException extends IllegalStateException {

    /** Why a start is refused, with the texts the operator reads. */
    public enum Reason {
        MALFORMED(
                "labplatform.data.installation must be exactly real or synthetic.",
                "Look in the configuration files, the environment variables and the start command, also for a value that"
                        + " another one overrides. If this installation holds real data, change the value to real, and"
                        + " start without dev, demo or ci. Remove it only if all the data is made up, and then start with"
                        + " the dev, demo or ci profile and without prod. The setting is one word under exactly this"
                        + " name: not a list, and nothing added after the name. If you are not sure, treat the data as"
                        + " real: do not start with dev, demo or ci until you know."),
        SOURCES_DISAGREE(
                "labplatform.data.installation is set in more than one place, and the places do not agree: one says"
                        + " real, another says synthetic.",
                "Look in the configuration files, the environment variables and the start command. If this installation"
                        + " holds real data, remove the setting wherever it says synthetic, and start with the prod"
                        + " profile, or with real and without dev, demo or ci. If all its data is made up, remove the"
                        + " setting everywhere and start with the dev, demo or ci profile and without prod. If you are"
                        + " not sure, treat the data as real: do not start with dev, demo or ci until you know."),
        UNKNOWN_SOURCE(
                "The configuration holds a source this version cannot read with certainty, so what"
                        + " labplatform.data.installation says cannot be established.",
                "The setting itself need not be wrong, and changing it or the profile does not settle this. Do not start"
                        + " this version here, whether the data is real or made up. Report it to whoever maintains the"
                        + " platform, and say what changed last, by name only and never with a value: a new version, a"
                        + " library, the server it runs in, a start option. If this is a first installation and nothing"
                        + " changed, say that, and where it runs. It starts again once that change is undone or the"
                        + " source has been reviewed."),
        JSON_GIVEN_TWICE(
                "The configuration gives spring.application.json (SPRING_APPLICATION_JSON) more than once. Only one of"
                        + " them is opened, so what labplatform.data.installation says cannot be established.",
                "Look in the configuration files, the environment variables and the start command. Read each one before you"
                        + " remove it: if any says real, treat the data as real. Keep one JSON setting at most, and state"
                        + " labplatform.data.installation outside it, as a setting of its own. If this installation holds"
                        + " real data, start it with the prod profile, or with real and without dev, demo or ci. If all"
                        + " its data is made up, start it with the dev, demo or ci profile and without prod. If you are"
                        + " not sure, treat the data as real: do not start with dev, demo or ci until you know."),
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
                "Outside the tests, labplatform.data.installation=synthetic is accepted only with the dev, demo or ci"
                        + " profile.",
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
