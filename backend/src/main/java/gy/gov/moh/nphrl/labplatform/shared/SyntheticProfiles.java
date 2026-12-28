package gy.gov.moh.nphrl.labplatform.shared;

import java.util.Objects;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;

/**
 * The one rule for where synthetic data may exist (plan Amendment 27, Errata 1, E6; A27-U0): the {@code dev},
 * {@code demo} or {@code ci} profile, and never {@code prod}, as the profile expression {@value #EXPRESSION}. The
 * synthetic seed runs only there, and the config loader lets the seed's made-up facilities exist only there.
 *
 * <p>Callers ask {@link #allow(Environment)}; they do not copy the expression, so the rule cannot drift between them
 * ({@code SyntheticProfilesTest} finds the expression in this class's bytecode only). The seed's reset rule
 * ({@code (dev | ci) & !demo & !prod}) is a different, narrower rule and stays with the seed.
 */
public final class SyntheticProfiles {

    /** The rule, as a Spring profile expression. */
    public static final String EXPRESSION = "(dev | demo | ci) & !prod";

    private static final Profiles PROFILES = Profiles.of(EXPRESSION);

    private SyntheticProfiles() {}

    /** Whether synthetic data may exist under {@code environment}'s active profiles. */
    public static boolean allow(Environment environment) {
        return Objects.requireNonNull(environment, "environment").acceptsProfiles(PROFILES);
    }

    /**
     * The same answer as a record's flag: synthetic where {@link #allow(Environment)} says so, else real. Meant for the
     * import alone, for a load's flag, until it asks the installation's own statement (register item 185). Nothing
     * calls it yet: the import still asks {@link #allow(Environment)}; step M4.33 moves it here, and step M4.34b's rule
     * will refuse any other caller.
     */
    public static Provenance provenance(Environment environment) {
        return allow(environment) ? Provenance.SYNTHETIC : Provenance.REAL;
    }
}
