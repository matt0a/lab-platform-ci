package gy.gov.moh.nphrl.labplatform.testsupport;

import java.util.List;

/**
 * The identity mode of a test's by-hand application start (main-application plan M3.9, section 5a (a)): every start
 * states its mode. A start with a profile ({@code ci}, {@code test}, and {@code dev} or {@code demo} through the
 * stand-in) states {@code local}; a start with no profile, which {@code local} refuses, states {@code oidc} with
 * placeholder provider settings (presence only in M3.9; the {@code .invalid} domain names nothing real) and an empty
 * seed password, which outranks any {@code SEED_USER_PASSWORD} of the environment ({@code oidc} refuses one).
 *
 * <p><b>A start that uses {@link #OIDC_WITH_PLACEHOLDERS} passes no seed password of its own.</b> Spring Boot joins
 * the values of an option given twice on the command line with a comma ({@code --a=x --a=} reads {@code "x,"}, and
 * even {@code --a= --a=} reads {@code ","}), so a second {@code --labplatform.seed.user-password} would make the
 * setting non-blank and the start would be refused.
 *
 * <p>A start with no profile also states what the installation holds (step M4.31b), or it is refused before any bean is
 * created: {@link #OIDC_WITH_PLACEHOLDERS} states {@code real}, the only word accepted without a profile. For the same
 * reason as above, a start that uses the list does not give that setting a second time.
 *
 * <p>From M3.15a an {@code oidc} start needs the fake provider's issuer instead (the compatibility table's row for
 * M3.15 to M3.20); this class is then the one place that changes.
 */
public final class IdentityModeArguments {

    /** {@code --labplatform.identity.mode=local}. */
    public static final String LOCAL = "--labplatform.identity.mode=local";

    /**
     * The command-line arguments of an {@code oidc} start with placeholder provider settings, no seed password, and the
     * statement that the installation is a real one.
     */
    public static final List<String> OIDC_WITH_PLACEHOLDERS = List.of(
            "--labplatform.identity.mode=oidc",
            "--labplatform.seed.user-password=",
            "--labplatform.identity.oidc.issuer-uri=https://idp.invalid/realms/synthetic",
            "--labplatform.identity.oidc.client-id=lab-platform-synthetic",
            "--labplatform.identity.oidc.public-origin=https://labs.invalid",
            "--labplatform.identity.oidc.fresh-authentication-verification=SYNTHETIC-CHECKLIST-ITEM",
            "--labplatform.identity.oidc.logout-style=none",
            "--labplatform.data.installation=real");

    private IdentityModeArguments() {}

    /** The arguments a start of {@code profile} states: {@link #OIDC_WITH_PLACEHOLDERS} for none, else {@link #LOCAL}. */
    public static List<String> forProfile(String profile) {
        return profile == null || profile.isBlank() ? OIDC_WITH_PLACEHOLDERS : List.of(LOCAL);
    }
}
