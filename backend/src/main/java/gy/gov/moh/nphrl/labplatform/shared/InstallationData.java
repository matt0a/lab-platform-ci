package gy.gov.moh.nphrl.labplatform.shared;

import gy.gov.moh.nphrl.labplatform.shared.internal.InstallationRefusedException;
import gy.gov.moh.nphrl.labplatform.shared.internal.InstallationRefusedException.Reason;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.context.annotation.Role;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Component;
import org.springframework.util.PlaceholderResolutionException;

/**
 * What this installation holds: real data or made-up data (main-application plan, section 5d, step M4.31; register item
 * 185). It is decided once, here, from the environment, and nothing changes it afterwards: no request, user or
 * department has a say.
 *
 * <p>The setting {@value #SETTING} is read first, as text. If it is present and not exactly {@code real} or
 * {@code synthetic}, or cannot be resolved, the start is refused, whatever the profile. Then the profiles decide, and
 * the setting only where none does:
 *
 * <ol>
 *   <li>{@code prod}: real. The setting {@code synthetic} contradicts it and is refused.
 *   <li>{@code dev}, {@code demo} or {@code ci} ({@link SyntheticProfiles#allow}, asked and never copied): synthetic.
 *       The setting {@code real} contradicts it and is refused.
 *   <li>The setting {@code real}: real. The setting {@code synthetic}: synthetic if the {@code test} profile is
 *       accepted, else refused, since a synthetic installation outside the tests runs one of the profiles above.
 *   <li>Neither: refused, since nothing says which it is.
 * </ol>
 *
 * <p>The profiles are asked with {@link Environment#acceptsProfiles(Profiles)}, as {@link SyntheticProfiles} does, so
 * a default profile counts here as it does there.
 *
 * <p>As a bean it is the answer for the code that asks. The start itself is refused earlier, before the database is
 * touched, by {@code shared.internal.InstallationGuard}, which applies the same rule.
 *
 * <p>The infrastructure role is what lets the class be both a bean and {@code final}: Spring Modulith's observability
 * wraps a module's exposed beans, except infrastructure ones and configuration properties, in a generated subclass,
 * which a final class cannot have, and the application would not start. The role also keeps the bean from being made
 * lazy; nothing relies on that, since the guard is what refuses.
 */
@Component
@Role(BeanDefinition.ROLE_INFRASTRUCTURE)
public final class InstallationData {

    /** The setting an installation states its kind with, where no profile decides it: {@code real} or {@code synthetic}. */
    public static final String SETTING = "labplatform.data.installation";

    private final Provenance provenance;

    /** @throws InstallationRefusedException if the environment states nothing, contradicts itself or is malformed */
    public InstallationData(Environment environment) {
        this.provenance = decide(environment);
    }

    /**
     * The flag this installation's typed records carry: stamped on an entity at insert, bound by the native insert of a
     * patient. A copy takes its source's instead: a loaded result its load's (which must be this one), a susceptibility
     * test and its results their isolate's and letters', an alert and its notifications their subject's. A load still asks
     * the profiles (register item 185).
     */
    public Provenance provenance() {
        return provenance;
    }

    /**
     * The setting's text, null if absent. A value that names a setting nobody gives cannot be resolved: Spring's exception
     * quotes the value, so it is left out of the refusal, as a cause too.
     */
    private static String stated(Environment environment) {
        try {
            return environment.getProperty(SETTING);
        } catch (PlaceholderResolutionException unresolvable) {
            throw new InstallationRefusedException(Reason.MALFORMED);
        }
    }

    private static Provenance decide(Environment environment) {
        String stated = stated(environment);
        boolean real = "real".equals(stated);
        boolean synthetic = "synthetic".equals(stated);
        if (stated != null && !real && !synthetic) {
            throw new InstallationRefusedException(Reason.MALFORMED);
        }
        if (environment.acceptsProfiles(Profiles.of("prod"))) {
            if (synthetic) {
                throw new InstallationRefusedException(Reason.PROD_CONTRADICTED);
            }
            return Provenance.REAL;
        }
        if (SyntheticProfiles.allow(environment)) {
            if (real) {
                throw new InstallationRefusedException(Reason.SYNTHETIC_PROFILE_CONTRADICTED);
            }
            return Provenance.SYNTHETIC;
        }
        if (real) {
            return Provenance.REAL;
        }
        if (synthetic) {
            if (!environment.acceptsProfiles(Profiles.of("test"))) {
                throw new InstallationRefusedException(Reason.SYNTHETIC_OUTSIDE_TESTS);
            }
            return Provenance.SYNTHETIC;
        }
        throw new InstallationRefusedException(Reason.NOT_STATED);
    }
}
