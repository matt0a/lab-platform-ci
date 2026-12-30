package gy.gov.moh.nphrl.labplatform.shared;

import gy.gov.moh.nphrl.labplatform.shared.internal.InstallationRefusedException;
import gy.gov.moh.nphrl.labplatform.shared.internal.InstallationRefusedException.Reason;
import gy.gov.moh.nphrl.labplatform.shared.internal.ReviewedSources;
import gy.gov.moh.nphrl.labplatform.shared.internal.ReviewedSources.Statement;
import java.util.HashSet;
import java.util.Set;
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
 * <p>Every statement of the setting {@value #SETTING} is read first, as text, in every configuration source and not only
 * in the strongest. A statement that is not exactly {@code real} or {@code synthetic}, or cannot be resolved, refuses the
 * start, also where a stronger source hides it; so do two statements with different words. Both whatever the profile:
 * there is no exception, for the tests either (step M4.33e; register item 176). Then the profiles decide, and the one
 * word only where none does:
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
 * <p><b>What states the setting.</b> A name counts by its letters and digits alone, in lower case: the setting's own name
 * in any spelling, the variable's {@code LABPLATFORM_DATA_INSTALLATION} among them, <b>also as a key in a file</b>, where
 * Spring Boot itself would pass it over without a word. A name that begins so and goes on (a list's entry, a nested key,
 * {@code LABPLATFORM_DATA_INSTALLATION_FILE}) is malformed whatever it holds, so <b>no other setting may ever begin with
 * {@code labplatform.data.installation}</b>: the first start given one is refused.
 *
 * <p><b>What this reading does not see.</b> A file that was never loaded: a missing optional import, a mount that failed,
 * the file or document of a profile that is not active. A placeholder whose own setting is stated differently in two
 * places: {@code ${LABPLATFORM_DATA_INSTALLATION:real}} in a file says {@code synthetic} when the variable does, which is
 * why {@code ENVIRONMENT.md} advises against a placeholder here. What was merged before the sources existed. A source
 * added after the guard has run, except that the bean reads again when it is built. And a wrong profile with no word
 * stated against it: a real database started under {@code dev}, {@code demo} or {@code ci} is decided synthetic (register
 * item 176).
 *
 * <p><b>Which sources are read.</b> Only plain ones of a reviewed kind ({@link ReviewedSources}, step M4.33f). Any other
 * source refuses the start before a word is judged, whatever the profile.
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

    private static final String REAL = "real";
    private static final String SYNTHETIC = "synthetic";

    private final Provenance provenance;

    /**
     * @throws InstallationRefusedException if the environment states nothing, contradicts its profiles or itself, or holds
     *     a malformed statement
     */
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
     * Every statement of the setting as the word it gives, malformed ones refused. The value the application itself would
     * read is judged with the others, so one that only the ordinary reading finds is not missed.
     */
    private static Set<String> statedWords(Environment environment) {
        Set<String> words = new HashSet<>();
        for (Statement statement : ReviewedSources.statements(environment, SETTING)) {
            if (!statement.plain()) {
                throw new InstallationRefusedException(Reason.MALFORMED);
            }
            words.add(word(resolved(statement.value(), environment)));
        }
        try {
            String winning = environment.getProperty(SETTING);
            if (winning != null) {
                words.add(word(winning));
            }
        } catch (PlaceholderResolutionException unresolvable) {
            throw new InstallationRefusedException(Reason.MALFORMED);
        }
        return words;
    }

    /**
     * A statement's text with its placeholders resolved. One that names a setting nobody gives cannot be: Spring's
     * exception quotes the text, so it is left out of the refusal, as a cause too.
     */
    private static String resolved(Object value, Environment environment) {
        try {
            return environment.resolveRequiredPlaceholders(String.valueOf(value));
        } catch (PlaceholderResolutionException unresolvable) {
            throw new InstallationRefusedException(Reason.MALFORMED);
        }
    }

    private static String word(String text) {
        if (!text.equals(REAL) && !text.equals(SYNTHETIC)) {
            throw new InstallationRefusedException(Reason.MALFORMED);
        }
        return text;
    }

    private static Provenance decide(Environment environment) {
        Set<String> stated = statedWords(environment);
        if (stated.size() > 1) {
            throw new InstallationRefusedException(Reason.SOURCES_DISAGREE);
        }
        boolean real = stated.contains(REAL);
        boolean synthetic = stated.contains(SYNTHETIC);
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
