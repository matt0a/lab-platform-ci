package gy.gov.moh.nphrl.labplatform.imports.internal;

import gy.gov.moh.nphrl.labplatform.shared.SyntheticProfiles;
import java.util.Locale;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * The gate for real data (main-application plan 5c (i); step S5.10a): imports are open in the synthetic profiles, by the
 * application's one synthetic-profiles rule ({@link SyntheticProfiles#allow}, the rule that also decides
 * {@code is_synthetic}; called, never copied, E69), and elsewhere only when
 * {@code labplatform.imports.open-outside-synthetic-profiles} is {@code true}. While closed, every import request is
 * answered 403 {@code imports-not-open} before anything is read or written (the upload asks after its department
 * checks, E102 New (15)).
 *
 * <p>The setting is read once, at start: a value other than {@code true} or {@code false} (in any letter case) stops
 * the start with {@link #REFUSED}, which names the setting and never repeats the value.
 */
@Component
class ImportGate {

    static final String SETTING = "labplatform.imports.open-outside-synthetic-profiles";

    /** The start's refusal of a value that is neither {@code true} nor {@code false}. */
    static final String REFUSED = SETTING + " must be true or false (ENVIRONMENT.md, \"Loading results from files\").";

    private final boolean openOutsideSyntheticProfiles;
    private final Environment environment;

    ImportGate(ImportsProperties properties, Environment environment) {
        this.openOutsideSyntheticProfiles = parse(properties.openOutsideSyntheticProfiles());
        this.environment = environment;
    }

    /** Whether an import request may go on: in a synthetic profile, or with the setting on. */
    boolean open() {
        return SyntheticProfiles.allow(environment) || openOutsideSyntheticProfiles;
    }

    /**
     * The setting's value: {@code true} or {@code false} in any letter case, without spaces around it.
     *
     * @throws IllegalStateException with {@link #REFUSED} for anything else (blank and null included)
     */
    static boolean parse(String value) {
        if (value != null) {
            String lower = value.toLowerCase(Locale.ROOT);
            if (lower.equals("true")) {
                return true;
            }
            if (lower.equals("false")) {
                return false;
            }
        }
        throw new IllegalStateException(REFUSED);
    }
}
